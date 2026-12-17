# Orbit app design spec (from the website mockups)

These mockups are the app screens shown on the Orbit website, exported as images. Use them as the
target look for the Android (Compose) and iOS (SwiftUI) apps. Values come from the website's
`styles.css` and `screens.jsx`, scaled to a 390 pt wide phone (iPhone 15 logical size).
On Android, read pt as dp.

- `light/` and `dark/`: one PNG per screen, 1170 × 2532 px (390 × 844 pt at 3x).
- `overview-light.png`, `overview-dark.png`: all eight screens side by side.
- `tools/render.mjs`: the script that drew them (Satori + resvg), for re-exporting after changes.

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

The mockups are drawn with Inter. The website itself uses the system font, so on iOS use the system
font (SF Pro) and on Android either the default font or a bundled Inter for the closest match.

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
