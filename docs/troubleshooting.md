# Troubleshooting

## Connecting

| Symptom | Cause / fix |
|---|---|
| *No Tailscale address found* under the switch | Tailscale isn't connected on the phone. Connect it, or choose another network mode. |
| Client: connection refused or timeout | The server isn't running (check the notification), you're using the wrong IP or port, or the client isn't on the tailnet. Test with `curl http://<ip>:8765/health`, which needs no token and should return `ok`. |
| `401 Unauthorized` | The token is wrong or missing. Copy the config again; tapping *New token* invalidates old ones. |
| `403 Forbidden origin` | A browser-based client sent a non-localhost `Origin`. Use a desktop client, or MCP Inspector on localhost. |
| `404 Session not found` | The app restarted, or the session sat idle for 24 h, since the client connected. Good clients re-initialize automatically; otherwise reconnect. |
| Works for a while, then stops | Android killed the service. Set battery to unrestricted, check [dontkillmyapp.com](https://dontkillmyapp.com) for your phone, and consider *Keep CPU & Wi-Fi awake*. |

## Tools

| Error / symptom | Fix |
|---|---|
| "accessibility service is not running" | Enable it in the app. On Android 13+ allow restricted settings first (see [getting-started](getting-started.md#restricted-setting-on-android-13)). Some phones turn it off after an app update or a crash, so enable it again. |
| "Unknown or stale ref" | The screen changed since the last `get_screen`. Call it again and use the new refs. |
| `get_screen` shows almost nothing | The app draws its own UI (game, map, Flutter canvas, video). Use `screenshot` with `mark_elements` and coordinate taps. Or the screen is off or locked: check `device_info`. |
| "Screenshot blocked … FLAG_SECURE" | The app forbids screenshots (banking, DRM). Use `get_screen`. |
| `type_text`: "field rejected text input" | Some custom inputs ignore the accessibility set-text action. Enable Shizuku and *Enable shell tool* for the keyboard fallback (ASCII only). |
| Taps hit the wrong spot | Coordinates were guessed from a downscaled screenshot. Use refs, or `mark_elements=true`, and remember that `@x,y` is in full-resolution screen pixels. |
| A confirmation never appears | Notifications are blocked for Droid MCP, or the *Action confirmations* channel is muted. The request is then denied, because it fails closed. |
| Every tap asks for confirmation | Your sensitive pattern is too broad, for example a word without `\b` boundaries. Edit it in the app. |
| `shell` isn't in the tool list | Turn on *Enable shell tool* in the app. The client may need to reconnect to refresh its tool list. |
| "Shizuku is not running" | Start Shizuku again. After a reboot it needs restarting with wireless debugging, unless the phone is rooted. |

## Diagnostics

- `files/audit.log` in the app's data folder lists every call with its ok/error status and duration. Read it with
  `adb shell run-as io.github.droidmcp cat files/audit.log` on debug builds.
- `adb logcat | grep -i droidmcp` shows crashes and service lifecycle events.
- `device_info` shows in one call which services the server can currently reach.
