# Droid MCP

**Let an AI assistant use your Android phone.** Droid MCP is an Android app that runs a
[Model Context Protocol](https://modelcontextprotocol.io) server on the phone itself. Claude Code, Claude
Desktop, Cursor or your own agent can read the screen, tap, type, scroll, launch apps and read
notifications, without a PC, ADB cable or root.

```
you › Open WhatsApp and tell me what Anna's last message was.

  get_screen → launch_app("WhatsApp") → get_screen(filter: "Anna")
  [e44] Item "Anna · Tot straks! · 12:41" {tap,long} @540,420

claude › Anna's last message (12:41) was "Tot straks!"
```

## Highlights

- **Reads the screen as text, not pixels.** The accessibility tree is turned into a compact element list
  with stable refs (`[e12] Button "Send" #send {tap} @980,2210`), so the model works with refs instead of
  guessing coordinates. Screenshots, with optional ref overlays, cover canvas-drawn apps.
- **Reliable input.** Accessibility node actions come first, with gesture fallbacks. Every action waits
  until the UI has settled before it returns.
- **Standard MCP.** Streamable HTTP, protocol versions `2025-11-25` to `2024-11-05`, tested against the
  official MCP SDK client.
- **Safety built in.**
  - The server is reachable over Tailscale only by default, and needs a bearer token.
  - You confirm sending, paying, deleting and calling on the phone, and it denies if you don't answer.
  - Tool calls are serialized, and everything goes into an audit log.
- **Optional Shizuku integration** for ADB-level extras: a `shell` tool, raw keycodes and wake-up.

## Tools

`get_screen` · `screenshot` · `screen_state` · `tap` · `tap_many` · `long_press` · `type_text` · `scroll` · `swipe` · `press_key` ·
`list_apps` · `launch_app` · `open_url` · `wait_for` · `read_notifications` · `dismiss_notification` ·
`device_info` · `shell` (Shizuku, opt-in)

See the [tools reference](docs/tools.md) for arguments and behaviour.

## Quick start

1. Install the APK from [Releases](../../releases), or build it: `./gradlew assembleRelease`.
2. Open **Droid MCP** and grant the accessibility service, notifications and unrestricted battery use.
   On Android 13+, first choose *App info › ⋮ › Allow restricted settings*.
3. Turn on **Run MCP server** (Tailscale mode by default), then tap **Copy client config**.
4. Add the server to your client:

```bash
claude mcp add --transport http android http://<phone-tailscale-ip>:8765/mcp \
  --header "Authorization: Bearer <token>"
```

The full walkthrough is in [docs/getting-started.md](docs/getting-started.md).

## Documentation

| | |
|---|---|
| [Getting started](docs/getting-started.md) | Install, permissions, network modes, client setup |
| [Tools reference](docs/tools.md) | Element model, every tool and argument |
| [Architecture](docs/architecture.md) | Components, request flow, screen model, design choices |
| [Security model](docs/security.md) | Threats, protections, and their limits. Read this. |
| [Troubleshooting](docs/troubleshooting.md) | Connection, permission and tool problems |
| [Development](docs/development.md) | Building, testing, adding tools, signing, CI |

## Limitations

- Apps that set `FLAG_SECURE` (banking, DRM) can't be screenshotted. Their element lists usually still work.
- Droid MCP can't get past a secure lock screen. That's by design.
- Games, maps and other canvas-drawn UIs expose few elements, so use screenshots and coordinates there.
- It isn't eligible for the Play Store under Google's accessibility API policy. Distribute by sideloading
  or F-Droid.

## Status

v0.1.0 is an early release. The MCP layer, argument handling, the confirmation policy, and the
Android-side prefs, audit log and confirmations have JVM tests (Robolectric where Android objects are
needed). The on-device behaviour still needs testing across phone brands and Android versions. Issues and
PRs are welcome.
