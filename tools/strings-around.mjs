// Prints the printable strings surrounding a byte pattern in a binary, so a constant found in a
// ROM dex can be read together with the literals its own method uses.
// usage: node strings-around.mjs <file> <pattern> [window] [limit]
import fs from 'node:fs';

const [file, pattern, windowArg, limitArg] = process.argv.slice(2);
if (!file || !pattern) {
  console.error('usage: node strings-around.mjs <file> <pattern> [window] [limit]');
  process.exit(2);
}
const window = Number(windowArg || 4096);
const limit = Number(limitArg || 60);
const data = fs.readFileSync(file);
const needle = Buffer.from(pattern, 'latin1');
const at = data.indexOf(needle);
if (at < 0) {
  console.error(`pattern not found: ${pattern}`);
  process.exit(1);
}
console.log(`"${pattern}" at 0x${at.toString(16)} (${at})`);

const from = Math.max(0, at - window);
const to = Math.min(data.length, at + window);
const slice = data.subarray(from, to).toString('latin1');
const re = /[\x20-\x7e]{4,}/g;
let match;
let shown = 0;
while ((match = re.exec(slice)) !== null) {
  if (shown++ >= limit) break;
  const offset = from + match.index;
  const marker = offset <= at && at < offset + match[0].length ? '>' : ' ';
  console.log(`${marker} 0x${offset.toString(16)}  ${match[0]}`);
}
