// Clears the Dalvik verifier bits in a dex file's class_def access flags. An .odex extracted from
// a KitKat ROM sets CLASS_ISPREVERIFIED | CLASS_ISOPTIMIZED, which makes the stock dexdump refuse
// to parse the file; without those bits the class and method structure can be dumped normally.
// usage: node dex-unoptimize.mjs <in.dex> <out.dex>
import fs from 'node:fs';

const CLASS_ISPREVERIFIED = 0x00010000;
const CLASS_ISOPTIMIZED = 0x00020000;

const [input, output] = process.argv.slice(2);
if (!input || !output) {
  console.error('usage: node dex-unoptimize.mjs <in.dex> <out.dex>');
  process.exit(2);
}
const dex = fs.readFileSync(input);
if (dex.toString('latin1', 0, 4) !== 'dex\n') {
  console.error('not a dex file');
  process.exit(1);
}
const classDefsSize = dex.readUInt32LE(0x60);
const classDefsOff = dex.readUInt32LE(0x64);
let cleared = 0;
for (let i = 0; i < classDefsSize; i++) {
  const flagsAt = classDefsOff + i * 32 + 4;
  const flags = dex.readUInt32LE(flagsAt);
  const cleaned = flags & ~(CLASS_ISPREVERIFIED | CLASS_ISOPTIMIZED);
  if (cleaned !== flags) {
    dex.writeUInt32LE(cleaned, flagsAt);
    cleared++;
  }
}
// dexdump verifies the Adler-32 in the header, which the edits above invalidated.
const fileSize = dex.readUInt32LE(0x20);
let a = 1;
let b = 0;
for (let i = 12; i < fileSize; i++) {
  a = (a + dex[i]) % 65521;
  b = (b + a) % 65521;
}
dex.writeUInt32LE(((b << 16) | a) >>> 0, 8);
fs.writeFileSync(output, dex);
console.log(`${input}: ${classDefsSize} class defs, cleared verifier bits on ${cleared}, checksum resealed -> ${output}`);
