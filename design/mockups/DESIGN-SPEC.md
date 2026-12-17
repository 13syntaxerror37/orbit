# Orbit app design spec (from the website mockups)

These mockups are the app screens shown on the Orbit website, exported as images. Use them as the
target look for the Android (Compose) and iOS (SwiftUI) apps. Values come from the website's
`styles.css` and `screens.jsx`, scaled to a 390 pt wide phone (iPhone 15 logical size).
On Android, read pt as dp.

- `ios/light/`, `ios/dark/`: one PNG per screen, 1170 × 2532 px (390 × 844 pt at 3x).
- `android/light/`, `android/dark/`: the same screens at 1080 × 2400 px (411 × 914 dp at 2.625x),
  with the Android status bar, punch-hole camera and gesture handle.
- `overview-{ios,android}-{light,dark}.png`: all 22 screens side by side.
- `tools/render.mjs`: the script that drew them (Satori + resvg), for re-exporting after changes.
  `tools/overview.py` builds the overview sheets.

Screens 01 to 08 are the ones shown on the website. Screens 09 to 22 cover the rest of what the app does
today (taken from `MainActivity.kt`, `CrashUi.kt`, `UpdateUi.kt` and the iOS views), plus the light/dark
setting. They use the same tokens and measurements, so the website images and the app should look like
one product.

| File | Screen |
|---|---|
| 01-live-map | Map with member pins, circle chip, bottom sheet of members with battery |
| 02-places | Arrival notification, geofence circle, list of places with alert tags |
| 03-sos | Hold-to-send SOS with progress ring and who will be alerted |
| 04-crash-detection | "Are you OK?" with 30 s countdown ring |
| 05-trips | Week summary tiles and trip list with route thumbnails |
| 06-live-mode | Red "Live" pill, dashed route, sheet with activity bars |
| 07-pause | Paused state with duration picker and auto-resume |
| 08-invite | QR invite card with share button and expiry |
| 09-welcome | First run: name field, relay set from the setup link (Change), Continue |
| 10-home | Main screen: circle switcher, settings button, sharing pill, recenter button; sheet with quick actions (Check in, Places, Invite, hold-for-SOS) and members with battery and Trips / Live / Ring buttons |
| 11-circles | Circle list with the current one ticked, create or join field, members with Remove, Leave circle |
| 12-add-place | Geofence preview on the map, name field, radius slider (50 m to 1 km), Add place |
| 13-sos-active | SOS running: STOP (hold to cancel), elapsed time, circles that can see you live |
| 14-friend-crash-alert | A friend not responding after a possible crash: time unresponsive, Call/Text them, Call/Text 911 |
| 15-emergency-help | "Calling 911 for Sam" dialog with the address and GPS to read to the dispatcher |
| 16-crash-circle-asked | Your own phone after no response: circle was asked to help, Call 911, I'm OK now |
| 17-settings | Settings: Appearance (System / Light / Dark), Safety (crash detection, phone number, test alert), Sharing |
| 18-privacy-data | History retention (1 / 7 / 30 days), Delete my history, relay server, share setup link, app version and update check |
| 19-update | Update available card over the map with download progress, Later / Update |
| 20-notices | Location problem banner ("Fix in Settings") and the check-in confirmation over the map |
| 21-empty-state | No circle yet: actions that need a circle are greyed out, "Start your first circle" |
| 22-trip-on-map | A trip drawn on the map with the close chip, and distance / moving time / top speed tiles |

The mockups are drawn with Inter. On iOS use the system font (SF Pro), which is what the website
shows on an iPhone. On Android, bundle Inter (regular, medium, semibold, bold, extra bold) and use it
everywhere: Roboto is wider and rounder and is the main reason an Android build looks less polished
than these images.

## Colours

| Token | Light | Dark | Use |
|---|---|---|---|
| screen (background) | `#FFFFFF` | `#0E1013` | Screen and sheet background |
| screen-2 (fill) | `#F3F5F7` | `#181B20` | Tiles, tags, segmented control track |
| ink (text) | `#0D1015` | `#EEF0F3` | Titles, primary text |
| ink-2 | `#4A5260` | `#A4ABB6` | Body text, battery %, tag text |
| ink-3 | `#8A93A0` | `#6A7280` | Subtitles, timestamps, captions |
| line | `#0D1015` at 8% | `#FFFFFF` at 8% | Row dividers, hairline borders |
| line-2 | `#0D1015` at 14% | `#FFFFFF` at 14% | Sheet grabber, countdown ring track |
| accent | `#0F9D8A` | `#3CC7B0` | Primary buttons, battery fill, geofence, notification icon |
| accent-ink | `#0B7C6D` | `#7BE3D1` | Accent text ("4 sharing", "Alerts on"), place icons |
| accent-soft | `#D7F3EE` | `#3CC7B0` at 14% | Place icon tile background |
| glass | `#FFFFFF` at 66% | `#121519` at 62% | Floating chips and notifications over the map (add blur where the platform allows) |
| sos | `#E5484D` | `#E5484D` | SOS, Live pill, low battery (20% or less), "Get help now" text |
| amber | `#F59E0B` | `#F59E0B` | Crash detection icon and countdown |
| indigo | `#5B6CFF` | `#5B6CFF` | Live route and activity bars |
| paused | `#8A8F98` | `#8A8F98` | Paused pins and avatars |
| map land / park / water / road | `#EEF1EC` / `#CFEBD5` / `#C7E3F5` / `#FFFFFF` | `#171B20` / `#17302A` / `#132A3A` / `#262C33` | Map styling, if the tile style can be tinted |

Avatar colours (unchanged from the app): `#0F9D8A #5B6CFF #F59E0B #EC4899 #8B5CF6 #10B981 #3B82F6 #EF6C4D`.

Differences from today's `Theme.kt`: dark accent is `#3CC7B0` (app has `#4FD1BC`), light background is
pure white for screens and sheets (app has `#F7F8FA`), text is `#0D1015` (app `#15181C`), and secondary
text uses two levels, ink-2 for body and ink-3 for captions (app uses `#6B7280` for both).

The SOS screen is dark in both themes: background gradient `#2A0F12` → `#120709`, with a red radial glow
behind the button.

## Type (pt)

| Role | Size | Weight | Tracking |
|---|---|---|---|
| Screen title ("Trips", "Are you OK?", "Sharing paused") | 26 | Bold | −3% |
| Sheet title ("Family", "Places") | 21 | Bold | −2% |
| SOS title ("Safety") | 23 | Bold | −2% |
| Row title (name, place, trip) | 17 | Bold | −1% |
| Body / explanation | 14.5, line height 1.45 | Regular, ink-2 | 0 |
| Row subtitle, caption | 13.5 | Regular, ink-3 | 0 |
| Chip, notification title | 14–15 | Semibold | 0 |
| Sheet title accessory ("4 sharing") | 13 | Semibold, accent-ink | 0 |
| Tag ("Arrive · Leave") | 12 | Semibold, ink-2 | 0 |
| Button label | 16 | Semibold | 0 |
| Status number ("0:27") | 25 | Bold, tabular figures | 0 |
| SOS button label | 34 | Extra bold | +2% |

## Shapes and spacing (pt)

- **Bottom sheet:** top corners 24, padding 10 top / 19 sides / 27 bottom, shadow 0 −10 30 black 8%.
  Grabber 44 × 5, fully rounded, line-2, 15 below it. Sheet overlaps the map by 24.
- **Sheet title row:** title left, accent-ink accessory right, 8 below.
- **List row:** 9.5 vertical padding, 13 between leading item and text, 1 pt line divider above every
  row except the first. Text block takes the remaining width; subtitle is one line with ellipsis.
- **Avatar:** 42 circle, initials white bold at 36% of the diameter. 32 in the SOS list.
- **Map pin:** 50 circle, initials 13 bold white, 3 pt white ring, shadow 0 6 14 black 30%.
  Your own pin gets two soft pulse rings in its colour (about 22% and 12% opacity).
- **Battery:** 25 × 13 outline (1.5 pt ink-3, radius 3) with accent fill to the level, red at 20% or
  less, then the % in ink-2 13 semibold.
- **Place icon tile:** 39 square, radius 12, accent-soft background, accent-ink pin icon.
- **Tag:** capsule, 4 × 7 padding, screen-2 background.
- **Floating chip over map** (circle name, Live): capsule, 6 × 13 padding, glass background, hairline
  border, shadow 0 12 32 −12 black 18%. Placed just under the status bar, centred.
- **Notification card over map:** 90% width, radius 19, 12 × 14 padding, glass, 36 accent icon tile
  (radius 10, white icon).
- **Geofence:** circle in accent at 16% fill with a 2 pt accent border at 60%, label capsule below it on
  screen background with a shadow.
- **Primary button:** full width, 52 tall, capsule, accent background, white label. Secondary danger
  button: same shape, sos at 14% background, sos label.
- **Summary tiles (Trips):** three equal tiles, radius 15, 12 × 10 padding, screen-2.
- **Trip thumbnail:** 65 × 44, radius 12, map-land background, 3 pt rounded route stroke in the
  member's colour.
- **Segmented control (Pause):** capsule track in screen-2, 4 inner padding; selected segment on screen
  background with shadow 0 2 8 black 10%.
- **Crash icon tile:** 62 square, radius 19, amber at 18%, amber car icon. Countdown ring 110, 6 pt
  stroke, line-2 track, amber progress with round caps.
- **SOS button:** about 200 across: 6 pt ring (white at 12% track, white progress) around a red
  radial-gradient disc (`#FF7A7E` → `#E5484D` → `#B4262B`), shadow 0 20 40 red 50%. Alert list rows:
  radius 12, white at 7%.
- **Pause orb:** 86 circle, grey gradient `#A3A9B2` → `#6B7280`, white pause icon.
- **QR card:** 74% of width, white, radius 22, 7% padding, hairline border, medium shadow.
- **Screen padding** (full screens like Trips, Pause, Invite): 23–31 sides; content starts below the
  status bar with roughly 60 pt of space.
- **Icons:** 24 grid line icons, 1.8 stroke, round caps and joins.

## Content and wording

Keep the app's wording where it exists. The mockups use the website's copy, for example
"4 sharing", "Alerts on", "will be alerted", "Works even when sharing is paused",
"Resumes automatically", "Expires in 23 h 59 m".

## Light and dark setting (17-settings)

Settings opens with an **Appearance** section: three tiles side by side, **System**, **Light** and
**Dark**, each a small preview of the home screen in that theme (System shows half light, half dark).
The chosen tile has a 2 pt accent border and a filled accent radio with a white tick under it; the
others have a 1 pt line-2 border and an empty ink-3 radio. Tiles are equal width with 10 pt gaps, the
preview is 1.25 times as tall as it is wide, radius 15.

- Default is System, which follows the phone's setting.
- The choice is stored on the phone and applied at once, with no restart, to every screen, sheet and
  dialog. The map style follows it too.
- The light and dark colours are exactly the tables above. The SOS, SOS-active and crash-help screens
  stay dark red in both themes, as on the website.

## More components (screens 09 to 22)

- **Top bar over the map:** circle capsule (glass, users icon, name, chevron) on the left; 40 pt round
  glass settings button; accent capsule "Sharing · Pause" with a white dot (grey `#8A8F98` and
  "Paused · Resume" when paused). 6 pt under the status bar, 4.5% side margins.
- **Quick actions:** four columns. 53 pt round buttons on screen-2 with a 24 pt icon, label 12 semibold
  ink-2 below. The SOS one uses the red radial disc and reads "SOS" with "Hold" under it; it reads
  "STOP" on a near-black disc while SOS runs. Actions that need a circle are at 40% opacity when there
  is none.
- **Member row:** 34 pt avatar on the home sheet, name 17 bold with a small battery and % right after it,
  status line 13.5 ink-3. Trailing round buttons 34 pt on screen-2, 7 apart: Trips (calendar), Live
  (bolt), Ring (bell). Your own row shows only Trips.
- **Recenter button:** 48 pt circle on screen background with the medium shadow, accent crosshair,
  10 above the sheet on the right.
- **Grouped list (Settings, Circles):** screen-2 container, radius 18, 15 side padding; rows at least
  53 tall with a hairline between them; a 36 pt icon tile (radius 11, accent-soft, accent-ink icon)
  leads each row; trailing chevron in ink-3, or an accent-ink text action ("Change", "Check").
  Section headers: 12.5 semibold ink-3 capitals, 6% tracking, 20 above and 8 below.
- **Toggle:** 51 × 31 track, accent when on, line-2 when off; 27 pt white knob with a soft shadow.
- **Text field:** screen-2 fill, 1 pt line border, radius 17, small label (12 semibold ink-3) above the
  value (17 regular).
- **Slider:** 6 pt track on screen-2, accent fill up to a 26 pt white knob with a hairline border and
  shadow; value shown at the right of the label row in bold.
- **Banner over the map:** 90% width, radius 19, 13 × 15 padding. Problems on sos red, confirmations on
  near-black at 92%; white title 14.5 semibold, white 85% subtitle, optional bold action on the right.
- **Dialog and bottom card:** screen background, radius 25 (dialog) / 27 (update card), 21 padding,
  over a black 35 to 45% dim. Buttons inside are 51 tall capsules: secondary on screen-2, primary on
  accent, emergency on sos.
- **Crash alert card (friend):** sos at 10% fill with a sos 25% border, radius 19; the time unresponsive
  in 25 bold sos; Call/Text the person as outlined capsules, Call/Text 911 as filled sos capsules.
- **Progress bar (update):** 6 pt, screen-2 track, accent fill, caption and % under it.
- **Android chrome:** status bar 48 dp with the time at 15 medium on the left, a 24 dp camera hole in
  the centre, wifi, signal and battery on the right; 108 × 4 gesture handle 9 dp from the bottom. Keep
  every app measurement the same as iOS (pt = dp); only the system bars differ.
