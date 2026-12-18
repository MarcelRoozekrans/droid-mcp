# Droid MCP

An Android app that turns the phone into an MCP server, so an AI assistant (Claude Code, Claude Desktop,
Cursor, your own agents) can see and operate it. Everything runs on the phone: no PC, no ADB cable.

- **Sees the screen** through an AccessibilityService, as a compact element list with refs
  (`[e12] Button "Send" #send {tap} @980,2210`), plus screenshots with optional ref overlays.
- **Acts** with node actions first (tap, set text, scroll), and falls back to gestures when needed.
- **Serves MCP over Streamable HTTP** (protocol 2025-11-25 down to 2024-11-05) from a foreground service,
  with bearer-token auth.
- **Optional Shizuku integration** for ADB-level extras: `shell`, any keycode, wake-up, and a fallback
  for typing into stubborn fields.
- **Safety:** you confirm sensitive actions on the phone, tool calls run one at a time, every call is
  written to an audit log, and the network is Tailscale-only by default.

## Tools

| Tool | What it does |
|---|---|
| `get_screen` | Element list with refs: role, label, view id, state flags, center point. Supports `filter`. |
| `screenshot` | JPEG of the screen. `mark_elements=true` draws the refs on it and returns the matching list. |
| `tap` / `long_press` | By ref (preferred) or x/y. |
| `type_text` | Replace or append text in a field; `submit=true` presses the keyboard action key. |
| `scroll` / `swipe` | Scroll a list in a direction (by ref or the main list), or a raw swipe. |
| `press_key` | back, home, recents, notifications, quick_settings, lock_screen, power_dialog, enter, volume; with Shizuku also `wakeup` and `keycode:<NAME>`. |
| `list_apps` / `launch_app` | Find and open apps by label or package. |
| `open_url` | https, geo and app deep links. tel/sms/mailto links need confirmation. |
| `wait_for` | Wait for text to appear or disappear, for an app to be in front, or for the screen to settle. |
| `read_notifications` / `dismiss_notification` | Needs notification access. |
| `device_info` | Model, Android version, screen, battery, lock state, IP addresses, capabilities. |
| `shell` | Shizuku only, off by default, and each call needs your confirmation. |

## Install

1. Install `app-release.apk` (sideload), or build it yourself: `./gradlew assembleRelease` (JDK 17+, Android SDK 35).
2. Open **Droid MCP** and work through the setup screen:
   - **Accessibility service:** enable *Droid MCP*. On Android 13+, sideloaded apps are blocked at first.
     Go to *App info › ⋮ › Allow restricted settings*, then enable it.
   - **Notifications:** allow them, because confirmations arrive as notifications.
   - **Battery: unrestricted:** this keeps the server alive. Samsung, Xiaomi and OnePlus phones often
     need extra steps; see dontkillmyapp.com.
   - **Notification access** (optional): needed for `read_notifications`.
   - **Shizuku** (optional): install Shizuku, start it (wireless debugging, no PC needed), then tap *Grant*.
3. Choose the network mode. **Tailscale** is the default and the recommendation. Then switch on *Run MCP server*.
4. Tap **Copy client config** and paste it into your client. For example:

```bash
claude mcp add --transport http android http://100.x.y.z:8765/mcp --header "Authorization: Bearer <token>"
```

## Security model

Whoever has the token controls the phone like you do. To keep that under control:

- **Network:** the server binds to the Tailscale address by default, so it can only be reached from your
  tailnet. *This phone only* (127.0.0.1) is for on-device clients or `adb forward`. *All networks* exposes
  the server to your Wi-Fi; avoid it.
- **Auth:** a random 256-bit bearer token is compared in constant time. *New token* revokes all clients.
  Requests with a non-localhost `Origin` are rejected, which blocks DNS-rebinding attacks from web pages.
- **Confirmations:** a notification asks you to *Allow* or *Deny*. No answer within 60 s, or notifications
  blocked, counts as deny. You'll be asked for:
  - taps on elements whose label matches the sensitive pattern (English and Dutch defaults: send/verstuur,
    pay/betaal, buy/koop, delete/verwijder, call/bel, …; you can edit the pattern),
  - `shell`,
  - tel/sms/mailto links.

  Tool calls are serialized, so the agent can't tap *Allow* on its own request.
- **Limits of the heuristic:** the pattern looks at the tapped element's label. It won't catch an unlabeled
  icon button, or a message sent with `type_text submit=true` (the keyboard's send key). Leave confirmations
  on, and treat the token like a password.
- **Prompt injection:** screen content is untrusted. A web page or message can contain text aimed at the
  model. The server tells clients this in its instructions, but the real protections are the confirmations
  and the narrow toolset.
- **Audit:** every call (tool, arguments, result, duration) is shown in the app and kept in `files/audit.log`.
  Typed text is logged as a length only.

## Known limitations

- Screenshots of apps that set FLAG_SECURE (banking, some streaming apps) are black. Their element lists
  usually still work.
- A secure lock screen can't be bypassed (by design). Unlock the phone, or keep the screen on while working.
- Apps that draw their own UI (games, Flutter/Unity canvas, maps) expose few or no elements. Use
  `screenshot` with coordinates there.
- Typing through the Shizuku fallback supports ASCII only (a limitation of `input text`).
- A Play Store release would conflict with Google's accessibility API policy. Distribute by sideloading or
  F-Droid.

## Project layout

```
app/src/main/java/io/github/droidmcp/
  mcp/       JSON-RPC dispatcher + Streamable HTTP transport (pure Kotlin/Ktor, unit-tested on the JVM)
  a11y/      AccessibilityService, screen → element-list model, input actions, notification listener
  tools/     The MCP tool definitions
  server/    Foreground service, settings, confirmations, audit log, policy gate
  shizuku/   Shizuku UserService (runs as the shell user) + client
  ui/        Setup screen
```

Tests: `./gradlew testDebugUnitTest`. They cover the protocol, sessions, auth, origin checks and batching.
The transport has also been checked against the official MCP Python SDK client.

## Ideas for v2

- A `tap_text` convenience tool, and multi-display support.
- An in-app "agent overlay" that shows what the AI is doing, with a big stop button.
- Per-app allow/deny lists (for example, never operate banking apps).
- OAuth 2.1 instead of a static token, for remote clients like claude.ai custom connectors.
