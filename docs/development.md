# Development

## Build

Requirements: JDK 17+ and the Android SDK (platform 35, build-tools 36.0.0). Gradle comes with the wrapper. CI runs
the build on JDK 25.

```bash
echo "sdk.dir=$ANDROID_HOME" > local.properties   # or open the project in Android Studio
./gradlew assembleDebug          # app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest      # JVM tests for the MCP layer
./gradlew lintDebug
./gradlew installDebug           # with a phone connected over adb
```

| Stack | Version |
|---|---|
| AGP / Gradle | 9.5.3 / 9.9.4 |
| Kotlin | 2.5.0 via AGP built-in Kotlin (KGP pinned in the root `buildscript`) |
| Ktor (server, CIO) | 3.6.3 |
| kotlinx.serialization / coroutines | 1.13.0 / 1.11.0 |
| Shizuku API | 13.1.5 |
| minSdk / targetSdk | 30 / 35 |

AGP 9 compiles Kotlin itself, so the app module does not apply `org.jetbrains.kotlin.android`. AGP 9.5 bundles
KGP 2.2.10, which cannot read the Kotlin 2.4/2.5 metadata of the kotlinx libraries; the root buildscript pins
KGP 2.5.0. The Kotlin `jvmTarget` defaults to `compileOptions.targetCompatibility` (17).

## Project layout

```
app/src/main/
  java/io/github/droidmcp/
    App.kt                 wiring: prefs, audit, confirmations, tools, dispatcher, server instructions
    mcp/                   transport-independent MCP core (no Android imports)
      Tools.kt             ToolDef, ToolCall (typed args), ToolResult, Schema builder
      McpDispatcher.kt     JSON-RPC handling, version negotiation, serialized tool calls, ToolGate
      McpHttpServer.kt     Streamable HTTP over Ktor CIO: auth, origin check, sessions
      SessionStore.kt      session ids with a sliding expiry and a cap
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
app/src/test/…/            JVM tests: transport, sessions, argument coercion, shell quoting, sensitive policy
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

`./gradlew testDebugUnitTest` runs the JVM suite. Most classes are plain JUnit; the ones that need Android
objects (prefs, audit log, notifications) use Robolectric.

| Test | Covers |
|---|---|
| `McpTest` | dispatcher and the real HTTP server: version negotiation, `tools/list`, results, batches, auth, sessions, origin checks |
| `SessionStoreTest` | expiry, the LRU cap, removal, concurrent creates |
| `ToolCallTest` | argument coercion and its error messages |
| `SchemaTest` | the input schemas sent to clients |
| `McpHttpServerTest` | origin checks and constant-time token comparison |
| `ActionsTest` | `shellInputText` quoting and the ASCII limit |
| `SensitivePolicyTest`, `PrefsTest` | the sensitive pattern, and the stored defaults and token |
| `AppMatchTest` | how `launch_app` resolves a query |
| `UrlPolicyTest` | which URL schemes are allowed, confirmed or refused |
| `AuditFormatTest`, `AuditLogTest` | audit lines, redaction of typed text, the 200-entry tail |
| `ConfirmationManagerTest` | fail-closed confirmations, allow and deny pass-through |
| `NetTest` | CGNAT detection for the Tailscale bind address |

Android-side code still needs a device: the accessibility service, gestures, screenshots, Shizuku and the
service lifecycle. A good manual smoke test:

1. Connect MCP Inspector.
2. Run `device_info`, then `get_screen` on the home screen.
3. `launch_app` with `Settings`, then `scroll` down and `tap` on *About phone*.
4. `screenshot` with `mark_elements=true`.
5. Open a chat app, type a message with `type_text`, and check that tapping *Send* asks for confirmation.

## Signing

`assembleRelease` works out of the box: without a key it signs with the debug key. For builds you share,
create a keystore and point the build at it:

```bash
keytool -genkeypair -v -keystore droidmcp.jks -alias droidmcp -keyalg RSA -keysize 4096 -validity 10000

export DROIDMCP_KEYSTORE="$PWD/droidmcp.jks"
export DROIDMCP_KEYSTORE_PASSWORD=…
export DROIDMCP_KEY_ALIAS=droidmcp
export DROIDMCP_KEY_PASSWORD=…
./gradlew assembleRelease
```

The build reads those variables in `app/build.gradle.kts`; no file has to be edited. CI does the same, from
repository secrets, so a tagged release is signed with the same key as the previous one.

Never commit the keystore. Users can only update in place if every release is signed with the same key.

## CI

`.github/workflows/build.yml` runs on every push and pull request: the JVM tests, lint and `assembleDebug`,
uploads the APK and the test and lint reports, and cancels superseded runs on the same branch. A second job
submits the dependency graph after a push to `main`, so Dependabot can flag vulnerable dependencies.

`.github/workflows/release.yml` runs on a `v*` tag: tests, then `assembleRelease`, then a GitHub Release
with the APK. The tag without the `v` becomes `versionName`; the run number becomes `versionCode`. Add
these repository secrets so releases are updatable:

| Secret | Value |
|---|---|
| `DROIDMCP_KEYSTORE_BASE64` | `base64 -w0 droidmcp.jks` |
| `DROIDMCP_KEYSTORE_PASSWORD` | keystore password |
| `DROIDMCP_KEY_ALIAS` | key alias, default `droidmcp` |
| `DROIDMCP_KEY_PASSWORD` | key password |

Without `DROIDMCP_KEYSTORE_BASE64` the workflow refuses to publish: a fresh runner would generate a
debug key that no existing install accepts as an update. Local `assembleRelease` still falls back to the
debug key, which is fine for a build you install with `adb install -r` once.

## Ruleset on main

GitHub keeps the protection for `main` in a repository ruleset named **Main** (Settings › Rules › Rulesets);
it is not a file in this repository. It is the same shape as in the other repositories and enforces:

- `main` cannot be deleted or force-pushed;
- changes land through a pull request, with every review thread resolved. Approving reviews are not
  required: the author cannot approve their own PR, and CodeRabbit is advisory;
- the `build` check from the Build workflow passes. `dependency-submission` runs only on pushes to `main`
  and is not a required check;
- merge commits, squashing and rebasing are all allowed.

Bypass actors are the repository admin role and the Renovate app (integration 2740), matching the shared
Renovate preset. Renovate auto-merges its non-major dependency PRs once checks are green and still waits
for them; majors stay manual. The repository admin can edit or disable the ruleset in the repository
settings.
