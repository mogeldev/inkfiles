// Extracts the embedded dex from a KitKat .odex file (header "dey\n036"), so the stock
// dexdump can read ROM classes. usage: node odex-dex.mjs <in.odex> <out.dex>
import fs from 'node:fs';

const [input, output] = process.argv.slice(2);
if (!input || !output) {
  console.error('usage: node odex-dex.mjs <in.odex> <out.dex>');
  process.exit(2);
}
const data = fs.readFileSync(input);
const magic = data.toString('latin1', 0, 8);
if (!magic.startsWith('dey\n')) {
  console.error(`not an odex (magic ${JSON.stringify(magic)})`);
  process.exit(1);
}
const dexOffset = data.readUInt32LE(8);
const dexLength = data.readUInt32LE(12);
if (dexOffset + dexLength > data.length) {
  console.error(`bad odex header: offset=${dexOffset} length=${dexLength} size=${data.length}`);
  process.exit(1);
}
const dex = data.subarray(dexOffset, dexOffset + dexLength);
fs.writeFileSync(output, dex);
console.log(`${input}: dex at ${dexOffset}, ${dexLength} bytes, version ${JSON.stringify(dex.toString('latin1', 4, 8))} -> ${output}`);
