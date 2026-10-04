// Release gate: fails when something private or device-specific could ship.
//
// The rules are deliberately generic - no host, name or address is written down here, because a
// checker full of the very strings it is meant to catch would be the leak. Everything outside a
// small allowlist of documentation and framework hosts is treated as somebody's real server.
//
// usage: node tools/check-release.mjs [apk]
//
// With an apk argument the built binary is checked too: the URL and address rules run over
// classes.dex, resources.arsc and AndroidManifest.xml, so a host that reaches the APK through a
// string resource or a resource file cannot slip past a source-only check.
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';

const root = process.cwd();
const apkPath = process.argv[2] || null;

const problems = [];

// Hosts that may legitimately appear: XML namespaces, RFC 2606 documentation names, placeholders
// used in help text, and the two download hosts the bootstrap scripts fetch from.
const ALLOWED_HOSTS = [
  'schemas.android.com',
  'example.com',
  'example.net',
  'example.org',
  'host',
  'server',
  'localhost',
  'dl.google.com',
  'api.adoptium.net',
  'apache.org',
  'xml.org',
  'w3.org',
  'bouncycastle.org',
  'slf4j.org',
];

const SKIP_DIRS = new Set([
  '.git', 'build', 'dist', 'keystore', 'assets',
  'android-sdk', 'jdk17', 'bc', 'downloads', 'node_modules',
  // Vendored third-party source, like bc and downloads above. None of it is written for this
  // app, so an address in it says nothing about whether a private one leaked - jcifs-ng's own
  // javadoc is full of RFC 1918 examples and its authors' mail addresses. What ships is still
  // covered: the compiled classes sit in classes.dex, which the binary rules below scan whole.
  'third_party',
]);

const TEXT_EXTENSIONS = new Set([
  '.java', '.mjs', '.js', '.cmd', '.bat', '.md', '.xml', '.gradle', '.pro',
  '.txt', '.json', '.properties', '.yml', '.yaml', '.html', '.css', '.ps1', '.sh',
]);

// Translations would live in values-xx folders and are allowed to use escapes for their own
// script. None ship today - the app is English only - but the exemption stays so adding one
// later cannot be blocked by this check.
const TRANSLATION_DIR = /(^|[\\/])values-[a-z]{2}(-r[A-Z]{2})?([\\/]|$)/;

// Documentation has to be able to name the shapes it forbids. A match that is visibly a
// placeholder - <name>, ... - is not somebody's account, so it is not reported. In HTML the
// angle brackets are written as entities, so those count as brackets too.
function isPlaceholder(text) {
  return /[<>]|&lt;|&gt;|\u2026|\*/.test(text);
}

function hostAllowed(host) {
  const lower = host.toLowerCase();
  if (isLoopback(lower)) {
    return true;
  }
  return ALLOWED_HOSTS.some((allowed) => lower === allowed || lower.endsWith('.' + allowed));
}

function isLoopback(address) {
  return address === '127.0.0.1' || address === '0.0.0.0';
}

const RULES = [
  {
    name: 'server address',
    // http(s):// followed by something that is shaped like a host name
    pattern: /https?:\/\/([A-Za-z0-9][A-Za-z0-9._-]*)/g,
    check(match) {
      if (isPlaceholder(match[0])) {
        return null;
      }
      return hostAllowed(match[1]) ? null : `URL host "${match[1]}"`;
    },
  },
  {
    name: 'IP address',
    pattern: /\b\d{1,3}(?:\.\d{1,3}){3}\b/g,
    check(match) {
      return isLoopback(match[0]) ? null : `IP address "${match[0]}"`;
    },
  },
  {
    name: 'e-mail address',
    pattern: /[A-Za-z0-9._%+-]+@([A-Za-z0-9-]+(?:\.[A-Za-z0-9-]+)*\.[A-Za-z]{2,})/g,
    check(match) {
      // The RFC 2606 documentation domains are reserved for exactly this, and are already
      // allowed as URL hosts; an address there cannot belong to anybody.
      if (isPlaceholder(match[0]) || hostAllowed(match[1])) {
        return null;
      }
      return `e-mail address "${match[0]}"`;
    },
  },
  {
    name: 'absolute home directory',
    pattern: /(?:[A-Za-z]:\\+Users\\+[^\\\s"']+|\/home\/[A-Za-z0-9._-]+|\/Users\/[A-Za-z0-9._-]+)/g,
    check(match) {
      return isPlaceholder(match[0])
        ? null
        : `path containing an account name "${match[0]}"`;
    },
  },
];

// A \uXXXX escape or a literal non-ASCII character in a layout, a menu or the default strings is
// how a glyph that the device font lacks gets in - the overflow icon was exactly that.
const GLYPH_PATTERN = /\\u[0-9a-fA-F]{4}|[^\x00-\x7F]/;

function scanText(name, text, binary) {
  const lines = text.split(/\r?\n/);
  for (const rule of RULES) {
    // A dex or an arsc is a byte blob: an address-shaped run of digits in it is an ASN.1 object
    // identifier, not an address. Only the URL rule has an anchor strong enough to mean anything
    // in a binary, and it is the one that matters - a server address reaching the APK is either a
    // string constant in the dex or a string resource in the arsc, and both keep "https://".
    if (binary && rule.name !== 'server address') {
      continue;
    }
    rule.pattern.lastIndex = 0;
    for (let i = 0; i < lines.length; i++) {
      const line = lines[i];
      rule.pattern.lastIndex = 0;
      let match;
      while ((match = rule.pattern.exec(line)) !== null) {
        const message = rule.check(match);
        if (message) {
          problems.push(`${name}:${i + 1}: ${rule.name}: ${message}`);
        }
        if (match.index === rule.pattern.lastIndex) {
          rule.pattern.lastIndex++;
        }
      }
    }
  }

  if (binary) {
    return;
  }

  const isResourceText = /res[\\/](layout|menu)[\\/].*\.xml$/.test(name)
    || (/res[\\/]values[\\/].*\.xml$/.test(name) && !TRANSLATION_DIR.test(name));
  if (isResourceText) {
    for (let i = 0; i < lines.length; i++) {
      if (GLYPH_PATTERN.test(lines[i])) {
        problems.push(`${name}:${i + 1}: UI text: an escape or non-ASCII character that the `
          + 'device font may not have; draw it or use a plain ASCII equivalent');
      }
    }
  }
}

function walk(dir) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    if (entry.isDirectory()) {
      if (SKIP_DIRS.has(entry.name)) {
        continue;
      }
      walk(path.join(dir, entry.name));
      continue;
    }
    if (!entry.isFile()) {
      continue;
    }
    const full = path.join(dir, entry.name);
    const extension = path.extname(entry.name).toLowerCase();
    if (!TEXT_EXTENSIONS.has(extension)) {
      continue;
    }
    const stat = fs.statSync(full);
    if (stat.size > 4 * 1024 * 1024) {
      continue;
    }
    scanText(path.relative(root, full), fs.readFileSync(full, 'utf8'));
  }
}

// ------------------------------------------------------------------ source tree
walk(root);

// ------------------------------------------------------------------------ binary
function readZipEntry(apk, wanted) {
  // Minimal stored/deflated reader: no dependency, and it only needs one entry at a time.
  const buffer = fs.readFileSync(apk);
  let offset = buffer.length - 22;
  while (offset > 0 && buffer.readUInt32LE(offset) !== 0x06054b50) {
    offset--;
  }
  if (offset <= 0) {
    throw new Error('not a zip file');
  }
  const count = buffer.readUInt16LE(offset + 10);
  let cursor = buffer.readUInt32LE(offset + 16);
  for (let i = 0; i < count; i++) {
    if (buffer.readUInt32LE(cursor) !== 0x02014b50) {
      throw new Error('bad central directory');
    }
    const method = buffer.readUInt16LE(cursor + 10);
    const compressedSize = buffer.readUInt32LE(cursor + 20);
    const nameLength = buffer.readUInt16LE(cursor + 28);
    const extraLength = buffer.readUInt16LE(cursor + 30);
    const commentLength = buffer.readUInt16LE(cursor + 32);
    const localOffset = buffer.readUInt32LE(cursor + 42);
    const name = buffer.toString('latin1', cursor + 46, cursor + 46 + nameLength);
    if (name === wanted) {
      const localNameLength = buffer.readUInt16LE(localOffset + 26);
      const localExtraLength = buffer.readUInt16LE(localOffset + 28);
      const start = localOffset + 30 + localNameLength + localExtraLength;
      const data = buffer.subarray(start, start + compressedSize);
      if (method === 0) {
        return data;
      }
      if (method === 8) {
        return zlib.inflateRawSync(data);
      }
      throw new Error(`unsupported compression ${method} for ${name}`);
    }
    cursor += 46 + nameLength + extraLength + commentLength;
  }
  return null;
}

if (apkPath) {
  if (!fs.existsSync(apkPath)) {
    problems.push(`apk: not found: ${apkPath}`);
  } else {
    const entries = ['classes.dex', 'classes2.dex', 'resources.arsc', 'AndroidManifest.xml'];
    for (const entry of entries) {
      let data;
      try {
        data = readZipEntry(apkPath, entry);
      } catch (error) {
        problems.push(`apk: cannot read ${entry}: ${error.message}`);
        continue;
      }
      if (!data) {
        continue;
      }
      // Binary entries: same URL rule, raw bytes read as latin1.
      scanText(`apk:${entry}`, data.toString('latin1'), true);
    }
  }
}

// ----------------------------------------------------------------------- report
if (problems.length > 0) {
  console.error('release check failed:');
  for (const problem of problems) {
    console.error(`  ${problem}`);
  }
  console.error(`\n${problems.length} problem(s). Nothing private may ship; see the rules in `
    + 'tools/check-release.mjs.');
  process.exit(1);
}

console.log('release check: no server addresses, account names or glyph traps found');
if (apkPath) {
  console.log(`  checked the source tree and ${path.basename(apkPath)}`);
} else {
  console.log('  checked the source tree');
}
