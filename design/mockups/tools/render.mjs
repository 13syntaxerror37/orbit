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
const S = 390 / 318, E = 13.94 * S; // E = 1em of the screen (~17.1pt); same on both platforms
let W = 390, H = 844, SB = 66, PLATFORM = 'ios'; // set per device before rendering
const DEVICES = {
  ios: { W: 390, H: 844, SB: 66, scale: 3 },                 // iPhone 15: 1170 x 2532
  android: { W: 1080 / 2.625, H: 2400 / 2.625, SB: 48, scale: 2.625 }, // Pixel 8: 1080 x 2400
};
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
  gear: '<circle cx="12" cy="12" r="3"/><path d="M12 2.8v2.4M12 18.8v2.4M2.8 12h2.4M18.8 12h2.4M5.5 5.5l1.7 1.7M16.8 16.8l1.7 1.7M5.5 18.5l1.7-1.7M16.8 7.2l1.7-1.7"/><circle cx="12" cy="12" r="6.3"/>',
  plus: '<path d="M12 5v14M5 12h14"/>',
  check: '<path d="m5 12.5 4.5 4.5L19 7.5"/>',
  checkCircle: '<circle cx="12" cy="12" r="9"/><path d="m8 12.3 2.8 2.8L16.2 9.6"/>',
  share: '<path d="M12 15V3.5M7.5 8 12 3.5 16.5 8"/><path d="M5 12.5v6A2.5 2.5 0 0 0 7.5 21h9a2.5 2.5 0 0 0 2.5-2.5v-6"/>',
  call: '<path d="M5 4h3.5l1.8 4.5-2.3 1.4a11 11 0 0 0 6.1 6.1l1.4-2.3L20 15.5V19a2 2 0 0 1-2 2A16 16 0 0 1 3 6a2 2 0 0 1 2-2Z"/>',
  message: '<path d="M4 5.5h16v10H9l-5 4v-14Z"/>',
  chevDown: '<path d="m6 9 6 6 6-6"/>',
  chevRight: '<path d="m9 6 6 6-6 6"/>',
  trash: '<path d="M4.5 7h15M10 7V4.5h4V7M6.5 7l1 13h9l1-13"/>',
  download: '<path d="M12 4v11M7.5 10.5 12 15l4.5-4.5"/><path d="M5 19.5h14"/>',
  crosshair: '<circle cx="12" cy="12" r="6"/><circle cx="12" cy="12" r="2" fill="currentColor"/><path d="M12 2.5v3.5M12 18v3.5M2.5 12H6M18 12h3.5"/>',
  calendar: '<rect x="4" y="5.5" width="16" height="14.5" rx="2.5"/><path d="M4 10h16M8.5 3.5v4M15.5 3.5v4"/>',
  bolt: '<path d="M13 3 5 13.5h6L10 21l8-10.5h-6L13 3Z"/>',
  bell: '<path d="M6 16V11a6 6 0 1 1 12 0v5l1.5 2h-15L6 16Z"/><path d="M10 20.5a2.2 2.2 0 0 0 4 0"/>',
  alert: '<path d="M12 4 2.8 19.5h18.4L12 4Z"/><path d="M12 10v4.5M12 17.2v.3"/>',
  history: '<path d="M3.5 12a8.5 8.5 0 1 0 2.6-6.1"/><path d="M3.5 4.5v4h4"/><path d="M12 8v4.5l3 1.8"/>',
  server: '<rect x="4" y="4" width="16" height="7" rx="2"/><rect x="4" y="13" width="16" height="7" rx="2"/><path d="M8 7.5h.01M8 16.5h.01"/>',
  phone: '<rect x="6.5" y="2.5" width="11" height="19" rx="2.5"/><path d="M11 18.5h2"/>',
  sun: '<circle cx="12" cy="12" r="4"/><path d="M12 2.5v2M12 19.5v2M4.6 4.6 6 6M18 18l1.4 1.4M2.5 12h2M19.5 12h2M4.6 19.4 6 18M18 6l1.4-1.4"/>',
  sparkle: '<path d="M12 3c.6 4.4 2.6 6.4 7 7-4.4.6-6.4 2.6-7 7-.6-4.4-2.6-6.4-7-7 4.4-.6 6.4-2.6 7-7Z"/>',
  route: '<circle cx="6" cy="18" r="2.2"/><circle cx="18" cy="6" r="2.2"/><path d="M8.2 18H15a3 3 0 0 0 0-6H9a3 3 0 0 1 0-6h6.8"/>',
  users: '<circle cx="9" cy="8.5" r="3.2"/><path d="M3 19.5c.6-3.2 3-5 6-5s5.4 1.8 6 5"/><circle cx="17" cy="9.5" r="2.4"/><path d="M16.5 14.6c2.3.2 4 1.7 4.5 4.4"/>',
};
const svgUri = (svg) => 'data:image/svg+xml;base64,' + Buffer.from(svg).toString('base64');
function Icon(name, size, color, sw = 1.8) {
  const svg = `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 24 24" fill="none" stroke="${color}" color="${color}" stroke-width="${sw}" stroke-linecap="round" stroke-linejoin="round">${ICON[name].replace(/currentColor/g, color)}</svg>`;
  return h('img', { src: svgUri(svg), width: size, height: size, style: { width: size, height: size } });
}
const img = (svg, w, hh, style = {}) => h('img', { src: svgUri(svg), width: w, height: hh, style: { width: w, height: hh, ...style } });

// ---------- shared pieces ----------
const div = (style, ...children) => h('div', { style: { display: 'flex', boxSizing: 'border-box', ...style } }, ...children);
const txt = (style, s) => h('div', { style: { display: 'flex', ...style } }, s);

function StatusBar(t, color) {
  const c = color || t.ink;
  if (PLATFORM === 'android') {
    const icons = `<svg xmlns="http://www.w3.org/2000/svg" width="58" height="14" viewBox="0 0 58 14">
      <path d="M1 5.5a10 10 0 0 1 14 0L8 13Z" fill="${c}"/>
      <polygon points="19,13 31,1 31,13" fill="${c}"/>
      <rect x="37" y="3" width="17" height="9" rx="2" fill="${c}"/><rect x="54.5" y="5.5" width="2" height="4" rx="1" fill="${c}"/></svg>`;
    return [
      div({ position: 'absolute', top: 0, left: 0, width: W, height: SB, alignItems: 'center', justifyContent: 'space-between', paddingLeft: 26, paddingRight: 22 },
        txt({ fontWeight: 500, fontSize: 15, color: c }, '9:41'),
        div({ position: 'absolute', left: W / 2 - 12, top: 12, width: 24, height: 24, borderRadius: 99, background: '#000' }),
        img(icons, 58, 14)),
      // gesture navigation handle
      div({ position: 'absolute', left: (W - 108) / 2, bottom: 9, width: 108, height: 4, borderRadius: 2, background: c, opacity: 0.45 }),
    ];
  }
  const icons = `<svg xmlns="http://www.w3.org/2000/svg" width="66" height="13" viewBox="0 0 66 13">
    <polygon points="0,12 18,1 18,12" fill="${c}"/>
    <polygon points="31,12 23,4 26.5,1 35.5,1 39,4" fill="${c}"/>
    <rect x="43" y="0.5" width="23" height="12" rx="3.5" fill="${c}" opacity="0.9"/></svg>`;
  return div({ position: 'absolute', top: 0, left: 0, width: W, height: SB, alignItems: 'center', justifyContent: 'space-between', paddingLeft: W * 0.11, paddingRight: W * 0.09 },
    txt({ fontWeight: 600, fontSize: E, color: c }, '9:41'),
    div({ position: 'absolute', left: (W - W * 0.31) / 2, top: SB * 0.22, width: W * 0.31, height: SB * 0.36 + 8, borderRadius: 999, background: '#000' }),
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
    div({ position: 'absolute', top: SB + 8, left: 0, width: W, justifyContent: 'center' },
      div({ alignItems: 'center', paddingTop: em(0.82 * 0.45), paddingBottom: em(0.82 * 0.45), paddingLeft: em(0.82 * 0.9), paddingRight: em(0.82 * 0.9), borderRadius: 999,
        background: t.glass, border: `1px solid ${t.line}`, boxShadow: t.shadowMd, fontWeight: 600, fontSize: em(0.82), color: t.ink },
        Icon('users', px(14), t.ink), txt({ marginLeft: px(6) }, 'Family · 4'))),
    ...Pin(maya, 62, 24, mapH), ...Pin(leo, 30, 46, mapH), ...Pin(sam, 74, 58, mapH), ...Pin(you, 44, 66, mapH, { pulse: true }),
    Sheet(t, [
      SheetTitle(t, 'Family', '4 sharing'),
      ...[[maya, 'At School', '2 min ago', 82], [leo, 'Near Market St', 'Just now', 54], [sam, 'At Home', '8 min ago', 17]]
        .map(([p, where, when, b], i) => Row(t, i === 0, Avatar(p, px(34)), p.name, `${where} · ${when}`, Batt(t, b))),
    ], sheetH),
    ...[].concat(StatusBar(t)));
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
    div({ position: 'absolute', top: SB + 6, left: W * 0.05, width: W * 0.9, alignItems: 'center', padding: `${em(0.7)}px ${em(0.8)}px`, borderRadius: em(1.1),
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
    ...[].concat(StatusBar(t)));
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
      paddingTop: SB + 40, paddingLeft: W * 0.08, paddingRight: W * 0.08, paddingBottom: W * 0.08, backgroundImage: 'linear-gradient(180deg, #2A0F12, #120709)' },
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
    ...[].concat(StatusBar(t, '#fff')));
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
    ...[].concat(StatusBar(t)));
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
    div({ flexDirection: 'column', width: W, height: H, paddingTop: SB + 40, paddingLeft: W * 0.06, paddingRight: W * 0.06 },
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
    ...[].concat(StatusBar(t)));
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
    div({ position: 'absolute', top: SB + 8, left: 0, width: W, justifyContent: 'center' },
      div({ alignItems: 'center', padding: `${em(0.8 * 0.45)}px ${em(0.8 * 0.95)}px`, borderRadius: 99, background: SOS, color: '#fff', fontSize: em(0.8), fontWeight: 700, boxShadow: '0px 8px 20px rgba(229,72,77,0.4)' },
        div({ width: em(0.8 * 0.55), height: em(0.8 * 0.55), borderRadius: 99, background: '#fff', marginRight: em(0.8 * 0.5) }), 'Live · 4:32 left')),
    ...Pin(leo, 66.5, 30, mapH, { pulse: true }),
    Sheet(t, [
      Row(t, true, Avatar(leo, px(34)), 'Leo is sharing live', 'Updates every few seconds for 5 minutes. Leo was told.'),
      div({ alignItems: 'flex-end', height: em(2.2), marginTop: em(0.6) },
        ...bars.map((b, i) => div({ flexGrow: 1, height: `${b * 100}%`, borderRadius: 2, background: INDIGO, opacity: 0.75, marginLeft: i ? 3 : 0 }))),
    ], sheetH),
    ...[].concat(StatusBar(t)));
}

function PauseScreen(t) {
  const segF = em(0.78);
  return Screen(t, t.screen,
    div({ flexDirection: 'column', alignItems: 'center', textAlign: 'center', width: W, height: H, paddingTop: SB + 60, paddingLeft: W * 0.08, paddingRight: W * 0.08, paddingBottom: W * 0.09 },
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
    ...[].concat(StatusBar(t)));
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
    div({ flexDirection: 'column', alignItems: 'center', width: W, height: H, paddingTop: SB + 40, paddingLeft: W * 0.07, paddingRight: W * 0.07 },
      ListHead(t, 'Invite to Family', 'Invites are valid for 24 hours. Share them only with the person you\u2019re inviting.', true),
      div({ width: card, height: card, padding: pad, marginTop: em(1.2), marginBottom: em(0.6), borderRadius: em(1.3), background: '#fff', boxShadow: t.shadowMd, border: `1px solid ${t.line}` },
        img(qrSvg(card - pad * 2 - 2), card - pad * 2 - 2, card - pad * 2 - 2)),
      Pill('Share setup link', t.accent, '#fff'),
      div({ alignItems: 'center', fontSize: em(0.74), color: t.ink3, marginTop: em(0.74 * 0.8) }, Icon('lock', px(14), t.ink3), txt({ marginLeft: em(0.74 * 0.4) }, 'Expires in 23 h 59 m'))),
    ...[].concat(StatusBar(t)));
}

// ---------- more pieces for the new screens (same tokens and measures as the site) ----------
const FULL = (t, bg, ...children) => div({ position: 'relative', width: W, height: H, background: bg || t.screen, overflow: 'hidden', fontFamily: 'Inter', color: t.ink }, ...children);
const sbar = (t, c) => [].concat(StatusBar(t, c));

function RoundBtn(t, icon, size, { bg, color, disabled } = {}) {
  return div({ width: size, height: size, borderRadius: 999, background: bg || t.screen2, alignItems: 'center', justifyContent: 'center', flexShrink: 0, opacity: disabled ? 0.4 : 1 },
    Icon(icon, size * 0.46, color || t.ink));
}

function Toggle(t, on) {
  return div({ width: 51, height: 31, borderRadius: 99, background: on ? t.accent : t.line2, padding: 2, justifyContent: on ? 'flex-end' : 'flex-start', flexShrink: 0 },
    div({ width: 27, height: 27, borderRadius: 99, background: '#fff', boxShadow: '0px 2px 6px rgba(0,0,0,0.2)' }));
}

function SectionHead(t, s) {
  return txt({ fontSize: 12.5, fontWeight: 600, letterSpacing: 0.06 * 12.5, color: t.ink3, marginTop: em(1.2), marginBottom: em(0.5), marginLeft: 4 }, s.toUpperCase());
}

// Grouped list: screen-2 container, rows split by hairlines.
function Group(t, rows) {
  return div({ flexDirection: 'column', width: '100%', borderRadius: em(1.05), background: t.screen2, paddingLeft: em(0.9), paddingRight: em(0.9) },
    ...rows.map((r, i) => div({ alignItems: 'center', minHeight: em(3.1), paddingTop: em(0.6), paddingBottom: em(0.6), borderTop: i ? `1px solid ${t.line}` : 'none' }, ...r)));
}

function IconTile(t, icon, { bg, color, size } = {}) {
  const sz = size || em(2.1);
  return div({ width: sz, height: sz, borderRadius: sz * 0.3, background: bg || t.accentSoft, alignItems: 'center', justifyContent: 'center', flexShrink: 0, marginRight: em(0.75) }, Icon(icon, sz * 0.55, color || t.accentInk));
}

function RowText(t, title, sub, { color } = {}) {
  return div({ flexDirection: 'column', flexGrow: 1, flexShrink: 1, minWidth: 0 },
    txt({ fontWeight: 600, fontSize: em(0.94), color: color || t.ink }, title),
    sub ? txt({ fontSize: em(0.78), color: t.ink3, marginTop: 2, lineHeight: 1.35 }, sub) : null);
}

function Field(t, label, value, { placeholder } = {}) {
  return div({ flexDirection: 'column', width: '100%', borderRadius: em(1), background: t.screen2, paddingTop: em(0.55), paddingBottom: em(0.6), paddingLeft: em(0.95), paddingRight: em(0.95), border: `1px solid ${t.line}` },
    txt({ fontSize: em(0.7), fontWeight: 600, color: t.ink3 }, label),
    txt({ fontSize: em(0.98), color: placeholder ? t.ink3 : t.ink, marginTop: 2 }, value));
}

function Seg(t, opts, on, bg, sel) {
  const f = em(0.78);
  return div({ width: '100%', padding: f * 0.25, borderRadius: 99, background: bg || t.screen2, fontSize: f, fontWeight: 600 },
    ...opts.map((l, i) => div({ flex: 1, justifyContent: 'center', paddingTop: f * 0.6, paddingBottom: f * 0.6, borderRadius: 99, color: i === on ? t.ink : t.ink2,
      background: i === on ? (sel || t.screen) : 'transparent', boxShadow: i === on ? '0px 2px 8px rgba(0,0,0,0.1)' : 'none' }, l)));
}

function Notice(t, text, { bg, color, sub, action } = {}) {
  return div({ width: W * 0.9, alignItems: 'center', padding: `${em(0.75)}px ${em(0.9)}px`, borderRadius: em(1.1), background: bg || 'rgba(22,25,30,0.92)', boxShadow: t.shadowMd },
    div({ flexDirection: 'column', flexGrow: 1, flexShrink: 1 },
      txt({ fontWeight: 600, fontSize: em(0.86), color: color || '#fff' }, text),
      sub ? txt({ fontSize: em(0.74), color: 'rgba(255,255,255,0.85)', marginTop: 2 }, sub) : null),
    action ? txt({ fontWeight: 700, fontSize: em(0.8), color: '#fff', marginLeft: em(0.6), whiteSpace: 'nowrap' }, action) : null);
}

function Batt2(t, v) { // compact battery next to a name
  const f = em(0.7);
  return div({ alignItems: 'center', marginLeft: em(0.45) },
    div({ width: f * 1.9, height: f * 0.95, borderRadius: f * 0.25, border: `1.5px solid ${t.ink3}`, padding: 1.3, marginRight: f * 0.3 },
      div({ width: `${v}%`, height: '100%', borderRadius: 1.2, background: v <= 20 ? SOS : t.accent })),
    txt({ fontSize: f, fontWeight: 600, color: v <= 20 ? SOS : t.ink2 }, `${v}%`));
}

// Top bar over the map: circle switcher, settings, the always-on sharing pill.
function TopBar(t, { paused, circle = 'Family' } = {}) {
  return div({ position: 'absolute', top: SB + 6, left: W * 0.045, width: W * 0.91, alignItems: 'center' },
    div({ alignItems: 'center', paddingTop: em(0.5), paddingBottom: em(0.5), paddingLeft: em(0.9), paddingRight: em(0.7), borderRadius: 99, background: t.glass, border: `1px solid ${t.line}`, boxShadow: t.shadowMd, fontWeight: 600, fontSize: em(0.86) },
      Icon('users', px(14), t.ink), txt({ marginLeft: 6, marginRight: 4 }, circle), Icon('chevDown', 14, t.ink3, 2.2)),
    div({ flexGrow: 1 }),
    div({ width: em(2.35), height: em(2.35), borderRadius: 99, background: t.glass, border: `1px solid ${t.line}`, boxShadow: t.shadowMd, alignItems: 'center', justifyContent: 'center', marginRight: 8 }, Icon('gear', 19, t.ink)),
    div({ alignItems: 'center', paddingTop: em(0.5), paddingBottom: em(0.5), paddingLeft: em(0.75), paddingRight: em(0.85), borderRadius: 99, background: paused ? '#8A8F98' : t.accent, boxShadow: t.shadowMd, color: '#fff', fontWeight: 600, fontSize: em(0.8) },
      div({ width: 7, height: 7, borderRadius: 99, background: '#fff', opacity: paused ? 0.6 : 1, marginRight: 7 }), paused ? 'Paused · Resume' : 'Sharing · Pause'));
}

function QuickActions(t, { disabled, sosActive } = {}) {
  const sz = em(3.1);
  const act = (icon, label, dis) => div({ flexDirection: 'column', alignItems: 'center', width: W * 0.2 },
    RoundBtn(t, icon, sz, { disabled: dis }), txt({ fontSize: em(0.72), fontWeight: 600, color: t.ink2, marginTop: 6, opacity: dis ? 0.4 : 1 }, label));
  return div({ justifyContent: 'space-between', marginBottom: em(0.9) },
    act('checkCircle', 'Check in', disabled), act('pin', 'Places', disabled), act('plus', 'Invite'),
    div({ flexDirection: 'column', alignItems: 'center', width: W * 0.2 },
      div({ width: sz, height: sz, borderRadius: 999, alignItems: 'center', justifyContent: 'center', color: '#fff', fontWeight: 800, fontSize: em(0.76),
        backgroundImage: sosActive ? 'linear-gradient(180deg, #2A2E34, #15181C)' : `radial-gradient(circle at 35% 30%, #FF7A7E, ${SOS} 55%, #B4262B)`, boxShadow: '0px 8px 18px rgba(229,72,77,0.35)' }, sosActive ? 'STOP' : 'SOS'),
      txt({ fontSize: em(0.72), fontWeight: 600, color: t.ink2, marginTop: 6 }, 'Hold')));
}

function MemberRow(t, first, p, sub, batt, { me, subColor } = {}) {
  const b = em(2);
  return div({ alignItems: 'center', paddingTop: em(0.5), paddingBottom: em(0.5), borderTop: first ? 'none' : `1px solid ${t.line}` },
    Avatar(p, px(34)),
    div({ flexDirection: 'column', flexGrow: 1, flexShrink: 1, minWidth: 0, marginLeft: em(0.75) },
      div({ alignItems: 'center' }, txt({ fontWeight: 700, fontSize: em(0.98), letterSpacing: -0.01 * em(0.98) }, me ? 'You' : p.name), batt != null ? Batt2(t, batt) : null),
      txt({ fontSize: em(0.78), color: subColor || t.ink3, marginTop: 2, whiteSpace: 'nowrap' }, sub)),
    RoundBtn(t, 'calendar', b),
    me ? null : div({ marginLeft: 7 }, RoundBtn(t, 'bolt', b)),
    me ? null : div({ marginLeft: 7 }, RoundBtn(t, 'bell', b)));
}

function HomeMap(t, mapH, pins, variant = 'a') {
  return [img(mapSvg(t, variant), W, H, { position: 'absolute', left: 0, top: 0 }), ...pins];
}

function Recenter(t, bottom) {
  return div({ position: 'absolute', right: W * 0.045, bottom, width: em(2.8), height: em(2.8), borderRadius: 99, background: t.screen, boxShadow: t.shadowMd, alignItems: 'center', justifyContent: 'center' }, Icon('crosshair', 22, t.accent));
}

// ---------- new screens ----------
function WelcomeScreen(t) {
  return FULL(t, t.screen,
    div({ flexDirection: 'column', width: W, height: H, paddingTop: SB + 34, paddingLeft: W * 0.075, paddingRight: W * 0.075, paddingBottom: 44 },
      div({ width: em(3.8), height: em(3.8), borderRadius: em(1.25), alignItems: 'center', justifyContent: 'center', backgroundImage: 'linear-gradient(140deg, #4FD1BC, #0F9D8A)', boxShadow: '0px 14px 28px rgba(15,157,138,0.35)' }, Icon('pin', 34, '#fff', 2)),
      txt({ fontSize: em(1.9), fontWeight: 700, letterSpacing: -0.03 * em(1.9), marginTop: em(1.3) }, 'Welcome to Orbit'),
      txt({ fontSize: em(0.88), color: t.ink2, lineHeight: 1.5, marginTop: em(0.5) }, 'Share your location privately with the people you choose. End-to-end encrypted and routed through Tor. You\u2019ll always see when you\u2019re sharing, and you can pause any time.'),
      div({ height: em(1.4) }),
      Field(t, 'Your name', 'Alex'),
      div({ height: em(0.7) }),
      div({ alignItems: 'center', width: '100%', borderRadius: em(1), background: t.accentSoft, padding: `${em(0.7)}px ${em(0.95)}px` },
        Icon('checkCircle', 22, t.accentInk, 2),
        div({ flexDirection: 'column', flexGrow: 1, marginLeft: em(0.65) },
          txt({ fontWeight: 600, fontSize: em(0.9) }, 'Relay set from your link'),
          txt({ fontSize: em(0.76), color: t.ink3, marginTop: 2 }, 'orbitrel4x…7kq2fq.onion')),
        txt({ fontWeight: 600, fontSize: em(0.82), color: t.accentInk }, 'Change')),
      txt({ fontSize: em(0.76), color: t.ink3, lineHeight: 1.45, marginTop: em(0.8) }, 'Everyone in a circle uses the same relay. It only stores encrypted data it can\u2019t read.'),
      div({ flexGrow: 1 }),
      Pill('Continue', t.accent, '#fff')),
    ...sbar(t));
}

function HomeScreen(t) {
  const { maya, leo, sam, you } = PEOPLE;
  const sheetH = H * 0.5, mapH = H - sheetH + em(1.4);
  return FULL(t, t.land,
    ...HomeMap(t, mapH, [...Pin(maya, 64, 34, mapH), ...Pin(leo, 28, 52, mapH), ...Pin(sam, 76, 64, mapH), ...Pin(you, 46, 74, mapH, { pulse: true })]),
    TopBar(t),
    Recenter(t, sheetH + 10 - em(1.4)),
    Sheet(t, [
      QuickActions(t),
      SheetTitle(t, 'Family', '4 sharing'),
      MemberRow(t, true, maya, 'At School · 2 min ago', 82),
      MemberRow(t, false, leo, 'Near Market St · Just now', 54),
      MemberRow(t, false, sam, 'At Home · 8 min ago', 17),
      MemberRow(t, false, you, 'Sharing · Updated just now', 91, { me: true }),
    ], sheetH),
    ...sbar(t));
}

function CirclesScreen(t) {
  const { maya, leo, sam, you } = PEOPLE;
  const circleRow = (name, sub, on) => [IconTile(t, 'users', on ? {} : { bg: t.screen, color: t.ink2 }), RowText(t, name, sub), on ? Icon('check', 20, t.accent, 2.2) : null];
  const mem = (p, sub, me) => [Avatar(p, px(30)), div({ width: em(0.7) }), RowText(t, me ? 'You' : p.name, sub), me ? null : txt({ fontSize: em(0.76), fontWeight: 600, color: SOS }, 'Remove')];
  return FULL(t, t.screen,
    div({ flexDirection: 'column', width: W, height: H, paddingTop: SB + 30, paddingLeft: W * 0.06, paddingRight: W * 0.06, paddingBottom: 40 },
      ListHead(t, 'Circles', 'Each circle has its own key. Removing someone rotates it, so they can\u2019t read anything new.'),
      div({ height: em(0.9) }),
      Group(t, [circleRow('Family', '4 people · sharing', true), circleRow('Friends', '3 people · sharing', false)]),
      div({ height: em(0.8) }),
      Field(t, 'New circle', 'Name, or paste an invite', { placeholder: true }),
      Pill('Create circle', t.accent, '#fff'),
      SectionHead(t, 'In Family'),
      Group(t, [mem(maya, 'Joined Oct 2'), mem(leo, 'Joined Oct 2'), mem(sam, 'Joined Nov 14'), mem(you, 'Created this circle', true)]),
      div({ flexGrow: 1 }),
      div({ justifyContent: 'center', width: '100%' }, txt({ fontSize: em(0.9), fontWeight: 600, color: SOS }, 'Leave Family'))),
    ...sbar(t));
}

function AddPlaceScreen(t) {
  const { you } = PEOPLE;
  const sheetH = H * 0.5, mapH = H - sheetH + em(1.4);
  const fx = 0.5 * W, fy = 0.52 * mapH, fd = em(8.4);
  return FULL(t, t.land,
    img(mapSvg(t, 'b'), W, H, { position: 'absolute', left: 0, top: 0 }),
    div({ position: 'absolute', left: fx - fd / 2, top: fy - fd / 2, width: fd, height: fd, borderRadius: 999, background: `rgba(${t.accentRGB},0.16)`, border: `2px solid rgba(${t.accentRGB},0.6)` }),
    ...Pin(you, 50, 52, mapH, { pulse: true }),
    div({ position: 'absolute', top: SB + 8, left: 0, width: W, justifyContent: 'center' },
      div({ alignItems: 'center', padding: `${em(0.82 * 0.45)}px ${em(0.82 * 0.9)}px`, borderRadius: 999, background: t.glass, border: `1px solid ${t.line}`, boxShadow: t.shadowMd, fontWeight: 600, fontSize: em(0.82) },
        Icon('crosshair', 15, t.accent), txt({ marginLeft: 6 }, 'Your current location'))),
    Sheet(t, [
      SheetTitle(t, 'Add a place', 'Family'),
      txt({ fontSize: em(0.8), color: t.ink2, lineHeight: 1.45, marginBottom: em(0.9) }, 'Get a notification when someone arrives or leaves. Checked on each phone, never on a server.'),
      Field(t, 'Name', 'Grandma\u2019s'),
      div({ justifyContent: 'space-between', marginTop: em(1), marginBottom: em(0.55) },
        txt({ fontSize: em(0.82), color: t.ink2 }, 'Radius'), txt({ fontSize: em(0.82), fontWeight: 700 }, '150 m')),
      div({ position: 'relative', height: 28, alignItems: 'center' },
        div({ width: '100%', height: 6, borderRadius: 99, background: t.screen2 }),
        div({ position: 'absolute', left: 0, top: 11, width: '11%', height: 6, borderRadius: 99, background: t.accent }),
        div({ position: 'absolute', left: (W - 2 * em(1.1)) * 0.11 - 13, top: 1, width: 26, height: 26, borderRadius: 99, background: '#fff', border: `1px solid ${t.line2}`, boxShadow: '0px 3px 8px rgba(0,0,0,0.2)' })),
      div({ justifyContent: 'space-between', marginTop: 2 }, txt({ fontSize: em(0.68), color: t.ink3 }, '50 m'), txt({ fontSize: em(0.68), color: t.ink3 }, '1 km')),
      div({ flexGrow: 1 }),
      Pill('Add place', t.accent, '#fff'),
    ], sheetH),
    ...sbar(t));
}

function SosActiveScreen(t) {
  const btn = W * 0.84 * 0.58, core = btn * 0.78;
  const ring = `<svg xmlns="http://www.w3.org/2000/svg" width="${btn}" height="${btn}" viewBox="0 0 120 120"><g fill="none" stroke-width="6">
    <circle cx="60" cy="60" r="54" stroke="rgba(255,255,255,0.9)"/><circle cx="60" cy="60" r="60" stroke="rgba(229,72,77,0.35)" stroke-width="1"/></g></svg>`;
  return div({ position: 'relative', width: W, height: H, overflow: 'hidden', fontFamily: 'Inter', color: '#fff', flexDirection: 'column', alignItems: 'center',
      paddingTop: SB + 40, paddingLeft: W * 0.08, paddingRight: W * 0.08, paddingBottom: 48, backgroundImage: 'linear-gradient(180deg, #3A1013, #120709)' },
    div({ position: 'absolute', left: (W - W * 1.5) / 2, top: H * 0.12, width: W * 1.5, height: W * 1.5, backgroundImage: 'radial-gradient(circle, rgba(229,72,77,0.7), rgba(229,72,77,0) 60%)' }),
    div({ alignItems: 'center', padding: `${em(0.35)}px ${em(0.8)}px`, borderRadius: 99, background: SOS, fontSize: em(0.76), fontWeight: 700 },
      div({ width: 7, height: 7, borderRadius: 99, background: '#fff', marginRight: 7 }), 'SOS ACTIVE · 1:42'),
    txt({ fontWeight: 700, fontSize: em(1.35), letterSpacing: -0.02 * em(1.35), marginTop: em(0.8) }, 'Help is on the way to you'),
    txt({ marginTop: em(0.35), fontSize: em(0.8), opacity: 0.72, lineHeight: 1.45, textAlign: 'center' }, 'Your circles see your live, high-accuracy location until you stop. This works even while sharing is paused.'),
    div({ position: 'relative', width: btn, height: btn, marginTop: em(1.6), marginBottom: em(1.6), alignItems: 'center', justifyContent: 'center' },
      img(ring, btn, btn, { position: 'absolute', left: 0, top: 0 }),
      div({ width: core, height: core, borderRadius: 999, flexDirection: 'column', alignItems: 'center', justifyContent: 'center', backgroundImage: 'radial-gradient(circle at 35% 30%, #3A3F46, #15181C 70%)', boxShadow: '0px 20px 40px rgba(0,0,0,0.5)' },
        txt({ fontSize: em(1.7), fontWeight: 800, letterSpacing: 0.04 * em(1.7), lineHeight: 1 }, 'STOP'),
        txt({ fontSize: em(0.76), opacity: 0.75, marginTop: em(0.25) }, 'Hold to cancel'))),
    div({ flexDirection: 'column', width: '100%' },
      ...[['Family', '4 people'], ['Friends', '3 people']].map(([c, n]) =>
        div({ alignItems: 'center', padding: `${em(0.55)}px ${em(0.75)}px`, borderRadius: em(0.75), background: 'rgba(255,255,255,0.08)', fontSize: em(0.86), marginBottom: em(0.45) },
          Icon('users', 18, '#fff'), txt({ marginLeft: em(0.6), fontWeight: 600 }, c), txt({ marginLeft: 6, opacity: 0.55 }, `· ${n}`), txt({ marginLeft: 'auto', fontSize: em(0.72), opacity: 0.6 }, 'seeing you live')))),
    txt({ marginTop: 'auto', fontSize: em(0.72), opacity: 0.6 }, 'Location updates every few seconds over Tor'),
    ...sbar(t, '#fff'));
}

function FriendCrashScreen(t) {
  const { maya, leo, sam } = PEOPLE;
  const sheetH = H * 0.62, mapH = H - sheetH + em(1.4);
  const hb = (label, icon, strong) => div({ flex: 1, height: em(2.5), borderRadius: 99, alignItems: 'center', justifyContent: 'center', background: strong ? SOS : t.screen, color: strong ? '#fff' : t.ink, fontWeight: 600, fontSize: em(0.82), border: strong ? 'none' : `1px solid ${t.line}` },
    Icon(icon, 15, strong ? '#fff' : t.ink), txt({ marginLeft: 6 }, label));
  return FULL(t, t.land,
    ...HomeMap(t, mapH, [...Pin(maya, 30, 38, mapH), ...Pin({ ...sam, color: SOS }, 66, 56, mapH, { pulse: true })]),
    TopBar(t),
    Sheet(t, [
      SheetTitle(t, 'Family', '4 sharing'),
      div({ flexDirection: 'column', borderRadius: em(1.1), background: 'rgba(229,72,77,0.10)', border: '1px solid rgba(229,72,77,0.25)', padding: em(0.85), marginBottom: em(0.5) },
        div({ alignItems: 'center' }, Avatar({ ...sam, color: SOS }, px(34)),
          div({ flexDirection: 'column', marginLeft: em(0.75), flexGrow: 1 },
            txt({ fontWeight: 700, fontSize: em(0.98) }, 'Sam'),
            txt({ fontSize: em(0.78), color: SOS, fontWeight: 600, marginTop: 2 }, 'Not responding after a possible crash'))),
        txt({ fontSize: em(1.45), fontWeight: 700, color: SOS, marginTop: em(0.6), letterSpacing: -0.02 * em(1.45) }, 'Unresponsive for 2:14'),
        txt({ fontSize: em(0.76), color: t.ink2, marginTop: 2 }, 'Near 1458 Market St · live location on the map'),
        div({ marginTop: em(0.7) }, hb('Call Sam', 'call'), div({ width: 8 }), hb('Text Sam', 'message')),
        div({ marginTop: 8 }, hb('Call 911', 'call', true), div({ width: 8 }), hb('Text 911', 'message', true))),
      MemberRow(t, true, maya, 'At School · 2 min ago', 82),
      MemberRow(t, false, leo, 'Near Market St · Just now', 54),
    ], sheetH),
    ...sbar(t));
}

function EmergencyHelpScreen(t) {
  return FULL(t, t.land,
    ...HomeMap(t, H * 0.6, [...Pin({ ...PEOPLE.sam, color: SOS }, 66, 40, H * 0.6, { pulse: true })]),
    div({ position: 'absolute', left: 0, top: 0, width: W, height: H, background: 'rgba(8,9,11,0.45)' }),
    div({ position: 'absolute', left: W * 0.06, top: H * 0.2, width: W * 0.88, flexDirection: 'column', borderRadius: em(1.5), background: t.screen, padding: em(1.25), boxShadow: '0px 20px 40px rgba(0,0,0,0.3)' },
      IconTile(t, 'call', { bg: 'rgba(229,72,77,0.14)', color: SOS, size: em(2.6) }),
      txt({ fontSize: em(1.25), fontWeight: 700, letterSpacing: -0.02 * em(1.25), marginTop: em(0.8) }, 'Calling 911 for Sam'),
      txt({ fontSize: em(0.8), fontWeight: 600, color: t.ink3, marginTop: em(0.9) }, 'TELL THE DISPATCHER'),
      div({ flexDirection: 'column', borderRadius: em(1), background: t.screen2, padding: em(0.9), marginTop: em(0.45) },
        txt({ fontSize: em(1.2), fontWeight: 700, letterSpacing: -0.01 * em(1.2) }, '1458 Market St, San Francisco'),
        txt({ fontSize: em(0.82), color: t.ink2, marginTop: 4 }, 'GPS: 37.77493, -122.41942'),
        txt({ fontSize: em(0.82), color: t.ink2, marginTop: em(0.55), lineHeight: 1.4 }, 'Possible car crash. Sam hasn\u2019t responded.')),
      txt({ fontSize: em(0.74), color: t.ink3, lineHeight: 1.45, marginTop: em(0.7) }, 'The full message with a map link is copied. Paste it into a text if they ask.'),
      Pill('Call 911 now', SOS, '#fff'),
      div({ justifyContent: 'center', marginTop: em(0.8) }, txt({ fontWeight: 600, fontSize: em(0.9), color: t.ink2 }, 'Close'))),
    ...sbar(t, '#fff'));
}

function CrashHelpScreen(t) {
  return div({ position: 'relative', width: W, height: H, overflow: 'hidden', fontFamily: 'Inter', color: '#fff', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', textAlign: 'center',
      paddingLeft: W * 0.09, paddingRight: W * 0.09, backgroundImage: 'linear-gradient(180deg, #2A0F12, #120709)' },
    div({ position: 'absolute', left: (W - W * 1.4) / 2, top: H * 0.06, width: W * 1.4, height: W * 1.4, backgroundImage: 'radial-gradient(circle, rgba(229,72,77,0.45), rgba(229,72,77,0) 60%)' }),
    div({ width: em(4.2), height: em(4.2), borderRadius: 999, alignItems: 'center', justifyContent: 'center', backgroundImage: `radial-gradient(circle at 35% 30%, #FF7A7E, ${SOS} 55%, #B4262B)`, boxShadow: '0px 16px 34px rgba(229,72,77,0.5)' }, Icon('users', 34, '#fff')),
    txt({ fontSize: em(1.55), fontWeight: 700, letterSpacing: -0.03 * em(1.55), marginTop: em(1.2), textAlign: 'center' }, 'Your circle was asked to help'),
    txt({ fontSize: em(0.84), opacity: 0.75, marginTop: em(0.5), lineHeight: 1.45, textAlign: 'center' }, 'They can see your live location, how long you\u2019ve been unresponsive, and can call you or emergency services.'),
    div({ height: em(2) }),
    div({ width: '100%', height: em(3.3), borderRadius: 99, background: '#fff', color: SOS, fontWeight: 700, fontSize: em(1.05), alignItems: 'center', justifyContent: 'center' }, Icon('call', 20, SOS, 2), txt({ marginLeft: 8 }, 'Call 911')),
    div({ width: '100%', height: em(3.1), borderRadius: 99, background: 'rgba(255,255,255,0.12)', color: '#fff', fontWeight: 600, fontSize: em(0.95), alignItems: 'center', justifyContent: 'center', marginTop: em(0.6) }, 'I\u2019m OK now'),
    ...sbar(t, '#fff'));
}

function ThemeTile(t, label, mode, on) {
  const tw = (W * 0.88 - 20) / 3, ph = tw * 1.25;
  const L = THEMES.light, D = THEMES.dark;
  const mini = (th, w) => div({ flexDirection: 'column', width: w, height: ph, background: th.land, overflow: 'hidden' },
    div({ flexGrow: 1 }),
    div({ flexDirection: 'column', height: ph * 0.46, background: th.screen, borderTopLeftRadius: 8, borderTopRightRadius: 8, padding: 6 },
      div({ width: 14, height: 2.5, borderRadius: 2, background: th.line2, alignSelf: 'center', marginBottom: 5 }),
      ...[0, 1].map(() => div({ alignItems: 'center', marginBottom: 4 }, div({ width: 9, height: 9, borderRadius: 99, background: th.accent, marginRight: 4 }), div({ width: w * 0.4, height: 3, borderRadius: 2, background: th.ink3 })))));
  const prev = mode === 'system' ? [mini(L, (tw - 4) / 2), mini(D, (tw - 4) / 2)] : [mini(mode === 'light' ? L : D, tw - 4)];
  return div({ flexDirection: 'column', alignItems: 'center', width: tw },
    div({ width: tw, height: ph + 4, borderRadius: em(0.9), padding: 2, border: on ? `2px solid ${t.accent}` : `1px solid ${t.line2}`, overflow: 'hidden' },
      div({ width: tw - 8, height: ph, borderRadius: em(0.7), overflow: 'hidden' }, ...prev)),
    div({ alignItems: 'center', marginTop: em(0.5) },
      div({ width: 16, height: 16, borderRadius: 99, border: on ? 'none' : `1.5px solid ${t.ink3}`, background: on ? t.accent : 'transparent', alignItems: 'center', justifyContent: 'center', marginRight: 6 }, on ? Icon('check', 12, '#fff', 3) : null),
      txt({ fontSize: em(0.82), fontWeight: 600, color: on ? t.ink : t.ink2 }, label)));
}

function SettingsScreen(t, themeName) {
  const chev = Icon('chevRight', 18, t.ink3, 2);
  return FULL(t, t.screen,
    div({ flexDirection: 'column', width: W, height: H, paddingTop: SB + 30, paddingLeft: W * 0.06, paddingRight: W * 0.06 },
      ListHead(t, 'Settings', 'Everything here stays on this phone unless it says otherwise.'),
      SectionHead(t, 'Appearance'),
      div({ justifyContent: 'space-between', width: '100%' },
        ThemeTile(t, 'System', 'system', false), ThemeTile(t, 'Light', 'light', themeName === 'light'), ThemeTile(t, 'Dark', 'dark', themeName === 'dark')),
      SectionHead(t, 'Safety'),
      Group(t, [
        [IconTile(t, 'car', { bg: 'rgba(245,158,11,0.16)', color: AMBER }), RowText(t, 'Crash detection', 'Asks if you\u2019re OK after a hard impact in a car'), div({ width: 8 }), Toggle(t, true)],
        [IconTile(t, 'call'), RowText(t, 'Your phone number', '+1 415 555 0134 · shared with your circles'), chev],
        [IconTile(t, 'bell'), RowText(t, 'Test crash alert', 'Runs the real alert, marked as a test'), chev],
      ]),
      SectionHead(t, 'Sharing'),
      Group(t, [
        [IconTile(t, 'pause', { bg: t.screen, color: t.ink2 }), RowText(t, 'Pause sharing', 'For 15 min, 1 hour or until tomorrow'), chev],
        [IconTile(t, 'pin'), RowText(t, 'Places', '3 places in Family'), chev],
      ])),
    ...sbar(t));
}

function PrivacySettingsScreen(t) {
  const chev = Icon('chevRight', 18, t.ink3, 2);
  return FULL(t, t.screen,
    div({ flexDirection: 'column', width: W, height: H, paddingTop: SB + 30, paddingLeft: W * 0.06, paddingRight: W * 0.06 },
      ListHead(t, 'Privacy & data', 'Your own history stays on your phone. The relay only holds padded, encrypted messages for 7 days.'),
      SectionHead(t, 'Location history'),
      div({ flexDirection: 'column', width: '100%', borderRadius: em(1.05), background: t.screen2, padding: em(0.9) },
        txt({ fontWeight: 600, fontSize: em(0.94) }, 'Keep my history for'),
        div({ marginTop: em(0.6), width: '100%' }, Seg(t, ['1 day', '7 days', '30 days'], 1, t.screen, t.screen2 === '#F3F5F7' ? '#E6EAEE' : '#2A3037')),
        div({ alignItems: 'center', marginTop: em(0.9), paddingTop: em(0.75), borderTop: `1px solid ${t.line}` },
          Icon('trash', 19, SOS), txt({ marginLeft: 10, fontWeight: 600, fontSize: em(0.94), color: SOS }, 'Delete my history'))),
      SectionHead(t, 'Relay'),
      Group(t, [
        [IconTile(t, 'server'), RowText(t, 'Relay server', 'orbitrel4x…7kq2fq.onion'), txt({ fontWeight: 600, fontSize: em(0.82), color: t.accentInk }, 'Change')],
        [IconTile(t, 'share'), RowText(t, 'Share setup link', 'Friends only need to enter their name'), chev],
      ]),
      SectionHead(t, 'App'),
      Group(t, [
        [IconTile(t, 'download'), RowText(t, 'Orbit 1.4.0', 'Checks for updates over Tor when you open it'), txt({ fontWeight: 600, fontSize: em(0.82), color: t.accentInk, marginLeft: em(0.6) }, 'Check')],
      ]),
      div({ flexGrow: 1 }),
      div({ justifyContent: 'center', alignItems: 'center', marginBottom: 46 }, Icon('lock', 14, t.ink3), txt({ marginLeft: 6, fontSize: em(0.74), color: t.ink3 }, 'End-to-end encrypted · routed through Tor'))),
    ...sbar(t));
}

function UpdateScreen(t) {
  const { maya, leo, sam, you } = PEOPLE;
  const mapH = H * 0.7;
  return FULL(t, t.land,
    ...HomeMap(t, mapH, [...Pin(maya, 64, 30, mapH), ...Pin(leo, 28, 48, mapH), ...Pin(you, 46, 70, mapH, { pulse: true })]),
    TopBar(t),
    div({ position: 'absolute', left: 0, top: 0, width: W, height: H, background: 'rgba(8,9,11,0.35)' }),
    div({ position: 'absolute', left: W * 0.04, bottom: 30, width: W * 0.92, flexDirection: 'column', borderRadius: em(1.6), background: t.screen, padding: em(1.2), boxShadow: '0px 20px 40px rgba(0,0,0,0.25)' },
      div({ alignItems: 'center' }, IconTile(t, 'download', { size: em(2.6) }),
        div({ flexDirection: 'column' }, txt({ fontSize: em(1.2), fontWeight: 700, letterSpacing: -0.02 * em(1.2) }, 'Update available'), txt({ fontSize: em(0.78), color: t.ink3, marginTop: 2 }, 'Version 1.4.0 · 21 MB'))),
      txt({ fontSize: em(0.84), color: t.ink2, lineHeight: 1.45, marginTop: em(0.8) }, 'Downloaded over Tor and installed only when you tap Update. Your circles and settings stay.'),
      div({ flexDirection: 'column', marginTop: em(0.9) },
        div({ width: '100%', height: 6, borderRadius: 99, background: t.screen2 }, div({ width: '62%', height: 6, borderRadius: 99, background: t.accent })),
        div({ justifyContent: 'space-between', marginTop: 6 }, txt({ fontSize: em(0.72), color: t.ink3 }, 'Downloading over Tor…'), txt({ fontSize: em(0.72), fontWeight: 600, color: t.ink2 }, '62%'))),
      div({ marginTop: em(0.9) },
        div({ flex: 1, height: em(3), borderRadius: 99, background: t.screen2, alignItems: 'center', justifyContent: 'center', fontWeight: 600, fontSize: em(0.92), color: t.ink }, 'Later'),
        div({ width: 10 }),
        div({ flex: 1, height: em(3), borderRadius: 99, background: t.accent, alignItems: 'center', justifyContent: 'center', fontWeight: 600, fontSize: em(0.92), color: '#fff' }, 'Update'))),
    ...sbar(t, '#fff'));
}

function NoticesScreen(t) {
  const { maya, leo, sam, you } = PEOPLE;
  const sheetH = 230, mapH = H - sheetH + em(1.4);
  return FULL(t, t.land,
    ...HomeMap(t, mapH, [...Pin(maya, 64, 50, mapH), ...Pin(leo, 26, 62, mapH), ...Pin({ ...you, color: '#8A8F98' }, 50, 80, mapH)]),
    TopBar(t),
    div({ position: 'absolute', top: SB + 62, left: W * 0.05, flexDirection: 'column' },
      Notice(t, 'Orbit can\u2019t use your location', { bg: SOS, sub: 'Your circles can\u2019t see where you are.', action: 'Fix in Settings' }),
      div({ height: 10 }),
      Notice(t, 'Checked in', { sub: 'Your circle was told you\u2019re here.' })),
    Recenter(t, sheetH + 10 - em(1.4)),
    Sheet(t, [
      SheetTitle(t, 'Family', '4 sharing'),
      MemberRow(t, true, maya, 'At School · 2 min ago', 82),
      MemberRow(t, false, leo, 'Near Market St · Just now', 54),
    ], sheetH),
    ...sbar(t));
}

function EmptyScreen(t) {
  const { you } = PEOPLE;
  const sheetH = H * 0.46, mapH = H - sheetH + em(1.4);
  return FULL(t, t.land,
    ...HomeMap(t, mapH, [...Pin(you, 50, 50, mapH, { pulse: true })]),
    TopBar(t, { circle: 'No circle yet' }),
    Sheet(t, [
      QuickActions(t, { disabled: true }),
      div({ flexDirection: 'column', alignItems: 'center', marginTop: em(0.6) },
        div({ width: em(3.4), height: em(3.4), borderRadius: em(1.05), background: t.accentSoft, alignItems: 'center', justifyContent: 'center' }, Icon('users', 28, t.accentInk)),
        txt({ fontSize: em(1.2), fontWeight: 700, letterSpacing: -0.02 * em(1.2), marginTop: em(0.8) }, 'Start your first circle'),
        txt({ fontSize: em(0.82), color: t.ink2, marginTop: em(0.35), textAlign: 'center' }, 'Create one for family or friends, or join with an invite.')),
      div({ flexGrow: 1 }),
      Pill('Create or join', t.accent, '#fff'),
    ], sheetH),
    ...sbar(t));
}

function TripMapScreen(t) {
  const sheetH = 250, mapH = H - sheetH + em(1.4);
  const route = `<svg xmlns="http://www.w3.org/2000/svg" width="${W}" height="${mapH}" viewBox="0 0 300 460" preserveAspectRatio="xMidYMid slice">
    <path d="M60 420 C 80 350, 120 320, 115 270 S 150 200, 200 180 S 250 140, 240 118" fill="none" stroke="${t.screen}" stroke-width="11" stroke-linecap="round"/>
    <path d="M60 420 C 80 350, 120 320, 115 270 S 150 200, 200 180 S 250 140, 240 118" fill="none" stroke="${t.accent}" stroke-width="6" stroke-linecap="round"/>
    <circle cx="60" cy="420" r="7" fill="#fff" stroke="${t.accent}" stroke-width="4"/></svg>`;
  return FULL(t, t.land,
    img(mapSvg(t, 'a'), W, H, { position: 'absolute', left: 0, top: 0 }),
    img(route, W, mapH, { position: 'absolute', left: 0, top: 0 }),
    ...Pin(PEOPLE.you, 80, 25.7, mapH),
    div({ position: 'absolute', top: SB + 8, left: 0, width: W, justifyContent: 'center' },
      div({ alignItems: 'center', padding: `${em(0.5)}px ${em(0.95)}px`, borderRadius: 99, background: t.screen, boxShadow: t.shadowMd, fontWeight: 600, fontSize: em(0.82) },
        Icon('route', 15, t.accent), txt({ marginLeft: 7 }, '12.4 km trip · tap to close'))),
    Sheet(t, [
      SheetTitle(t, 'Your trip', 'Today'),
      txt({ fontSize: em(0.8), color: t.ink3, marginBottom: em(0.8) }, '8:12 – 8:36 · Home to Office'),
      div({ justifyContent: 'space-between' },
        ...[['12.4 km', 'distance'], ['24 min', 'moving'], ['68 km/h', 'top speed']].map(([b, s]) =>
          div({ flexDirection: 'column', width: (W * 0.88 - em(1)) / 3, padding: `${em(0.7)}px ${em(0.6)}px`, borderRadius: em(0.9), background: t.screen2 },
            txt({ fontWeight: 700, fontSize: em(1.05), letterSpacing: -0.02 * em(1.05) }, b), txt({ fontSize: em(0.7), color: t.ink3, marginTop: 2 }, s)))),
      txt({ fontSize: em(0.74), color: t.ink3, marginTop: em(0.9), lineHeight: 1.4 }, 'Worked out on this phone. Nothing extra is stored on the relay.'),
    ], sheetH),
    ...sbar(t));
}

const SCREENS = [
  ['01-live-map', MapScreen], ['02-places', PlacesScreen], ['03-sos', SosScreen], ['04-crash-detection', CrashScreen],
  ['05-trips', TripsScreen], ['06-live-mode', LiveScreen], ['07-pause', PauseScreen], ['08-invite', InviteScreen],
  ['09-welcome', WelcomeScreen], ['10-home', HomeScreen], ['11-circles', CirclesScreen], ['12-add-place', AddPlaceScreen],
  ['13-sos-active', SosActiveScreen], ['14-friend-crash-alert', FriendCrashScreen], ['15-emergency-help', EmergencyHelpScreen],
  ['16-crash-circle-asked', CrashHelpScreen], ['17-settings', SettingsScreen], ['18-privacy-data', PrivacySettingsScreen],
  ['19-update', UpdateScreen], ['20-notices', NoticesScreen], ['21-empty-state', EmptyScreen], ['22-trip-on-map', TripMapScreen],
];

const font = (w) => ({ name: 'Inter', weight: w, style: 'normal', data: fs.readFileSync(`node_modules/@fontsource/inter/files/inter-latin-${w}-normal.woff`) });
const fonts = [font(400), font(500), font(600), font(700), font(800)];

const ONLY = process.env.ONLY ? new RegExp(process.env.ONLY) : null;
for (const [plat, d] of Object.entries(DEVICES)) {
  W = d.W; H = d.H; SB = d.SB; PLATFORM = plat;
  for (const [theme, t] of Object.entries(THEMES)) {
    for (const [name, fn] of SCREENS) {
      if (ONLY && !ONLY.test(name)) continue;
      const svg = await satori(fn(t, theme), { width: W, height: H, fonts });
      const png = new Resvg(svg, { fitTo: { mode: 'width', value: Math.round(W * d.scale) }, font: { loadSystemFonts: false } }).render().asPng();
      const file = path.join(OUT, plat, theme, `${name}.png`);
      fs.mkdirSync(path.dirname(file), { recursive: true });
      fs.writeFileSync(file, png);
    }
    console.log(plat, theme, 'done');
  }
}
