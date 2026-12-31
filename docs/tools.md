# Tools reference

Every tool returns text content. `screenshot` also returns a JPEG image. An expected failure (stale ref,
user denied, no permission) comes back as a normal result with `isError: true` and a message the model
can act on. Unknown tools and malformed requests return JSON-RPC errors.

Tool calls run **one at a time**. A call that's waiting, such as `wait_for` or a pending confirmation,
holds up the calls behind it.

## The element model

`get_screen` describes the UI like this:

```
app: com.whatsapp (HomeActivity) | screen 1080x2400 portrait | keyboard: hidden

# app window: com.whatsapp (active)
[e41] Text "WhatsApp" @180,160
[e42] Button desc="Search" #menuitem_search {tap} @860,160
[e43] Group #conversations_row_contact_name
  [e44] Item "Anna · Tot straks! · 12:41" {tap,long} @540,420
  [e45] Item "Family · Photo · 11:02" {tap,long} @540,600
[e46] Button desc="New chat" #fab {tap} @960,2150
```

| Part | Meaning |
|---|---|
| `[e44]` | The ref. Pass it to `tap`, `type_text`, `long_press` or `scroll`. |
| Role | `Button`, `Input`, `Text`, `Item` (a clickable container), `Group`, `Switch`, `ImageView`, and so on. |
| `"…"` | The label: the element's own text or content description. A clickable container with no label of its own gets its descendants' text joined with `·`. |
| `desc=` / `hint=` | The content description when it differs from the label, and the hint text of an input. |
| `#id` | The view id, without the package prefix. |
| `{…}` | Flags: `tap`, `long`, `edit`, `scroll`, `checked`/`unchecked`, `selected`, `focused`, `disabled`, `password`, and the state description (for example `On`). |
| `@x,y` | The center of the element in screen pixels. Useful for `tap` with coordinates when there's no ref. |

Indentation shows nesting. Refs keep counting up across snapshots (`e1…e40`, then `e41…`). A ref from an
older snapshot is rejected as stale, so the model can't accidentally tap a different element that happens
to have the same number.

## Screen

### `get_screen`
Lists the current UI. Read-only.

| Argument | Type | Default | |
|---|---|---|---|
| `filter` | string | none | Only elements whose label or view id contains this text (case-insensitive). Results are flat, without indentation. |
| `max_elements` | int | 200 | Range 10–1000. Elements past the cap are counted in a "… N more" line. |
| `include_system` | bool | false | Also include the status bar and navigation bar windows. Dialogs and the notification shade are always included. |

### `screenshot`
Captures the screen as a JPEG. Read-only. The image is preprocessed on the device: crop first, then
downscale to `max_size`, then JPEG-encode. Smaller images cost fewer tokens and speed up every later
model turn.

| Argument | Type | Default | |
|---|---|---|---|
| `max_size` | int | 1024 | Longest side of the returned image in pixels, 256–2048; applies after cropping. |
| `quality` | int | 70 | JPEG quality, 30–95. |
| `mark_elements` | bool | false | Draws a box and its ref on every interactive element, and also returns the matching element list. This takes a fresh snapshot, so earlier refs become stale. |
| `region` | string | none | Crop area in device pixels as `x,y,w,h` before scaling. Keeps the panel you need sharp at the same token budget. Clamped to the screen: partly off-screen edges are trimmed and the metadata `region` reports the actual crop; a rectangle that does not overlap the screen is an error. Cannot be combined with `only_changed`. |
| `only_changed` | bool | false | Compare a 4px average-luma grid with this MCP session's previous full screenshot and crop to the changed area (expanded by 24 device px). Returns text-only `{"changed":false}` with no image when nothing changed. The first call for a session (or a sessionless call) returns the full frame with `"baseline":"first"` or `"baseline":"none"`. |

Every image reply includes one JSON text line with `region`, the encoded `image` size and
`scale_x` / `scale_y` (full-precision ratios; `device_x = region_x + pixel_x / scale_x`,
`device_y = region_y + pixel_y / scale_y`). A full-frame screenshot reports
`region: "0,0,screenW,screenH"`, so clients never need to guess a pixel-to-device factor from
`max_size`. Both ratios are reported because each dimension scales and rounds independently for
narrow crops. `only_changed` also
reports `changed` and the number of changed luma `cells`. Full-frame `screenshot` calls, including
`only_changed`, advance that session's baseline after the image encodes successfully; `region` calls do
not. `only_changed` with `mark_elements=true` does not take an element snapshot on the unchanged result,
so existing refs stay valid. If an image reply is lost or encoding fails before you saw it, call a full
`screenshot` (omit `only_changed`) to restore the complete current view and reset the baseline.
Baselines are kept per MCP session (bounded to the last 8 active sessions) so one client cannot advance
another's change view.

Example: after tapping Upgrade in a panel, request `screenshot({ region: "300,600,620,900", max_size: 512, quality: 45 })`
to read only the panel; or `screenshot({ only_changed: true, max_size: 512, quality: 45 })` to get the
small changed area (or just `{"changed":false}`).

Apps that set `FLAG_SECURE` return an error instead of an image. Use `get_screen` for those.

If the display turns off or locks, the accessibility screenshot callback is bounded at 5 s and a
gesture callback at 10 s; the call returns a clear timeout `ToolError` instead of holding the tool
mutex. For `tap_many`, a gesture timeout keeps the completed-tap count, reports the timed-out point
as having an unknown outcome (it may still be applied), and notes that remaining taps were not sent.
Unlock the phone, check the screen, and retry only what is still needed.

### `screen_state`
Compact text state of the screen. Read-only, no image returned. Poll it between taps or after `tap_many`
instead of sending screenshots: each screenshot stays in the model's context and slows every later turn.

| Argument | Type | Default | |
|---|---|---|---|
| `step` | int | 4 | Red-blob scan step in pixels, 2–12. |
| `min_red` | int | 4 | Minimum red samples for a blob, 1–50. |
| `since_hash` | string | none | The `hash` from your previous `screen_state` reply. When given, `changed` is `true` if the current frame hash differs. |

Returns one JSON line: `yellowBar` (fraction) and `yellowBarOn` for the bottom order bar of the base
HUD, `redDots` (small saturated-red blobs with device `x`, `y` and 12x24 grid `cell`), `hash`, and
`changed` (`true`/`false` when `since_hash` is passed, `null` without it). `changed` compares an 8x8
dHash and is approximate: a tiny change such as a 20x20 red dot between hash samples can leave
`changed=false` even when `redDots` changes, so confirm with `redDots` or a screenshot. `redDots` also
catches small red game art, so confirm with a screenshot before acting on a dot.

## Input

All input tools wait until the screen settles (no accessibility events for 300 ms, at most 2.5 s) before
they return.

### `tap`
| Argument | Type | |
|---|---|---|
| `ref` | string | Preferred. Tries the element's click action, then its clickable ancestors (up to 4 levels), then a tap gesture at its center. |
| `x`, `y` | int | Used when there's no `ref`. Performs a tap gesture. |

Asks for confirmation when the target's label matches the sensitive pattern (see [security.md](security.md)).

### `tap_many`
| Argument | Type | Default | |
|---|---|---|---|
| `points` | string | required | Screen points as `x,y` pairs separated by `;` or newlines, at most 100. |
| `interval_ms` | int | 150 | Pause between taps, 0–2000. |
| `wait_ms` | int | 0 | Extra pause after the last tap before the screen settle check, 0–5000. |
| `snapshot_ms` | int | none | Requested delay in ms after the last tap completes before taking one snapshot JPEG, 0–2000. Omit for no image. |
| `snapshot_max_size` | int | 1024 | Snapshot longest side in pixels, 256–2048. |
| `snapshot_quality` | int | 50 | Snapshot JPEG quality, 30–95. |

Runs each point as a short gesture in one call: repeated taps on one point, double taps (the same point
twice, `interval_ms` around 110) or a planned sequence. Every point is bounds-checked before the first tap.
Like `tap`, each point asks the owner for confirmation when the element at that position has a sensitive
label. A denied confirmation names the point and how many taps were already applied, and keeps its
no-retry instruction. A gesture Android cancels returns a gesture-cancelled error with the point and the
number of completed taps; a submitted but Android-cancelled tap is not counted in `applied`.

With `snapshot_ms`, the call requests one full-frame JPEG that many milliseconds after the last tap
completes (before `wait_ms` and the settle wait) and returns it with the same `region`/`image`/
`scale_x`/`scale_y` text line as `screenshot`; this can catch click animations and verify where a tap
landed. The summary reports the requested delay and the measured time from the last tap to the
returned frame, because the system's ~333 ms minimum screenshot interval can add a retry delay; avoid a
`screenshot` call in the same `execute` right before the tap if you need a short animation. If the
snapshot fails after the taps completed (for example a secure window, timeout or rate limit), the call
still settles and reports all completed taps plus a separate snapshot warning, so the taps must not be
repeated. The snapshot is independent of the per-session `only_changed` baseline. Cancellation is
polled during the snapshot delay, retry backoff, capture and encoding; a cancelled call skips the
image but still reports the applied taps.

### `tap_area`
| Argument | Type | Default | |
|---|---|---|---|
| `region` | string | required | Target box in device pixels as `x,y,w,h`; clamped to the screen. |
| `pattern` | string | `center` | `center` taps the exact midpoint; `plus` taps the midpoint plus four quarter-offset points inside the box. |
| `interval_ms` | int | 200 | Pause between taps, 0–2000. |
| `wait_ms` | int | 600 | Extra pause after the last tap before settling, 0–5000. |

Taps the middle of a device-pixel rectangle, or a 5-point plus cluster inside it. Use it after a tight
screenshot crop around a target (a present box, building, large icon): pass the target's solid-body box
as `region`; `center` taps its exact midpoint so the caller does not have to compute the center, and
`plus` adds four points at quarter-width/height offsets for large map objects whose coordinate estimate
is uncertain by ±20–30 px. Duplicate points are removed (a tiny box still taps once per unique spot).
Never use `plus` on action buttons, tabs, popups or small controls, where repeated taps can double-fire
or hit the next panel. It uses the same per-point sensitive-target confirmation, cancellation and
gesture-timeout accounting as `tap_many` and reports the region and center coordinate in its result.

`notifications/cancelled` stops the remaining taps only when the call has an MCP session; sessionless
calls cannot be cancelled by a notification. For a session-backed call, cancellation stops the batch
before the next tap is dispatched and the error names the next point and how many completed taps were
applied. A queued call cancelled before it starts returns `Request cancelled before it started` without a
point or count; cancellation after the last tap can return success. `DELETE /mcp` cancels every active or
queued call of that session the same way. Gesture submission is ordered against cancellation, so a
cancelled call never dispatches another tap; a tap already submitted either completes and is counted or
is cancelled by Android and is not counted. A pending confirmation prompt for a cancelled tap is
dismissed right away, and an allowed confirmation is not accepted if the call was cancelled.

### `long_press`
Takes the same `ref` or `x`/`y`, plus `duration_ms` (default 800, range 300–5000) for coordinate presses.
Asks for confirmation like `tap` when the target's label matches the sensitive pattern.

### `type_text`
| Argument | Type | Default | |
|---|---|---|---|
| `text` | string | required | An empty string clears the field when `mode=replace`. |
| `ref` | string | focused field | An `Input` ref, or any element that contains an input. |
| `mode` | `replace` \| `append` | `replace` | |
| `submit` | bool | false | Presses the keyboard action key afterwards (search, send, go). |

Uses the accessibility "set text" action. If the field rejects it, Shizuku is ready and *Enable shell tool*
is on, it falls back to `input text`, which supports ASCII only.

### `scroll`
| Argument | Type | |
|---|---|---|
| `direction` | `down` \| `up` \| `left` \| `right` | Which way to reveal more content. `down` shows what's below. |
| `ref` | string | Any element inside the list. The nearest scrollable ancestor is used. Without a ref, the largest scrollable area on screen is used. |

Tries the directional scroll action, then the generic forward/backward action, then a swipe gesture.

### `swipe`
`x1`, `y1`, `x2`, `y2` (required) and `duration_ms` (default 300). For lists, `scroll` is more reliable.

### `press_key`
| Key | Notes |
|---|---|
| `back`, `home`, `recents` | |
| `notifications`, `quick_settings` | Pull down the shade. |
| `lock_screen`, `power_dialog` | |
| `enter` | The keyboard action key on the focused field. Falls back to `KEYCODE_ENTER` via Shizuku when the shell tool is on. |
| `volume_up`, `volume_down` | |
| `wakeup` | Needs Shizuku and *Enable shell tool*. |
| `keycode:<NAME or number>` | Needs Shizuku and *Enable shell tool*. For example `keycode:KEYCODE_MEDIA_PLAY_PAUSE` or `keycode:85`. |

## Apps and links

### `list_apps`
Optional `filter`. Returns `Label — package` lines for every launchable app. Read-only.

### `launch_app`
`app` takes a package name (`com.whatsapp`), an exact label (`WhatsApp`) or part of a label. If several
apps match, it returns an error listing them. Waits up to 5 s for the app to come to the foreground.

### `open_url`
`url` with a scheme, such as `https://…`, `geo:52.33,4.64`, or an app deep link. `tel:`, `sms:`, `smsto:`,
`mms:` and `mailto:` need confirmation. `intent:`, `file:` and `content:` are refused.

## Waiting

### `wait_for`
| Argument | Type | Default | |
|---|---|---|---|
| `text` | string | none | Case-insensitive substring to look for in any visible element. |
| `gone` | bool | false | Wait for `text` to disappear instead. |
| `package` | string | none | This package must be in the foreground. |
| `timeout_ms` | int | 10000 | Maximum 60000. |

With neither `text` nor `package`, it waits until the screen stops changing for 500 ms. It wakes up on
accessibility events rather than polling with snapshots, so waiting costs almost nothing. Read-only.

## Notifications
Both tools need notification access.

### `read_notifications`
`limit` (default 30) and `app` (a package filter). Each line has the time, app, title and text (up to 300
characters), plus a `key`. Read-only.

### `dismiss_notification`
Takes the `key` from `read_notifications`. Asks for confirmation first, showing the app, title and text.

## Device

### `device_info`
Shows the model, Android version, screen size, whether the screen is on and locked, battery level and
charging state, the foreground app, which services are running, Shizuku status and IPv4 addresses.
Read-only.

### `shell`
Only listed when *Enable shell tool* is on in the app. Needs Shizuku.

| Argument | Type | Default |
|---|---|---|
| `command` | string | required. Runs with `sh -c` as the `shell` user. |
| `timeout_ms` | int | 15000 (500–120000) |

Returns `exit=<code>` followed by the combined stdout and stderr, at most 64 KB. **Every call needs
confirmation.**

## Server instructions

During `initialize`, the server sends instructions that steer the model toward the get_screen → act →
get_screen loop. They also tell it to prefer refs over coordinates, not to retry denied actions, and to
treat on-screen text as untrusted. You can find the text in `App.INSTRUCTIONS`.
