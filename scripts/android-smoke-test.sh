#!/usr/bin/env bash
# Installs the APK on a running emulator, checks the setup screen, configures
# it against a local relay, and checks the app runs, syncs and doesn't crash.
# Screenshots and logcat go to smoke/.
set -uxo pipefail
APK=$1
mkdir -p smoke
./target/debug/orbit-relay --listen 0.0.0.0:8080 > smoke/relay.log 2>&1 &
RELAY=$!
# Screen recording of the whole test (screenrecord caps at 180 s per file).
adb shell screenrecord --bit-rate 4000000 --time-limit 180 /sdcard/smoke.mp4 &
REC=$!
stop_rec() { kill -INT $REC 2>/dev/null; adb shell pkill -INT screenrecord; sleep 3; adb pull /sdcard/smoke.mp4 smoke/android-test-run.mp4 || true; }
fail() { echo "SMOKE TEST FAILED: $1"; adb logcat -d > smoke/logcat.txt; stop_rec; kill $RELAY; exit 1; }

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

# 2. Configure (name + emulator-host relay) and relaunch into the main screen.
adb shell am force-stop app.orbit
adb shell "run-as app.orbit sh -c 'mkdir -p shared_prefs && cat > shared_prefs/orbit.xml'" <<'XML'
<?xml version='1.0' encoding='utf-8' standalone='yes' ?>
<map>
    <string name="display_name">Smoke Test</string>
    <string name="relay">http://10.0.2.2:8080</string>
</map>
XML
adb emu geo fix -122.4194 37.7749
adb shell am start -W -n app.orbit/.MainActivity || fail "relaunch"
sleep 15
adb emu geo fix -122.4184 37.7759
sleep 10
adb exec-out screencap -p > smoke/2-main.png
adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml smoke/2-main.xml
adb shell pidof app.orbit || fail "app died after setup"
grep -q "Sharing" smoke/2-main.xml || fail "main screen not shown"

# 3. Create a circle through the UI: empty state button, type a name, tap Create.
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

adb logcat -d > smoke/logcat.txt
# Print any crash of our app straight into the CI log.
if grep -A40 "FATAL EXCEPTION" smoke/logcat.txt | grep -q "Process: app.orbit"; then
  grep -A40 "FATAL EXCEPTION" smoke/logcat.txt
  fail "app crash in logcat"
fi
grep -A40 "FATAL EXCEPTION" smoke/logcat.txt | head -60 || true
stop_rec
kill $RELAY
echo "SMOKE TEST PASSED"
