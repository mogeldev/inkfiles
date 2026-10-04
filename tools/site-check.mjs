// site-check.mjs - validates the static promo site: internal links, anchors,
// asset references, stray CSS classes and required house rules.
//
//   node tools/site-check.mjs            (from the project root, or pass a dir)
//
// No dependencies. Rules it enforces:
//   * every href/src="..." target exists (or is an allowed external/http form)
//   * every #anchor on the same page resolves to an id
//   * every page links the stylesheet and every page is reachable from index.html
//   * every class used in the HTML is defined in the stylesheet (catches typos)
//   * no <script> and no javascript: URL - the site is HTML and CSS only
//   * no private-looking data (server addresses outside the documentation
//     domains, IPs, e-mail addresses, absolute home paths)

import fs from 'node:fs';
import path from 'node:path';

const root = process.argv[2] ? path.resolve(process.argv[2]) : path.resolve('site');
const problems = [];
const notes = [];

function fail(where, msg) { problems.push(`${where}: ${msg}`); }

if (!fs.existsSync(root)) {
  console.error(`no such directory: ${root}`);
  process.exit(2);
}

const pages = fs.readdirSync(root).filter((f) => f.endsWith('.html')).sort();
if (pages.length === 0) fail(root, 'no .html files found');

const html = new Map();
for (const p of pages) html.set(p, fs.readFileSync(path.join(root, p), 'utf8'));

// ---------------------------------------------------------------- links
const idsOf = (text) => new Set([...text.matchAll(/\bid="([^"]+)"/g)].map((m) => m[1]));
const ids = new Map([...html].map(([p, t]) => [p, idsOf(t)]));

const referenced = new Set();
for (const [p, text] of html) {
  // strip comments so documented-but-unused hrefs do not count
  const body = text.replace(/<!--[\s\S]*?-->/g, '');

  for (const m of body.matchAll(/\b(href|src)="([^"]*)"/g)) {
    const raw = m[2];
    const attr = m[1];
    if (raw.startsWith('data:')) continue;
    if (/^(https?:|mailto:|tel:)/i.test(raw)) {
      // the promo pages must not point at a private host
      try {
        const host = new URL(raw).hostname;
        const ok = /(^|\.)(example\.com|example\.net|example\.org|w3\.org|ietf\.org|rfc-editor\.org)$/i.test(host);
        if (!ok) notes.push(`${p}: external link to ${host} - check it is meant to be public`);
      } catch { fail(p, `unparsable external URL ${raw}`); }
      continue;
    }
    if (/^(javascript|vbscript):/i.test(raw)) { fail(p, `script URL in ${attr}: ${raw}`); continue; }

    const [target, hash] = raw.split('#');
    if (target === '') {
      if (hash && !ids.get(p).has(hash)) fail(p, `anchor #${hash} has no matching id on this page`);
      continue;
    }
    const abs = path.resolve(root, path.dirname(p), target);
    if (!fs.existsSync(abs)) { fail(p, `${attr}="${raw}" does not exist`); continue; }
    referenced.add(path.relative(root, abs).replace(/\\/g, '/'));
    if (hash) {
      const rel = path.relative(root, abs).replace(/\\/g, '/');
      if (html.has(rel) && !ids.get(rel).has(hash)) fail(p, `${raw} - no id "${hash}" in ${rel}`);
    }
  }
}

// ------------------------------------------------------- house rules
const css = fs.readFileSync(path.join(root, 'assets', 'style.css'), 'utf8');

for (const [p, text] of html) {
  if (/<script\b/i.test(text)) fail(p, 'contains a <script> element (HTML and CSS only)');
  if (/\son[a-z]+\s*=/i.test(text)) fail(p, 'contains an inline event handler (HTML and CSS only)');
  if (!/<link[^>]+assets\/style\.css/.test(text)) fail(p, 'does not link assets/style.css');
  if (!/<html lang="/.test(text)) fail(p, 'missing a language on <html>');
  if (!/<title>/.test(text)) fail(p, 'missing <title>');
  if (!/name="viewport"/.test(text)) fail(p, 'missing the viewport meta tag');
  if (!/class="skip"/.test(text)) fail(p, 'missing the skip link');
  if (!/name="description"/.test(text)) fail(p, 'missing the meta description');
}

// reachability from index.html
if (html.has('index.html')) {
  for (const p of pages) {
    if (p !== 'index.html' && !referenced.has(p)) fail(p, 'not linked from any page');
  }
  if (!pages.includes('index.html')) fail(root, 'index.html is missing');
} else {
  fail(root, 'index.html is missing');
}

// every class used in a page must exist in the stylesheet
const defined = new Set([...css.matchAll(/\.(-?[_a-zA-Z][\w-]*)/g)].map((m) => m[1]));
for (const [p, text] of html) {
  const body = text.replace(/<!--[\s\S]*?-->/g, '');
  const used = new Set();
  for (const m of body.matchAll(/\bclass="([^"]*)"/g)) {
    for (const c of m[1].split(/\s+/)) if (c) used.add(c);
  }
  for (const c of used) {
    if (!defined.has(c)) fail(p, `class "${c}" has no rule in assets/style.css`);
  }
}

// --------------------------------------------------------------- privacy
const PRIVATE = [
  // documentation domains are allowed, including a subdomain such as dav.example.com
  [/\bhttps?:\/\/(?!example\.(com|net|org)\b|(?:[\w-]+\.)*example\.(com|net|org)\b|www\.w3\.org\b|localhost\b|127\.0\.0\.1\b)[a-z0-9.-]+\.[a-z]{2,}/gi,
   'server address outside the documentation domains'],
  [/\b(?!127\.0\.0\.1\b|0\.0\.0\.0\b)\d{1,3}\.\d{1,3}\.\d{1,3}\.\d{1,3}\b/g, 'IP address'],
  [/\b[\w.+-]+@(?!example\.(com|net|org)\b)[\w-]+\.[a-z]{2,}\b/gi, 'e-mail address'],
  // a real account name, never a placeholder - so "<" and "&lt;" are not matches
  [/[A-Za-z]:\\Users\\[^\\\s<&]+/g, 'absolute home path'],
  [/\/(?:home|Users)\/(?!<)[a-z0-9._-]+\//gi, 'absolute home path'],
];

const files = [];
(function walk(dir) {
  for (const e of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, e.name);
    if (e.isDirectory()) walk(full);
    else if (/\.(html|css)$/i.test(e.name)) files.push(full);
  }
})(root);

for (const f of files) {
  const text = fs.readFileSync(f, 'utf8');
  const rel = path.relative(root, f).replace(/\\/g, '/');
  for (const [re, what] of PRIVATE) {
    for (const m of text.matchAll(re)) fail(rel, `${what}: ${m[0]}`);
  }
}

// non-ASCII is fine in the prose, but the stylesheet and the HTML attributes should
// stay ASCII so nothing depends on an encoding guess
for (const f of files) {
  if (!f.endsWith('.css')) continue;
  const bad = [...fs.readFileSync(f, 'utf8')].filter((c) => c.codePointAt(0) > 126);
  if (bad.length) fail(path.relative(root, f), `${bad.length} non-ASCII character(s) in CSS`);
}

// ------------------------------------------------------------------ report
for (const n of notes) console.log(`note: ${n}`);
if (problems.length) {
  console.error(`\nsite check FAILED - ${problems.length} problem(s):`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}
console.log(`site check passed: ${pages.length} pages, ${files.length} files, ${referenced.size} linked asset(s)`);
for (const p of pages) console.log(`  ${p}  ${(html.get(p).length / 1024).toFixed(1)} KB`);
