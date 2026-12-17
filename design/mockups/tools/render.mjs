// Renders the Orbit app screens from the website (src/components/screens.jsx + styles.css)
// to phone-size PNGs with Satori (layout -> SVG) and resvg (SVG -> PNG). No browser involved.
import fs from 'node:fs';
import path from 'node:path';
import React from 'react';
import satori from 'satori';
import { Resvg } from '@resvg/resvg-js';

const OUT = process.argv[2] || './out';
fs.mkdirSync(OUT, { recursive: true });
const h = React.createElement;

// ---------- geometry ----------
// The site's large phone screen is ~318 x 678 CSS px with a 13.94px base font.
// Here the screen is 390 x 844 pt (iPhone 15 logical size), so everything scales by S.
const W = 390, H = 844, S = 390 / 318, E = 13.94 * S; // E = 1em of the screen (~17.1pt)
const em = (v) => v * E;
const px = (v) => v * S;

// ---------- themes (from styles.css :root and dark) ----------
const THEMES = {
  light: {
    ink: '#0D1015', ink2: '#4A5260', ink3: '#8A93A0',
    line: 'rgba(13,16,21,0.08)', line2: 'rgba(13,16,21,0.14)',
    accent: '#0F9D8A', accentRGB: '15,157,138', accentInk: '#0B7C6D', accentSoft: '#D7F3EE',
    glass: 'rgba(255,255,255,0.66)', glassLine: 'rgba(255,255,255,0.7)',
    shadowMd: '0px 12px 32px -12px rgba(16,24,40,0.18)',
    land: '#EEF1EC', park: '#CFEBD5', water: '#C7E3F5', road: '#FFFFFF', road2: '#FFFFFF',
    screen: '#FFFFFF', screen2: '#F3F5F7',
  },
  dark: {
    ink: '#EEF0F3', ink2: '#A4ABB6', ink3: '#6A7280',
    line: 'rgba(255,255,255,0.08)', line2: 'rgba(255,255,255,0.14)',
    accent: '#3CC7B0', accentRGB: '60,199,176', accentInk: '#7BE3D1', accentSoft: 'rgba(60,199,176,0.14)',
    glass: 'rgba(18,21,25,0.62)', glassLine: 'rgba(255,255,255,0.08)',
    shadowMd: '0px 12px 32px -12px rgba(0,0,0,0.6)',
    land: '#171B20', park: '#17302A', water: '#132A3A', road: '#262C33', road2: '#2E353D',
    screen: '#0E1013', screen2: '#181B20',
  },
};
const SOS = '#E5484D', AMBER = '#F59E0B', INDIGO = '#5B6CFF';
const PEOPLE = {
  maya: { name: 'Maya', init: 'MA', color: '#EC4899' },
  leo: { name: 'Leo', init: 'LE', color: '#5B6CFF' },
  sam: { name: 'Sam', init: 'SA', color: '#F59E0B' },
  mom: { name: 'Mom', init: 'MO', color: '#8B5CF6' },
  you: { name: 'You', init: 'J', color: '#0F9D8A' },
};

// ---------- icons (Icon.jsx) ----------
const ICON = {
  pin: '<path d="M12 21s-7-6.2-7-11.5A7 7 0 0 1 19 9.5C19 14.8 12 21 12 21Z"/><circle cx="12" cy="9.5" r="2.5"/>',
  car: '<path d="M5 16.5V12l2-5h10l2 5v4.5"/><path d="M3.5 12h17v4.5h-17z"/><circle cx="7.5" cy="16.8" r="1.6"/><circle cx="16.5" cy="16.8" r="1.6"/>',
  pause: '<rect x="6.5" y="5" width="3.5" height="14" rx="1.2"/><rect x="14" y="5" width="3.5" height="14" rx="1.2"/>',
  lock: '<rect x="5" y="10.5" width="14" height="10" rx="2.5"/><path d="M8 10.5V8a4 4 0 0 1 8 0v2.5"/>',
  users: '<circle cx="9" cy="8.5" r="3.2"/><path d="M3 19.5c.6-3.2 3-5 6-5s5.4 1.8 6 5"/><circle cx="17" cy="9.5" r="2.4"/><path d="M16.5 14.6c2.3.2 4 1.7 4.5 4.4"/>',
};
const svgUri = (svg) => 'data:image/svg+xml;base64,' + Buffer.from(svg).toString('base64');
function Icon(name, size, color) {
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="${color}" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round">${ICON[name]}</svg>`;
  return h('img', { src: svgUri(svg), width: size, height: size, style: { width: size, height: size } });
}
const img = (svg, w, hh, style = {}) => h('img', { src: svgUri(svg), width: w, height: hh, style: { width: w, height: hh, ...style } });

// ---------- shared pieces ----------
const div = (style, ...children) => h('div', { style: { display: 'flex', boxSizing: 'border-box', ...style } }, ...children);
const txt = (style, s) => h('div', { style: { display: 'flex', ...style } }, s);

function StatusBar(t, color) {
  const c = color || t.ink;
  const sbH = px(54);
  const icons = `<svg xmlns="http://www.w3.org/2000/svg" width="66" height="13" viewBox="0 0 66 13">
    <polygon points="0,12 18,1 18,12" fill="${c}"/>
    <polygon points="31,12 23,4 26.5,1 35.5,1 39,4" fill="${c}"/>
    <rect x="43" y="0.5" width="23" height="12" rx="3.5" fill="${c}" opacity="0.9"/></svg>`;
  return div({ position: 'absolute', top: 0, left: 0, width: W, height: sbH, alignItems: 'center', justifyContent: 'space-between', paddingLeft: W * 0.11, paddingRight: W * 0.09 },
    txt({ fontWeight: 600, fontSize: E, color: c }, '9:41'),
    div({ position: 'absolute', left: (W - W * 0.31) / 2, top: sbH * 0.22, width: W * 0.31, height: sbH * 0.36 + 8, borderRadius: 999, background: '#000' }),
    img(icons, 66, 13),
  );
}

function mapSvg(t, variant) {
  // viewBox 300x460, "slice" into the whole screen. Variant transforms match .map-b / .map-c.
  const g = variant === 'b' ? 'translate(150 230) scale(1.3) translate(-150 -230) translate(-24 27.6)'
    : variant === 'c' ? 'translate(150 230) scale(1.15) rotate(-6) translate(-150 -230)' : '';
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${W}" height="${H}" viewBox="0 0 300 460" preserveAspectRatio="xMidYMid slice">
  <rect x="-200" y="-200" width="700" height="860" fill="${t.land}"/>
  <g transform="${g}">
    <rect width="300" height="460" fill="${t.land}"/>
    <path fill="${t.water}" d="M-10 330 C 60 300, 90 360, 160 350 S 260 300, 320 330 L 320 470 L -10 470 Z"/>
    <path fill="${t.park}" d="M190 70 q40 -10 70 20 q10 40 -20 60 q-40 10 -60 -20 q-10 -40 10 -60Z"/>
    <path fill="${t.park}" d="M20 190 q30 -8 48 14 q6 30 -18 40 q-30 4 -36 -22Z"/>
    <g stroke="${t.road}" stroke-width="5" fill="none">
      <path d="M-10 60 L 320 40"/><path d="M-10 200 L 320 190"/><path d="M40 -10 L 60 470"/>
      <path d="M200 -10 L 210 470"/><path d="M260 -10 L 250 470"/><path d="M-10 310 L 320 300"/>
      <path d="M160 -10 L 170 470"/>
    </g>
    <g stroke="${t.road2}" stroke-width="10" fill="none" stroke-linecap="round">
      <path d="M-10 120 C 80 110, 160 150, 320 130"/><path d="M110 -10 C 120 120, 90 260, 130 470"/>
      <path d="M-10 270 C 100 250, 200 280, 320 240"/>
    </g>
  </g></svg>`;
}

// The map region is the screen above the bottom sheet. Pins use the site's % positions within it.
function Pin(p, x, y, mapH, { pulse } = {}) {
  const d = em(2.9);
  const cx = (x / 100) * W, cy = (y / 100) * mapH;
  const rings = pulse ? [
    div({ position: 'absolute', left: cx - d * 1.1, top: cy - d * 1.1, width: d * 2.2, height: d * 2.2, borderRadius: 999, background: p.color, opacity: 0.12 }),
    div({ position: 'absolute', left: cx - d * 0.75, top: cy - d * 0.75, width: d * 1.5, height: d * 1.5, borderRadius: 999, background: p.color, opacity: 0.22 }),
  ] : [];
  return [
    ...rings,
    div({ position: 'absolute', left: cx - d / 2, top: cy - d / 2, width: d, height: d, borderRadius: 999, background: p.color, border: '3px solid #fff',
      boxShadow: '0px 6px 14px rgba(0,0,0,0.3)', alignItems: 'center', justifyContent: 'center', color: '#fff', fontWeight: 700, fontSize: em(0.78) }, p.init),
  ];
}

function Avatar(p, size) {
  return div({ width: size, height: size, borderRadius: 999, background: p.color, color: '#fff', fontWeight: 700, fontSize: size * 0.36, alignItems: 'center', justifyContent: 'center', flexShrink: 0 }, p.init);
}

function Batt(t, v) {
  const f = em(0.78);
  const low = v <= 20;
  return div({ alignItems: 'center', fontSize: f, color: t.ink2 },
    div({ width: f * 1.9, height: f * 0.95, borderRadius: f * 0.25, border: `1.5px solid ${t.ink3}`, padding: 1.5, marginRight: f * 0.35 },
      div({ width: `${v}%`, height: '100%', borderRadius: 1.5, background: low ? SOS : t.accent })),
    txt({ fontWeight: 600 }, `${v}%`));
}

function Row(t, first, left, title, sub, right) {
  return div({ alignItems: 'center', paddingTop: em(0.55), paddingBottom: em(0.55), borderTop: first ? 'none' : `1px solid ${t.line}` },
    left,
    div({ flexDirection: 'column', flexGrow: 1, minWidth: 0, marginLeft: em(0.75), marginRight: right ? em(0.75) : 0 },
      txt({ fontWeight: 700, fontSize: em(0.98), letterSpacing: -0.01 * em(0.98), color: t.ink }, title),
      txt({ fontSize: em(0.8), color: t.ink3, whiteSpace: 'nowrap', overflow: 'hidden', textOverflow: 'ellipsis', marginTop: 2 }, sub)),
    right || null);
}

function Sheet(t, children, height) {
  return div({ position: 'absolute', left: 0, bottom: 0, width: W, height, flexDirection: 'column', background: t.screen,
    borderTopLeftRadius: em(1.4), borderTopRightRadius: em(1.4), paddingTop: em(0.6), paddingLeft: em(1.1), paddingRight: em(1.1), paddingBottom: em(1.6),
    boxShadow: '0px -10px 30px rgba(0,0,0,0.08)' },
    div({ width: em(2.6), height: em(0.28), borderRadius: 99, background: t.line2, alignSelf: 'center', marginBottom: em(0.9) }),
    ...children);
}

function SheetTitle(t, title, right) {
  return div({ justifyContent: 'space-between', alignItems: 'flex-end', marginBottom: em(0.5) },
    txt({ fontWeight: 700, fontSize: em(1.25), letterSpacing: -0.02 * em(1.25), color: t.ink }, title),
    txt({ fontWeight: 600, fontSize: em(1.25 * 0.62), color: t.accentInk, marginBottom: 3 }, right));
}

const Screen = (t, bg, ...children) => div({ position: 'relative', width: W, height: H, background: bg || t.screen, overflow: 'hidden', fontFamily: 'Inter', color: t.ink }, ...children);

// ---------- screens (screens.jsx) ----------
function MapScreen(t) {
  const { maya, leo, sam, you } = PEOPLE;
  const sheetH = 282, mapH = H - sheetH + em(1.4);
  return Screen(t, t.land,
    img(mapSvg(t, 'a'), W, H, { position: 'absolute', left: 0, top: 0 }),
    div({ position: 'absolute', top: px(54) + 8, left: 0, width: W, justifyContent: 'center' },
      div({ alignItems: 'center', paddingTop: em(0.82 * 0.45), paddingBottom: em(0.82 * 0.45), paddingLeft: em(0.82 * 0.9), paddingRight: em(0.82 * 0.9), borderRadius: 999,
        background: t.glass, border: `1px solid ${t.line}`, boxShadow: t.shadowMd, fontWeight: 600, fontSize: em(0.82), color: t.ink },
        Icon('users', px(14), t.ink), txt({ marginLeft: px(6) }, 'Family · 4'))),
    ...Pin(maya, 62, 24, mapH), ...Pin(leo, 30, 46, mapH), ...Pin(sam, 74, 58, mapH), ...Pin(you, 44, 66, mapH, { pulse: true }),
    Sheet(t, [
      SheetTitle(t, 'Family', '4 sharing'),
      ...[[maya, 'At School', '2 min ago', 82], [leo, 'Near Market St', 'Just now', 54], [sam, 'At Home', '8 min ago', 17]]
        .map(([p, where, when, b], i) => Row(t, i === 0, Avatar(p, px(34)), p.name, `${where} · ${when}`, Batt(t, b))),
    ], sheetH),
    StatusBar(t));
}

function PlacesScreen(t) {
  const { maya } = PEOPLE;
  const sheetH = 298, mapH = H - sheetH + em(1.4);
  const fx = 0.58 * W, fy = 0.44 * mapH, fd = em(9);
  return Screen(t, t.land,
    img(mapSvg(t, 'b'), W, H, { position: 'absolute', left: 0, top: 0 }),
    div({ position: 'absolute', left: fx - fd / 2, top: fy - fd / 2, width: fd, height: fd, borderRadius: 999,
      background: `rgba(${t.accentRGB},0.16)`, border: `2px solid rgba(${t.accentRGB},0.6)` }),
    div({ position: 'absolute', left: fx - 70, top: fy + fd / 2 + em(0.72 * 1.9) - em(0.72 * 1.5), width: 140, justifyContent: 'center' },
      txt({ fontSize: em(0.72), fontWeight: 600, paddingTop: em(0.72 * 0.25), paddingBottom: em(0.72 * 0.25), paddingLeft: em(0.72 * 0.7), paddingRight: em(0.72 * 0.7),
        borderRadius: 99, background: t.screen, boxShadow: t.shadowMd, color: t.ink, whiteSpace: 'nowrap' }, 'School · 200 m')),
    ...Pin(maya, 58, 44, mapH),
    div({ position: 'absolute', top: px(54) + 6, left: W * 0.05, width: W * 0.9, alignItems: 'center', padding: `${em(0.7)}px ${em(0.8)}px`, borderRadius: em(1.1),
      background: t.glass, border: `1px solid ${t.glassLine}`, boxShadow: t.shadowMd },
      div({ width: em(2.1), height: em(2.1), borderRadius: em(0.6), background: t.accent, alignItems: 'center', justifyContent: 'center', marginRight: em(0.7), flexShrink: 0 }, Icon('pin', px(14), '#fff')),
      div({ flexDirection: 'column' },
        txt({ fontWeight: 700, fontSize: em(0.88), color: t.ink }, 'Maya arrived at School'),
        txt({ fontSize: em(0.72), color: t.ink3, marginTop: 1 }, 'Orbit · now'))),
    Sheet(t, [
      SheetTitle(t, 'Places', 'Alerts on'),
      ...[['Home', '120 m radius', 'Arrive · Leave'], ['School', '200 m radius', 'Arrive'], ["Grandma's", '150 m radius', 'Arrive · Leave']]
        .map(([n, r, a], i) => Row(t, i === 0,
          div({ width: em(2.3), height: em(2.3), borderRadius: em(0.7), background: t.accentSoft, alignItems: 'center', justifyContent: 'center', flexShrink: 0 }, Icon('pin', px(16), t.accentInk)),
          n, r,
          txt({ fontSize: em(0.7), fontWeight: 600, paddingTop: em(0.7 * 0.3), paddingBottom: em(0.7 * 0.3), paddingLeft: em(0.7 * 0.6), paddingRight: em(0.7 * 0.6), borderRadius: 99, background: t.screen2, color: t.ink2, whiteSpace: 'nowrap' }, a))),
    ], sheetH),
    StatusBar(t));
}

function SosScreen(t) {
  const btn = W * 0.84 * 0.62; // .sos-btn is 62% of the padded content box
  const r = 54, c = 2 * Math.PI * r;
  const ring = `<svg xmlns="http://www.w3.org/2000/svg" width="${btn}" height="${btn}" viewBox="0 0 120 120">
    <g transform="rotate(-90 60 60)" fill="none" stroke-width="6">
      <circle cx="60" cy="60" r="54" stroke="rgba(255,255,255,0.12)"/>
      <circle cx="60" cy="60" r="54" stroke="#fff" stroke-linecap="round" stroke-dasharray="${c}" stroke-dashoffset="${c * 0.35}"/>
    </g></svg>`;
  const core = btn * 0.78;
  return div({ position: 'relative', width: W, height: H, overflow: 'hidden', fontFamily: 'Inter', color: '#fff', flexDirection: 'column', alignItems: 'center',
      paddingTop: W * 0.17 + 40, paddingLeft: W * 0.08, paddingRight: W * 0.08, paddingBottom: W * 0.08, backgroundImage: 'linear-gradient(180deg, #2A0F12, #120709)' },
    div({ position: 'absolute', left: (W - W * 1.4) / 2, top: H * 0.16, width: W * 1.4, height: W * 1.4, backgroundImage: 'radial-gradient(circle, rgba(229,72,77,0.55), rgba(229,72,77,0) 60%)' }),
    div({ flexDirection: 'column', alignItems: 'center', textAlign: 'center' },
      txt({ fontWeight: 700, fontSize: em(1.35), letterSpacing: -0.02 * em(1.35) }, 'Safety'),
      txt({ marginTop: em(0.3), fontSize: em(0.78), opacity: 0.7, lineHeight: 1.4, textAlign: 'center', maxWidth: W * 0.8 }, 'Your circle sees your live location until you cancel.')),
    div({ position: 'relative', width: btn, height: btn, marginTop: W * 0.84 * 0.09, marginBottom: W * 0.84 * 0.09, alignItems: 'center', justifyContent: 'center' },
      img(ring, btn, btn, { position: 'absolute', left: 0, top: 0 }),
      div({ width: core, height: core, borderRadius: 999, flexDirection: 'column', alignItems: 'center', justifyContent: 'center',
        backgroundImage: `radial-gradient(circle at 35% 30%, #FF7A7E, ${SOS} 55%, #B4262B)`, boxShadow: '0px 20px 40px rgba(229,72,77,0.5)' },
        txt({ fontSize: em(2), fontWeight: 800, letterSpacing: 0.02 * em(2), lineHeight: 1 }, 'SOS'),
        txt({ fontSize: em(0.78), opacity: 0.85, marginTop: em(0.2) }, 'Hold'))),
    div({ flexDirection: 'column', width: '100%' },
      ...[PEOPLE.mom, PEOPLE.leo, PEOPLE.maya].map((p) =>
        div({ alignItems: 'center', padding: `${em(0.86 * 0.45)}px ${em(0.86 * 0.6)}px`, borderRadius: em(0.86 * 0.8), background: 'rgba(255,255,255,0.07)', fontSize: em(0.86), marginBottom: em(0.86 * 0.45) },
          Avatar(p, px(26)), txt({ marginLeft: em(0.86 * 0.6) }, p.name), txt({ marginLeft: 'auto', fontSize: em(0.86 * 0.82), opacity: 0.55 }, 'will be alerted')))),
    txt({ marginTop: 'auto', fontSize: em(0.74), opacity: 0.6 }, 'Works even when sharing is paused'),
    StatusBar(t, '#fff'));
}

function Pill(label, bg, color) {
  return div({ width: '100%', height: em(0.95 * 3.1), borderRadius: 99, background: bg, color, fontWeight: 600, fontSize: em(0.95), alignItems: 'center', justifyContent: 'center', marginTop: em(0.95 * 0.55) }, label);
}

function CrashScreen(t) {
  const d = em(6.4), r = 44, c = 2 * Math.PI * r;
  const ring = `<svg xmlns="http://www.w3.org/2000/svg" width="${d}" height="${d}" viewBox="0 0 100 100">
    <g transform="rotate(-90 50 50)" fill="none" stroke-width="6">
      <circle cx="50" cy="50" r="44" stroke="${t.line2}"/>
      <circle cx="50" cy="50" r="44" stroke="${AMBER}" stroke-linecap="round" stroke-dasharray="${c}" stroke-dashoffset="${c * 0.1}"/>
    </g></svg>`;
  return div({ position: 'relative', width: W, height: H, overflow: 'hidden', fontFamily: 'Inter', color: t.ink, flexDirection: 'column', alignItems: 'center', justifyContent: 'center', textAlign: 'center',
      paddingTop: W * 0.18, paddingLeft: W * 0.09, paddingRight: W * 0.09, paddingBottom: W * 0.1, backgroundImage: `linear-gradient(180deg, ${t.screen}, ${t.screen2})` },
    div({ width: em(3.6), height: em(3.6), borderRadius: em(1.1), background: 'rgba(245,158,11,0.18)', alignItems: 'center', justifyContent: 'center', marginBottom: em(1) }, Icon('car', px(30), AMBER)),
    txt({ fontSize: em(1.55), fontWeight: 700, letterSpacing: -0.03 * em(1.55) }, 'Are you OK?'),
    txt({ fontSize: em(0.84), color: t.ink2, marginTop: em(0.84 * 0.5), lineHeight: 1.45, textAlign: 'center' }, "It looks like you were in a car crash. Your circle will be told if you don't respond."),
    div({ position: 'relative', width: d, height: d, marginTop: em(1.3), marginBottom: em(1.3), alignItems: 'center', justifyContent: 'center' },
      img(ring, d, d, { position: 'absolute', left: 0, top: 0 }),
      txt({ fontSize: em(1.5), fontWeight: 700 }, '0:27')),
    Pill("I'm OK", t.accent, '#fff'),
    Pill('Get help now', 'rgba(229,72,77,0.14)', SOS),
    StatusBar(t));
}

function ListHead(t, title, sub, center) {
  return div({ flexDirection: 'column', alignItems: center ? 'center' : 'flex-start', textAlign: center ? 'center' : 'left' },
    txt({ fontSize: em(1.55), fontWeight: 700, letterSpacing: -0.03 * em(1.55), color: t.ink }, title),
    txt({ fontSize: em(0.76), color: t.ink3, marginTop: em(0.76 * 0.4), lineHeight: 1.4, textAlign: center ? 'center' : 'left' }, sub));
}

function TripsScreen(t) {
  const trips = [
    ['Today, 8:12', '12.4 km trip', '24 min', 'M4 34 C 14 10, 26 30, 36 16 S 52 8, 56 6', '#0F9D8A'],
    ['Yesterday, 17:40', '3.1 km trip', '11 min', 'M4 30 C 20 30, 22 12, 34 14 S 50 30, 56 24', '#5B6CFF'],
    ['Mon, 9:05', '27.8 km trip', '38 min', 'M4 8 C 18 20, 20 36, 36 30 S 46 10, 56 34', '#F59E0B'],
    ['Sun, 13:22', '1.6 km trip', '19 min', 'M6 20 C 16 6, 30 6, 32 20 S 50 34, 54 18', '#EC4899'],
  ];
  const rw = em(3.8), rh = em(2.6);
  return Screen(t, t.screen,
    div({ flexDirection: 'column', width: W, height: H, paddingTop: W * 0.17 + 40, paddingLeft: W * 0.06, paddingRight: W * 0.06 },
      ListHead(t, 'Trips', 'Past 7 days. Worked out on this phone; nothing extra is stored on the relay.'),
      div({ marginTop: em(1.1), marginBottom: em(0.6), justifyContent: 'space-between' },
        ...[['45.0 km', 'this week'], ['4', 'trips'], ['1h 32m', 'moving']].map(([b, s]) =>
          div({ flexDirection: 'column', width: (W * 0.88 - em(1)) / 3, padding: `${em(0.7)}px ${em(0.6)}px`, borderRadius: em(0.9), background: t.screen2 },
            txt({ fontWeight: 700, fontSize: em(1.05), letterSpacing: -0.02 * em(1.05) }, b),
            txt({ fontSize: em(0.7), color: t.ink3, marginTop: 2 }, s)))),
      ...trips.map(([when, d, m, p, c]) =>
        div({ alignItems: 'center', paddingTop: em(0.6), paddingBottom: em(0.6), borderTop: `1px solid ${t.line}` },
          div({ width: rw, height: rh, borderRadius: em(0.7), background: t.land, overflow: 'hidden', flexShrink: 0 },
            img(`<svg xmlns="http://www.w3.org/2000/svg" width="${rw}" height="${rh}" viewBox="0 0 60 40"><path d="${p}" stroke="${c}" stroke-width="3" fill="none" stroke-linecap="round"/></svg>`, rw, rh)),
          div({ flexDirection: 'column', marginLeft: em(0.8) },
            txt({ fontWeight: 700, fontSize: em(0.98), letterSpacing: -0.01 * em(0.98) }, d),
            txt({ fontSize: em(0.8), color: t.ink3, marginTop: 2 }, `${when} · ${m}`))))),
    StatusBar(t));
}

function LiveScreen(t) {
  const { leo } = PEOPLE;
  const sheetH = 196, mapH = H - sheetH + em(1.4);
  const route = `<svg xmlns="http://www.w3.org/2000/svg" width="${W}" height="${mapH}" viewBox="0 0 300 460" preserveAspectRatio="xMidYMid slice">
    <path d="M70 380 C 90 320, 140 330, 150 270 S 210 200, 200 140" fill="none" stroke="${INDIGO}" stroke-width="6" stroke-linecap="round" stroke-dasharray="8 12"/></svg>`;
  const bars = Array.from({ length: 18 }, (_, i) => 0.25 + 0.75 * (0.5 + 0.5 * Math.sin(i * 0.75)));
  return Screen(t, t.land,
    img(mapSvg(t, 'c'), W, H, { position: 'absolute', left: 0, top: 0 }),
    img(route, W, mapH, { position: 'absolute', left: 0, top: 0 }),
    div({ position: 'absolute', top: px(54) + 8, left: 0, width: W, justifyContent: 'center' },
      div({ alignItems: 'center', padding: `${em(0.8 * 0.45)}px ${em(0.8 * 0.95)}px`, borderRadius: 99, background: SOS, color: '#fff', fontSize: em(0.8), fontWeight: 700, boxShadow: '0px 8px 20px rgba(229,72,77,0.4)' },
        div({ width: em(0.8 * 0.55), height: em(0.8 * 0.55), borderRadius: 99, background: '#fff', marginRight: em(0.8 * 0.5) }), 'Live · 4:32 left')),
    ...Pin(leo, 66.5, 30, mapH, { pulse: true }),
    Sheet(t, [
      Row(t, true, Avatar(leo, px(34)), 'Leo is sharing live', 'Updates every few seconds for 5 minutes. Leo was told.'),
      div({ alignItems: 'flex-end', height: em(2.2), marginTop: em(0.6) },
        ...bars.map((b, i) => div({ flexGrow: 1, height: `${b * 100}%`, borderRadius: 2, background: INDIGO, opacity: 0.75, marginLeft: i ? 3 : 0 }))),
    ], sheetH),
    StatusBar(t));
}

function PauseScreen(t) {
  const segF = em(0.78);
  return Screen(t, t.screen,
    div({ flexDirection: 'column', alignItems: 'center', textAlign: 'center', width: W, height: H, paddingTop: W * 0.22 + 40, paddingLeft: W * 0.08, paddingRight: W * 0.08, paddingBottom: W * 0.09 },
      div({ width: em(5), height: em(5), borderRadius: 999, alignItems: 'center', justifyContent: 'center', backgroundImage: 'linear-gradient(140deg, #A3A9B2, #6B7280)',
        boxShadow: '0px 16px 30px rgba(107,114,128,0.35)', marginBottom: em(1.1) }, Icon('pause', px(34), '#fff')),
      txt({ fontSize: em(1.55), fontWeight: 700, letterSpacing: -0.03 * em(1.55) }, 'Sharing paused'),
      txt({ fontSize: em(0.84), color: t.ink2, marginTop: em(0.84 * 0.5), lineHeight: 1.45, textAlign: 'center' }, 'Your circles can\u2019t see where you are. They see \u201CPaused\u201D, never a fake location.'),
      div({ width: '100%', padding: segF * 0.25, borderRadius: 99, background: t.screen2, marginTop: segF * 1.3 * 1.28, marginBottom: segF * 0.8 * 1.28, fontSize: segF, fontWeight: 600 },
        ...[['15 min', false], ['1 hour', true], ['Until tomorrow', false]].map(([l, on]) =>
          div({ flex: 1, justifyContent: 'center', paddingTop: segF * 0.55, paddingBottom: segF * 0.55, borderRadius: 99, color: on ? t.ink : t.ink2,
            background: on ? t.screen : 'transparent', boxShadow: on ? '0px 2px 8px rgba(0,0,0,0.1)' : 'none' }, l))),
      div({ width: '100%', justifyContent: 'space-between', fontSize: em(0.82), paddingTop: em(0.82 * 0.8), paddingBottom: em(0.82 * 0.8), borderTop: `1px solid ${t.line}`, borderBottom: `1px solid ${t.line}`, marginBottom: 'auto' },
        txt({ color: t.ink2 }, 'Resumes automatically'), txt({ fontWeight: 700 }, 'in 58 min')),
      Pill('Resume now', t.accent, '#fff')),
    StatusBar(t));
}

function qrSvg(size) {
  const n = 21; let s = 7; let cells = '';
  const finder = (x, y) => (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7);
  for (let y = 0; y < n; y++) for (let x = 0; x < n; x++) {
    s = (s * 1103515245 + 12345) & 0x7fffffff;
    if (finder(x, y)) continue;
    if (s % 100 < 46) cells += `<rect x="${x}" y="${y}" width="1" height="1" rx=".2"/>`;
  }
  const F = (x, y) => `<rect x="${x}" y="${y}" width="7" height="7" rx="1.6"/><rect x="${x + 1}" y="${y + 1}" width="5" height="5" rx="1.1" fill="#fff"/><rect x="${x + 2}" y="${y + 2}" width="3" height="3" rx=".7"/>`;
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="-1 -1 23 23" fill="#0D1015">${cells}${F(0, 0)}${F(n - 7, 0)}${F(0, n - 7)}</svg>`;
}

function InviteScreen(t) {
  const card = W * 0.86 * 0.74, pad = card * 0.07;
  return Screen(t, t.screen,
    div({ flexDirection: 'column', alignItems: 'center', width: W, height: H, paddingTop: W * 0.17 + 40, paddingLeft: W * 0.07, paddingRight: W * 0.07 },
      ListHead(t, 'Invite to Family', 'Invites are valid for 24 hours. Share them only with the person you\u2019re inviting.', true),
      div({ width: card, height: card, padding: pad, marginTop: em(1.2), marginBottom: em(0.6), borderRadius: em(1.3), background: '#fff', boxShadow: t.shadowMd, border: `1px solid ${t.line}` },
        img(qrSvg(card - pad * 2 - 2), card - pad * 2 - 2, card - pad * 2 - 2)),
      Pill('Share setup link', t.accent, '#fff'),
      div({ alignItems: 'center', fontSize: em(0.74), color: t.ink3, marginTop: em(0.74 * 0.8) }, Icon('lock', px(14), t.ink3), txt({ marginLeft: em(0.74 * 0.4) }, 'Expires in 23 h 59 m'))),
    StatusBar(t));
}

const SCREENS = [
  ['01-live-map', MapScreen], ['02-places', PlacesScreen], ['03-sos', SosScreen], ['04-crash-detection', CrashScreen],
  ['05-trips', TripsScreen], ['06-live-mode', LiveScreen], ['07-pause', PauseScreen], ['08-invite', InviteScreen],
];

const font = (w) => ({ name: 'Inter', weight: w, style: 'normal', data: fs.readFileSync(`node_modules/@fontsource/inter/files/inter-latin-${w}-normal.woff`) });
const fonts = [font(400), font(500), font(600), font(700), font(800)];

for (const [theme, t] of Object.entries(THEMES)) {
  for (const [name, fn] of SCREENS) {
    const svg = await satori(fn(t), { width: W, height: H, fonts });
    const png = new Resvg(svg, { fitTo: { mode: 'width', value: W * 3 }, font: { loadSystemFonts: false } }).render().asPng();
    const file = path.join(OUT, theme, `${name}.png`);
    fs.mkdirSync(path.dirname(file), { recursive: true });
    fs.writeFileSync(file, png);
    console.log(file, png.length);
  }
}
