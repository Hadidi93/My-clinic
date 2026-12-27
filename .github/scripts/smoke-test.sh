#!/usr/bin/env bash
# Installs the debug APK on the emulator and checks that:
#   1. the app starts and keeps running;
#   2. opening email links (expired, and with an unusable sign-in code) never
#      crashes it and shows the right message on the sign-in screen;
#   3. the back button goes back one screen.
# The full device log, screen text and a screenshot are saved for diagnosis.
set -uo pipefail
APK=$(ls "${1:-app-apk}"/*.apk | head -1)
echo "Testing $APK"
adb install -r "$APK"
adb logcat -c
fail=0

# The emulator sometimes drops its connection. Wait for it, so that is never
# taken for a crash of the app, nor an empty log for "no crash".
connected() {
  for _ in 1 2 3 4 5 6 7 8 9 10 11 12; do
    [ "$(adb get-state 2>/dev/null)" = device ] && return
    echo "The emulator is not connected; trying again"
    adb reconnect offline > /dev/null 2>&1
    sleep 5
  done
  echo "::error::Lost the connection to the emulator ($1): this says nothing about the app"
  exit 1
}

check_crash() {
  connected "$1"
  adb logcat -d > logcat.txt
  if ! [ -s logcat.txt ]; then echo "::error::The device log could not be read ($1)"; exit 1; fi
  if grep -q "FATAL EXCEPTION" logcat.txt; then
    echo "::error::The app crashed ($1)"
    grep -A 60 "FATAL EXCEPTION" logcat.txt | head -120
    exit 1
  fi
}

screen_has() {
  adb shell uiautomator dump /sdcard/ui.xml > /dev/null 2>&1
  adb pull /sdcard/ui.xml ui.xml > /dev/null 2>&1
  grep -q "$1" ui.xml
}

echo "== 1. Normal start"
adb shell am start -W -n com.myclinic.app/.debug.LaunchActivity
sleep 25
check_crash "normal start"
if ! adb shell pidof com.myclinic.app > /dev/null; then
  echo "::error::The app is not running after start"; exit 1
fi
echo "OK: app started and is still running."

echo "== 2. Expired verification link"
adb shell am start -W -a android.intent.action.VIEW \
  -d "'myclinic://auth-callback/verified#error=access_denied&error_code=otp_expired'" com.myclinic.app
sleep 8
check_crash "expired link"
if screen_has "This link has expired"; then echo "OK: expired-link message shown."; else
  echo "::error::Expired-link message not shown"; fail=1; fi

echo "== 3. Verification link with an unusable sign-in code"
adb shell am start -W -a android.intent.action.VIEW \
  -d "'myclinic://auth-callback/verified?code=not-a-real-code'" com.myclinic.app
sleep 12
check_crash "link with bad code"
if screen_has "Your email is verified"; then echo "OK: 'email verified, please sign in' shown."; else
  echo "::error::'Email verified' message not shown"; fail=1; fi

echo "== 4. Back button: from 'create account' back to signing in, not out of the app"
SIGN_UP="New here? Create an account"
# The text may be below the edge of a small screen.
IFS=x read -r W H < <(adb shell wm size | tail -1 | grep -oE "[0-9]+x[0-9]+")
for _ in 1 2 3 4; do
  screen_has "$SIGN_UP" && break
  adb shell input swipe $((W / 2)) $((H * 3 / 4)) $((W / 2)) $((H / 3)) 400
  sleep 2
done
if screen_has "$SIGN_UP"; then
  read -r X Y < <(python3 - "$SIGN_UP" <<'PY'
import re, sys, xml.etree.ElementTree as ET
for n in ET.parse("ui.xml").iter("node"):
    if n.get("text") == sys.argv[1]:
        a, b, c, d = map(int, re.findall(r"\d+", n.get("bounds")))
        print((a + c) // 2, (b + d) // 2)
        break
PY
)
  adb shell input tap "$X" "$Y"
  sleep 5
  if screen_has "$SIGN_UP"; then echo "::error::'Create account' did not open"; fail=1; fi
  adb shell input keyevent KEYCODE_BACK
  sleep 5
  check_crash "back button"
  # Back at the top of the screen, "Create account" may be out of sight again.
  if screen_has "$SIGN_UP" || screen_has "Forgot"; then echo "OK: back returned to signing in."; else
    echo "::error::Back did not return to the sign-in screen"; fail=1; fi
else
  echo "::error::'Create account' not found on the sign-in screen"; fail=1
  echo "Screen ${W}x${H} shows:"; grep -oE 'text="[^"]+"' ui.xml
fi

adb shell screencap -p /sdcard/screen.png && adb pull /sdcard/screen.png screen.png > /dev/null 2>&1 || true
adb logcat -d > logcat.txt
exit $fail
