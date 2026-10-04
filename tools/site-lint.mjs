// site-lint.mjs - a dependency-free structure check for the static promo site.
//
//   node tools/site-lint.mjs [siteDir]
//
// The site has to be valid without a build step and without a browser, so this
// checks what a browser would otherwise tell us only by silently rendering
// something wrong: unbalanced tags, void elements written as containers,
// duplicate ids, heading order, and attributes an HTML parser would misread.
//
// It is deliberately not a full HTML parser. It strips the raw-text elements
// first (style, script, pre, code, svg), then walks the remaining tags and
// verifies that every open element is closed in the right order.

import fs from 'node:fs';
import path from 'node:path';

const root = process.argv[2] ? path.resolve(process.argv[2]) : path.resolve('site');
const problems = [];

// Elements that never have a closing tag.
const VOID = new Set(['area', 'base', 'br', 'col', 'embed', 'hr', 'img', 'input',
  'link', 'meta', 'param', 'source', 'track', 'wbr']);

// Elements whose content is not markup and must be skipped verbatim.
const RAW = ['script', 'style', 'pre', 'code', 'svg', 'textarea'];

function stripRaw(text) {
  let out = text;
  for (const el of RAW) {
    out = out.replace(new RegExp(`<${el}\\b[^>]*>[\\s\\S]*?<\\/${el}>`, 'gi'),
      (m) => `\u0000${el}\u0000`.padEnd(m.length, ' '));
  }
  return out;
}

const pages = fs.readdirSync(root).filter((f) => f.endsWith('.html')).sort();

for (const page of pages) {
  const raw = fs.readFileSync(path.join(root, page), 'utf8');
  const text = stripRaw(raw);
  const stack = [];
  const ids = new Map();
  const headings = [];
  let line = 1;
  let cursor = 0;

  const bump = (to) => { for (let i = cursor; i < to; i++) if (text[i] === '\n') line++; cursor = to; };

  const tagRe = /<(\/?)([a-zA-Z][a-zA-Z0-9-]*)((?:"[^"]*"|'[^']*'|[^>"'])*?)(\/?)>/g;
  let m;
  while ((m = tagRe.exec(text)) !== null) {
    bump(m.index);
    const [, closing, rawName, attrs, selfClose] = m;
    const name = rawName.toLowerCase();

    if (closing) {
      if (VOID.has(name)) { problems.push(`${page}:${line}: </${name}> for a void element`); continue; }
      const open = stack.pop();
      if (!open) { problems.push(`${page}:${line}: </${name}> without an opening tag`); continue; }
      if (open.name !== name) {
        problems.push(`${page}:${line}: </${name}> closes <${open.name}> opened at line ${open.line}`);
      }
      continue;
    }

    // Attributes an HTML parser would misread. Walk the attribute text so that a
    // quoted value is skipped as a unit - a data: URI contains quote characters of
    // its own, and a regex that does not respect that reports it as unquoted.
    for (let i = 0; i < attrs.length; i++) {
      if (!/[=]/.test(attrs[i])) continue;
      let j = i + 1;
      while (j < attrs.length && /\s/.test(attrs[j])) j++;
      const c = attrs[j];
      if (c === undefined) { problems.push(`${page}:${line}: dangling "=" in <${name}>`); break; }
      if (c === '"' || c === "'") {           // skip the whole quoted value
        i = j + 1;
        while (i < attrs.length && attrs[i] !== c) i++;
        continue;
      }
      problems.push(`${page}:${line}: unquoted attribute value ("${c}...") in <${name}>`);
    }
    if (/(?:href|src)\s*=\s*""/.test(attrs)) {
      problems.push(`${page}:${line}: empty href/src in <${name}>`);
    }

    const id = /\bid\s*=\s*"([^"]*)"/.exec(attrs);
    if (id) {
      if (ids.has(id[1])) {
        problems.push(`${page}:${line}: duplicate id "${id[1]}" (first at line ${ids.get(id[1])})`);
      } else {
        ids.set(id[1], line);
      }
    }
    const hm = /^h([1-6])$/.exec(name);
    if (hm) headings.push({ level: Number(hm[1]), line });

    if (VOID.has(name) || selfClose === '/') continue;
    stack.push({ name, line });
  }

  if (stack.length) {
    const leftover = stack.map((s) => `<${s.name}> (line ${s.line})`).join(', ');
    problems.push(`${page}: unclosed element(s): ${leftover}`);
  }

  // heading order: a jump of more than one level down is a structure mistake
  let prev = 0;
  for (const h of headings) {
    if (prev && h.level > prev + 1) {
      problems.push(`${page}:${h.line}: h${h.level} follows h${prev} - skipped a level`);
    }
    prev = h.level;
  }
  if (!headings.some((h) => h.level === 1)) problems.push(`${page}: no <h1>`);

  // The e-paper story must not smuggle a glyph trap back in. A literal non-ASCII
  // character is fine in prose, but a \uXXXX escape in markup is exactly how the
  // unrenderable overflow glyph got into a layout once.
  for (const mm of text.matchAll(/\\u[0-9a-fA-F]{4}/g)) {
    problems.push(`${page}: a Unicode escape (${mm[0]}) - the app draws glyphs it cannot type`);
  }
}

if (problems.length) {
  console.error(`site lint FAILED - ${problems.length} problem(s):`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}
console.log(`site lint passed: ${pages.length} page(s) structurally valid`);
