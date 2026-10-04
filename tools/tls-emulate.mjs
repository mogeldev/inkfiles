// Sends hand-built ClientHellos to a real TLS server and reports the raw response, so a
// client that cannot complete a handshake can be explained from the server's side instead of
// guessed at.
//
// The point is fidelity: a Node or browser ClientHello is nothing like the one Android 4.4's
// OpenSSL 1.0.1e sends, so "it works from my PC" proves very little. Each variant here is a
// ClientHello Android 4.4 could actually produce, plus variants that isolate one difference
// at a time (TLS 1.2 suites present or absent, SNI present or absent, SHA-1-only signature
// algorithms, and so on).
//
// usage: node tools/tls-emulate.mjs <host> [port]
import net from 'node:net';
import tls from 'node:tls';
import crypto from 'node:crypto';

const HOST = process.argv[2];
if (!HOST) {
  console.error('usage: node tools/tls-emulate.mjs <host> [port]');
  process.exit(2);
}
const PORT = Number(process.argv[3] || 443);
const TIMEOUT = 8000;

const u8 = (n) => Buffer.from([n & 0xff]);
const u16 = (n) => {
  const b = Buffer.alloc(2);
  b.writeUInt16BE(n & 0xffff);
  return b;
};
const u24 = (n) => Buffer.from([(n >> 16) & 0xff, (n >> 8) & 0xff, n & 0xff]);
const vec8 = (buf) => Buffer.concat([u8(buf.length), buf]);
const vec16 = (buf) => Buffer.concat([u16(buf.length), buf]);
const ext = (type, body) => Buffer.concat([u16(type), vec16(body)]);

// Cipher suites an Android 4.4 (OpenSSL 1.0.1e) socket knows, in the order the platform
// reports them. The first block is what a TLS 1.0-capable socket offers; the GCM pair is
// only usable once TLS 1.2 is enabled, which is the whole question here.
const ANDROID_LEGACY_SUITES = [
  0xc009, // ECDHE-ECDSA-AES128-SHA
  0xc00a, // ECDHE-ECDSA-AES256-SHA
  0xc013, // ECDHE-RSA-AES128-SHA
  0xc014, // ECDHE-RSA-AES256-SHA
  0x0033, // DHE-RSA-AES128-SHA
  0x0039, // DHE-RSA-AES256-SHA
  0x0032, // DHE-DSS-AES128-SHA
  0x0038, // DHE-DSS-AES256-SHA
  0x002f, // AES128-SHA
  0x0035, // AES256-SHA
  0x000a, // DES-CBC3-SHA (3DES)
  0x0005, // RC4-SHA
  0x0004, // RC4-MD5
];
const ANDROID_TLS12_SUITES = [
  0xc02b, // ECDHE-ECDSA-AES128-GCM-SHA256
  0xc02c, // ECDHE-ECDSA-AES256-GCM-SHA384
];
const SCSV_RENEGOTIATION = 0x00ff;

// OpenSSL 1.0.1e announces SHA-1 based schemes first and walks up the SHA-2 family.
const SIG_ALGS_FULL = [
  0x0201, 0x0202, 0x0203, // rsa/dsa/ecdsa + SHA-1
  0x0401, 0x0402, 0x0403, // + SHA-256
  0x0501, 0x0502, 0x0503, // + SHA-384
  0x0601, 0x0602, 0x0603, // + SHA-512
];
const SIG_ALGS_SHA1_ONLY = [0x0201, 0x0202, 0x0203];
const CURVES_ANDROID = [23, 24, 25]; // P-256, P-384, P-521

const SUITE_NAMES = {
  0x0004: 'RC4-MD5', 0x0005: 'RC4-SHA', 0x000a: '3DES-CBC-SHA',
  0x002f: 'AES128-SHA', 0x0032: 'DHE-DSS-AES128-SHA', 0x0033: 'DHE-RSA-AES128-SHA',
  0x0035: 'AES256-SHA', 0x0038: 'DHE-DSS-AES256-SHA', 0x0039: 'DHE-RSA-AES256-SHA',
  0x003c: 'AES128-SHA256', 0x003d: 'AES256-SHA256',
  0xc009: 'ECDHE-ECDSA-AES128-SHA', 0xc00a: 'ECDHE-ECDSA-AES256-SHA',
  0xc013: 'ECDHE-RSA-AES128-SHA', 0xc014: 'ECDHE-RSA-AES256-SHA',
  0xc023: 'ECDHE-ECDSA-AES128-SHA256', 0xc024: 'ECDHE-ECDSA-AES256-SHA384',
  0xc027: 'ECDHE-RSA-AES128-SHA256', 0xc028: 'ECDHE-RSA-AES256-SHA384',
  0xc02b: 'ECDHE-ECDSA-AES128-GCM-SHA256', 0xc02c: 'ECDHE-ECDSA-AES256-GCM-SHA384',
  0xc02f: 'ECDHE-RSA-AES128-GCM-SHA256', 0xc030: 'ECDHE-RSA-AES256-GCM-SHA384',
  0xcca8: 'ECDHE-RSA-CHACHA20-POLY1305', 0xcca9: 'ECDHE-ECDSA-CHACHA20-POLY1305',
  0x1301: 'AES128-GCM-SHA256 (TLS1.3)', 0x1302: 'AES256-GCM-SHA384 (TLS1.3)',
  0x1303: 'CHACHA20-POLY1305 (TLS1.3)',
  0x00ff: 'TLS_EMPTY_RENEGOTIATION_INFO_SCSV',
};

const ALERTS = {
  0: 'close_notify', 10: 'unexpected_message', 20: 'bad_record_mac', 22: 'record_overflow',
  40: 'handshake_failure', 42: 'bad_certificate', 43: 'unsupported_certificate',
  44: 'certificate_revoked', 45: 'certificate_expired', 46: 'certificate_unknown',
  47: 'illegal_parameter', 48: 'unknown_ca', 49: 'access_denied', 50: 'decode_error',
  51: 'decrypt_error', 70: 'protocol_version', 71: 'insufficient_security', 80: 'internal_error',
  86: 'inappropriate_fallback', 90: 'user_canceled', 100: 'no_renegotiation',
  109: 'missing_extension', 110: 'unsupported_extension', 112: 'unrecognized_name',
  113: 'bad_certificate_status_response', 115: 'unknown_psk_identity',
  116: 'certificate_required', 120: 'no_application_protocol',
};

function versionName(v) {
  switch (v) {
    case 0x0300: return 'SSL 3.0';
    case 0x0301: return 'TLS 1.0';
    case 0x0302: return 'TLS 1.1';
    case 0x0303: return 'TLS 1.2';
    case 0x0304: return 'TLS 1.3';
    case 0x0000: return 'unset (0x0000)';
    default: return '0x' + v.toString(16).padStart(4, '0');
  }
}

function buildClientHello(v) {
  const suites = v.suites.slice();
  if (v.scsv) suites.push(SCSV_RENEGOTIATION);
  const extensions = [];
  if (v.sni) {
    const name = Buffer.from(HOST, 'utf8');
    const entry = Buffer.concat([u8(0), u16(name.length), name]);
    extensions.push(ext(0, Buffer.concat([u16(entry.length), entry])));
  }
  if (v.curves) extensions.push(ext(10, vec16(Buffer.concat(v.curves.map(u16)))));
  extensions.push(ext(11, Buffer.from([1, 0]))); // ec_point_formats: uncompressed only
  if (v.sigAlgs) extensions.push(ext(13, vec16(Buffer.concat(v.sigAlgs.map(u16)))));
  extensions.push(ext(0x23, Buffer.alloc(0))); // session_ticket
  extensions.push(ext(0xff01, Buffer.from([0]))); // renegotiation_info
  const body = Buffer.concat([
    u16(v.clientVersion),
    crypto.randomBytes(32),
    vec8(crypto.randomBytes(32)),
    vec16(Buffer.concat(suites.map(u16))),
    Buffer.from([1, 0]), // compression: null only
    vec16(Buffer.concat(extensions)),
  ]);
  const handshake = Buffer.concat([u8(1), u24(body.length), body]);
  return Buffer.concat([u8(0x16), u16(v.recordVersion), u16(handshake.length), handshake]);
}

/**
 * Builds the SSL 2.0-compatible ClientHello that OpenSSL 1.0.1e sends when ssl2_compat is
 * still set - which it is unless the app has put a hostname in the TLS extensions. The
 * handshake is version 3.0/3.1/3.2/3.3 in a two byte header, and the cipher specs are three
 * bytes each, so no modern server parses it as TLS at all.
 */
function buildSsl2Hello(v) {
  const specs = Buffer.concat(v.suites.map((s) => Buffer.from([0x00, (s >> 8) & 0xff, s & 0xff])));
  const challenge = crypto.randomBytes(32);
  const body = Buffer.concat([
    u8(1), // SSL2_MT_CLIENT_HELLO
    u8(0x03), u8(v.ssl2Minor), // version_major, version_minor
    u16(specs.length),
    specs,
    u16(0), // session id length
    u16(challenge.length),
    challenge,
  ]);
  return Buffer.concat([Buffer.from([0x80 | ((body.length >> 8) & 0xff), body.length & 0xff]), body]);
}

/**
 * Replays the version/format mapping that OpenSSL 1.0.1e's ssl23_get_server_hello applies to
 * a response, and returns the error the device would surface. This is what turns a server's
 * alert into whatever the app's dialog actually shows.
 */
function clientVerdict(buffer, enabled) {
  if (buffer.length < 7) return 'response too short to classify';
  const p = buffer;
  // SSLv2 ServerHello is recognised by shape, then rejected because SSLv2 is not compiled in.
  if ((p[0] & 0x80) && p[2] === 4 && p[5] === 0 && p[6] === 2) {
    return 'SSL_R_UNSUPPORTED_PROTOCOL (102): SSLv2 ServerHello, SSLv2 not compiled in';
  }
  const isServerHello = p[0] === 0x16 && p[5] === 2;
  const isAlert = p[0] === 0x15 && p[3] === 0 && p[4] === 2;
  if (p[1] !== 0x03 || p[2] > 3 || !(isServerHello || isAlert)) {
    return 'SSL_R_UNKNOWN_PROTOCOL (0x10c)';
  }
  const key = ['ssl3', 'tls10', 'tls11', 'tls12'][p[2]];
  if (!enabled[key]) {
    return `SSL_R_UNSUPPORTED_PROTOCOL (102): response record is ${versionName(0x0300 | p[2])}, not an enabled protocol`;
  }
  if (isAlert && p[5] !== 1) {
    return `sslv3 alert ${ALERTS[p[6]] || p[6]} (${1000 + p[6]})`;
  }
  return 'accepted as ServerHello';
}

/** Parses whatever the server sent back: a ServerHello, a fatal alert, or neither. */
function describeResponse(buffer) {
  if (buffer.length === 0) return { kind: 'nothing', note: 'no response before the timeout' };
  if (buffer.length < 5) return { kind: 'short', note: buffer.toString('hex') };
  const recordType = buffer[0];
  const recordVersion = buffer.readUInt16BE(1);
  const recordLength = buffer.readUInt16BE(3);
  const base = { recordType, recordVersion, recordLength, hex: buffer.subarray(0, 16).toString('hex') };
  if (recordType === 0x15) {
    // Alert: level and description are the two bytes of the fragment.
    const level = buffer.length >= 6 ? buffer[5] : null;
    const description = buffer.length >= 7 ? buffer[6] : null;
    return {
      ...base,
      kind: 'alert',
      level,
      description,
      alert: description === null ? '?' : ALERTS[description] || 'unknown alert ' + description,
      fatal: level === 2,
    };
  }
  if (recordType === 0x16 && buffer.length >= 6 && buffer[5] === 0x02) {
    const serverVersion = buffer.length >= 11 ? buffer.readUInt16BE(9) : null;
    // record header 5 + handshake header 4 + version 2 + random 32 = 43, then the session id.
    const sessionIdLength = buffer.length >= 44 ? buffer[43] : 0;
    const cipherOffset = 44 + sessionIdLength;
    const cipher = buffer.length >= cipherOffset + 2 ? buffer.readUInt16BE(cipherOffset) : null;
    // A TLS 1.3 ServerHello keeps legacy_version 0x0303 and carries supported_versions (43).
    let realVersion = serverVersion;
    let pos = cipherOffset + 3; // cipher suite + compression method
    if (buffer.length >= pos + 2) {
      const extTotal = buffer.readUInt16BE(pos);
      pos += 2;
      const end = Math.min(buffer.length, pos + extTotal);
      while (pos + 4 <= end) {
        const type = buffer.readUInt16BE(pos);
        const length = buffer.readUInt16BE(pos + 2);
        if (type === 43 && length >= 2) realVersion = buffer.readUInt16BE(pos + 4);
        pos += 4 + length;
      }
    }
    return {
      ...base,
      kind: 'serverhello',
      serverVersion,
      version: realVersion,
      cipher,
      cipherName: SUITE_NAMES[cipher] || '0x' + (cipher || 0).toString(16),
    };
  }
  if (recordType === 0x16) {
    return { ...base, kind: 'handshake-other', handshakeType: buffer[5] };
  }
  return { ...base, kind: 'not-tls' };
}

function probe(name, hello) {
  return new Promise((resolve) => {
    const socket = net.connect({ host: HOST, port: PORT });
    const chunks = [];
    let done = false;
    const finish = (note) => {
      if (done) return;
      done = true;
      socket.destroy();
      const raw = Buffer.concat(chunks);
      resolve({ name, ...describeResponse(raw), note, raw });
    };
    socket.setTimeout(TIMEOUT);
    socket.on('connect', () => socket.write(hello));
    socket.on('data', (chunk) => {
      chunks.push(chunk);
      const buffer = Buffer.concat(chunks);
      if (buffer.length >= 5) {
        // Take the whole first record, then stop: alerts are 2 bytes of payload, a
        // ServerHello is one record. Anything more is the server's problem, not ours.
        if (buffer.length >= 5 + buffer.readUInt16BE(3)) finish();
      }
    });
    socket.on('timeout', () => finish('timed out after ' + TIMEOUT + 'ms'));
    socket.on('error', (e) => finish('socket error: ' + e.message));
    socket.on('close', () => finish());
  });
}

const VARIANTS = [
  {
    name: 'android-4.4 (TLS1.0-1.2, +GCM)',
    note: 'what the app should be sending',
    hello: () => buildClientHello({
      recordVersion: 0x0301, clientVersion: 0x0303,
      suites: [...ANDROID_LEGACY_SUITES, ...ANDROID_TLS12_SUITES], scsv: true,
      sni: true, curves: CURVES_ANDROID, sigAlgs: SIG_ALGS_FULL,
    }),
  },
  {
    name: 'android-4.4 (no GCM suites)',
    note: 'the socket if TLS 1.2 never got enabled',
    hello: () => buildClientHello({
      recordVersion: 0x0301, clientVersion: 0x0303,
      suites: ANDROID_LEGACY_SUITES, scsv: true,
      sni: true, curves: CURVES_ANDROID, sigAlgs: SIG_ALGS_FULL,
    }),
  },
  {
    name: 'android-4.4 (TLS 1.0 only)',
    note: 'the socket if only TLS 1.0 got enabled',
    hello: () => buildClientHello({
      recordVersion: 0x0301, clientVersion: 0x0301,
      suites: ANDROID_LEGACY_SUITES, scsv: true,
      sni: true, curves: CURVES_ANDROID, sigAlgs: null,
    }),
  },
  {
    name: 'android-4.4 (no SNI)',
    note: 'if the app fails to put the host in the ClientHello',
    hello: () => buildClientHello({
      recordVersion: 0x0301, clientVersion: 0x0303,
      suites: [...ANDROID_LEGACY_SUITES, ...ANDROID_TLS12_SUITES], scsv: true,
      sni: false, curves: CURVES_ANDROID, sigAlgs: SIG_ALGS_FULL,
    }),
  },
  {
    name: 'android-4.4 (SHA-1 sigalgs only)',
    note: 'Go refuses SHA-1 signatures since 1.18',
    hello: () => buildClientHello({
      recordVersion: 0x0301, clientVersion: 0x0303,
      suites: [...ANDROID_LEGACY_SUITES, ...ANDROID_TLS12_SUITES], scsv: true,
      sni: true, curves: CURVES_ANDROID, sigAlgs: SIG_ALGS_SHA1_ONLY,
    }),
  },
  {
    name: 'android-4.4 (no sigalgs ext)',
    note: 'a client too old to announce signature algorithms',
    hello: () => buildClientHello({
      recordVersion: 0x0301, clientVersion: 0x0303,
      suites: [...ANDROID_LEGACY_SUITES, ...ANDROID_TLS12_SUITES], scsv: true,
      sni: true, curves: CURVES_ANDROID, sigAlgs: null,
    }),
  },
  {
    name: 'android-4.4 (P-256 curve only)',
    note: 'isolates the curve list',
    hello: () => buildClientHello({
      recordVersion: 0x0301, clientVersion: 0x0303,
      suites: [...ANDROID_LEGACY_SUITES, ...ANDROID_TLS12_SUITES], scsv: true,
      sni: true, curves: [23], sigAlgs: SIG_ALGS_FULL,
    }),
  },
  {
    name: 'android-4.4 (GCM suites only)',
    note: 'the exact intersection with this server',
    hello: () => buildClientHello({
      recordVersion: 0x0301, clientVersion: 0x0303,
      suites: ANDROID_TLS12_SUITES, scsv: true,
      sni: true, curves: CURVES_ANDROID, sigAlgs: SIG_ALGS_FULL,
    }),
  },
  {
    name: 'android-4.4 SSLv2-compat hello',
    note: 'what OpenSSL sends when no SNI hostname is set',
    hello: () => buildSsl2Hello({ suites: [...ANDROID_LEGACY_SUITES, ...ANDROID_TLS12_SUITES], ssl2Minor: 3 }),
  },
  {
    name: 'android-4.4 SSLv2-compat (SSL3 max)',
    note: 'same, with the hello advertising SSL 3.0',
    hello: () => buildSsl2Hello({ suites: ANDROID_LEGACY_SUITES, ssl2Minor: 0 }),
  },
];

/** Control: a modern client, to prove the server is up and what it wants. */
function probeNodeDefault() {
  return new Promise((resolve) => {
    const socket = tls.connect({
      host: HOST, port: PORT, servername: HOST,
      minVersion: 'TLSv1.2', maxVersion: 'TLSv1.2',
      rejectUnauthorized: false,
    });
    let done = false;
    const finish = (result) => {
      if (done) return;
      done = true;
      socket.destroy();
      resolve(result);
    };
    socket.setTimeout(TIMEOUT, () => finish({ kind: 'nothing', note: 'timed out' }));
    socket.on('secureConnect', () => finish({
      kind: 'serverhello',
      version: socket.getProtocol(),
      cipherName: socket.getCipher() ? socket.getCipher().name : '?',
      note: 'modern control client',
    }));
    socket.on('error', (e) => finish({ kind: 'error', note: e.message }));
  });
}

console.log(`Probing ${HOST}:${PORT} with Android 4.4-shaped ClientHellos\n`);
const results = [];
for (const variant of VARIANTS) {
  const result = await probe(variant.name, variant.hello());
  results.push({ ...result, note: result.note || variant.note });
  const verdict = result.kind === 'serverhello'
    ? `SERVER HELLO  version=${versionName(result.version)} cipher=${result.cipherName}`
    : result.kind === 'alert'
      ? `FATAL ALERT ${result.description} (${result.alert}) in a ${versionName(result.recordVersion)} record`
      : `${result.kind.toUpperCase()} ${result.note || ''}`;
  console.log(`${variant.name.padEnd(34)} -> ${verdict}`);
  console.log(`${' '.repeat(34)}    record: type=0x${(result.recordType ?? 0).toString(16)} version=${versionName(result.recordVersion ?? 0)} bytes=${result.hex || ''}`);
  // What the device itself would say about this response, given the protocols the app enabled.
  const modern = clientVerdict(result.raw, { ssl3: false, tls10: true, tls11: true, tls12: true });
  console.log(`${' '.repeat(34)}    app MODERN would report: ${modern}`);
  const legacy = clientVerdict(result.raw, { ssl3: true, tls10: true, tls11: true, tls12: true });
  if (legacy !== modern) {
    console.log(`${' '.repeat(34)}    app LEGACY would report: ${legacy}`);
  }
}
const control = await probeNodeDefault();
console.log(`\n${'modern control (TLS 1.2)'.padEnd(34)} -> ${control.kind === 'serverhello' ? `SERVER HELLO version=${control.version} cipher=${control.cipherName}` : `${control.kind}: ${control.note}`}`);

// The interception test: does the same ClientHello get a different answer twice, or does a
// plain HTTP request to port 443 get anything other than a TLS record?
console.log('\nSummary of what the server needs, as measured above:');
const accepted = results.filter((r) => r.kind === 'serverhello');
const alerts = results.filter((r) => r.kind === 'alert');
if (accepted.length) {
  console.log('  accepted: ' + accepted.map((r) => r.name).join(', '));
}
if (alerts.length) {
  const byAlert = new Map();
  for (const a of alerts) {
    const key = `${a.description}/${a.alert} in a ${versionName(a.recordVersion)} record`;
    byAlert.set(key, [...(byAlert.get(key) || []), a.name]);
  }
  for (const [key, names] of byAlert) {
    console.log(`  refused with ${key}: ${names.join(', ')}`);
  }
}
