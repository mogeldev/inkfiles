// site-measure.mjs - renders a page in a real browser and reports which elements
// are wider than the viewport, so a layout overflow is found by measurement
// instead of by guessing.
//
//   node tools/site-measure.mjs <page.html> <viewportWidth> [--msedge <path>]
//
// How it works, and why it looks odd: a confined sandbox blocks the named pipe a
// child process needs for piped stdio, so the browser's stdout cannot be captured.
// The measuring script is therefore written as its own file next to the page, and
// the report is *photographed* by --screenshot with the report pinned over the
// top of the page. The temporary files are removed afterwards.

import fs from 'node:fs';
import path from 'node:path';
import os from 'node:os';
import { execFileSync } from 'node:child_process';

const args = process.argv.slice(2);
const msIndex = args.indexOf('--msedge');
const positional = args.filter((a, i) =>
  !a.startsWith('--') && !(msIndex >= 0 && i === msIndex + 1));
const target = positional[0];
const width = Number(positional[1] || 360);
const candidates = msIndex >= 0 ? [args[msIndex + 1]] : [
  'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe',
  'C:\\Program Files\\Microsoft\\Edge\\Application\\msedge.exe',
  'C:\\Program Files\\Google\\Chrome\\Application\\chrome.exe',
  'C:\\Program Files (x86)\\Google\\Chrome\\Application\\chrome.exe',
];

if (!target) {
  console.error('usage: node tools/site-measure.mjs <page.html> <viewportWidth> [--msedge <path>]');
  process.exit(2);
}
const browser = candidates.find((b) => b && fs.existsSync(b));
if (!browser) {
  console.error('no Edge/Chrome found; pass --msedge <path>');
  process.exit(2);
}

const pagePath = path.resolve(target);
if (!fs.existsSync(pagePath)) {
  console.error(`no such page: ${pagePath}`);
  process.exit(2);
}

const dir = path.dirname(pagePath);
const probePage = path.join(dir, '.probe.html');
const probeScript = path.join(dir, '.probe.js');
const base = path.basename(pagePath);
const outDir = path.join(os.tmpdir(), 'dsh-measure');
fs.mkdirSync(outDir, { recursive: true });
const shotFile = path.join(outDir, `report-${width}.png`);
const profile = path.join(outDir, 'profile');
fs.rmSync(shotFile, { force: true });

// The probe: collect every element that crosses the viewport edge, then pin the
// result over the page so a photograph of the top of the page contains it.
fs.writeFileSync(probeScript, `
(function () {
  var vw = document.documentElement.clientWidth;
  var out = [];
  var all = document.querySelectorAll('body *');
  for (var i = 0; i < all.length; i++) {
    var el = all[i];
    if (el.id === 'probe-result') continue;
    var r = el.getBoundingClientRect();
    if (r.width === 0) continue;
    if (r.right > vw + 1 || r.left < -1) {
      var cls = (typeof el.className === 'string' && el.className.trim())
        ? '.' + el.className.trim().split(/\\s+/).join('.') : '';
      out.push(el.tagName.toLowerCase() + cls +
        ' L' + Math.round(r.left) + ' R' + Math.round(r.right) + ' W' + Math.round(r.width));
    }
  }
  var pre = document.createElement('pre');
  pre.id = 'probe-result';
  pre.setAttribute('style', 'position:fixed;left:0;top:0;right:0;margin:0;padding:6px;' +
    'background:#fff;color:#000;font:11px/1.3 monospace;z-index:99999;overflow:hidden');
  pre.textContent = 'viewport=' + vw + ' scrollWidth=' + document.documentElement.scrollWidth +
    '\\n' + (out.slice(0, 26).join('\\n') || 'nothing crosses the viewport edge');
  document.body.appendChild(pre);
})();
`, 'utf8');

const probeHtml = fs.readFileSync(pagePath, 'utf8')
  .replace(/<\/body>/i, `<script src=".probe.js"></script></body>`);
fs.writeFileSync(probePage, probeHtml, 'utf8');

let ok = true;
try {
  execFileSync(browser, [
    '--headless=new', '--no-sandbox', '--disable-gpu', '--disable-breakpad',
    '--disable-crash-reporter', `--user-data-dir=${profile}`, '--virtual-time-budget=2500',
    `--window-size=${width},1500`, `--screenshot=${shotFile}`,
    'file:///' + probePage.replace(/\\/g, '/'),
  ], { stdio: 'ignore' });
} catch {
  ok = false;
} finally {
  fs.rmSync(probePage, { force: true });
  fs.rmSync(probeScript, { force: true });
}

if (!ok && !fs.existsSync(shotFile)) {
  console.error('browser produced no screenshot (named pipes blocked? run with wider sandbox access)');
  process.exit(1);
}
console.log(`report for ${base} at ${width}px: ${shotFile}`);
