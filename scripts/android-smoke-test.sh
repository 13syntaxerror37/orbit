#!/usr/bin/env bash
# Installs the APK on a running emulator, checks the setup screen, configures
# it against a local relay, and checks the app runs, syncs and doesn't crash.
# Screenshots and logcat go to smoke/.
set -uxo pipefail
APK=$1
mkdir -p smoke
./target/debug/orbit-relay --listen 0.0.0.0:8080 > smoke/relay.log 2>&1 &
RELAY=$!
fail() { echo "SMOKE TEST FAILED: $1"; adb logcat -d > smoke/logcat.txt; kill $RELAY; exit 1; }

adb install -r "$APK" || fail "install"
adb logcat -c
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS; do adb shell pm grant app.orbit android.permission.$p; done

# 1. First launch shows the setup screen.
adb shell am start -W -n app.orbit/.MainActivity || fail "launch"
sleep 8
adb exec-out screencap -p > smoke/1-setup.png
adb shell pidof app.orbit || fail "app died on first launch"
adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml smoke/1-setup.xml
grep -q "Welcome to Orbit" smoke/1-setup.xml || fail "setup screen not shown"

tap() { # tap the centre of the first node whose text matches $1
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null
  b=$(python3 - "$1" <<'PY'
import re,sys
x=open('smoke/ui.xml').read()
m=re.search(r'text="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(sys.argv[1]), x)
print(f"{(int(m[1])+int(m[3]))//2} {(int(m[2])+int(m[4]))//2}" if m else "")
PY
)
  [ -n "$b" ] || fail "no '$1' on screen"
  adb shell input tap $b
  sleep 2
}
# 2. Fill the setup screen through the UI, the way a person would. The relay
#    field is pre-filled with "http://", so typing a full address doubles it;
#    Continue must still enable and the saved address must come out clean.
adb emu geo fix -122.4194 37.7749
tap "Your name"
adb shell input text "Smoke%sTest"
adb shell input keyevent KEYCODE_BACK   # close the keyboard
sleep 1
tap "Relay address (http://…onion)"
adb shell input keyevent KEYCODE_MOVE_END
adb shell input text "HTTP://10.0.2.2:8080/"
sleep 1
adb exec-out screencap -p > smoke/1b-setup-filled.png
adb shell input keyevent KEYCODE_BACK   # close the keyboard
sleep 1
tap "Continue"
sleep 15
adb shell "run-as app.orbit cat shared_prefs/orbit.xml" > smoke/prefs.xml
grep -q '>http://10.0.2.2:8080<' smoke/prefs.xml || fail "relay address not normalised: $(cat smoke/prefs.xml)"
adb emu geo fix -122.4184 37.7759
sleep 10
adb exec-out screencap -p > smoke/2-main.png
adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml smoke/2-main.xml
adb shell pidof app.orbit || fail "app died after setup"
grep -q "Sharing" smoke/2-main.xml || fail "main screen not shown"

# 3. Create a circle through the UI: empty state button, type a name, tap Create.
tap "Create or join"
tap "New circle name, or paste an invite"
adb shell input text "Family"
sleep 1
adb exec-out screencap -p > smoke/3a-create-sheet.png
tap "Create circle"
sleep 5
adb exec-out screencap -p > smoke/3-circle.png
adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml smoke/3-circle.xml
grep -q "Smoke Test (you)" smoke/3-circle.xml || fail "circle not created"
adb shell pidof app.orbit || fail "app died after creating circle"

# 4. Crash alert: share a phone number, run a test alert, escalate, answer.
tapdesc() { # tap the centre of the first node whose content-desc matches $1
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null
  b=$(python3 - "$1" <<'PY'
import re,sys
x=open('smoke/ui.xml').read()
m=re.search(r'content-desc="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(sys.argv[1]), x)
print(f"{(int(m[1])+int(m[3]))//2} {(int(m[2])+int(m[4]))//2}" if m else "")
PY
)
  [ -n "$b" ] || fail "no '$1' button on screen"
  adb shell input tap $b
  sleep 2
}
seen() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null; grep -q "$1" smoke/ui.xml; }
tapdesc "Safety"
adb exec-out screencap -p > smoke/4a-safety.png
seen "Crash detection" || fail "safety sheet not shown"
tap "Phone number"
adb shell input text "+14155550100"
adb shell input keyevent KEYCODE_BACK
sleep 1
tap "Save phone number"
sleep 2
tap "Test crash alert"
sleep 3
adb exec-out screencap -p > smoke/4b-are-you-ok.png
seen "Are you OK?" || fail "crash alert screen not shown"
seen "TEST" || fail "test alert not labelled"
tap "I need help"
sleep 3
adb exec-out screencap -p > smoke/4c-escalated.png
seen "Your circle was asked to help" || fail "escalation screen not shown"
tap "I'm OK now"
sleep 3
adb exec-out screencap -p > smoke/4d-ok.png
seen "Are you OK?" && fail "crash alert did not close"
seen "Your circle was asked" && fail "crash alert did not close"
adb shell pidof app.orbit || fail "app died during crash alert"

adb logcat -d > smoke/logcat.txt
# Print any crash of our app straight into the CI log.
if grep -A40 "FATAL EXCEPTION" smoke/logcat.txt | grep -q "Process: app.orbit"; then
  grep -A40 "FATAL EXCEPTION" smoke/logcat.txt
  fail "app crash in logcat"
fi
grep -A40 "FATAL EXCEPTION" smoke/logcat.txt | head -60 || true
kill $RELAY
echo "SMOKE TEST PASSED"
