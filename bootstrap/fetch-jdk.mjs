// Downloads the latest Temurin 17 JDK for Windows x64 with the SHA-256 Adoptium publishes for it.
//
// The plain binary endpoint answers with the archive and nothing to check it against, so the
// release is resolved through the assets API first, which names the archive and its checksum;
// codeload.mjs then refuses a file that does not match.
//
// usage: node fetch-jdk.mjs <outfile>
import https from 'node:https';
import path from 'node:path';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const API = 'https://api.adoptium.net/v3/assets/latest/17/hotspot'
  + '?architecture=x64&image_type=jdk&os=windows&vendor=eclipse';

const [out] = process.argv.slice(2);
if (!out) {
  console.error('usage: fetch-jdk.mjs <outfile>');
  process.exit(2);
}

function getJson(url, redirects = 0) {
  return new Promise((resolve, reject) => {
    if (redirects > 8) {
      reject(new Error('too many redirects'));
      return;
    }
    https.get(url, { timeout: 60000, headers: { 'User-Agent': 'curl/8.0', 'Accept': 'application/json' } }, (res) => {
      if ([301, 302, 303, 307, 308].includes(res.statusCode) && res.headers.location) {
        res.resume();
        resolve(getJson(new URL(res.headers.location, url).toString(), redirects + 1));
        return;
      }
      if (res.statusCode !== 200) {
        res.resume();
        reject(new Error(`HTTP ${res.statusCode} for ${url}`));
        return;
      }
      let body = '';
      res.setEncoding('utf8');
      res.on('data', (c) => { body += c; });
      res.on('end', () => {
        try {
          resolve(JSON.parse(body));
        } catch (e) {
          reject(new Error('the Adoptium API answered with something that is not JSON'));
        }
      });
    }).on('error', reject);
  });
}

let assets;
try {
  assets = await getJson(API);
} catch (e) {
  console.error('ERR ' + e.message);
  process.exit(1);
}

const release = Array.isArray(assets) ? assets.find((a) => a && a.binary && a.binary.package) : null;
const pkg = release && release.binary.package;
if (!pkg || !pkg.link || !/^[0-9a-f]{64}$/i.test(pkg.checksum || '')) {
  console.error('!! the Adoptium API did not name a JDK 17 archive with a SHA-256 checksum');
  process.exit(1);
}

console.log(`  ${release.release_name}: ${pkg.name} (${(pkg.size / 1048576).toFixed(1)}MB)`);
const codeload = path.join(path.dirname(fileURLToPath(import.meta.url)), 'codeload.mjs');
try {
  execFileSync(process.execPath, [codeload, pkg.link, out, 'sha256=' + pkg.checksum], { stdio: 'inherit' });
} catch {
  process.exit(1);
}
