// Resolve Android SDK package archives from google's repository XML and unpack them.
// usage: node fetch-sdk-packages.mjs <repo.xml> <sdkRoot> <downloadDir> <pkg> [pkg...]
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { execFileSync } from 'node:child_process';

const scriptDir = path.dirname(fileURLToPath(import.meta.url));

// Every download goes through codeload.mjs, which verifies the server certificate. That is what
// makes the checksums below worth checking: the manifest they come from is fetched the same way.

const [repoXml, sdkRoot, dlDir, ...wanted] = process.argv.slice(2);
if (!repoXml || !sdkRoot || wanted.length === 0) {
  console.error('usage: fetch-sdk-packages.mjs <repo.xml> <sdkRoot> <downloadDir> <pkg...>');
  process.exit(2);
}

const xml = fs.readFileSync(repoXml, 'utf8');

/** Split the manifest into <remotePackage ...>...</remotePackage> blocks. */
function packageBlocks(text) {
  const blocks = [];
  const re = /<remotePackage\b([^>]*)>([\s\S]*?)<\/remotePackage>/g;
  let m;
  while ((m = re.exec(text))) blocks.push({ attrs: m[1], body: m[2] });
  return blocks;
}

function attr(attrs, name) {
  const m = attrs.match(new RegExp(`${name}="([^"]*)"`));
  return m ? m[1] : null;
}

function archives(body) {
  const out = [];
  const re = /<archive>([\s\S]*?)<\/archive>/g;
  let m;
  while ((m = re.exec(body))) {
    const b = m[1];
    const hostOs = b.match(/<host-os>([^<]*)<\/host-os>/);
    const hostArch = b.match(/<host-arch>([^<]*)<\/host-arch>/);
    const complete = b.match(/<complete>([\s\S]*?)<\/complete>/);
    const size = complete && complete[1].match(/<size>(\d+)<\/size>/);
    const checksum = complete && complete[1].match(/<checksum[^>]*>([^<]*)<\/checksum>/);
    const url = complete && complete[1].match(/<url>([^<]*)<\/url>/);
    out.push({
      os: hostOs ? hostOs[1] : null,
      arch: hostArch ? hostArch[1] : null,
      size: size ? Number(size[1]) : 0,
      sha1: checksum ? checksum[1] : null,
      url: url ? url[1] : null,
    });
  }
  return out;
}

const blocks = packageBlocks(xml);
const index = new Map();
for (const b of blocks) {
  const p = attr(b.attrs, 'path');
  if (p) index.set(p, b);
}

function pickArchive(list) {
  const win = list.filter((a) => a.url && (!a.os || a.os === 'windows'));
  if (win.length === 0) return null;
  const noArch = win.find((a) => !a.arch);
  return noArch || win[0];
}

const base = 'https://dl.google.com/android/repository/';

for (const pkg of wanted) {
  const block = index.get(pkg);
  if (!block) {
    console.error(`!! package not found in manifest: ${pkg}`);
    process.exitCode = 1;
    continue;
  }
  const arch = pickArchive(archives(block.body));
  if (!arch) {
    console.error(`!! no windows archive for ${pkg}`);
    process.exitCode = 1;
    continue;
  }
  const file = path.join(dlDir, arch.url.split('/').pop());
  if (!fs.existsSync(file)) {
    console.log(`downloading ${pkg} <- ${arch.url} (${(arch.size / 1048576).toFixed(1)}MB)`);
    execFileSync(process.execPath, [path.join(scriptDir, 'codeload.mjs'), base + arch.url, file], {
      stdio: 'inherit',
    });
  } else {
    console.log(`have ${file}`);
  }
  // Verify the manifest checksum before trusting the archive.
  if (arch.sha1) {
    const crypto = await import('node:crypto');
    const hash = crypto.createHash('sha1').update(fs.readFileSync(file)).digest('hex');
    if (hash.toLowerCase() !== arch.sha1.toLowerCase()) {
      console.error(`!! sha1 mismatch for ${file}: ${hash} != ${arch.sha1}`);
      process.exit(1);
    }
    console.log(`sha1 ok ${path.basename(file)}`);
  }
  const dest = path.join(sdkRoot, pkg.replace(';', path.sep));
  fs.mkdirSync(dest, { recursive: true });
  console.log(`unpacking ${path.basename(file)} -> ${dest}`);
  execFileSync('tar', ['-xf', file, '-C', dest], { stdio: 'inherit' });
  // Some archives nest everything under a single top-level directory that already
  // matches the package name; flatten when the expected marker is one level down.
  flattenIfNeeded(dest, pkg);
}

function flattenIfNeeded(dest, pkg) {
  const entries = fs.readdirSync(dest);
  if (entries.length !== 1) return;
  const inner = path.join(dest, entries[0]);
  if (!fs.statSync(inner).isDirectory()) return;
  const markers = { platforms: 'android.jar', 'build-tools': 'aapt2.exe', 'platform-tools': 'adb.exe' };
  const marker = markers[pkg.split(';')[0]];
  if (marker && fs.existsSync(path.join(inner, marker))) {
    for (const f of fs.readdirSync(inner)) {
      fs.renameSync(path.join(inner, f), path.join(dest, f));
    }
    fs.rmdirSync(inner);
  }
}
