// Extracts printable ASCII runs from a binary file, so ROM libraries and odex files can be
// searched without shipping strings(1).
// usage: node strings.mjs <file> [minLength] [filterRegex]
import fs from 'node:fs';

const [file, minArg, filterArg] = process.argv.slice(2);
if (!file) {
  console.error('usage: node strings.mjs <file> [minLength] [filterRegex]');
  process.exit(2);
}
const minLength = Number(minArg || 4);
const filter = filterArg ? new RegExp(filterArg, 'i') : null;

const data = fs.readFileSync(file);
const text = data.toString('latin1');
const runs = text.match(new RegExp(`[\\x20-\\x7e]{${minLength},}`, 'g')) || [];
const seen = new Set();
for (const run of runs) {
  if (filter && !filter.test(run)) continue;
  if (seen.has(run)) continue;
  seen.add(run);
  console.log(run);
}
