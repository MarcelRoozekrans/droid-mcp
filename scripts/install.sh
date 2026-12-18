#!/usr/bin/env bash
# Install and configure Droid MCP on a USB-connected Android phone, over adb.
#
# Works in bash on Linux, macOS and Windows (Git Bash). What it does:
#   1. installs the APK
#   2. grants notifications, unrestricted battery use, "restricted settings"
#   3. turns on the accessibility service and notification access
#   4. sets the network mode, starts the server and reads the access token
#   5. (USB mode) forwards the port and checks that the server answers
#   6. prints the command that connects Claude Code to the phone
#
# Requires USB debugging on the phone. On some phones (Xiaomi/HyperOS) you also need
# "USB debugging (Security settings)" for the accessibility and notification steps.
#
# Usage: scripts/install.sh [options]
#   --apk PATH       APK to install (default: newest build in app/build/outputs/apk)
#   --serial ID      adb device serial, when more than one device is connected
#   --mode MODE      usb (default): 127.0.0.1 on the phone plus `adb forward`
#                    tailscale: bind to the phone's Tailscale address
#   --port N         server port (default 8765)
#   --name NAME      name of the MCP server in the client (default: android)
#   --no-start       configure everything but leave the server off
#   -h, --help       show this help

set -euo pipefail
export MSYS_NO_PATHCONV=1 MSYS2_ARG_CONV_EXCL='*'   # stop Git Bash rewriting adb arguments

PKG=io.github.droidmcp
A11Y="$PKG/$PKG.a11y.PilotService"
NOTIF="$PKG/$PKG.a11y.NotifListener"

APK="" SERIAL="" MODE=usb PORT=8765 NAME=android START=1
MANUAL=()   # steps adb was not allowed to do; printed at the end

usage() { awk 'NR==1{next} /^set -/{exit} {sub(/^# ?/,""); print}' "$0"; }
die() { echo "error: $*" >&2; exit 1; }
step() { echo; echo "==> $*"; }
ok() { echo "    ok: $*"; }
warn() { echo "    warning: $*" >&2; }

while [ $# -gt 0 ]; do
  case "$1" in
    --apk) APK="${2:?--apk needs a path}"; shift 2 ;;
    --serial) SERIAL="${2:?--serial needs an id}"; shift 2 ;;
    --mode) MODE="${2:?--mode needs usb or tailscale}"; shift 2 ;;
    --port) PORT="${2:?--port needs a number}"; shift 2 ;;
    --name) NAME="${2:?--name needs a value}"; shift 2 ;;
    --no-start) START=0; shift ;;
    -h|--help) usage; exit 0 ;;
    *) die "unknown option: $1 (see --help)" ;;
  esac
done
case "$MODE" in usb|tailscale) ;; *) die "--mode must be usb or tailscale" ;; esac
case "$PORT" in ''|*[!0-9]*) die "--port must be a number" ;; esac
{ [ "$PORT" -ge 1024 ] && [ "$PORT" -le 65535 ]; } || die "--port must be 1024-65535"

# ---- find adb ---------------------------------------------------------------------------------
ADB_BIN=""
if command -v adb >/dev/null 2>&1; then
  ADB_BIN="$(command -v adb)"
else
  for root in "${ANDROID_HOME:-}" "${ANDROID_SDK_ROOT:-}" "$HOME/Android/Sdk" "$HOME/Library/Android/sdk"; do
    for exe in adb adb.exe; do
      if [ -n "$root" ] && [ -x "$root/platform-tools/$exe" ]; then ADB_BIN="$root/platform-tools/$exe"; break 2; fi
    done
  done
fi
[ -n "$ADB_BIN" ] || die "adb not found. Install Android platform-tools or set ANDROID_HOME."

adb() { if [ -n "$SERIAL" ]; then "$ADB_BIN" -s "$SERIAL" "$@"; else "$ADB_BIN" "$@"; fi; }
sh_() { adb shell "$@" | tr -d '\r'; }   # adb shell on Windows ends lines with CRLF

# ---- find device ------------------------------------------------------------------------------
step "Looking for a phone"
if [ -z "$SERIAL" ]; then
  DEVICES=()
  while IFS= read -r line; do
    DEVICES+=("$line")
  done < <("$ADB_BIN" devices | tr -d '\r' | awk 'NR>1 && $2=="device"{print $1}')
  case "${#DEVICES[@]}" in
    0) "$ADB_BIN" devices | tr -d '\r' | awk 'NR>1 && $2=="unauthorized"{f=1} END{exit !f}' \
         && die "phone is unauthorized: accept the USB debugging prompt on the phone and retry"
       die "no phone found. Enable USB debugging, connect over USB and retry" ;;
    1) SERIAL="${DEVICES[0]}" ;;
    *) die "several devices connected (${DEVICES[*]}). Choose one with --serial" ;;
  esac
fi
SDK="$(sh_ getprop ro.build.version.sdk)"
ok "$(sh_ getprop ro.product.model), Android $(sh_ getprop ro.build.version.release) (API $SDK), serial $SERIAL"
[ "$SDK" -ge 30 ] || die "Droid MCP needs Android 11 (API 30) or newer"

# ---- find apk ---------------------------------------------------------------------------------
if [ -z "$APK" ]; then
  ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
  # shellcheck disable=SC2012
  APK="$(ls -t "$ROOT"/app/build/outputs/apk/*/*.apk 2>/dev/null | head -n1 || true)"
  [ -n "$APK" ] || die "no APK found. Run ./gradlew assembleDebug, or pass --apk PATH"
fi
[ -f "$APK" ] || die "APK not found: $APK"
APK_ARG="$APK"
# A Windows adb.exe cannot read Git Bash paths such as /c/Users/...
command -v cygpath >/dev/null 2>&1 && APK_ARG="$(cygpath -w "$APK")"

# ---- 1. install -------------------------------------------------------------------------------
step "Installing $(basename "$APK")"
if ! OUT="$(adb install -r "$APK_ARG" 2>&1 | tr -d '\r')"; then
  echo "$OUT" >&2
  case "$OUT" in
    *INSTALL_FAILED_UPDATE_INCOMPATIBLE*|*INSTALL_FAILED_VERSION_DOWNGRADE*)
      die "a copy signed with another key is installed. Uninstall it first: adb uninstall $PKG (this erases its token and settings)" ;;
    *INSTALL_FAILED_USER_RESTRICTED*)
      die "the phone refused the install. Xiaomi/HyperOS/Oppo: turn on 'Install via USB' in Developer options, keep the screen unlocked and tap Install if a prompt appears, then rerun" ;;
    *) die "install failed" ;;
  esac
fi
ok "installed"

# ---- 2. permissions ---------------------------------------------------------------------------
step "Granting permissions"
if [ "$SDK" -ge 33 ]; then
  if adb shell pm grant "$PKG" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1; then
    ok "notifications"
  else
    warn "could not grant the notification permission"; MANUAL+=("Open Droid MCP and tap Allow for notifications (needed for confirmation prompts)")
  fi
fi
if adb shell dumpsys deviceidle whitelist "+$PKG" >/dev/null 2>&1; then
  ok "unrestricted battery use"
else
  warn "could not exempt the app from battery optimisation; do it in the app"
fi
# Android 13+ blocks accessibility for sideloaded apps ("Restricted setting"). Harmless if not applicable.
adb shell cmd appops set "$PKG" ACCESS_RESTRICTED_SETTINGS allow >/dev/null 2>&1 \
  && ok "restricted settings allowed" || true

# ---- 3. accessibility + notification access --------------------------------------------------
step "Enabling accessibility service and notification access"
CUR="$(sh_ settings get secure enabled_accessibility_services 2>&1 || true)"
CUR="${CUR%%$'\n'*}"
case "$CUR" in null|*Exception*|*denial*) CUR="" ;; esac
A11Y_OK=0
case ":$CUR:" in
  *":$A11Y:"*) A11Y_OK=1 ;;
  *) OUT="$(adb shell settings put secure enabled_accessibility_services "${CUR:+$CUR:}$A11Y" 2>&1 | tr -d '\r' || true)"
     if [ -z "$OUT" ]; then
       adb shell settings put secure accessibility_enabled 1 >/dev/null 2>&1
       sleep 1
       NOW="$(sh_ settings get secure enabled_accessibility_services || true)"
       case "$NOW" in *"$A11Y"*) A11Y_OK=1 ;; esac
     else
       case "$OUT" in
         *WRITE_SECURE_SETTINGS*) warn "the phone denies adb permission to change security settings (Xiaomi/HyperOS/Oppo: 'USB debugging (Security settings)' in Developer options, then replug and rerun)" ;;
         *) warn "could not enable the accessibility service: $(echo "$OUT" | head -n1)" ;;
       esac
     fi ;;
esac
if [ "$A11Y_OK" = 1 ]; then
  ok "accessibility service enabled"
else
  MANUAL+=("Settings > Accessibility > Installed apps > Droid MCP > turn on (on Android 13+ first: Settings > Apps > Droid MCP > menu > Allow restricted settings)")
fi
LOUT="$(adb shell cmd notification allow_listener "$NOTIF" 2>&1 | tr -d '\r' || true)"
if printf '%s' "$LOUT" | grep -qiE 'exception|denial|error'; then
  MANUAL+=("Settings > Notifications > Device & app notifications (Notification access) > Droid MCP > turn on")
  warn "could not enable notification access"
else
  ok "notification access"
fi

# ---- 4. server --------------------------------------------------------------------------------
step "Configuring the server"
BIND=LOCALHOST; [ "$MODE" = tailscale ] && BIND=TAILSCALE
# The foreground service can only be started while the app is in the foreground.
adb shell am start -n "$PKG/.ui.MainActivity" >/dev/null
sleep 2
START_FLAG=false; [ "$START" = 1 ] && START_FLAG=true
# content call runs as the shell uid, which the provider checks with Binder.getCallingUid().
RESP="$(sh_ content call --uri "content://$PKG.setup" --method configure \
        --arg "bind=$BIND,port=$PORT,start=$START_FLAG")"
DATA="$(printf '%s\n' "$RESP" | sed -n 's/.*Bundle\[{\(.*\)}\].*/\1/p' | head -n1)"
case "$DATA" in
  *error=*) die "the app refused the setup: ${DATA#*error=}" ;;
  *token=*) ;;
  *) printf '%s\n' "$RESP" >&2; die "the app did not answer. Open it once on the phone and retry" ;;
esac
TOKEN="$(printf '%s\n' "$DATA" | tr ',' '\n' | sed -n 's/^ *token=\(.*\)$/\1/p' | head -n1)"
ok "mode $BIND, port $PORT"

# ---- 5. connectivity --------------------------------------------------------------------------
HOST=127.0.0.1
if [ "$MODE" = tailscale ]; then
  HOST="$(sh_ ip -4 addr | sed -n 's/.*inet \(100\.\(6[4-9]\|[7-9][0-9]\|1[01][0-9]\|12[0-7]\)\.[0-9]*\.[0-9]*\).*/\1/p' | head -n1 || true)"
  [ -n "$HOST" ] || { warn "no Tailscale address on the phone. Start Tailscale on it and rerun"; HOST="<phone-tailscale-ip>"; }
else
  adb forward "tcp:$PORT" "tcp:$PORT" >/dev/null && ok "adb forward tcp:$PORT"
fi
URL="http://$HOST:$PORT/mcp"

if [ "$START" = 1 ] && [ "$MODE" = usb ] && command -v curl >/dev/null 2>&1; then
  step "Checking the server"
  CODE=000
  for _ in 1 2 3 4 5 6 7 8; do
    CODE="$(curl -s -o /dev/null -m 3 -w '%{http_code}' -X POST "$URL" \
      -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
      -H 'Accept: application/json, text/event-stream' \
      -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"install-check","version":"1"}}}' || true)"
    [ "$CODE" = 200 ] && break
    sleep 1
  done
  [ "$CODE" = 200 ] && ok "server answered at $URL" || warn "server did not answer (HTTP $CODE). See docs/troubleshooting.md"
fi

# ---- 6. result --------------------------------------------------------------------------------
echo
echo "Done. Connect Claude Code with:"
echo
echo "  claude mcp add --transport http $NAME $URL --header \"Authorization: Bearer $TOKEN\""
echo
if [ "${#MANUAL[@]}" -gt 0 ]; then
  echo "Still to do on the phone (adb was not allowed to do these):"
  for m in "${MANUAL[@]}"; do echo "  - $m"; done
  echo
fi
echo "The command contains your access token. Don't share it or paste it into public places."
[ "$MODE" = usb ] && echo "The port forward ends when the phone is unplugged; rerun this script, or 'adb forward tcp:$PORT tcp:$PORT'."
exit 0
