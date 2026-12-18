#!/usr/bin/env bash
# Installs the APK on a running emulator, checks the setup screen, configures
# it against a local relay, and checks the app runs, syncs and doesn't crash.
# Screenshots and logcat go to smoke/.
set -uxo pipefail
# SMOKE_PART=main|tor runs half the test, so CI can run both halves on two
# emulators at once: "tor" sets up the app and downloads maps over Tor
# (step 7), "main" does everything else. Unset: the whole test, in order.
PART=${SMOKE_PART:-all}
part() { [ "$PART" = all ] || [ "$PART" = "$1" ]; }
APK=$1
NEXT=${2:-}   # the same app with a higher version number, to test updating
mkdir -p smoke
# Local relay port: change it when another test on this machine already uses 8080.
RP=${ORBIT_RELAY_PORT:-8080}
# Same geocoder as the production relay (scripts/setup-relay.sh). Map files
# no longer come from the relay: the app downloads them over Tor (step 7).
./target/debug/orbit-relay --listen 0.0.0.0:$RP \
  --geocode 'https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat={lat}&lon={lon}&zoom=18' > smoke/relay.log 2>&1 &
RELAY=$!
fail() { echo "SMOKE TEST FAILED: $1"; adb logcat -d > smoke/logcat.txt; grep -A25 "FATAL EXCEPTION" smoke/logcat.txt | head -60; grep -E "Fatal signal|DEBUG   :|libc    :|CRASH|organicmaps|OrganicMaps|CoMap|MapEngine|orbit" smoke/logcat.txt | tail -120; kill $RELAY ${UPDATES:-}; exit 1; }

# typein <text>: type into the focused field and check it arrived. `input text`
# can lose characters on a busy emulator (a cold keyboard drops all of them,
# a long string can lose its tail), so type in short pieces, read the field
# back and type whatever is still missing.
focused_text() {
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null
  python3 - <<'PY'
import re, html
x = open('smoke/ui.xml').read()
for n in re.findall(r'<node [^>]*>', x):
    if 'focused="true"' in n and 'EditText' in n:
        print(html.unescape(re.search(r' text="([^"]*)"', n)[1])); break
PY
}
typein() { # typein <whole text the field should end up with> (it may already hold a start of it)
  local want=$1 got rest i
  got=$(focused_text | tr -d '\r')
  for _ in 1 2 3 4; do
    case "$want" in
      "$got"*) rest=${want:${#got}} ;;
      *) [ -n "$got" ] && case "$got" in *"${want:0:4}"*) fail "typed '$got', wanted '$want'" ;; esac
         rest=$want ;;  # an empty field can report its label as its text
    esac
    for ((i = 0; i < ${#rest}; i += 20)); do
      local piece=${rest:$i:20}
      adb shell input text "${piece// /%s}"
    done
    sleep 1
    got=$(focused_text | tr -d '\r')
    [ "$got" = "$want" ] && return 0
    sleep 2
  done
  fail "could not type '$want' (field has '$got')"
}

adb install -r "$APK" || fail "install"
# Safety: in test mode the app never opens the dialer or Messages (no 911, ever).
adb shell 'touch /data/local/tmp/orbit-test-mode && chmod 644 /data/local/tmp/orbit-test-mode'
adb shell dumpsys package app.orbit | grep -E "android.permission.(CALL_PHONE|SEND_SMS)" && fail "app must never be able to call or text by itself"
adb logcat -c
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS; do adb shell pm grant app.orbit android.permission.$p; done

if part main; then
# 0. Setup link: tapping orbit://relay/<address> opens setup with the relay
#    already filled in, so only a name is needed. Then wipe the app and do
#    the manual setup below as well.
seen0() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null; grep -q "$1" smoke/ui.xml; }
timeout 60 adb shell am start -W -a android.intent.action.VIEW -d "orbit://relay/10.0.2.2:$RP" app.orbit || fail "setup link did not open Orbit"
sleep 8
adb exec-out screencap -p > smoke/0-setup-link.png
seen0 "Relay set from your link" || fail "setup link did not fill in the relay"
seen0 "Relay address (http" && fail "relay field still asked for after a setup link"
adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null
b=$(python3 -c "
import re
x=open('smoke/ui.xml').read()
m=re.search(r'text=\"Your name\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"', x)
print(f'{(int(m[1])+int(m[3]))//2} {(int(m[2])+int(m[4]))//2}' if m else '')")
[ -n "$b" ] || fail "no name field on link setup"
adb shell input tap $b; sleep 1
typein "Link User"
adb shell input keyevent KEYCODE_BACK; sleep 1
# The keyboard has closed and moved Continue: find it on a fresh dump.
adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null
b=$(python3 -c "
import re
x=open('smoke/ui.xml').read()
m=re.search(r'text=\"Continue\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"', x)
print(f'{(int(m[1])+int(m[3]))//2} {(int(m[2])+int(m[4]))//2}' if m else '')")
adb shell input tap $b
sleep 10
adb shell "run-as app.orbit cat shared_prefs/orbit.xml" > smoke/prefs0.xml
grep -q ">http://10.0.2.2:$RP<" smoke/prefs0.xml && grep -q '>Link User<' smoke/prefs0.xml || fail "link setup not saved: $(cat smoke/prefs0.xml)"
adb exec-out screencap -p > smoke/0b-after-link-setup.png
adb shell pm clear app.orbit
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS; do adb shell pm grant app.orbit android.permission.$p; done
# pm clear removes the old task in the background. Launching straight away can
# start a process that this removal then kills ("Destroy timeout of
# remove-task"): a splash screen for ever and am start -W never returns.
# Let the removal finish, and never wait on am start for ever.
sleep 5
fi  # end of part main (step 0)

# 1. First launch shows the setup screen.
launch() { timeout 60 adb shell am start -W -S -n app.orbit/.MainActivity; }
launch || launch || fail "launch"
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
typein "Smoke Test"
adb shell input keyevent KEYCODE_BACK   # close the keyboard
sleep 1
tap "Relay address (http://…onion)"
adb shell input keyevent KEYCODE_MOVE_END
typein "http://HTTP://10.0.2.2:$RP/"
sleep 1
adb exec-out screencap -p > smoke/1b-setup-filled.png
adb shell input keyevent KEYCODE_BACK   # close the keyboard
sleep 1
tap "Continue"
sleep 15
adb shell "run-as app.orbit cat shared_prefs/orbit.xml" > smoke/prefs.xml
grep -q ">http://10.0.2.2:$RP<" smoke/prefs.xml || fail "relay address not normalised: $(cat smoke/prefs.xml)"
adb emu geo fix -122.4184 37.7759
sleep 10
adb exec-out screencap -p > smoke/2-main.png
adb shell uiautomator dump /sdcard/ui.xml && adb pull /sdcard/ui.xml smoke/2-main.xml
adb shell pidof app.orbit || fail "app died after setup"
grep -q "Sharing" smoke/2-main.xml || fail "main screen not shown"

# 3. Create a circle through the UI: empty state button, type a name, tap Create.
tap "Create or join"
tap "New circle name, or paste an invite"
typein "Family"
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
if part main; then
tapdesc "Settings"
adb exec-out screencap -p > smoke/4a-safety.png
seen "Crash detection" || fail "settings page not shown"
read -r W H < <(adb shell wm size | tail -1 | sed 's/.*: //; s/x/ /')
for _ in 1 2 3; do seen "Your phone number" && break; adb shell input swipe $((W / 2)) $((H * 80 / 100)) $((W / 2)) $((H * 45 / 100)) 300; sleep 1; done
tap "Your phone number"
tap "Phone number"
typein "+14155550100"
adb shell input keyevent KEYCODE_BACK
sleep 1
tap "Save phone number"
sleep 2
read -r W H < <(adb shell wm size | tail -1 | sed 's/.*: //; s/x/ /')
for _ in 1 2 3; do seen "Test crash alert" && break; adb shell input swipe $((W / 2)) $((H * 80 / 100)) $((W / 2)) $((H * 45 / 100)) 300; sleep 1; done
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
fi  # end of part main (step 4)

# Helpers for the map checks.
wait_for() { # wait_for <seconds> <command...>: retry every 10 s
  local t=$1; shift
  for _ in $(seq 1 $((t / 10))); do "$@" && return 0; sleep 10; done
  return 1
}
front() { timeout 60 adb shell am start -W -n app.orbit/.MainActivity >/dev/null; sleep 3; }
# Open Settings. A tap can be lost while another sheet is closing.
open_safety() {
  front
  read -r W H < <(adb shell wm size | tail -1 | sed 's/.*: //; s/x/ /')
  # A friend's crash alert (step 8) pulls the member list up over the top bar;
  # drag it back down so the Settings button can be tapped.
  for _ in 1 2 3; do
    tapdesc "Settings"
    seen "Crash detection" && return 0
    adb shell input swipe $((W / 2)) $((H * 12 / 100)) $((W / 2)) $((H * 90 / 100)) 400; sleep 2
  done
  seen "Crash detection" || fail "settings page did not open"
}
# Settings > Privacy & data (tapped by its subtitle: the "&" is escaped in the dump).
open_privacy() {
  open_safety
  for _ in 1 2 3 4; do
    seen "Location history, relay server, app version" && break
    adb shell input swipe $((W / 2)) $((H * 85 / 100)) $((W / 2)) $((H * 25 / 100)) 300; sleep 1
  done
  tap "Location history, relay server, app version"
  seen "Keep my history for" || fail "privacy page did not open"
}
# Switch relay through Settings > Privacy & data > Relay server > Change, the way a person would.
use_relay() {
  open_privacy
  tap "Change"
  adb exec-out screencap -p > smoke/relay-field.png
  tap "Relay address"
  adb shell input keyevent KEYCODE_MOVE_END
  adb shell input keyevent $(printf '67 %.0s' $(seq 1 80))
  typein "$1"
  adb shell input keyevent KEYCODE_BACK
  sleep 1
  tap "Use this relay"
  sleep 10
  adb emu geo fix -122.4194 37.7749
  adb shell "run-as app.orbit cat shared_prefs/orbit.xml" | grep -q ">$1<" || fail "relay setting not saved as $1"
  adb shell pidof app.orbit || timeout 60 adb shell am start -W -n app.orbit/.MainActivity
}

# 5. The offline map engine (CoMaps) starts and shows its map card. Map files
#    download only through Tor, so with this plain local relay the world map
#    can't download yet (step 7 downloads it over Tor).
mapcard() { seen "world map" || seen "Map of " || seen "Downloading "; }
wait_for 90 mapcard || { adb exec-out screencap -p > smoke/5-no-map.png; fail "map engine did not start (no map card)"; }
adb shell pidof app.orbit || fail "app died starting the map engine"
sleep 3
adb exec-out screencap -p > smoke/5-map-local.png

# 5b. Your own location: blue dot + recenter button, and your card shows a place, not "Waiting for location".
wait_for 60 seen "Center on my location" || { adb exec-out screencap -p > smoke/5b-no-location.png; fail "own location never reached the map (no blue dot)"; }
front
seen "Waiting for location" && { adb exec-out screencap -p > smoke/5b-waiting.png; fail "own card still says Waiting for location"; }
read -r W H < <(adb shell wm size | tail -1 | sed 's/.*: //; s/x/ /')
adb shell input swipe $((W / 4)) $((H / 5)) $((W * 3 / 4)) $((H * 2 / 5)) 300   # pan the map away...
sleep 1
tapdesc "Center on my location"            # ...and come back
sleep 2
adb exec-out screencap -p > smoke/5b-recenter.png

if part main; then
# 8. A friend in the circle (a scripted second phone on the same relay):
#    join their circle by invite, see them drive, see their trip on the map,
#    get their crash alert with the live "unresponsive" timer.
FRIEND="./target/debug/examples/friend smoke/friend http://127.0.0.1:$RP"
INV=$($FRIEND create "Road trip" "+14155550111") || fail "friend could not create a circle"
front
tapdesc "Circles"
tap "New circle name, or paste an invite"
typein "$INV"
adb shell input keyevent KEYCODE_BACK
sleep 1
tap "Join circle"
sleep 8
adb exec-out screencap -p > smoke/8a-joined.png
seen "Road trip" || fail "joined circle not shown"
tap "Road trip"
$FRIEND drive 37.7749 -122.4194 4 || fail "friend drive"
$FRIEND crash || fail "friend crash"
wait_for 90 seen "Unresponsive for" || { adb exec-out screencap -p > smoke/8b-no-alert.png; fail "friend's crash alert not shown"; }
# 911 guard: in test mode, "Call 911 now" must not leave Orbit or open the dialer.
if seen "Call 911"; then
  adb shell ls /data/local/tmp/orbit-test-mode >/dev/null || fail "test-mode file missing: refusing to tap Call 911"
  tap "Call 911"
  wait_for 30 seen "Call 911 now" || fail "emergency call sheet not shown"
  tap "Call 911 now"; sleep 2
  adb shell dumpsys activity activities | grep -E "topResumedActivity|mResumedActivity" | grep -q "app.orbit" || fail "Call 911 left Orbit in test mode"
  adb logcat -d -s OrbitEmergency | grep -q "test mode: blocked" || fail "Call 911 was not blocked in test mode"
  tap "Close"
fi
adb exec-out screencap -p > smoke/8b-friend-crash.png
# The bottom panel is fixed now: on a small screen the member list scrolls
# inside it, and a row (name + its icons) can be above or below what shows.
# Scroll the list to the top, then down, until text $1 is on screen.
reveal() {
  read -r W H < <(adb shell wm size | tail -1 | sed 's/.*: //; s/x/ /')
  for _ in 1 2 3 4; do
    seen "$1" && return 0
    adb shell input swipe $((W / 2)) $((H * 70 / 100)) $((W / 2)) $((H * 97 / 100)) 400; sleep 1
  done
  for _ in 1 2 3 4 5 6; do
    seen "$1" && return 0
    adb shell input swipe $((W / 2)) $((H * 93 / 100)) $((W / 2)) $((H * 75 / 100)) 400; sleep 1
  done
  seen "$1"
}
reveal "Sam Friend" || fail "friend not listed"
tapnear() { # tap the node with content-desc $1 on the same row as text $2
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null
  b=$(python3 - "$1" "$2" <<'PY'
import re,sys
x=open('smoke/ui.xml').read()
def boxes(attr, val):
    return [tuple(map(int,m.groups())) for m in re.finditer(r'%s="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % (attr, re.escape(val)), x)]
rows=boxes('text', sys.argv[2])
# Nearest one to the right of the name, vertically: on a narrow screen the
# name sits at the top of a tall card row and doesn't overlap the icon.
best=None; dist=10**9
for b in boxes('content-desc', sys.argv[1]):
    for r in rows:
        d=abs((b[1]+b[3])//2 - (r[1]+r[3])//2)
        if b[0] >= r[0] and d < dist and d < 150:
            best, dist = b, d
print(f"{(best[0]+best[2])//2} {(best[1]+best[3])//2}" if best else "")
PY
)
  [ -n "$b" ] || fail "no '$1' next to '$2'"
  adb shell input tap $b
  sleep "${TAPNEAR_SLEEP:-3}"
}
tapnear "Trips" "Sam Friend"
adb exec-out screencap -p > smoke/8c-friend-trips.png
seen "Sam Friend's trips" || fail "trips sheet not shown"
seen " mi · " || seen " km · " || fail "friend's trip not listed"
b=$(python3 -c "
import re
x=open('smoke/ui.xml').read()
m=re.search(r'text=\"(Today|Yesterday)[^\"]*\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"', x)
print(f'{(int(m[2])+int(m[4]))//2} {(int(m[3])+int(m[5]))//2}' if m else '')")
[ -n "$b" ] || fail "no trip row to tap"
adb shell input tap $b
sleep 6
adb exec-out screencap -p > smoke/8d-trip-on-map.png
seen "trip · tap to close" || fail "trip not drawn on the map"
tap "$(grep -o 'text="[^"]*trip · tap to close"' smoke/ui.xml | head -1 | sed 's/text="//; s/"$//')"

# 8e. Ring: the button says what it did, and pressing it again right away
#     says to wait instead of sending another ring. The friend gets one.
reveal "Sam Friend" || fail "friend not listed for ring"
TAPNEAR_SLEEP=0 tapnear "Ring" "Sam Friend"
soon() { for _ in $(seq 1 15); do seen "$1" && return 0; sleep 1; done; return 1; }
soon "phone is ringing\|Ringing Sam" || { adb exec-out screencap -p > smoke/8e-no-ring-notice.png; fail "no confirmation after Ring"; }
adb exec-out screencap -p > smoke/8e-ring-sent.png
TAPNEAR_SLEEP=0 tapnear "Ring" "Sam Friend"
seen "ring again in" || { adb exec-out screencap -p > smoke/8e-no-wait-notice.png; fail "second Ring press didn't say to wait"; }
TAPNEAR_SLEEP=0 tapnear "Ring" "Sam Friend"
RINGS=$($FRIEND rings) || fail "friend rings"
[ "$RINGS" = "1" ] || fail "friend got $RINGS rings from 3 presses, expected 1"
TAPNEAR_SLEEP=0 tapnear "Live" "Sam Friend"
soon "live location" || { adb exec-out screencap -p > smoke/8e-no-live-notice.png; fail "no confirmation after Live"; }

# 8f. Being rung: the friend rings this phone; the app says who, and Dismiss
#     stops it (banner gone).
$FRIEND ring "Smoke Test" || fail "friend could not ring"
front
wait_for 60 seen "Sam Friend is looking for this phone" || { adb exec-out screencap -p > smoke/8f-no-ring.png; fail "ring not shown in the app"; }
adb exec-out screencap -p > smoke/8f-ringing.png
tap "Dismiss"
sleep 2
seen "is looking for this phone" && fail "Dismiss did not stop the ring"

# 9. Spoofed GPS: the emulator drives ~2 km north. The friend must see the
#    new position and an (ongoing) trip, and our own Trips list must show it.
lat=37.7749
for i in $(seq 1 45); do
  lat=$(python3 -c "print(round($lat + 40/111195, 6))")
  adb emu geo fix -122.4194 $lat
  sleep 3
done
sleep 20
$FRIEND status > smoke/9-friend-view.json
cat smoke/9-friend-view.json
python3 - <<'PY' || fail "friend didn't see our drive"
import json
v=json.load(open('smoke/9-friend-view.json'))
me=[m for c in v for m in c['members'] if m['name']=='Smoke Test'][0]
assert me['lat'] and me['lat'] > 37.785, me
assert me['trips'], me
print("friend sees Smoke Test at", me['lat'], "trips", me['trips'])
PY
front
reveal "Smoke Test (you)" || fail "own card not listed"
tapnear "Trips" "Smoke Test (you)"
adb exec-out screencap -p > smoke/9b-my-trips.png
seen "Your trips" || fail "own trips sheet not shown"
seen " mi · " || seen " km · " || fail "own trip not listed"
adb shell input keyevent KEYCODE_BACK
sleep 2
$FRIEND ok

# 9c. Design screenshots in light and dark mode, to compare with
#     design/mockups (no checks: a missing control only skips its picture).
softtap() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null
  b=$(python3 - "$1" <<'PY'
import re,sys
x=open('smoke/ui.xml').read()
m=re.search(r'text="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(sys.argv[1]), x)
print(f"{(int(m[1])+int(m[3]))//2} {(int(m[2])+int(m[4]))//2}" if m else "")
PY
)
  [ -n "$b" ] && adb shell input tap $b && sleep 3; }
softdesc() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null
  b=$(python3 - "$1" <<'PY'
import re,sys
x=open('smoke/ui.xml').read()
m=re.search(r'content-desc="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(sys.argv[1]), x)
print(f"{(int(m[1])+int(m[3]))//2} {(int(m[2])+int(m[4]))//2}" if m else "")
PY
)
  [ -n "$b" ] && adb shell input tap $b && sleep 3; }
design_shots() { # $1 = light|dark
  front; sleep 2
  adb exec-out screencap -p > smoke/d-$1-1-map.png
  softtap "Places" && { adb exec-out screencap -p > smoke/d-$1-2-places.png; adb shell input keyevent KEYCODE_BACK; sleep 2; }
  softtap "Invite" && { sleep 3; adb exec-out screencap -p > smoke/d-$1-8-invite.png; adb shell input keyevent KEYCODE_BACK; sleep 2; }
  softdesc "Circles" && { adb exec-out screencap -p > smoke/d-$1-11-circles.png; adb shell input keyevent KEYCODE_BACK; sleep 2; }
  if softdesc "Settings"; then
    adb exec-out screencap -p > smoke/d-$1-17-settings.png
    softtap "Location history, relay server, app version" && { adb exec-out screencap -p > smoke/d-$1-18-privacy.png; adb shell input keyevent KEYCODE_BACK; sleep 2; }
    softtap "For 15 min, 1 hour or until tomorrow" && { adb exec-out screencap -p > smoke/d-$1-07-pause.png; adb shell input keyevent KEYCODE_BACK; sleep 2; }
    adb shell input keyevent KEYCODE_BACK; sleep 2
  fi
  reveal "Smoke Test (you)" >/dev/null 2>&1 && TAPNEAR_SLEEP=4 tapnear "Trips" "Smoke Test (you)" && { adb exec-out screencap -p > smoke/d-$1-5-trips.png; adb shell input keyevent KEYCODE_BACK; sleep 2; }
  return 0
}
design_shots light
adb shell cmd uimode night yes; sleep 5
design_shots dark
adb shell cmd uimode night no; sleep 5
# The Appearance setting: Dark from Settings, then back to System.
front; tapdesc "Settings"; sleep 2
if softtap "Dark"; then
  sleep 2; adb exec-out screencap -p > smoke/d-setting-dark.png
  adb shell input keyevent KEYCODE_BACK; sleep 2
  adb exec-out screencap -p > smoke/d-setting-dark-map.png
  tapdesc "Settings"; sleep 2; softtap "System"
fi
adb shell input keyevent KEYCODE_BACK; sleep 2

# 9d. SOS: hold SOS for the dark red screen; a short hold on STOP fills part
#     of the ring and lets go (SOS stays on); a full 2 s hold cancels it.
at() { # centre of the first node whose text or content-desc is exactly $1
  adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null
  python3 - "$1" <<'PY'
import re,sys
x=open('smoke/ui.xml').read()
m=re.search(r'(?:text|content-desc)="%s"[^>]*bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"' % re.escape(sys.argv[1]), x)
print(f"{(int(m[1])+int(m[3]))//2} {(int(m[2])+int(m[4]))//2}" if m else "")
PY
}
front
p=$(at "SOS")
if [ -n "$p" ]; then
  adb shell input swipe $p $p 1500; sleep 4
  adb exec-out screencap -p > smoke/d-13-sos.png
  seen "SOS ACTIVE" || fail "SOS screen not shown"
  q=$(at "Stop SOS, hold to cancel")
  [ -n "$q" ] || fail "no STOP button"
  adb shell input swipe $q $q 900 & HOLDING=$!
  sleep 0.7; adb exec-out screencap -p > smoke/d-13-sos-holding.png
  wait $HOLDING; sleep 1   # only this swipe: the relays also run in the background
  seen "SOS ACTIVE" || fail "a short hold cancelled SOS"
  adb shell input swipe $q $q 2600; sleep 4
  seen "SOS ACTIVE" && fail "holding STOP did not cancel SOS"
  adb exec-out screencap -p > smoke/d-13-sos-stopped.png
fi

# 11. Update from inside the app: a newer build is found, downloaded and
#     installed, and the circle is still there afterwards.
if [ -n "$NEXT" ]; then
  vcode() { adb shell dumpsys package app.orbit | grep -m1 -oE "versionCode=[0-9]+" | cut -d= -f2; }
  OLD=$(vcode)
  rm -rf smoke/updates && mkdir -p smoke/updates && cp "$NEXT" smoke/updates/orbit-next.apk
  bash "$(dirname "$0")/version-json.sh" smoke/updates/orbit-next.apk $((OLD + 1)) > smoke/updates/version.json
  python3 "$(dirname "$0")/update-server.py" 8099 smoke/updates > smoke/updates.log 2>&1 &
  UPDATES=$!
  adb shell appops set app.orbit REQUEST_INSTALL_PACKAGES allow
  open_privacy
  for _ in 1 2 3 4 5 6; do
    seen "Check for updates\|Update now" && break
    adb shell input swipe $((W / 2)) $((H * 80 / 100)) $((W / 2)) $((H * 50 / 100)) 400; sleep 1
  done
  seen "App version 0.1.$OLD" || fail "app version not shown"
  # CI builds look for an update by themselves when Orbit opens, so it may
  # already be on offer here.
  seen "Update now" || tap "Check for updates"
  wait_for 30 seen "Update now" || { cat smoke/updates.log; adb exec-out screencap -p > smoke/11-no-update.png; fail "newer build not offered"; }
  adb exec-out screencap -p > smoke/11-update-offered.png
  tap "Update now"
  for _ in $(seq 1 40); do
    [ "$(vcode)" = "$((OLD + 1))" ] && break
    # Android may still want its own "update this app?" confirmed.
    if seen 'package="com.[a-z.]*packageinstaller"'; then
      adb exec-out screencap -p > smoke/11-android-asks.png
      grep -q 'text="Update"' smoke/ui.xml && tap "Update"
    fi
    sleep 3
  done
  [ "$(vcode)" = "$((OLD + 1))" ] || { adb exec-out screencap -p > smoke/11-not-installed.png; adb logcat -d | grep -iE "orbit|PackageInstaller" | tail -40; fail "update was not installed"; }
  kill $UPDATES
  rm -rf smoke/updates
  # --noredact: without it Android leaves the notification's text out.
  told() { [ "$(adb shell dumpsys notification --noredact | grep -c "Orbit was updated")" -gt 0 ]; }
  wait_for 30 told || fail "no notification after the update"
  front
  wait_for 30 seen "Smoke Test (you)" || { adb exec-out screencap -p > smoke/11-data-lost.png; fail "circle gone after the update"; }
  adb exec-out screencap -p > smoke/11-updated.png
  echo "updated in place: $OLD -> $(vcode)"
fi

fi  # end of part main (steps 8-11)

# 7. End to end over Tor: an onion service in front of the relay. The app
#    talks to it only through Arti, like on a real phone, and the map engine
#    downloads the world map and the map of the area on screen through Tor too.
if [ -n "${ORBIT_ONION:-}" ] && part tor; then
  adb emu geo fix -122.4194 37.7749
  use_relay "$ORBIT_ONION"
  front
  world_ready() {
    seen "Download the world map" && tap "Download"
    seen "world map didn" && tap "Try again"
    seen "world map" && return 1
    return 0
  }
  wait_for 900 world_ready || { adb exec-out screencap -p > smoke/7-no-world.png; adb logcat -d | grep -iE "orbit|organicmaps|downloader" | tail -60; fail "world map did not download over Tor"; }
  adb exec-out screencap -p > smoke/7a-world-tor.png
  # Zoomed in on you: the card offers the map of the region you're in.
  tapdesc "Center on my location"
  wait_for 120 seen "Map of " || { adb exec-out screencap -p > smoke/7-no-region.png; fail "no region download card"; }
  adb exec-out screencap -p > smoke/7b-region-card.png
  tap "Download"
  region_done() { seen "didn't download" && tap "Retry"; ! seen "Map of " && ! seen "Downloading "; }
  wait_for 900 region_done || { adb exec-out screencap -p > smoke/7-region-stuck.png; adb logcat -d | grep -iE "organicmaps|downloader" | tail -60; fail "region map did not download over Tor"; }
  sleep 10
  adb exec-out screencap -p > smoke/7-map-tor.png
  # Dark mode: the map follows Orbit's appearance setting (Settings > Appearance).
  open_safety
  for _ in 1 2 3; do seen 'text="Dark"' && break; adb shell input swipe $((W / 2)) $((H * 80 / 100)) $((W / 2)) $((H * 45 / 100)) 300; sleep 1; done
  tap "Dark"
  adb shell input keyevent KEYCODE_BACK; sleep 4
  adb exec-out screencap -p > smoke/7d-map-dark.png
  open_safety
  for _ in 1 2 3; do seen 'text="System"' && break; adb shell input swipe $((W / 2)) $((H * 80 / 100)) $((W / 2)) $((H * 45 / 100)) 300; sleep 1; done
  tap "System"
  adb shell input keyevent KEYCODE_BACK; sleep 2
  adb shell "run-as app.orbit sh -c 'ls -R . 2>/dev/null | grep -c mwm'" | tr -d '\r' | sed 's/^/mwm files in app storage: /'
fi

if part main; then
# 10. Location not allowed: a "Fix in Settings" banner opens Orbit's settings page.
adb shell pm revoke app.orbit android.permission.ACCESS_FINE_LOCATION
adb shell pm revoke app.orbit android.permission.ACCESS_COARSE_LOCATION
sleep 2
front
# Orbit asks again a few seconds after opening: answer "Don't allow" (never a
# blind BACK, which closes Orbit when no prompt is showing yet), and keep Orbit
# in front. Keep watching for a while, since the prompt comes late.
top() { adb shell dumpsys activity activities | grep -E "topResumedActivity|mResumedActivity" | head -1; }
for _ in 1 2 3 4 5 6; do
  sleep 3
  if top | grep -q permissioncontroller; then
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null && adb pull /sdcard/ui.xml smoke/ui.xml >/dev/null
    b=$(python3 -c "
import re
x=open('smoke/ui.xml').read()
m=re.search(r'resource-id=\"[^\"]*permission_deny[^\"]*\"[^>]*bounds=\"\[(\d+),(\d+)\]\[(\d+),(\d+)\]\"', x)
print(f'{(int(m[1])+int(m[3]))//2} {(int(m[2])+int(m[4]))//2}' if m else '')")
    if [ -n "$b" ]; then adb shell input tap $b; else adb shell input keyevent KEYCODE_BACK; fi
  elif top | grep -q "app.orbit"; then
    :
  else
    front
  fi
done
wait_for 30 seen "Fix in Settings" || { adb exec-out screencap -p > smoke/10-no-banner.png; fail "no Fix in Settings banner without location permission"; }
adb exec-out screencap -p > smoke/10-location-banner.png
tap "Fix in Settings"; sleep 3
adb shell dumpsys activity activities | grep -E "topResumedActivity|mResumedActivity" | grep -qi "settings" || fail "banner did not open Settings"
for p in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION; do adb shell pm grant app.orbit android.permission.$p; done
front

fi  # end of part main (step 10)

adb logcat -d > smoke/logcat.txt
# Print any crash of our app straight into the CI log.
if grep -A40 "FATAL EXCEPTION" smoke/logcat.txt | grep -q "Process: app.orbit"; then
  grep -A40 "FATAL EXCEPTION" smoke/logcat.txt
  fail "app crash in logcat"
fi
grep -A40 "FATAL EXCEPTION" smoke/logcat.txt | head -60 || true
kill $RELAY
echo "SMOKE TEST PASSED"
