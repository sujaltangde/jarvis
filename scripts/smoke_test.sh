#!/usr/bin/env bash
# On-emulator smoke test (run by CI inside android-emulator-runner).
#   smoke_test.sh <apk> [model.gguf]
# Installs the release APK, grants permissions, starts the app (which starts the
# wake-word foreground service), pushes the model, types two commands through the
# real UI and fails on any crash / ANR / native abort. Logs go to smoke-out/.
set -uo pipefail

APK="$1"
MODEL="${2:-}"
PKG=com.jarvis.assistant
OUT=smoke-out
mkdir -p "$OUT"

dump_logs() {
  adb logcat -d > "$OUT/logcat.txt" 2>/dev/null || true
  adb logcat -d -b crash > "$OUT/crash.txt" 2>/dev/null || true
  adb shell dumpsys activity services "$PKG" > "$OUT/services.txt" 2>/dev/null || true
}

fail() {
  echo "::error::$*"
  dump_logs
  echo "----- crash buffer -----"
  cat "$OUT/crash.txt" 2>/dev/null | tail -n 80
  echo "----- app log -----"
  grep -E "AndroidRuntime|FATAL|Fatal signal|Abort message|DEBUG|$PKG|JarvisLLM|LlmEngine|WakeWord|JarvisService|sherpa|llama" \
    "$OUT/logcat.txt" | tail -n 150
  exit 1
}

# The model saturates the emulator's CPUs, so a single adb call can come back empty.
# Only report "not running" after several attempts with two different methods.
app_pid() {
  local p i
  for i in 1 2 3 4; do
    p="$(timeout 30 adb shell pidof "$PKG" 2>/dev/null | tr -d '\r')"
    [ -n "$p" ] && { echo "$p"; return 0; }
    p="$(timeout 30 adb shell ps -A -o PID,NAME 2>/dev/null | tr -d '\r' | awk -v n="$PKG" '$2==n {print $1}')"
    [ -n "$p" ] && { echo "$p"; return 0; }
    sleep 5
  done
  return 1
}

check_alive() {
  local where="$1" quiet="${2:-}"
  if adb logcat -d -b crash 2>/dev/null | grep -q "$PKG"; then fail "Crash detected ($where)"; fi
  if adb logcat -d 2>/dev/null | grep -qE "ANR in $PKG"; then fail "ANR detected ($where)"; fi
  local pid
  pid="$(app_pid)" || fail "App process is not running ($where)"
  [ -n "$quiet" ] || echo "OK: alive ($where), pid $pid"
}

tap_id() { # tap the center of the view with resource id $1
  local id="$1" b x1 y1 x2 y2
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb pull /sdcard/ui.xml "$OUT/ui.xml" > /dev/null 2>&1
  b="$(grep -o "resource-id=\"$PKG:id/$id\"[^>]*bounds=\"[^\"]*\"" "$OUT/ui.xml" | grep -o 'bounds="[^"]*"' | head -n 1)"
  [ -n "$b" ] || return 1
  read -r x1 y1 x2 y2 < <(echo "$b" | tr -c '0-9' ' ')
  adb shell input tap $(((x1 + x2) / 2)) $(((y1 + y2) / 2))
}

type_command() { # type $1 into the chat box and press send
  local text="${1// /%s}"
  tap_id input || fail "Chat input box not found on screen"
  sleep 1
  adb shell input text "$text"
  sleep 1
  tap_id btnSend || adb shell input keyevent 66
  echo "Typed: $1"
}

wait_for_log() { # wait until logcat contains $1 (max $2 seconds)
  local pattern="$1" max="$2" t=0
  while [ "$t" -lt "$max" ]; do
    if timeout 60 adb logcat -d 2>/dev/null | grep -q "$pattern"; then echo "Seen: $pattern (${t}s)"; return 0; fi
    check_alive "waiting for '$pattern'" quiet
    if [ $((t % 30)) -eq 0 ]; then
      timeout 60 adb logcat -d -s JarvisLLM:I LlmEngine:I Router:W 2>/dev/null | tail -n 2
    fi
    sleep 10
    t=$((t + 10))
  done
  fail "Timed out after ${max}s waiting for log: $pattern"
}

echo "== install"
adb install -r -g "$APK" || fail "adb install failed"
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow || true
adb shell cmd notification allow_listener "$PKG/$PKG.service.JarvisNotificationListener" || true
adb shell dumpsys deviceidle whitelist +"$PKG" > /dev/null || true
adb logcat -c || true
adb logcat -b crash -c || true

echo "== first launch (setup screen + wake-word service start)"
adb shell am start -W -n "$PKG/.ui.MainActivity" || fail "could not start MainActivity"
sleep 20
check_alive "after first launch"
adb logcat -d | grep -E "WakeWord|JarvisService|sherpa" | tail -n 20

echo "== back to the chat screen"
adb shell input keyevent KEYCODE_BACK
sleep 3
adb shell am start -W -n "$PKG/.ui.MainActivity" > /dev/null
sleep 5
check_alive "chat screen"

if [ -n "$MODEL" ] && [ -f "$MODEL" ]; then
  echo "== push model"
  adb shell mkdir -p "/sdcard/Android/data/$PKG/files/models"
  adb push "$MODEL" "/sdcard/Android/data/$PKG/files/models/Qwen3-0.6B-Q4_K_M.gguf" > /dev/null || fail "adb push model failed"
  adb shell am start -W -n "$PKG/.ui.MainActivity" > /dev/null
  sleep 5

  echo "== tool command"
  type_command "what time is it"
  wait_for_log "gen ROUTER" 420
  sleep 5
  check_alive "after router"
  if adb logcat -d | grep -q "gen ROUTER: status=-"; then fail "Router generation returned an error status"; fi

  echo "== chat command"
  sleep 10
  type_command "tell me a joke"
  wait_for_log "gen CHAT" 420
  sleep 5
  check_alive "after chat"
  if adb logcat -d | grep -q "gen CHAT: status=-"; then fail "Chat generation returned an error status"; fi
fi

dump_logs
echo "== summary"
grep -E "Loaded .* in|gen (ROUTER|CHAT)|Wake keywords|Keyword spotter|WakeWord|session created" "$OUT/logcat.txt" | tail -n 30
echo "SMOKE TEST PASSED"
