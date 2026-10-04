// Generates the app's PNG icons at every density, so they are reproducible from this file
// instead of being hand-drawn binaries nobody can edit.
//
// The artwork is deliberately monochrome: an e-paper panel has no colour and makes grey by
// dithering dots, so a coloured icon turns into a muddy patch. These icons are line drawings -
// black outlines, white fills and at most one mid grey - which the panel renders exactly as drawn.
//
// usage: node make-icons.mjs <resDir>
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';

const resDir = process.argv[2];
if (!resDir) {
  console.error('usage: node make-icons.mjs <resDir>');
  process.exit(2);
}

const CRC_TABLE = (() => {
  const table = new Int32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    table[n] = c;
  }
  return table;
})();

function crc32(buffer) {
  let c = 0xffffffff;
  for (let i = 0; i < buffer.length; i++) c = CRC_TABLE[(c ^ buffer[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}

function chunk(type, data) {
  const length = Buffer.alloc(4);
  length.writeUInt32BE(data.length, 0);
  const typeAndData = Buffer.concat([Buffer.from(type, 'ascii'), data]);
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(typeAndData), 0);
  return Buffer.concat([length, typeAndData, crc]);
}

function encodePng(width, height, rgba) {
  const raw = Buffer.alloc(height * (width * 4 + 1));
  for (let y = 0; y < height; y++) {
    raw[y * (width * 4 + 1)] = 0; // filter: none
    rgba.copy(raw, y * (width * 4 + 1) + 1, y * width * 4, (y + 1) * width * 4);
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0);
  ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8; // bit depth
  ihdr[9] = 6; // RGBA
  return Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlib.deflateSync(raw, { level: 9 })),
    chunk('IEND', Buffer.alloc(0)),
  ]);
}

const INK = [0x00, 0x00, 0x00, 0xff];
const PAPER = [0xff, 0xff, 0xff, 0xff];
const GREY = [0x9a, 0x9a, 0x9a, 0xff];
const LIGHT = [0xc8, 0xc8, 0xc8, 0xff];

// One palette for every icon. 'X' is the outline, 'a' the white fill, 'b' a black detail,
// 'c' the mid grey and 'd' the light grey.
const MONO = { X: INK, a: PAPER, b: INK, c: GREY, d: LIGHT };

// Each grid is 16x16; every row must be exactly 16 characters.
const GRIDS = {
  folder: [
    '................',
    '................',
    '..XXX...........',
    '.XaaaX..........',
    '.XaaaaX.........',
    '.XaaaaaXXXXXXX..',
    '.XaaaaaaaaaaaX..',
    '.XaaaaaaaaaaaX..',
    '.XaaaaaaaaaaaX..',
    '.XaaaaaaaaaaaX..',
    '.XaaaaaaaaaaaX..',
    '.XaaaaaaaaaaaX..',
    '.XaaaaaaaaaaaX..',
    '..XXXXXXXXXXX...',
    '................',
    '................',
  ],
  file: [
    '................',
    '.....XXXXX......',
    '....XaaaaXX.....',
    '...XaaaaaaXc....',
    '...XaaaaaaXc....',
    '...XaaaaaaXc....',
    '...XaaaaaaXXX...',
    '...XaaaaaaaaX...',
    '...XaaaaaaaaX...',
    '...XaaaaaaaaX...',
    '...XaaaaaaaaX...',
    '...XaaaaaaaaX...',
    '...XaaaaaaaaX...',
    '...XXXXXXXXXX...',
    '................',
    '................',
  ],
  image: [
    '................',
    '...XXXXXXXXXX...',
    '...XaaaaaaaaX...',
    '...XaaaaaaaaX...',
    '...XaaacccaaX...',
    '...XaaacccaaX...',
    '...XaaaaaaaaX...',
    '...XaaaaaaaaX...',
    '...XaaaaaabXX...',
    '...XaaaaabbbX...',
    '...XaaaabbbbX...',
    '...XaaabbbbbX...',
    '...XaabbbbbbX...',
    '...XXXXXXXXXX...',
    '................',
    '................',
  ],
  audio: [
    '................',
    '..........XXX...',
    '.........XaaaX..',
    '.........XaaaX..',
    '.........XaaaX..',
    '.........XaaaX..',
    '.........XaaaX..',
    '....XXX..XaaaX..',
    '...XbbbX.XaaaX..',
    '..XbbbbbXXaaaX..',
    '..XbbbbbXXaaaX..',
    '...XbbbX.XaaaX..',
    '....XXX...XXX...',
    '................',
    '................',
    '................',
  ],
  video: [
    '................',
    '....XXXXXXXX....',
    '...XaaaaaaaaX...',
    '...XaaaaaaaaX...',
    '...XaabaaaaaX...',
    '...XaabbaaaaX...',
    '...XaabbbaaaX...',
    '...XaabbbbaaX...',
    '...XaabbbaaaX...',
    '...XaabbaaaaX...',
    '...XaabaaaaaX...',
    '...XaaaaaaaaX...',
    '....XXXXXXXX....',
    '................',
    '................',
    '................',
  ],
  archive: [
    '................',
    '....XXXXXXXX....',
    '...XaaaaaaaaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XaaaaaaaaX...',
    '....XXXXXXXX....',
    '................',
    '................',
    '................',
  ],
  text: [
    '................',
    '....XXXXXXXXX...',
    '...XaaaaaaaaaX..',
    '...XacccccccaX..',
    '...XaaaaaaaaaX..',
    '...XacccccccaX..',
    '...XaaaaaaaaaX..',
    '...XacccccccaX..',
    '...XaaaaaaaaaX..',
    '...XacccccccaX..',
    '...XaaaaaaaaaX..',
    '...XacccaaaaaX..',
    '...XaaaaaaaaaX..',
    '....XXXXXXXXX...',
    '................',
    '................',
  ],
  document: [
    '................',
    '...XXXXXXXXXX...',
    '...XaaaaaaaaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XaaaaaaaaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XaaaaaaaaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XaaaaaaaaX...',
    '...XXXXXXXXXX...',
    '................',
    '................',
    '................',
  ],
  apk: [
    '................',
    '......XXXX......',
    '....XXaaaaXX....',
    '...XaaaaaaaaX...',
    '..XaaaaaaaaaaX..',
    '..XaabbbbbbaaX..',
    '..XaabbbbbbaaX..',
    '..XaaaaaaaaaaX..',
    '..XaaaaaaaaaaX..',
    '...XaaaaaaaaX...',
    '....XXaaaaXX....',
    '......XXXX......',
    '................',
    '................',
    '................',
    '................',
  ],

  // Home screen tiles.
  storage: [
    '................',
    '....XXXXXXXX....',
    '...XaaaaaaaaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XaaaaaaaaX...',
    '...XaaaaaaaaX...',
    '...XaaXXXXaaX...',
    '...XaaaaaaaaX...',
    '....XXXXXXXX....',
    '................',
    '................',
  ],
  sdcard: [
    '................',
    '....XXXXXXXX....',
    '...XaaaaaaaaX...',
    '...XacacacaaX...',
    '...XacacacaaX...',
    '...XacacacaaX...',
    '...XaaaaaaaaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XabbbbbbaX...',
    '...XaaaaaaaaX...',
    '....XXXXXXXX....',
    '................',
  ],
  server: [
    '................',
    '................',
    '...XXXXXXXXXX...',
    '...XaaaaaaaaX...',
    '...XaXXXXXXaX...',
    '...XaaaaaaaaX...',
    '...XXXXXXXXXX...',
    '...XaaaaaaaaX...',
    '...XaXXXXXXaX...',
    '...XaaaaaaaaX...',
    '...XXXXXXXXXX...',
    '...XaaaaaaaaX...',
    '...XaXXXXXXaX...',
    '...XaaaaaaaaX...',
    '...XXXXXXXXXX...',
    '................',
  ],
  // ---- browser furniture: header, breadcrumb, selection bar, transfer page ----------------
  // Every one of these is geometry rather than a character. KitKat's font has no arrow, chevron or
  // tick this app could rely on, and a missing glyph is drawn as a hollow box on the panel.
  back: [
    '................',
    '................',
    '................',
    '.......bb.......',
    '......bbb.......',
    '.....bbbb.......',
    '....bbbbb.......',
    '...bbbbbbbbbbbb.',
    '...bbbbbbbbbbbb.',
    '....bbbbb.......',
    '.....bbbb.......',
    '......bbb.......',
    '.......bb.......',
    '................',
    '................',
    '................',
  ],
  close: [
    '................',
    '................',
    '..bb........bb..',
    '..bbb......bbb..',
    '...bbb....bbb...',
    '....bbb..bbb....',
    '.....bbbbbb.....',
    '......bbbb......',
    '......bbbb......',
    '.....bbbbbb.....',
    '....bbb..bbb....',
    '...bbb....bbb...',
    '..bbb......bbb..',
    '..bb........bb..',
    '................',
    '................',
  ],
  home: [
    '................',
    '.......bb.......',
    '......bbbb......',
    '.....bbbbbb.....',
    '....bbbbbbbb....',
    '...bbbbbbbbbb...',
    '..bbbbbbbbbbbb..',
    '.bbbbbbbbbbbbbb.',
    '..bbbbbbbbbbbb..',
    '..bbbbbbbbbbbb..',
    '..bbbb....bbbb..',
    '..bbbb....bbbb..',
    '..bbbb....bbbb..',
    '..bbbb....bbbb..',
    '..bbbbbbbbbbbb..',
    '................',
  ],
  chevron: [
    '................',
    '................',
    '.....bb.........',
    '......bb........',
    '.......bb.......',
    '........bb......',
    '.........bb.....',
    '..........bb....',
    '..........bb....',
    '.........bb.....',
    '........bb......',
    '.......bb.......',
    '......bb........',
    '.....bb.........',
    '................',
    '................',
  ],
  chevron_down: [
    '................',
    '................',
    '................',
    '................',
    '................',
    '................',
    '....bbbbbbbb....',
    '....bbbbbbbb....',
    '.....bbbbbb.....',
    '......bbbb......',
    '.......bb.......',
    '................',
    '................',
    '................',
    '................',
    '................',
  ],
  view_list: [
    '................',
    '................',
    '..bbbbbbbbbbbb..',
    '..bbbbbbbbbbbb..',
    '................',
    '..bbbbbbbbbbbb..',
    '..bbbbbbbbbbbb..',
    '................',
    '..bbbbbbbbbbbb..',
    '..bbbbbbbbbbbb..',
    '................',
    '..bbbbbbbbbbbb..',
    '..bbbbbbbbbbbb..',
    '................',
    '................',
    '................',
  ],
  view_grid: [
    '................',
    '................',
    '..bbbbbb..bbbbbb',
    '..bbbbbb..bbbbbb',
    '..bbbbbb..bbbbbb',
    '..bbbbbb..bbbbbb',
    '..bbbbbb..bbbbbb',
    '................',
    '................',
    '..bbbbbb..bbbbbb',
    '..bbbbbb..bbbbbb',
    '..bbbbbb..bbbbbb',
    '..bbbbbb..bbbbbb',
    '..bbbbbb..bbbbbb',
    '................',
    '................',
  ],
  // Selected / unselected row checkbox. A black box with a knocked-out tick reads at a glance on a
  // panel that shows no colour, which is the whole job of this control.
  //
  // Both grids occupy exactly the same 14x14 cells, so the box is square and does not change size
  // when it is ticked. The first version of the empty box was 12 cells wide and 14 tall, which
  // rendered as a rectangle 48x56 px on a 300 dpi panel - visible, and wrong next to the ticked one.
  check_on: [
    '................',
    '.XXXXXXXXXXXXXX.',
    '.XbbbbbbbbbbbbX.',
    '.XbbbbbbbbbbbbX.',
    '.XbbbbbbbbbbbaX.',
    '.XbbbbbbbbbbabX.',
    '.XbbbbbbbbbabbX.',
    '.XbbbbbbbbabbbX.',
    '.XbbbabbbabbbbX.',
    '.XbbbbababbbbbX.',
    '.XbbbbbabbbbbbX.',
    '.XbbbbbbbbbbbbX.',
    '.XbbbbbbbbbbbbX.',
    '.XbbbbbbbbbbbbX.',
    '.XXXXXXXXXXXXXX.',
    '................',
  ],
  check_off: [
    '................',
    '.XXXXXXXXXXXXXX.',
    '.X............X.',
    '.X............X.',
    '.X............X.',
    '.X............X.',
    '.X............X.',
    '.X............X.',
    '.X............X.',
    '.X............X.',
    '.X............X.',
    '.X............X.',
    '.X............X.',
    '.X............X.',
    '.XXXXXXXXXXXXXX.',
    '................',
  ],
  // Selection bar: copy is two sheets, move is a sheet with an arrow leaving it, rename is the
  // text cursor Cx uses, delete is a bin.
  copy: [
    '................',
    '..XXXXXXXX......',
    '..XaaaaaaX......',
    '..XaaaaaaX......',
    '..XaaaXXXXXXX...',
    '..XaaaXaaaaaX...',
    '..XaaaXaaaaaX...',
    '..XXXXXaaaaaX...',
    '......XaaaaaX...',
    '......XaaaaaX...',
    '......XXXXXXX...',
    '................',
    '................',
    '................',
    '................',
    '................',
  ],
  move: [
    '................',
    '..XXXXXX........',
    '..XaaaaX........',
    '..XaaaaX........',
    '..XaaaaX........',
    '..XaaaaX.....bb.',
    '..XaaaaX....bbb.',
    '..XaaaaXbbbbbbb.',
    '..XaaaaX....bbb.',
    '..XaaaaX.....bb.',
    '..XaaaaX........',
    '..XaaaaX........',
    '..XXXXXX........',
    '................',
    '................',
    '................',
  ],
  rename: [
    '................',
    '...bbbbbbbbbb...',
    '.......bb.......',
    '.......bb.......',
    '.......bb.......',
    '.......bb.......',
    '.......bb.......',
    '.......bb.......',
    '.......bb.......',
    '.......bb.......',
    '.......bb.......',
    '.......bb.......',
    '.......bb.......',
    '...bbbbbbbbbb...',
    '................',
    '................',
  ],
  delete: [
    '................',
    '......bbbb......',
    '..bbbbbbbbbbbb..',
    '..XXXXXXXXXXXX..',
    '...XbbbbbbbbX...',
    '...Xbb.bb.bbX...',
    '...Xbb.bb.bbX...',
    '...Xbb.bb.bbX...',
    '...Xbb.bb.bbX...',
    '...Xbb.bb.bbX...',
    '...Xbb.bb.bbX...',
    '...Xbb.bb.bbX...',
    '...XXXXXXXXXX...',
    '................',
    '................',
    '................',
  ],
  paste: [
    '................',
    '......bbbb......',
    '..XXXXXXXXXXXX..',
    '..XaaaaaaaaaaX..',
    '..XaccccccccaX..',
    '..XaaaaaaaaaaX..',
    '..XaccccccccaX..',
    '..XaaaaaaaaaaX..',
    '..XaccccccccaX..',
    '..XaaaaaaaaaaX..',
    '..XaccccccccaX..',
    '..XaaaaaaaaaaX..',
    '..XaaaaaaaaaaX..',
    '..XXXXXXXXXXXX..',
    '................',
    '................',
  ],
  // The plus is deliberately not here: a 16x16 grid cannot draw one evenly - the arms came out 10
  // cells wide and 11 tall - and scaling its 72 px bitmap onto a 120 px view made it worse. It is
  // drawable/ic_plus.xml instead, two rectangles that are symmetric by construction.
  // The launcher icon is a solid silhouette on transparency. An earlier version put a thin
  // outlined folder on a grey plate, which at 48 px collapsed into "a square inside a square" -
  // the ActionBar showed exactly that. A filled shape survives being scaled down.
  launcher: [
    '................',
    '................',
    '................',
    '..XXXXX.........',
    '..XXXXX.........',
    '.XXXXXXXXXXXXXX.',
    '.XXXXXXXXXXXXXX.',
    '.XXXXXXXXXXXXXX.',
    '.XXXXXXXXXXXXXX.',
    '.XXXXXXXXXXXXXX.',
    '.XXXXXXXXXXXXXX.',
    '.XXXXXXXXXXXXXX.',
    '.XXXXXXXXXXXXXX.',
    '................',
    '................',
    '................',
  ],
};

function render(name, size) {
  const grid = GRIDS[name];
  if (!grid) {
    throw new Error(`unknown icon: ${name}`);
  }
  for (const [index, row] of grid.entries()) {
    if (row.length !== 16) {
      throw new Error(`${name} row ${index} has ${row.length} columns: ${JSON.stringify(row)}`);
    }
  }
  const palette = MONO;
  const rgba = Buffer.alloc(size * size * 4);
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      const gx = Math.floor((x * 16) / size);
      const gy = Math.floor((y * 16) / size);
      const ch = grid[gy][gx];
      const offset = (y * size + x) * 4;
      if (ch === '.') {
        rgba[offset + 3] = 0;
        continue;
      }
      const color = palette[ch];
      if (!color) {
        throw new Error(`no colour "${ch}" for ${name} at ${gx},${gy} (row ${JSON.stringify(grid[gy])})`);
      }
      rgba[offset] = color[0];
      rgba[offset + 1] = color[1];
      rgba[offset + 2] = color[2];
      rgba[offset + 3] = color[3];
    }
  }
  return encodePng(size, size, rgba);
}

// Launcher icons per density, plus the list icons and the 32dp furniture icons.
//
// The "action" size is 2 px per grid cell at mdpi, which is the smallest whole multiple that keeps
// a 16x16 drawing legible; every other density is the same multiple in its own pixels, so a 32dp
// ImageView shows the bitmap 1:1 and nothing is resampled.
const DENSITIES = [
  { name: 'mdpi', launcher: 48, list: 36, action: 32 },
  { name: 'hdpi', launcher: 72, list: 54, action: 48 },
  { name: 'xhdpi', launcher: 96, list: 72, action: 64 },
  { name: 'xxhdpi', launcher: 144, list: 108, action: 96 },
];

const LIST_ICONS = [
  'folder', 'file', 'image', 'audio', 'video', 'archive', 'text', 'document', 'apk',
  'storage', 'sdcard', 'server',
];

const ACTION_ICONS = [
  'back', 'close', 'home', 'chevron', 'chevron_down', 'view_list', 'view_grid',
  'check_on', 'check_off', 'copy', 'move', 'rename', 'delete', 'paste',
];

for (const density of DENSITIES) {
  const dir = path.join(resDir, `drawable-${density.name}`);
  fs.mkdirSync(dir, { recursive: true });
  const expected = new Set([
    'ic_launcher.png',
    ...LIST_ICONS.map((icon) => `ic_${icon}.png`),
    ...ACTION_ICONS.map((icon) => `ic_${icon}.png`),
  ]);
  // Drop anything this script generated before and no longer generates. A leftover PNG in a
  // density folder wins over a drawable of the same name in res/drawable, so a stale ic_plus.png
  // would silently shadow drawable/ic_plus.xml on the device.
  let removed = 0;
  for (const name of fs.readdirSync(dir)) {
    if (/^ic_.*\.png$/.test(name) && !expected.has(name)) {
      fs.unlinkSync(path.join(dir, name));
      removed++;
    }
  }
  fs.writeFileSync(path.join(dir, 'ic_launcher.png'), render('launcher', density.launcher));
  for (const icon of LIST_ICONS) {
    fs.writeFileSync(path.join(dir, `ic_${icon}.png`), render(icon, density.list));
  }
  for (const icon of ACTION_ICONS) {
    fs.writeFileSync(path.join(dir, `ic_${icon}.png`), render(icon, density.action));
  }
  console.log(`drawable-${density.name}: ic_launcher (${density.launcher}px) + ${LIST_ICONS.length} list icons (${density.list}px)`
    + ` + ${ACTION_ICONS.length} furniture icons (${density.action}px)`
    + (removed > 0 ? `, removed ${removed} stale` : ''));
}

// A small preview sheet so the icons can be eyeballed without an emulator.
const previewDir = path.join(resDir, '..', '..', '..', '..', 'build', 'icons');
fs.mkdirSync(previewDir, { recursive: true });
fs.writeFileSync(path.join(previewDir, 'icon-preview.png'), render('launcher', 192));
for (const icon of LIST_ICONS) {
  fs.writeFileSync(path.join(previewDir, `${icon}.png`), render(icon, 96));
}
for (const icon of ACTION_ICONS) {
  fs.writeFileSync(path.join(previewDir, `action-${icon}.png`), render(icon, 96));
}
console.log('preview sheet written to build/icons');
