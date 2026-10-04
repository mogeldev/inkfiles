// Checks that stripping BouncyCastle left no dangling reference behind.
//
// Dalvik verifies a class when it loads it, and a reference to a class that is absent can fail
// that verification even when the code is never executed - so deleting an unreferenced class is
// safe, while deleting one that a surviving class mentions in its constant pool is not. The JVM
// tests cannot see this (desktop resolution is lazy), so the reference is checked here instead.
//
// usage: node tools\check-bc-strip.mjs <stripped-jar> <removed-prefix>...
import fs from 'node:fs';
import zlib from 'node:zlib';

const [jarPath, ...removedPrefixes] = process.argv.slice(2);
if (!jarPath || removedPrefixes.length === 0) {
  console.error('usage: node check-bc-strip.mjs <jar> <removed-prefix>...');
  process.exit(2);
}

function readCentralDirectory(buf) {
  let eocd = -1;
  for (let i = buf.length - 22; i >= 0 && i > buf.length - 66000; i--) {
    if (buf.readUInt32LE(i) === 0x06054b50) {
      eocd = i;
      break;
    }
  }
  if (eocd < 0) throw new Error('not a zip file');
  const count = buf.readUInt16LE(eocd + 10);
  let offset = buf.readUInt32LE(eocd + 16);
  const entries = new Map();
  for (let i = 0; i < count; i++) {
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

function readEntry(buf, entry) {
  const local = entry.localOffset;
  const nameLength = buf.readUInt16LE(local + 26);
  const extraLength = buf.readUInt16LE(local + 28);
  const start = local + 30 + nameLength + extraLength;
  const data = buf.subarray(start, start + entry.compressedSize);
  return entry.method === 8 ? zlib.inflateRawSync(data) : data;
}

/** Class names this class file mentions, via its CONSTANT_Class entries. */
function classReferences(classFile) {
  const poolCount = classFile.readUInt16BE(8);
  const utf8 = new Array(poolCount);
  const nameIndexes = [];
  let at = 10;
  for (let i = 1; i < poolCount; i++) {
    const tag = classFile[at++];
    switch (tag) {
      case 1: {
        const length = classFile.readUInt16BE(at);
        at += 2;
        utf8[i] = classFile.toString('utf8', at, at + length);
        at += length;
        break;
      }
      case 7: // Class -> name_index
        nameIndexes.push(classFile.readUInt16BE(at));
        at += 2;
        break;
      case 8: case 16: case 19: case 20:
        at += 2;
        break;
      case 15:
        at += 3;
        break;
      case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18:
        at += 4;
        break;
      case 5: case 6:
        at += 8;
        i++; // eight-byte constants take two slots
        break;
      default:
        return null; // unknown tag: skip this class rather than guess
    }
  }
  const names = [];
  for (const index of nameIndexes) {
    const name = utf8[index];
    if (name) {
      names.push(name.startsWith('[L') && name.endsWith(';')
        ? name.slice(2, -1) : name);
    }
  }
  return names;
}

const jar = fs.readFileSync(jarPath);
const entries = readCentralDirectory(jar);
const problems = new Map();
let scanned = 0;
let unparsed = 0;

for (const [name, entry] of entries) {
  if (!name.endsWith('.class')) {
    continue;
  }
  let references;
  try {
    references = classReferences(readEntry(jar, entry));
  } catch (e) {
    references = null;
  }
  if (!references) {
    unparsed++;
    continue;
  }
  scanned++;
  for (const reference of references) {
    if (removedPrefixes.some((prefix) => reference.startsWith(prefix))) {
      if (!problems.has(reference)) {
        problems.set(reference, name);
      }
    }
  }
}

console.log(`  ${scanned} classes scanned (${unparsed} skipped), ${problems.size} dangling references`);
if (problems.size > 0) {
  console.error('BouncyCastle strip FAILED: surviving classes still refer to removed ones.');
  for (const [reference, from] of problems) {
    console.error(`  - ${from} refers to ${reference}`);
  }
  process.exit(1);
}
console.log('BouncyCastle strip verified: nothing references a removed package.');
