// Node.js downloader used by the build bootstrap.
// Windows schannel TLS is unavailable in this environment, so all HTTPS is done from Node.
//
// Certificates are verified: everything fetched here ends up compiling or signing the app, so an
// unverified connection would let anyone on the network path hand over a different toolchain.
// Behind a TLS-intercepting proxy, point NODE_EXTRA_CA_CERTS at the proxy's CA certificate
// rather than switching verification off.
//
// usage: codeload.mjs <url> <outfile> [sha256=<hex> | sha1=<hex>]
// With an expected hash the file is only kept when it matches.
import crypto from 'node:crypto';
import fs from 'node:fs';
import https from 'node:https';
import http from 'node:http';
import path from 'node:path';

const [url, out, expected] = process.argv.slice(2);
if (!url || !out) {
  console.error('usage: codeload.mjs <url> <outfile> [sha256=<hex> | sha1=<hex>]');
  process.exit(2);
}

let algorithm = null;
let wantedHash = null;
if (expected) {
  const m = expected.match(/^(sha256|sha1)=([0-9a-fA-F]+)$/);
  if (!m) {
    console.error(`expected hash must be sha256=<hex> or sha1=<hex>, not "${expected}"`);
    process.exit(2);
  }
  algorithm = m[1];
  wantedHash = m[2].toLowerCase();
}

fs.mkdirSync(path.dirname(path.resolve(out)), { recursive: true });
const tmp = path.resolve(out) + '.part';
const file = fs.createWriteStream(tmp);
const hash = algorithm ? crypto.createHash(algorithm) : null;

function discard() {
  try {
    file.close();
    fs.unlinkSync(tmp);
  } catch {}
}

function get(u, redirects = 0) {
  if (redirects > 8) throw new Error('too many redirects');
  const lib = u.startsWith('https:') ? https : http;
  const req = lib.get(
    u,
    {
      timeout: 120000,
      headers: { 'User-Agent': 'curl/8.0', 'Accept': '*/*' },
    },
    (res) => {
      if ([301, 302, 303, 307, 308].includes(res.statusCode) && res.headers.location) {
        res.resume();
        return get(new URL(res.headers.location, u).toString(), redirects + 1);
      }
      if (res.statusCode !== 200) {
        console.error(`HTTP ${res.statusCode} for ${u}`);
        discard();
        process.exit(1);
      }
      const total = Number(res.headers['content-length'] || 0);
      let done = 0;
      let lastLog = 0;
      res.on('data', (c) => {
        done += c.length;
        if (hash) hash.update(c);
        const now = Date.now();
        if (now - lastLog > 2000) {
          lastLog = now;
          const pct = total ? ((done / total) * 100).toFixed(1) + '%' : '';
          process.stdout.write(`  ${path.basename(out)} ${(done / 1048576).toFixed(1)}MB ${pct}\n`);
        }
      });
      res.pipe(file);
      file.on('finish', () => {
        file.close(() => {
          if (hash) {
            const actual = hash.digest('hex');
            if (actual !== wantedHash) {
              fs.unlinkSync(tmp);
              console.error(`!! ${algorithm} mismatch for ${path.basename(out)}: ${actual} != ${wantedHash}`);
              process.exit(1);
            }
            console.log(`  ${algorithm} ok ${path.basename(out)}`);
          }
          fs.renameSync(tmp, path.resolve(out));
          console.log(`  saved ${out} (${(done / 1048576).toFixed(1)}MB)`);
        });
      });
    }
  );
  req.on('timeout', () => {
    req.destroy(new Error('timeout'));
  });
  req.on('error', (e) => {
    console.error('ERR ' + e.message);
    if (/certificate|self.signed|CERT_/i.test(e.message + (e.code || ''))) {
      console.error('   the server certificate could not be verified; behind a TLS-intercepting proxy,');
      console.error('   set NODE_EXTRA_CA_CERTS to the proxy CA certificate (a .pem file)');
    }
    discard();
    process.exit(1);
  });
}

get(url);
