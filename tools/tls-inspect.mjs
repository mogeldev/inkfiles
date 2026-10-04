// Records exactly what a TLS client offers, by listening for the ClientHello on a raw TCP
// socket and dumping it. No certificate is needed: the ClientHello arrives before any
// certificate is sent, so a plain socket is enough and nothing has to be generated.
//
// Point the app at this machine as a WebDAV server with an https:// address, e.g.
//   https://<this-machine-lan-ip>:8443/
// press Test, and the offered protocol versions / cipher suites / curves are printed here.
// The app will report a connection failure afterwards - that is expected, only the
// ClientHello matters.
//
// usage: node tools/tls-inspect.mjs [port]        # default 8443
import net from 'node:net';
import os from 'node:os';

const port = Number(process.argv[2] || 8443);

// Cipher suite id -> name, for the suites that matter to an Android 4.4 client.
const SUITE_NAMES = {
  0x0000: 'TLS_NULL_WITH_NULL_NULL',
  0x0004: 'RC4-MD5',
  0x0005: 'RC4-SHA',
  0x000a: 'DES-CBC3-SHA (3DES)',
  0x002f: 'AES128-SHA',
  0x0035: 'AES256-SHA',
  0x003c: 'AES128-SHA256',
  0x003d: 'AES256-SHA256',
  0x009c: 'AES128-GCM-SHA256',
  0x009d: 'AES256-GCM-SHA384',
  0xc009: 'ECDHE-ECDSA-AES128-CBC-SHA',
  0xc00a: 'ECDHE-ECDSA-AES256-CBC-SHA',
  0xc023: 'ECDHE-ECDSA-AES128-SHA256',
  0xc024: 'ECDHE-ECDSA-AES256-SHA384',
  0xc02b: 'ECDHE-ECDSA-AES128-GCM-SHA256',
  0xc02c: 'ECDHE-ECDSA-AES256-GCM-SHA384',
  0xcca9: 'ECDHE-ECDSA-CHACHA20-POLY1305',
  0xc013: 'ECDHE-RSA-AES128-CBC-SHA',
  0xc014: 'ECDHE-RSA-AES256-CBC-SHA',
  0xc027: 'ECDHE-RSA-AES128-SHA256',
  0xc028: 'ECDHE-RSA-AES256-SHA384',
  0xc02f: 'ECDHE-RSA-AES128-GCM-SHA256',
  0xc030: 'ECDHE-RSA-AES256-GCM-SHA384',
  0xcca8: 'ECDHE-RSA-CHACHA20-POLY1305',
  0x5600: 'TLS_FALLBACK_SCSV',
  0x00ff: 'TLS_EMPTY_RENEGOTIATION_INFO_SCSV',
};

const CURVE_NAMES = {
  1: 'sect163k1', 19: 'secp192r1', 21: 'secp224r1', 23: 'secp256r1 (P-256)',
  24: 'secp384r1 (P-384)', 25: 'secp521r1 (P-521)', 29: 'x25519', 30: 'x448',
  256: 'ffdhe2048', 257: 'ffdhe3072', 258: 'ffdhe4096', 259: 'ffdhe6144', 260: 'ffdhe8192',
};

const SIG_ALG_NAMES = {
  0x0401: 'rsa_pkcs1_sha256', 0x0501: 'rsa_pkcs1_sha384', 0x0601: 'rsa_pkcs1_sha512',
  0x0403: 'ecdsa_secp256r1_sha256', 0x0503: 'ecdsa_secp384r1_sha384', 0x0603: 'ecdsa_secp521r1_sha512',
  0x0201: 'rsa_pkcs1_sha1', 0x0203: 'ecdsa_sha1', 0x0804: 'rsa_pss_rsae_sha256',
  0x0805: 'rsa_pss_rsae_sha384', 0x0806: 'rsa_pss_rsae_sha512',
};

const EXTENSION_NAMES = {
  0: 'server_name', 5: 'status_request', 10: 'supported_groups', 11: 'ec_point_formats',
  13: 'signature_algorithms', 16: 'application_layer_protocol_negotiation', 18: 'signed_certificate_timestamp',
  21: 'padding', 23: 'extended_master_secret', 35: 'session_ticket', 43: 'supported_versions',
  45: 'psk_key_exchange_modes', 51: 'key_share', 65281: 'renegotiation_info',
};

const hex = (id) => '0x' + id.toString(16).padStart(4, '0');

function versionName(v) {
  if (v === 0x0300) return 'SSL 3.0';
  if (v === 0x0301) return 'TLS 1.0';
  if (v === 0x0302) return 'TLS 1.1';
  if (v === 0x0303) return 'TLS 1.2';
  if (v === 0x0304) return 'TLS 1.3';
  return hex(v);
}

/** Minimal ClientHello parser: enough to list versions, suites, curves and extensions. */
function parseClientHello(buffer) {
  const info = { recordVersion: buffer.readUInt16BE(1), extensions: [], suites: [], curves: [], sigAlgs: [] };
  // A two-byte header means OpenSSL took the SSL 2.0 compatibility path, which it only does
  // when no SNI hostname was set. This is the shape that makes a modern server refuse the
  // handshake before it is even parsed as TLS.
  if ((buffer[0] & 0x80) !== 0) {
    return {
      ...info,
      ssl2: true,
      error: 'SSLv2-format ClientHello (two byte record header) - OpenSSL sends this when no '
        + 'SNI hostname was set. Current servers reject it outright, and the device then reports '
        + 'the refusal as "SSL23_GET_SERVER_HELLO: unsupported protocol".',
    };
  }
  let pos = 5; // record header
  if (buffer.length < pos + 4 || buffer[pos] !== 0x01) return { ...info, error: 'not a ClientHello' };
  pos += 4; // handshake header (type + 3 byte length)
  if (pos + 2 > buffer.length) return { ...info, error: 'truncated ClientHello' };
  info.clientVersion = buffer.readUInt16BE(pos);
  pos += 2;
  if (pos + 32 > buffer.length) return { ...info, error: 'truncated ClientHello (random)' };
  pos += 32; // random
  if (pos >= buffer.length) return { ...info, error: 'truncated ClientHello (session id)' };
  const sessionIdLength = buffer[pos];
  pos += 1 + sessionIdLength;
  if (pos + 2 > buffer.length) return { ...info, error: 'truncated ClientHello (cipher length)' };
  const suiteLength = buffer.readUInt16BE(pos);
  pos += 2;
  if (pos + suiteLength > buffer.length) return { ...info, error: 'truncated ClientHello (cipher list)' };
  for (let i = 0; i + 1 < suiteLength; i += 2) {
    info.suites.push(buffer.readUInt16BE(pos + i));
  }
  pos += suiteLength;
  if (pos >= buffer.length) return { ...info, error: 'truncated ClientHello (compression)' };
  const compressionLength = buffer[pos];
  pos += 1 + compressionLength;
  if (pos + 2 > buffer.length) return info; // no extensions at all
  const extensionsLength = buffer.readUInt16BE(pos);
  pos += 2;
  // Clamp to what actually arrived: a ClientHello can be split across records.
  const end = Math.min(buffer.length, pos + extensionsLength);
  while (pos + 4 <= end) {
    const type = buffer.readUInt16BE(pos);
    const length = buffer.readUInt16BE(pos + 2);
    const bodyStart = pos + 4;
    const bodyEnd = Math.min(end, bodyStart + length);
    if (bodyStart > end) break;
    const body = buffer.subarray(bodyStart, bodyEnd);
    info.extensions.push(type);
    if (type === 10 && body.length >= 2) { // supported_groups
      const count = body.readUInt16BE(0);
      for (let i = 0; i < count && 2 + i * 2 + 1 < body.length; i++) {
        info.curves.push(body.readUInt16BE(2 + i * 2));
      }
    } else if (type === 13 && body.length >= 2) { // signature_algorithms
      const count = body.readUInt16BE(0);
      for (let i = 0; i < count && 2 + i * 2 + 1 < body.length; i++) {
        info.sigAlgs.push(body.readUInt16BE(2 + i * 2));
      }
    } else if (type === 43 && body.length >= 1) { // supported_versions (TLS 1.3 style)
      const count = body[0];
      info.supportedVersions = [];
      for (let i = 0; i < count && 1 + i * 2 + 1 < body.length; i++) {
        info.supportedVersions.push(body.readUInt16BE(1 + i * 2));
      }
    } else if (type === 0 && body.length >= 5) { // server_name
      try {
        const nameLength = body.readUInt16BE(3);
        info.sni = body.toString('utf8', 5, Math.min(body.length, 5 + nameLength));
      } catch {}
    }
    pos = bodyStart + length;
  }
  return info;
}

let connection = 0;
const server = net.createServer((socket) => {
  const id = ++connection;
  const chunks = [];
  let handled = false;
  const onData = (chunk) => {
    if (handled) return;
    chunks.push(chunk);
    const buffer = Buffer.concat(chunks);
    if (buffer.length > 64 * 1024) {
      console.log(`\n(connection #${id}: more than 64 KB without a complete record, giving up)`);
      handled = true;
      socket.destroy();
      return;
    }
    // Frame the record: an SSLv2-format hello has a two byte header with the high bit set on
    // the first byte, everything else has the usual five byte header. Getting this wrong means
    // waiting for bytes that will never arrive and reporting "closed before a full record".
    if ((buffer[0] & 0x80) !== 0) {
      if (buffer.length < 2) return;
      const ssl2Length = ((buffer[0] & 0x7f) << 8) | buffer[1];
      if (buffer.length < 2 + ssl2Length) return;
    } else {
      if (buffer.length < 5) return;
      const recordLength = buffer.readUInt16BE(3);
      if (buffer.length < 5 + recordLength) return;
    }
    handled = true;
    socket.removeListener('data', onData);
    try {
      const info = parseClientHello(buffer);
      console.log(`\n=== ClientHello #${id} from ${socket.remoteAddress} ===`);
      if (info.error) {
        console.log('  ' + info.error);
        return;
      }
      console.log(`  legacy version : ${versionName(info.clientVersion)}`);
      if (info.supportedVersions) {
        console.log(`  supported      : ${info.supportedVersions.map(versionName).join(', ')}`);
      } else {
        console.log('  supported      : (no supported_versions extension: client is pre-TLS 1.3)');
      }
      console.log(`  SNI            : ${info.sni || '(none!)'}`);
      console.log(`  cipher suites  : ${info.suites.length}`);
      for (const suite of info.suites) {
        console.log(`      ${hex(suite)} ${SUITE_NAMES[suite] || '(unknown to this script)'}`);
      }
      console.log(`  curves         : ${info.curves.map((c) => CURVE_NAMES[c] || hex(c)).join(', ') || '(none)'}`);
      console.log(`  sig algorithms : ${info.sigAlgs.map((s) => SIG_ALG_NAMES[s] || hex(s)).join(', ') || '(none!)'}`);
      console.log(`  extensions     : ${info.extensions.map((e) => `${e}(${EXTENSION_NAMES[e] || '?'})`).join(', ')}`);
    } catch (e) {
      // A malformed record must never take the listener down.
      console.log(`\n=== ClientHello #${id} from ${socket.remoteAddress} ===`);
      console.log('  could not parse: ' + e.message);
    } finally {
      // No certificate is presented, so the device reports a failure - that is expected and
      // is the whole point: the ClientHello has already been recorded.
      socket.destroy();
    }
  };
  socket.on('data', onData);
  socket.on('error', () => {});
  socket.on('close', () => {
    if (!handled) {
      console.log(`\n(connection #${id} closed before a full record arrived)`);
    }
  });
});

server.listen(port, '0.0.0.0', () => {
  console.log(`ClientHello inspector listening on 0.0.0.0:${port}`);
  console.log('Set one of these LAN addresses as a WebDAV server in the app, with an https:// URL:');
  for (const entries of Object.values(os.networkInterfaces())) {
    for (const entry of entries || []) {
      if (entry.family === 'IPv4' && !entry.internal) {
        console.log(`  https://${entry.address}:${port}/`);
      }
    }
  }
  console.log('Press Test in the app. The handshake will fail on purpose; only the ClientHello matters.');
});
