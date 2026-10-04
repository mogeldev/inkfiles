// Sanity checks the built APK without spawning other programs: it reads the zip, inspects
// the packed AndroidManifest.xml bytes and scans every dex for the classes the app needs.
//
// This guard exists because reflection-based wiring once silently dropped a transport class
// from the build, producing an APK that looked fine but crashed on launch.
//
// usage: node verify-apk.mjs <apk> [bundled-jar...]
import fs from 'node:fs';
import path from 'node:path';
import zlib from 'node:zlib';
import { fileURLToPath } from 'node:url';

const apk = process.argv[2];
const bundledJars = process.argv.slice(3);
if (!apk) {
  console.error('usage: node verify-apk.mjs <apk> [bundled-jar...]');
  process.exit(2);
}

const buffer = fs.readFileSync(apk);
const problems = [];
const notes = [];

// ---------------------------------------------------------------- zip reading
function readCentralDirectory(buf) {
  // Find the end-of-central-directory record by scanning backwards.
  let eocd = -1;
  for (let i = buf.length - 22; i >= 0 && i > buf.length - 66000; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) {
      eocd = i;
      break;
    }
  }
  if (eocd < 0) throw new Error('not a zip file (no end-of-central-directory record)');
  const count = buf.readUInt16LE(eocd + 10);
  let offset = buf.readUInt32LE(eocd + 16);
  const entries = new Map();
  for (let i = 0; i < count; i++) {
    if (buf.readUInt32LE(offset) !== 0x02014b50) throw new Error('broken central directory');
    const method = buf.readUInt16LE(offset + 10);
    const compressedSize = buf.readUInt32LE(offset + 20);
    const nameLength = buf.readUInt16LE(offset + 28);
    const extraLength = buf.readUInt16LE(offset + 30);
    const commentLength = buf.readUInt16LE(offset + 32);
    const localOffset = buf.readUInt32LE(offset + 42);
    const name = buf.toString('utf8', offset + 46, offset + 46 + nameLength);
    entries.set(name, { method, compressedSize, localOffset });
    offset += 46 + nameLength + extraLength + commentLength;
  }
  return entries;
}

function readEntry(buf, entries, name) {
  const entry = entries.get(name);
  if (!entry) return null;
  const local = entry.localOffset;
  if (buf.readUInt32LE(local) !== 0x04034b50) throw new Error('broken local header for ' + name);
  const nameLength = buf.readUInt16LE(local + 26);
  const extraLength = buf.readUInt16LE(local + 28);
  const start = local + 30 + nameLength + extraLength;
  const data = buf.subarray(start, start + entry.compressedSize);
  if (entry.method === 0) return data;
  if (entry.method === 8) return zlib.inflateRawSync(data);
  throw new Error(`unsupported compression method ${entry.method} for ${name}`);
}

const entries = readCentralDirectory(buffer);

// ------------------------------------------------------- binary manifest parse
/** Pulls the UTF-16 string pool and every element/attribute name out of binary XML. */
function parseBinaryXml(data) {
  if (data.readUInt16LE(0) !== 0x0003) {
    throw new Error('AndroidManifest.xml is not in binary XML form');
  }
  const strings = [];
  const elements = [];
  let offset = 8;
  while (offset + 8 <= data.length) {
    const type = data.readUInt16LE(offset);
    const headerSize = data.readUInt16LE(offset + 2);
    const chunkSize = data.readUInt32LE(offset + 4);
    if (chunkSize <= 0 || offset + chunkSize > data.length) break;
    if (type === 0x0001) { // string pool
      const stringCount = data.readUInt32LE(offset + 8);
      const flags = data.readUInt32LE(offset + 16);
      const stringsStart = data.readUInt32LE(offset + 20);
      const utf8 = (flags & (1 << 8)) !== 0;
      const offsetsBase = offset + headerSize;
      for (let i = 0; i < stringCount; i++) {
        const stringOffset = stringsStart + offset + data.readUInt32LE(offsetsBase + i * 4);
        if (utf8) {
          // UTF-8 pools store two lengths before the bytes.
          let cursor = stringOffset;
          let length = data[cursor++];
          if (length & 0x80) {
            length = ((length & 0x7f) << 8) | data[cursor++];
          }
          let byteLength = data[cursor++];
          if (byteLength & 0x80) {
            byteLength = ((byteLength & 0x7f) << 8) | data[cursor++];
          }
          strings.push(data.toString('utf8', cursor, cursor + byteLength));
        } else {
          let cursor = stringOffset;
          let length = data.readUInt16LE(cursor);
          cursor += 2;
          if (length & 0x8000) {
            length = ((length & 0x7fff) << 16) | data.readUInt16LE(cursor);
            cursor += 2;
          }
          strings.push(data.toString('utf16le', cursor, cursor + length * 2));
        }
      }
    } else if (type === 0x0102) { // start element
      const nameIndex = data.readUInt32LE(offset + 20);
      const attributeCount = data.readUInt16LE(offset + 28);
      const attributes = {};
      let attributeOffset = offset + 36;
      for (let i = 0; i < attributeCount; i++) {
        const attributeName = strings[data.readUInt32LE(attributeOffset + 4)];
        const rawValueIndex = data.readUInt32LE(attributeOffset + 8);
        const typedValue = data.readUInt32LE(attributeOffset + 16);
        const valueType = data[attributeOffset + 19];
        let value = rawValueIndex !== 0xffffffff ? strings[rawValueIndex] : null;
        if (value == null || value === undefined) value = String(typedValue);
        attributes[attributeName] = value;
        attributeOffset += 20;
      }
      elements.push({ name: strings[nameIndex], attributes });
    }
    offset += chunkSize;
  }
  return { strings, elements };
}

const manifestEntry = readEntry(buffer, entries, 'AndroidManifest.xml');
if (!manifestEntry) {
  problems.push('apk: AndroidManifest.xml is missing');
} else {
  let manifest = null;
  try {
    manifest = parseBinaryXml(manifestEntry);
  } catch (e) {
    problems.push('apk: cannot parse AndroidManifest.xml: ' + e.message);
  }
  if (manifest) {
    const find = (elementName) => manifest.elements.find((element) => element.name === elementName);
    const application = find('application');
    const usesSdk = find('uses-sdk');
    const manifestRoot = find('manifest');
    const activities = manifest.elements.filter((element) => element.name === 'activity');
    const permissions = manifest.elements
      .filter((element) => element.name === 'uses-permission')
      .map((element) => element.attributes['name']);

    if (!manifestRoot || manifestRoot.attributes['package'] !== 'com.dsh.inkfiles') {
      problems.push('manifest: package is not com.dsh.inkfiles');
    }
    if (!usesSdk || usesSdk.attributes['minSdkVersion'] !== '19') {
      problems.push('manifest: minSdkVersion is not 19 (Android 4.4.2)');
    }
    if (!usesSdk || usesSdk.attributes['targetSdkVersion'] !== '19') {
      problems.push('manifest: targetSdkVersion is not 19');
    }
    if (!application || !/InkfilesApp/.test(application.attributes['name'] || '')) {
      // Without this the HTTP transport is never registered and the app cannot reach a server.
      problems.push('manifest: android:name=".InkfilesApp" is missing from <application>');
    }
    if (!activities.some((activity) => /MainActivity/.test(activity.attributes['name'] || ''))) {
      problems.push('manifest: MainActivity is not declared');
    }
    if (!permissions.includes('android.permission.INTERNET')) {
      problems.push('manifest: INTERNET permission is missing');
    }
    if (!permissions.includes('android.permission.WRITE_EXTERNAL_STORAGE')) {
      problems.push('manifest: WRITE_EXTERNAL_STORAGE permission is missing');
    }
    notes.push(`manifest: ${permissions.length} permissions, ${activities.length} activities`);
  }
}

// ---------------------------------------------------------------- dex contents
const REQUIRED_CLASSES = [
  'Lcom/dsh/inkfiles/MainActivity;',
  'Lcom/dsh/inkfiles/ConnectActivity;',
  'Lcom/dsh/inkfiles/ServersActivity;',
  'Lcom/dsh/inkfiles/ViewerActivity;',
  'Lcom/dsh/inkfiles/SettingsActivity;',
  'Lcom/dsh/inkfiles/FilesProvider;',
  'Lcom/dsh/inkfiles/InkfilesApp;',
  'Lcom/dsh/inkfiles/android/FileListAdapter;',
  'Lcom/dsh/inkfiles/android/HomeAdapter;',
  'Lcom/dsh/inkfiles/android/CrumbBar;',
  'Lcom/dsh/inkfiles/android/TransferPanel;',
  'Lcom/dsh/inkfiles/android/StorageGaugeView;',
  'Lcom/dsh/inkfiles/android/AppDialogs;',
  'Lcom/dsh/inkfiles/android/EinkRefresh;',
  'Lcom/dsh/inkfiles/android/HttpUrlTransport;',
  'Lcom/dsh/inkfiles/android/StorageUtil;',
  'Lcom/dsh/inkfiles/android/ZoomImageView;',
  'Lcom/dsh/inkfiles/dav/DavClient;',
  'Lcom/dsh/inkfiles/dav/DavParser;',
  'Lcom/dsh/inkfiles/dav/SslCompat;',
  'Lcom/dsh/inkfiles/dav/BcTlsTransport;',
  'Lcom/dsh/inkfiles/dav/BcTlsClient;',
  'Lorg/bouncycastle/crypto/tls/TlsClientProtocol;',
  'Lorg/bouncycastle/crypto/tls/DefaultTlsClient;',
  'Lcom/dsh/inkfiles/fs/LocalFileSystem;',
  'Lcom/dsh/inkfiles/fs/WebDavFileSystem;',
  'Lcom/dsh/inkfiles/fs/SmbFileSystem;',
];

const dexNames = [...entries.keys()].filter((name) => /^classes\d*\.dex$/.test(name)).sort();
if (dexNames.length === 0) {
  problems.push('apk: no classes.dex packed');
}

// ------------------------------------------------------------ API 19 guard
// javac cannot catch this class of mistake: with `--release 8` it resolves java.* and javax.*
// against the desktop JDK's Java 8 API, while the app has to run on API 19. A type that does
// not exist there fails at runtime with NoClassDefFoundError - or, worse on Dalvik, with a
// VerifyError raised while the class is being loaded, which a try/catch inside that same class
// cannot catch. Both javax.net.ssl.SNIHostName and java.lang.String.join were written into
// this app by hand before this check existed, so it is checked mechanically now.
const GATED_TYPES = new Set([
  // Referenced only from SslCompat.SniSetter, a separate class that is loaded only when
  // SslCompat.hasSniClass() says the type exists.
  'javax/net/ssl/SNIHostName',
  'javax/net/ssl/SNIServerName',
]);
// Android has no JNDI. BouncyCastle's LDAP certificate-store helper refers to it, but that
// class is never loaded: the app uses only the lightweight TLS client and its primitives.
const UNREACHABLE_PREFIXES = ['javax/naming/'];
// Classes the app ships from a bundled jar count as present, so a library's own internal
// references are not reported as missing platform API.
const bundledTypes = new Set();
for (const jar of bundledJars) {
  try {
    for (const name of readCentralDirectory(fs.readFileSync(jar)).keys()) {
      if (name.endsWith('.class')) bundledTypes.add(name.slice(0, -'.class'.length));
    }
  } catch (e) {
    problems.push(`bundled jar ${jar} could not be read: ${e.message}`);
  }
}
const TYPE_PATTERN = /L([A-Za-z0-9_$]+(?:\/[A-Za-z0-9_$]+)+);/g;

let api19Types = null;
try {
  const here = path.dirname(fileURLToPath(import.meta.url));
  const jarPath = path.join(here, 'android-sdk', 'platforms', 'android-19', 'android.jar');
  if (fs.existsSync(jarPath)) {
    api19Types = new Set();
    for (const name of readCentralDirectory(fs.readFileSync(jarPath)).keys()) {
      if (name.endsWith('.class')) api19Types.add(name.slice(0, -'.class'.length));
    }
  } else {
    notes.push('api 19 guard skipped: platforms/android-19/android.jar not found');
  }
} catch (e) {
  notes.push(`api 19 guard skipped: ${e.message}`);
}

for (const dexName of dexNames) {
  const dex = readEntry(buffer, entries, dexName);
  const text = dex.toString('latin1');
  for (const required of [...REQUIRED_CLASSES]) {
    if (text.includes(required)) {
      REQUIRED_CLASSES.splice(REQUIRED_CLASSES.indexOf(required), 1);
    }
  }
  // The dex header carries "035" plus a NUL byte; aapt2/d8 may also write "035\0" after
  // a magic-only header, so compare the printable version string.
  const versionText = dex.subarray(4, 8).toString('latin1').replace(/\0/g, '');
  if (versionText !== '035') {
    problems.push(`${dexName}: dex version is ${JSON.stringify(versionText)}, expected 035`);
  }
  if (text.includes('invoke-custom')) {
    problems.push(`${dexName}: contains invoke-custom, which Android 4.4 cannot run`);
  }
  if (api19Types) {
    const reported = new Set();
    for (const match of text.matchAll(TYPE_PATTERN)) {
      const type = match[1];
      if (reported.has(type) || GATED_TYPES.has(type) || api19Types.has(type)
          || bundledTypes.has(type)) {
        continue;
      }
      // Only the namespaces Android itself provides are judged: the app bundles no libraries,
      // so anything else here would be its own class.
      if (!/^(java|javax|android|org|sun)\//.test(type) || type.startsWith('com/dsh/')) {
        continue;
      }
      if (UNREACHABLE_PREFIXES.some((prefix) => type.startsWith(prefix))) {
        continue;
      }
      reported.add(type);
      problems.push(`${dexName}: references ${type}, which does not exist on API 19`);
    }
  }
  if (dexName === 'classes.dex') {
    notes.push(`dex: version ${versionText}, ${(dex.length / 1024).toFixed(0)} KB`);
  }
}
for (const missing of REQUIRED_CLASSES) {
  problems.push(`dex: class ${missing} is missing from every dex`);
}

// ----------------------------------------------------------------- packaging
// aapt2 adds the -v4 qualifier to drawables, so match directory prefixes rather than
// exact paths.
for (const required of ['resources.arsc']) {
  if (!entries.has(required)) {
    problems.push(`apk: ${required} is missing`);
  }
}
const pngEntries = [...entries.keys()].filter((name) => name.endsWith('.png'));
for (const density of ['mdpi', 'hdpi', 'xhdpi', 'xxhdpi']) {
  if (!pngEntries.some((name) => name.includes(`drawable-${density}`) && name.endsWith('ic_launcher.png'))) {
    problems.push(`apk: launcher icon for ${density} is missing`);
  }
}
for (const icon of ['ic_folder', 'ic_file', 'ic_image', 'ic_text']) {
  if (!pngEntries.some((name) => name.includes('drawable-') && name.endsWith(`${icon}.png`))) {
    problems.push(`apk: list icon ${icon} is missing`);
  }
}
notes.push(`apk: ${pngEntries.length} png resources`);
notes.push(`apk: ${entries.size} entries, ${(buffer.length / 1024).toFixed(0)} KB, ${dexNames.length} dex`);

for (const note of notes) console.log('  ' + note);
if (problems.length > 0) {
  console.error('APK verification FAILED:');
  for (const problem of problems) console.error('  - ' + problem);
  process.exit(1);
}
console.log(`APK verified: ${path.basename(apk)}`);
