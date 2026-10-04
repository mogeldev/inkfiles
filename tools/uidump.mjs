// Prints what is on the device's screen from a uiautomator dump, with a tap target per
// labelled element. Used with:
//   adb shell uiautomator dump /sdcard/ui.xml
//   adb pull /sdcard/ui.xml build\ui.xml
//   node tools\uidump.mjs build\ui.xml
import fs from 'node:fs';

const file = process.argv[2] || 'build/ui.xml';
const xml = fs.readFileSync(file, 'utf8');

// Every node, in document order, with the attributes that explain what it is.
const nodePattern = /<node\b([^>]*?)\/?>/g;
let match;
let index = 0;
while ((match = nodePattern.exec(xml)) !== null) {
  const attributes = match[1];
  const pick = (name) => {
    const found = new RegExp(`${name}="([^"]*)"`).exec(attributes);
    return found ? found[1] : '';
  };
  const bounds = pick('bounds');

  const text = pick('text');
  const cls = pick('class').replace('android.widget.', '').replace('android.view.', '');
  const id = pick('resource-id');
  const clickable = pick('clickable') === 'true';
  const enabled = pick('enabled') !== 'false';
  const focused = pick('focused') === 'true';
  const checked = pick('checked') === 'true';
  const selected = pick('selected') === 'true';

  const interesting = text.length > 0 || /EditText|Button|CheckBox|RadioButton|ImageButton|ToggleButton|TextView|ListView|ScrollView|ProgressBar/.test(cls);
  if (!interesting) {
    continue;
  }
  const box = /\[(\d+),(\d+)\]\[(\d+),(\d+)\]/.exec(bounds);
  const tap = box
    ? `tap=${Math.round((Number(box[1]) + Number(box[3])) / 2)},${Math.round((Number(box[2]) + Number(box[4])) / 2)}`
    : '';
  const flags = [clickable ? 'clickable' : '', focused ? 'FOCUSED' : '', checked ? 'checked' : '',
    selected ? 'selected' : '', enabled ? '' : 'DISABLED'].filter(Boolean).join(' ');
  const label = text.length > 0 ? `"${text}"` : '(no text)';
  console.log(`  ${String(++index).padStart(3)} ${cls.padEnd(14)} ${label}  ${tap}` +
    `${id ? '  id=' + id.split('/').pop() : ''}${flags ? '  [' + flags + ']' : ''}`);
}
console.log(`  (${index} nodes)`);
