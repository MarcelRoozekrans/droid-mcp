# Architecture

## Overview

```mermaid
flowchart LR
    C[MCP client<br/>Claude Code / Desktop / Cursor] -- "HTTP POST /mcp<br/>Bearer token" --> H

    subgraph Phone["Droid MCP (one APK)"]
        direction LR
        subgraph FG["McpService (foreground service)"]
            H[McpHttpServer<br/>Ktor CIO] --> D[McpDispatcher<br/>JSON-RPC, serialized calls]
            D --> G[AndroidGate<br/>confirm + audit]
        end
        G --> T[AndroidTools]
        T --> A[PilotService<br/>AccessibilityService]
        T --> N[NotifListener]
        T --> S[ShizukuShell]
        G -. heads-up prompt .-> U((Owner))
        A --> SC[Screen<br/>tree → element list]
        A --> AC[Actions<br/>node actions / gestures]
    end

    S -- "Binder (UserService)" --> SH[ShellService<br/>runs as shell uid]
```

The app has four parts that run independently and meet in `App`:

| Component | Android type | Lifetime |
|---|---|---|
| `PilotService` | AccessibilityService | Bound by the system for as long as the user leaves the service enabled. |
| `McpService` | Foreground service (`specialUse`) | While *Run MCP server* is on. |
| `NotifListener` | NotificationListenerService | While notification access is granted. |
| `ShellService` | Shizuku UserService, in a separate process | Started on first use, while Shizuku runs. |

## Server lifecycle

`McpService` owns the listener. On start, on a settings change and on a network change it reconciles with
the current settings under a mutex: the old engine stops completely before the new one binds, so two
instances never race for the same port. A `ConnectivityManager` callback triggers the same path, so a new
Tailscale address is picked up without a restart. When the tailnet disappears the service stays up and
reports that it is waiting, instead of staying bound to an address that no longer exists. Rebinding is
skipped when the address and port are unchanged.

## Request flow

1. **Transport** (`mcp/McpHttpServer.kt`). Ktor CIO accepts `POST /mcp` and rejects it unless the request
   has the right `Authorization: Bearer`, compared in constant time, and either no `Origin` header or a
   localhost one. A successful `initialize` creates an `Mcp-Session-Id`. Ids expire after 24 h without
   use, and at most 64 are kept, so a long-running server doesn't accumulate them. A request with an
   unknown or expired session id gets 404, which tells the client to re-initialize (for example after the
   app restarts). Responses are plain `application/json`. Notifications get `202 Accepted`. `GET /mcp`
   returns 405 because the server never pushes server-initiated messages. Each session owns a
   `SessionState`; `DELETE /mcp` removes the session and closes that state, which cancels its active
   calls and refuses calls already admitted but not yet started. Expiry and capacity eviction close
   only idle sessions atomically with admission, and a validated POST holds a session lease until
   its body finishes so eviction cannot invalidate it mid-request; when all 64 sessions are busy a
   new `initialize` gets 503 so the cap is never exceeded.
2. **Dispatch** (`mcp/McpDispatcher.kt`). Pure Kotlin with no Android dependencies, so it's unit-tested on
   the JVM. It handles `initialize` (version negotiation from `2025-11-25` down to `2024-11-05`), `ping`,
   `tools/list` and `tools/call`, and returns empty lists for the resources and prompts methods. It also
   accepts batches, for older clients. A 2.0 `notifications/cancelled` marks the matching active or queued
   call of its session cancelled immediately, without waiting for the call mutex; handlers observe
   `ToolCall.isCancelled` between steps. A queued call that was cancelled returns an error before it
   starts. Sessionless calls have no cancellation identity, so a cancellation notification without a
   session is ignored; duplicate in-flight request ids in one session are rejected after numeric
   normalization (`1`, `1.0` and `1e0` share a key; string ids stay distinct). Batch tool calls are
   admitted up front, in the batch's own order, so a cancellation after its call in the same body
   stops it before it starts, a cancellation before its call is a no-op, and a cancellation from
   another request reaches a member queued behind an earlier one. Pass 2 of the batch skips id-less
   messages that carry a method because pass 1 already applied them; invalid id-less messages still
   get their error response.
3. **Serialization.** All `tools/call` executions go through a single `Mutex`. Phone input isn't
   concurrent anyway, and this is what makes confirmations safe: no other tool can run, and so tap
   *Allow*, while a prompt is waiting.
4. **Gate** (`server/AndroidGate.kt`). Tools marked `sensitive` (currently `shell`) need confirmation
   before they run. After every call, the gate writes an audit line.
5. **Tool** (`tools/AndroidTools.kt`). Thin handlers that check arguments, call into `a11y/`, wait for the
   UI to settle, and report the foreground app. Per-target confirmations (taps on "Send", tel: links)
   happen in here through `Guard`, because only the tool knows what it's about to touch.

## Screen model (`a11y/Screen.kt`)

The model needs something smaller and more stable than raw accessibility nodes:

- **Windows.** It walks `AccessibilityService.getWindows()` from the top layer down. It skips the keyboard
  (reported as `keyboard: visible`), overlays and dividers. Small inactive system windows (status and
  navigation bars) are left out unless `include_system` is set. Dialogs, popups and the notification shade
  are always included.
- **Which nodes become elements:**
  - any visible node that is clickable, long-clickable, editable, scrollable or checkable,
  - plus visible nodes with text or a description that aren't already inside a labelled clickable container.
  A clickable container without a label of its own takes its descendants' text, and those descendants
  aren't listed again. That's why a chat row shows up as one `Item "Anna · Tot straks! · 12:41"` instead
  of four lines.
- **Refs** come from a process-wide counter that never resets between snapshots. The ref map only holds
  the latest snapshot, so an old ref fails with "stale". `resolve()` also calls `node.refresh()`, so an
  element that disappeared since the snapshot fails cleanly.

A typical screen comes to 1–4k tokens as an element list. A screenshot costs more, and the model has to
guess coordinates from it.

## Actions (`a11y/Actions.kt`)

The general rule: **use the semantic action first, and fall back to a gesture.**

| Operation | First choice | Fallbacks |
|---|---|---|
| Tap | `ACTION_CLICK` on the node | Clickable ancestor (up to 4 levels), then a tap gesture at the center |
| Type | `ACTION_SET_TEXT` | Shizuku `input text` (ASCII) |
| Submit | `ACTION_IME_ENTER` | Shizuku `KEYCODE_ENTER` |
| Scroll | `ACTION_SCROLL_DOWN/UP/LEFT/RIGHT` | `SCROLL_FORWARD/BACKWARD`, then a swipe across the container |

Node actions work no matter where the element is on screen, and they don't depend on animations or
overlays. Gestures cover apps that draw their own UI.

**Settling.** `PilotService` records when the last accessibility event arrived. `waitIdle()` waits for a
quiet period, so each action returns after the UI has finished reacting instead of after a fixed sleep.
`wait_for` uses the same event stream (a `SharedFlow`) to wake up instead of polling.

## Screenshots

`AccessibilityService.takeScreenshot()` (API 30+) gives a hardware buffer without the MediaProjection
consent dialog. The system allows about one capture per 333 ms, so rate-limit errors are retried with
backoff. A secure window is reported as a clear error. With `mark_elements`, ref boxes are drawn on the
full-resolution bitmap before it's scaled down and encoded as JPEG.

## Shizuku

Shizuku starts a process with ADB (`shell` uid) privileges. Droid MCP binds a **UserService**
(`ShellService`, defined by `IShellService.aidl`) into that process and runs commands there with
`sh -c`. Output is capped at 64 KB and every command has a timeout. Shizuku is optional. Without it,
the features that depend on it return a clear error.

## Why these choices

- **Not the Kotlin MCP SDK.** The server only needs the tools capability over JSON-response Streamable
  HTTP. That's about 300 lines and has no dependencies to fall behind the spec. It's tested against the
  official Python SDK client.
- **Plain Views instead of Compose** for the setup screen. It has no extra dependencies and the APK stays
  small. It's a settings screen, not a product UI.
- **Tool calls are serialized.** Simpler and safer, as explained above. Parallel read-only calls would make
  little difference.
- **minSdk 30.** It's needed for `takeScreenshot()`, `ACTION_IME_ENTER` and `stateDescription`, and covers
  the vast majority of phones in use.
