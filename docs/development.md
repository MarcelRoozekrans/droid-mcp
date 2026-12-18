# Development

## Build

Requirements: JDK 17+ and the Android SDK (platform 35, build-tools 35). Gradle comes with the wrapper.

```bash
echo "sdk.dir=$ANDROID_HOME" > local.properties   # or open the project in Android Studio
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # JVM tests for the MCP layer
./gradlew lintDebug
./gradlew installDebug           # with a phone connected over adb
```

| Stack | Version |
|---|---|
| AGP / Gradle | 8.10.1 / 8.14.3 |
| Kotlin | 2.1.21 |
| Ktor (server, CIO) | 3.1.3 |
| kotlinx.serialization / coroutines | 1.8.1 / 1.10.2 |
| Shizuku API | 13.1.5 |
| minSdk / targetSdk | 30 / 35 |

## Project layout

```
app/src/main/
  java/io/github/droidmcp/
    App.kt                 wiring: prefs, audit, confirmations, tools, dispatcher, server instructions
    mcp/                   transport-independent MCP core (no Android imports)
      Tools.kt             ToolDef, ToolCall (typed args), ToolResult, Schema builder
      McpDispatcher.kt     JSON-RPC handling, version negotiation, serialized tool calls, ToolGate
      McpHttpServer.kt     Streamable HTTP over Ktor CIO: auth, origin check, sessions
    a11y/
      PilotService.kt      AccessibilityService: events, idle detection, gestures, screenshots
      Screen.kt            accessibility tree → element list with refs
      Actions.kt           click / type / scroll / swipe with fallbacks
      NotifListener.kt
    tools/AndroidTools.kt  every MCP tool
    server/                McpService (FGS), Prefs, Net, AndroidGate + Guard, ConfirmationManager, AuditLog
    shizuku/               ShizukuShell (client) and ShellService (runs as shell uid)
    ui/MainActivity.kt     setup screen
  aidl/…/IShellService.aidl
  res/xml/accessibility_config.xml
app/src/test/…/mcp/McpTest.kt
```

## Adding a tool

Add a `ToolDef` to the `list` in `tools/AndroidTools.kt`:

```kotlin
ToolDef(
    name = "toggle_flashlight",
    title = "Toggle flashlight",
    description = "Turn the camera flashlight on or off.",
    inputSchema = Schema.obj("on" to Schema.bool("true = on"), required = listOf("on")),
) { c ->
    val cm = app.getSystemService(CameraManager::class.java)
    val id = cm.cameraIdList.first { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
    cm.setTorchMode(id, c.bool("on")!!)
    ToolResult.text("Flashlight ${if (c.bool("on")!!) "on" else "off"}")
}
```

Guidelines:

- **Throw `ToolError`** for expected failures, with a message that tells the model what to do next. Other
  exceptions are caught and reported as internal errors.
- **Set `readOnly = true`** for tools that only observe, and `destructive = true` for ones that delete or
  change things. Clients use these hints when deciding whether to ask for approval.
- **Set `sensitive = true`** if the tool needs confirmation on every call. For confirmation that depends on
  the target, call `guard.confirmIfSensitive(...)` or `guard.confirm(...)` inside the handler.
- For UI actions, end with `settled(svc, "…")` so the call returns after the screen has finished reacting.
- Keep output compact. Every character goes into the model's context.

## Tests

`McpTest` runs on the JVM:

- dispatcher behaviour: version negotiation, notifications, tool listing, success, error and denial
  results, protocol errors, batches,
- the real HTTP server on a random port: 401 without a token, the full session flow, 202 for
  notifications, 404 for an unknown session, 400 for bad JSON, 403 for a foreign origin, 405 for GET.

Android-side code (accessibility, gestures, Shizuku) needs a device. A good manual smoke test:

1. Connect MCP Inspector.
2. Run `device_info`, then `get_screen` on the home screen.
3. `launch_app` with `Settings`, then `scroll` down and `tap` on *About phone*.
4. `screenshot` with `mark_elements=true`.
5. Open a chat app, type a message with `type_text`, and check that tapping *Send* asks for confirmation.

## Signing

The release build type falls back to the debug key, so `assembleRelease` works out of the box. For builds
you share, create a keystore and configure it:

```bash
keytool -genkeypair -v -keystore droidmcp.jks -alias droidmcp -keyalg RSA -keysize 4096 -validity 10000
```

```kotlin
// app/build.gradle.kts
android {
    signingConfigs {
        create("release") {
            storeFile = file(System.getenv("DROIDMCP_KEYSTORE") ?: "../droidmcp.jks")
            storePassword = System.getenv("DROIDMCP_KEYSTORE_PASSWORD")
            keyAlias = "droidmcp"
            keyPassword = System.getenv("DROIDMCP_KEY_PASSWORD")
        }
    }
    buildTypes { release { signingConfig = signingConfigs.getByName("release") } }
}
```

Never commit the keystore. Users can only update in place if every release is signed with the same key.

## CI

`.github/workflows/build.yml` runs the unit tests, lint and `assembleDebug` on every push and pull request,
and uploads the APK as a build artifact.
