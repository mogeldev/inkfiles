// WebDAV compatibility probe.
//
// Answers one question: which TLS profile (if any) does this server complete a handshake
// with, and does it actually speak WebDAV?
//
// It needs NO password: TLS negotiation finishes before authentication, so this is safe to
// run and to paste the output of. Credentials, if you supply them, are used only for the
// authenticated PROPFIND and are never printed.
//
// usage:
//   node tools/probe-webdav.mjs https://cloud.example.com/remote.php/dav/files/user
//   node tools/probe-webdav.mjs https://host/path -u user -p 'secret'
//   node tools/probe-webdav.mjs https://host/path --insecure
import tls from 'node:tls';
import http from 'node:http';
import https from 'node:https';
import crypto from 'node:crypto';
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';

// ------------------------------------------------------------------ arguments
const argv = process.argv.slice(2);
const flags = { insecure: false, user: null, password: null, timeout: 8000, battery: false };
const positional = [];
for (let i = 0; i < argv.length; i++) {
  const arg = argv[i];
  if (arg === '--insecure' || arg === '-k') flags.insecure = true;
  else if (arg === '--user' || arg === '-u') flags.user = argv[++i];
  else if (arg === '--password' || arg === '-p') flags.password = argv[++i];
  else if (arg === '--timeout') flags.timeout = Number(argv[++i]) || 8000;
  else if (arg === '--battery') flags.battery = true;
  else if (arg === '--help' || arg === '-h') {
    console.log('usage: node tools/probe-webdav.mjs <url> [-u user] [-p password] [--insecure] [--timeout ms] [--battery]');
    console.log('  credentials may also come from the DAV_USER / DAV_PASSWORD environment variables,');
    console.log('  which keeps them out of the shell history and the process list.');
    process.exit(0);
  } else if (!arg.startsWith('-')) positional.push(arg);
}
// Environment variables take precedence: they avoid the password appearing in the command
// line, the shell history and the process list.
if (process.env.DAV_USER) flags.user = process.env.DAV_USER;
if (process.env.DAV_PASSWORD) flags.password = process.env.DAV_PASSWORD;
if (positional.length === 0) {
  console.error('usage: node tools/probe-webdav.mjs <url> [-u user] [-p password] [--insecure]');
  process.exit(2);
}

let url;
try {
  url = new URL(positional[0].includes('://') ? positional[0] : 'https://' + positional[0]);
} catch (e) {
  console.error('not a valid URL: ' + positional[0]);
  process.exit(2);
}

const secure = url.protocol === 'https:';
const port = url.port ? Number(url.port) : secure ? 443 : 80;
const label = `${url.protocol}//${url.host}${url.pathname}`;

// The SSL key log lets openssl s_client name the negotiated cipher even when the handshake
// fails part way, which is where the interesting information is.
const keyLog = path.join(process.env.TEMP || process.env.TMP || '.', 'davprobe-keys.log');

const profiles = [
  {
    id: 'modern',
    title: 'modern (TLS 1.2+1.3, strong ciphers only)',
    options: { minVersion: 'TLSv1.2', maxVersion: 'TLSv1.3' },
  },
  {
    id: 'tls12',
    title: 'TLS 1.2 only',
    options: { minVersion: 'TLSv1.2', maxVersion: 'TLSv1.2' },
  },
  {
    id: 'tls10',
    title: 'TLS 1.0 only, default ciphers',
    options: { minVersion: 'TLSv1', maxVersion: 'TLSv1' },
  },
  {
    id: 'legacy',
    title: 'TLS 1.0/1.1/1.2 + legacy ciphers (SECLEVEL=0)',
    options: { minVersion: 'TLSv1', maxVersion: 'TLSv1.2', ciphers: 'ALL:@SECLEVEL=0' },
  },
  {
    id: 'renegotiation',
    title: 'TLS 1.2 + unsafe legacy renegotiation + SECLEVEL=0',
    options: {
      minVersion: 'TLSv1',
      maxVersion: 'TLSv1.2',
      ciphers: 'ALL:@SECLEVEL=0',
      secureOptions: crypto.constants.SSL_OP_LEGACY_SERVER_CONNECT,
    },
  },
];

function attempt(profile) {
  return new Promise((resolve) => {
    const started = Date.now();
    const options = {
      host: url.hostname,
      port,
      servername: url.hostname,
      rejectUnauthorized: !flags.insecure,
      ALPNProtocols: ['http/1.1'],
      timeout: flags.timeout,
      ...profile.options,
    };
    let settled = false;
    const finish = (result) => {
      if (settled) return;
      settled = true;
      try {
        socket.destroy();
      } catch {}
      resolve({ ...result, ms: Date.now() - started });
    };
    let socket;
    try {
      socket = tls.connect(options, () => {
        finish({
          ok: true,
          protocol: socket.getProtocol(),
          cipher: socket.getCipher() ? `${socket.getCipher().name} (${socket.getCipher().version})` : null,
          alpn: socket.alpnProtocol || null,
          authorized: socket.authorized,
          authorizationError: socket.authorizationError ? String(socket.authorizationError) : null,
          peer: describePeer(socket),
        });
      });
    } catch (e) {
      resolve({ ok: false, error: e.message, ms: Date.now() - started });
      return;
    }
    socket.on('error', (e) => finish({ ok: false, error: e.message, code: e.code }));
    socket.on('timeout', () => finish({ ok: false, error: 'timeout' }));
  });
}

function describePeer(socket) {
  try {
    const cert = socket.getPeerCertificate();
    if (!cert || !cert.subject) return null;
    const cn = cert.subject.CN || cert.subject.CN;
    const issuer = cert.issuer ? cert.issuer.O || cert.issuer.CN : null;
    return {
      subject: cn,
      issuer,
      validFrom: cert.valid_from,
      validTo: cert.valid_to,
      bits: cert.bits,
      selfSigned: cert.issuer && cert.subject && cert.issuer.CN === cert.subject.CN,
    };
  } catch {
    return null;
  }
}

// ------------------------------------------------------------------- HTTP part
function httpRequest({ method, requestPath, body, useInsecure }) {
  return new Promise((resolve) => {
    const headers = {
      'User-Agent': 'WebDAV-compat-probe/1.0',
      Accept: '*/*',
      Host: url.host,
    };
    if (method === 'PROPFIND') {
      headers.Depth = '0';
      headers['Content-Type'] = 'application/xml; charset=utf-8';
    }
    if (flags.user) {
      headers.Authorization =
        'Basic ' + Buffer.from(`${flags.user}:${flags.password || ''}`).toString('base64');
    }
    if (body) headers['Content-Length'] = String(Buffer.byteLength(body));

    const options = {
      host: url.hostname,
      port,
      method,
      path: requestPath,
      headers,
      rejectUnauthorized: useInsecure ? false : !flags.insecure,
      minVersion: 'TLSv1',
      maxVersion: 'TLSv1.2',
      ciphers: 'ALL:@SECLEVEL=0',
    };
    const started = Date.now();
    const req = (secure ? https : http).request(options, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () =>
        resolve({
          status: res.statusCode,
          headers: res.headers,
          body: Buffer.concat(chunks).toString('utf8'),
          ms: Date.now() - started,
        })
      );
    });
    req.on('error', (e) => resolve({ error: e.message, code: e.code, ms: Date.now() - started }));
    req.setTimeout(flags.timeout, () => {
      req.destroy(new Error('timeout'));
    });
    if (body) req.write(body);
    req.end();
  });
}

function xmlSummary(body) {
  const text = (body || '').replace(/\s+/g, ' ').trim();
  const hrefs = [...text.matchAll(/<[^>]*href[^>]*>([^<]*)</gi)].map((m) => m[1]);
  const kinds = [];
  if (/multistatus/i.test(text)) kinds.push('multistatus');
  if (/resourcetype/i.test(text)) kinds.push('resourcetype');
  if (/<[^>]*collection/i.test(text)) kinds.push('collection');
  return { length: text.length, kinds, sampleHrefs: hrefs.slice(0, 5), head: text.slice(0, 300) };
}

// ------------------------------------------------------------------ openssl
function opensslProbe() {
  const command = process.platform === 'win32' ? 'openssl.exe' : 'openssl';
  const args = ['s_client', '-connect', `${url.hostname}:${port}`, '-servername', url.hostname,
    '-tls1', '-cipher', 'ALL:@SECLEVEL=0', '-brief', '-keylogfile', keyLog];
  try {
    const out = execFileSync(command, args, {
      encoding: 'utf8',
      timeout: flags.timeout + 3000,
      input: '',
      stdio: ['pipe', 'pipe', 'pipe'],
    });
    return { ok: /Verification|Protocol|Cipher/i.test(out), output: out.trim().slice(0, 1500) };
  } catch (e) {
    const output = `${e.stdout || ''}${e.stderr || ''}`.trim();
    if (/not recognized|not found|ENOENT/i.test(output) || e.code === 'ENOENT') {
      return { ok: false, unavailable: true };
    }
    return { ok: false, output: output.slice(0, 1500) || String(e.message) };
  }
}

// ---------------------------------------------------------------------- main
console.log(`WebDAV compatibility probe`);
console.log(`  target     : ${label}`);
console.log(`  address    : ${url.hostname}:${port} (${secure ? 'TLS' : 'plain HTTP'})`);
console.log(`  credentials: ${flags.user ? 'supplied (used for PROPFIND, never printed)' : 'none (TLS check only)'}`);
console.log(`  node       : ${process.version}`);

let workingProfile = null;
console.log('\n== TLS handshake ==');
if (!secure) {
  console.log('  plain http, no TLS handshake to test');
  workingProfile = 'plain';
} else {
  for (const profile of profiles) {
    const result = await attempt(profile);
    if (result.ok) {
      console.log(`  OK    ${profile.title}`);
      console.log(`          protocol=${result.protocol} cipher=${result.cipher} alpn=${result.alpn}`);
      if (result.peer) {
        console.log(`          cert subject=${JSON.stringify(result.peer.subject)} issuer=${JSON.stringify(result.peer.issuer)}`);
        console.log(`          valid ${result.peer.validFrom} .. ${result.peer.validTo}, ${result.peer.bits} bits${result.peer.selfSigned ? ', SELF-SIGNED' : ''}`);
      }
      console.log(`          trusted=${result.authorized}${result.authorizationError ? ' (' + result.authorizationError + ')' : ''}`);
      if (!workingProfile) workingProfile = profile.id;
    } else {
      console.log(`  FAIL  ${profile.title}`);
      console.log(`          ${result.error}${result.code ? ' [' + result.code + ']' : ''}`);
    }
  }
}

console.log('\n== WebDAV ==');
const requestPath = `${url.pathname}${url.search}`;
const propfindBody =
  '<?xml version="1.0" encoding="utf-8"?>' +
  '<D:propfind xmlns:D="DAV:"><D:prop>' +
  '<D:resourcetype/><D:getcontentlength/><D:getlastmodified/><D:displayname/>' +
  '</D:prop></D:propfind>';

let bestPropfind = null;
for (const attemptInsecure of flags.insecure ? [true] : [false, true]) {
  const mode = attemptInsecure ? 'no cert check' : 'certs verified';
  const response = await httpRequest({ method: 'PROPFIND', requestPath, body: propfindBody, useInsecure: attemptInsecure });
  if (response.error) {
    console.log(`  FAIL  PROPFIND (${mode}): ${response.error}${response.code ? ' [' + response.code + ']' : ''}`);
    continue;
  }
  if (!bestPropfind || rank(response) > rank(bestPropfind)) bestPropfind = response;
  console.log(`  ${response.status === 207 ? 'OK   ' : 'INFO '} PROPFIND ${requestPath} -> ${response.status} (${mode}, ${response.ms} ms)`);
  const interesting = ['server', 'dav', 'www-authenticate', 'allow', 'content-type', 'location'];
  for (const name of interesting) {
    if (response.headers[name]) console.log(`          ${name}: ${response.headers[name]}`);
  }
  if (response.status === 207) {
    const summary = xmlSummary(response.body);
    console.log(`          body: ${summary.length} chars, saw ${summary.kinds.join(', ') || 'nothing recognisable'}`);
    if (summary.sampleHrefs.length) console.log(`          hrefs: ${summary.sampleHrefs.join(' | ')}`);
  } else if (response.body) {
    console.log(`          body head: ${response.body.replace(/\s+/g, ' ').slice(0, 200)}`);
  }
  if (response.status === 207) break;
}

/** Higher is more informative: a real 207 beats an auth challenge, which beats an error. */
function rank(response) {
  if (response.status === 207) return 3;
  if (response.status === 401 || response.status === 403) return 2;
  return 1;
}

/** Did the server answer like a WebDAV collection rather than a plain web server? */
function classify(response) {
  if (!response) return 'unknown';
  const type = (response.headers['content-type'] || '').toLowerCase();
  const wwwAuth = response.headers['www-authenticate'] || '';
  const dav = response.headers['dav'] || '';
  if (response.status === 207 && /multistatus/i.test(response.body)) return 'webdav-ok';
  if ((response.status === 401 || response.status === 403) && /dav|basic|digest|bearer/i.test(wwwAuth)) {
    return 'webdav-auth';
  }
  if (response.status === 207) return 'webdav-odd';
  if (response.status === 405 || response.status === 501) {
    return type.includes('html') ? 'web-server' : 'no-webdav';
  }
  if (response.status === 404) {
    // A 404 can just mean the path is wrong, so say so rather than blaming the server.
    return type.includes('html') ? 'not-found-html' : 'not-found';
  }
  if (response.status === 301 || response.status === 302 || response.status === 308) return 'redirect';
  return type.includes('html') ? 'web-server' : 'unknown';
}
const webdavVerdict = classify(bestPropfind);

console.log('\n== cipher suites accepted for TLS 1.2 ==');
// TLS 1.2 is what Android 4.4 can do at best, so this list is the compatibility surface.
// Every candidate here is a suite that KitKat's OpenSSL/JSSE can speak; whatever the server
// refuses from this list is the reason an old client cannot connect.
const CANDIDATES = [
  'ECDHE-ECDSA-AES128-GCM-SHA256',
  'ECDHE-ECDSA-AES256-GCM-SHA384',
  'ECDHE-ECDSA-CHACHA20-POLY1305',
  'ECDHE-ECDSA-AES128-CBC-SHA',
  'ECDHE-ECDSA-AES256-CBC-SHA',
  'ECDHE-ECDSA-AES128-SHA256',
  'ECDHE-ECDSA-AES256-SHA384',
  'ECDHE-RSA-AES128-GCM-SHA256',
  'ECDHE-RSA-AES256-GCM-SHA384',
  'ECDHE-RSA-CHACHA20-POLY1305',
  'ECDHE-RSA-AES128-CBC-SHA',
  'ECDHE-RSA-AES256-CBC-SHA',
  'AES128-GCM-SHA256',
  'AES256-GCM-SHA384',
  'AES128-SHA',
  'AES256-SHA',
];
const accepted = [];
const refused = [];
if (!secure) {
  console.log('  plain http, no ciphers to test');
} else {
  for (const cipher of CANDIDATES) {
    const result = await attempt({
      id: cipher,
      title: cipher,
      options: { minVersion: 'TLSv1.2', maxVersion: 'TLSv1.2', ciphers: `${cipher}:@SECLEVEL=0` },
    });
    if (result.ok) {
      accepted.push(cipher);
      console.log(`  OK    ${cipher.padEnd(32)} -> ${result.protocol} ${result.cipher}`);
    } else {
      refused.push(cipher);
    }
  }
  console.log(`  refused: ${refused.join(', ') || 'none'}`);
  for (const curve of ['P-256', 'P-384', 'P-521']) {
    const result = await attempt({
      id: 'curve-' + curve,
      title: curve,
      options: { minVersion: 'TLSv1.2', maxVersion: 'TLSv1.2', ecdhCurve: curve, ciphers: 'ECDHE-ECDSA-AES128-GCM-SHA256:@SECLEVEL=0' },
    });
    console.log(`  curve ${curve.padEnd(6)} ${result.ok ? 'accepted' : 'refused  '} ${result.error || ''}`);
  }
}

if (secure && fs.existsSync(keyLog)) {
  try {
    fs.unlinkSync(keyLog);
  } catch {}
}

console.log('\n== verdict ==');
console.log(`  TLS    : ${tlsVerdict()}`);
console.log(`  WebDAV : ${webdavText()}`);

function tlsVerdict() {
  if (!secure) return 'plain HTTP, nothing to negotiate';
  if (workingProfile === 'modern') return 'modern TLS works (TLS 1.2/1.3 with strong ciphers)';
  if (workingProfile === 'tls12') return 'maxes out at TLS 1.2 with strong ciphers';
  if (workingProfile === 'tls10') return 'only TLS 1.0 completes a handshake';
  if (workingProfile === 'legacy') return 'TLS 1.0/1.1/1.2 with legacy ciphers (SECLEVEL=0), i.e. old firmware';
  if (workingProfile === 'renegotiation') return 'TLS 1.2 with unsafe legacy renegotiation enabled';
  if (workingProfile === 'plain') return 'plain HTTP';
  return 'NO profile completed a handshake -> server-side problem';
}

function webdavText() {
  switch (webdavVerdict) {
    case 'webdav-ok':
      return 'confirmed: PROPFIND returned 207 Multi-Status';
    case 'webdav-auth':
      return 'WebDAV present, but it wants credentials (401/403 with a WWW-Authenticate header). '
        + 'Re-run with -u user -p password to confirm the listing.';
    case 'webdav-odd':
      return 'PROPFIND returned 207 but the body is not multistatus - unusual server, worth a look';
    case 'no-webdav':
      return 'the server explicitly refuses PROPFIND (405/501): this path is not a WebDAV collection';
    case 'web-server':
      return 'answered PROPFIND with an HTML error page: this is a web server or web UI, not a WebDAV path. '
        + 'Check the path (Nextcloud needs /remote.php/dav/files/<user>).';
    case 'not-found':
    case 'not-found-html':
      return '404: the path does not exist. Check the collection path, not just the host.';
    case 'redirect':
      return 'redirected: check the Location header above and use the final URL';
    default:
      return 'could not be determined from the response above';
  }
}

const tlsOk = !secure || (workingProfile !== null && workingProfile !== 'plain');
if (secure && !tlsOk) {
  console.log('  The server did not complete a handshake with ANY TLS profile. That is a');
  console.log('  server-side problem no client can work around. Fixes, in order:');
  console.log('    1. update the server firmware / TLS stack;');
  console.log('    2. terminate TLS in a modern reverse proxy (nginx/Caddy/Traefik) in front of it;');
  console.log('    3. use plain http:// if it is only reachable on your own network.');
  const openssl = opensslProbe();
  if (openssl.unavailable) {
    console.log('  (openssl is not installed, so no second opinion from s_client)');
  } else {
    console.log('\n== openssl s_client second opinion (TLS 1.0, SECLEVEL=0) ==');
    console.log(openssl.output.split('\n').map((line) => '  ' + line).join('\n'));
  }
} else if (secure && (workingProfile === 'legacy' || workingProfile === 'tls10' || workingProfile === 'renegotiation')) {
  console.log('  On KitKat: tick "Use old TLS (1.0/1.1)" for this server (the app also finds');
  console.log('  this by itself on a failed handshake, but the checkbox saves a round trip).');
} else if (secure && (workingProfile === 'modern' || workingProfile === 'tls12')) {
  console.log('  Modern TLS is fine, so a phone-side failure is about the certificate or the');
  console.log('  path, not the protocol: check "Accept self-signed certificates" and the URL.');
}
const webdavPresent = webdavVerdict === 'webdav-ok' || webdavVerdict === 'webdav-auth';
const tlsLooksModern = !secure || workingProfile === 'modern' || workingProfile === 'tls12';
if (webdavVerdict === 'webdav-auth') {
  console.log('  The server is WebDAV and TLS is fine (or not involved), but the listing is');
  console.log('  still unconfirmed. If you are comfortable with it, re-run with');
  console.log('  -u <user> -p <password> to get the definitive answer.');
  console.log('  Note: the password ends up in this shell\'s history, so clear it afterwards if');
  console.log('  that matters on this machine.');
} else if (webdavPresent && tlsLooksModern) {
  console.log('  Server, TLS and WebDAV all check out with the URL above. If the phone still');
  console.log('  cannot connect, the remaining suspects are the credentials and this app.');
  console.log('  Paste this output back and the failure can be narrowed down.');
} else if (webdavPresent && !tlsLooksModern) {
  console.log('  WebDAV itself is fine; only the TLS profile is old. Use the checkbox as above.');
} else if (!webdavPresent) {
  console.log('  The WebDAV part failed, so this is a URL or server-setup problem rather than');
  console.log('  a phone/TLS problem. Fix the path (or enable WebDAV) and re-run the probe.');
}
