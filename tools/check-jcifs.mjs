// Checks that the jar tools\build-jcifs.cmd produced really contains the SMB client.
//
// The build compiles a reduced fork from source, so the interesting failure is not a dangling
// reference (javac would have refused) but a jar that came out empty or half-written - which
// would sail through the rest of the pipeline and only show up as a crash on the device.
//
// usage: node check-jcifs.mjs <jcifs-jar>
import fs from 'node:fs';

const jarPath = process.argv[2];
if (!jarPath) {
  console.error('usage: node check-jcifs.mjs <jcifs-jar>');
  process.exit(2);
}

// The classes the SMB backend actually reaches, plus the two patched ones.
const REQUIRED = [
  'jcifs/CIFSContext.class',
  'jcifs/config/PropertyConfiguration.class',
  'jcifs/context/BaseContext.class',
  'jcifs/smb/SmbFile.class',
  'jcifs/smb/NtlmPasswordAuthenticator.class',
  'jcifs/smb/SmbTransportImpl.class',
  'jcifs/smb/SmbFileInputStream.class',
  'jcifs/smb/SmbFileOutputStream.class',
  'jcifs/smb/SmbRandomAccessFile.class',
  'jcifs/smb/SmbSessionImpl.class',
  'jcifs/smb/SpnegoContext.class',
  'jcifs/internal/smb2/Smb2SigningDigest.class',
  'jcifs/internal/smb2/Smb3KeyDerivation.class',
  'jcifs/ntlmssp/Type3Message.class',
  'jcifs/spnego/NegTokenInit.class',
  'jcifs/util/Crypto.class',
  'jcifs/util/Md4MessageDigest.class',
  'jcifs/util/AesCmacProvider.class',
  'jcifs/util/AesCmacSpi.class',
];

// Packages removed for Android. Their return would mean the reduction was undone.
const FORBIDDEN = [
  'jcifs/http/',
  'jcifs/https/',
  'jcifs/pac/',
  'jcifs/smb/JAASAuthenticator.class',
  'jcifs/smb/Kerb5Context.class',
  'jcifs/smb/Kerb5Authenticator.class',
  'jcifs/smb/StaticJAASConfiguration.class',
];

function readCentralDirectory(buf) {
  let eocd = -1;
  for (let i = buf.length - 22; i >= 0 && i > buf.length - 66000; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) { eocd = i; break; }
  }
  if (eocd < 0) {
    throw new Error('not a zip file (no end-of-central-directory record)');
  }
  const count = buf.readUInt16LE(eocd + 10);
  let offset = buf.readUInt32LE(eocd + 16);
  const names = [];
  for (let i = 0; i < count; i++) {
    if (buf.readUInt32LE(offset) !== 0x02014b50) {
      throw new Error('broken central directory');
    }
    const nameLength = buf.readUInt16LE(offset + 28);
    const extraLength = buf.readUInt16LE(offset + 30);
    const commentLength = buf.readUInt16LE(offset + 32);
    names.push(buf.toString('utf8', offset + 46, offset + 46 + nameLength));
    offset += 46 + nameLength + extraLength + commentLength;
  }
  return names;
}

const names = readCentralDirectory(fs.readFileSync(jarPath));
const problems = [];

for (const required of REQUIRED) {
  if (!names.includes(required)) {
    problems.push(`missing ${required}`);
  }
}
for (const forbidden of FORBIDDEN) {
  const hit = names.find((name) => name.startsWith(forbidden));
  if (hit) {
    problems.push(`still contains ${hit}, which does not run on Android`);
  }
}

const classes = names.filter((name) => name.endsWith('.class')).length;
console.log(`  jcifs: ${classes} classes, ${(fs.statSync(jarPath).size / 1024).toFixed(0)} KB`);

if (problems.length > 0) {
  console.error('jcifs jar check FAILED:');
  for (const problem of problems) {
    console.error('  - ' + problem);
  }
  process.exit(1);
}
console.log('jcifs jar verified');
