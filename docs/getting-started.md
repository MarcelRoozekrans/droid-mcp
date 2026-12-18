# Getting started

This guide takes you from a fresh install to an AI client tapping around on your phone.

## Requirements

- Android 11 (API 30) or newer.
- An MCP client that supports **Streamable HTTP**: Claude Code, Claude Desktop, Cursor, VS Code, MCP Inspector, or your own client built on an MCP SDK.
- Recommended: [Tailscale](https://tailscale.com) on both the phone and the client machine.
- Optional: [Shizuku](https://shizuku.rikka.app) for ADB-level extras.

## 1. Install the app

Download the APK from the [Releases](../../releases) page, or build it yourself:

```bash
./gradlew assembleRelease
# → app/build/outputs/apk/release/app-release.apk
```

Install it by opening the APK on the phone, or with `adb install app-release.apk`.

> Building yourself? Configure your own signing key (see [development.md](development.md#signing)).
> Android only installs an update over an existing install when both are signed with the same key.

## 2. Grant permissions

Open **Droid MCP**. The setup screen shows a status line for each item.

| Item | Needed for | How |
|---|---|---|
| Accessibility service | Everything: reading the screen, input, screenshots | *Open settings* → Installed apps → Droid MCP → on |
| Notifications | Confirmation prompts | *Allow* |
| Battery: unrestricted | Keeping the server alive in the background | *Fix* → Allow |
| Notification access | `read_notifications`, `dismiss_notification` | *Open settings* → Droid MCP → on |
| Shizuku | `shell`, raw keycodes, `wakeup`, the typing fallback | Start Shizuku, then *Grant* |

### "Restricted setting" on Android 13+

Android blocks accessibility access for sideloaded apps until you allow it:

1. Try to enable the service once. You'll see a "Restricted setting" dialog.
2. Go to **Settings › Apps › Droid MCP**, open the **⋮** menu, and choose **Allow restricted settings**.
3. Enable the accessibility service again.

### Aggressive battery managers

Samsung, Xiaomi, OnePlus, Huawei and some other brands stop background services even when battery
optimisation is off. Look up your phone on [dontkillmyapp.com](https://dontkillmyapp.com). Typical fixes
are "never sleeping apps" on Samsung and "autostart" plus "no restrictions" on Xiaomi. If the server
must survive long idle periods, also turn on *Keep CPU & Wi-Fi awake* in the app.

## 3. Choose how clients connect

| Mode | Binds to | Use when |
|---|---|---|
| **Tailscale only** (default) | the phone's `100.x.y.z` address | Your client runs on another machine in your tailnet. Recommended. |
| **This phone only** | `127.0.0.1` | The client runs on the phone (Termux, for example), or you tunnel with `adb forward`. |
| **All networks** | `0.0.0.0` | Last resort on a network you trust. Anyone on that network can reach the port, protected only by the token. |

The default port is **8765**. You can change it in the app.

Using USB instead of Tailscale? Pick *This phone only*, then on the PC run:

```bash
adb forward tcp:8765 tcp:8765
# client URL: http://127.0.0.1:8765/mcp
```

## 4. Start the server

Turn on **Run MCP server**. A persistent notification shows the URL. If the server can't start (for
example, Tailscale isn't connected), the reason appears under the switch.

## 5. Connect a client

Tap **Copy client config**. The clipboard then holds both snippets below, with your URL and token
filled in.

### Claude Code

```bash
claude mcp add --transport http android http://100.x.y.z:8765/mcp \
  --header "Authorization: Bearer <token>"
```

### Claude Desktop, Cursor, VS Code and other JSON-configured clients

```json
{
  "mcpServers": {
    "android": {
      "type": "http",
      "url": "http://100.x.y.z:8765/mcp",
      "headers": { "Authorization": "Bearer <token>" }
    }
  }
}
```

The exact key (`type: "http"` or `"streamable-http"`) varies by client. Check your client's docs.

### MCP Inspector

```bash
npx @modelcontextprotocol/inspector
```

Choose transport **Streamable HTTP**, enter the URL, and add the header `Authorization: Bearer <token>`.

## 6. First test

Ask your assistant:

> Use the android tools: call device_info, then get_screen, then open the Settings app and tell me the Android version shown under "About phone".

Every tool call appears under **Activity** in the app.

## Next

- [Tools reference](tools.md): every tool and its arguments.
- [Security model](security.md): read this before you use it for real.
- [Troubleshooting](troubleshooting.md).
