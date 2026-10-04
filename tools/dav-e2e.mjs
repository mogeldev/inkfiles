// End-to-end WebDAV behaviour check with real credentials: an authenticated PROPFIND listing,
// a download, then an isolated write round-trip in a uniquely named folder.
//
// It only ever creates and deletes paths under its own <base>/_davprobe-<random>/ folder, so
// existing data is not touched. Credentials come from the environment, never from argv:
//
//   set DAV_USER=yourname
//   set DAV_PASSWORD=...
//   node tools/dav-e2e.mjs https://host/remote.php/dav/files/yourname
import https from 'node:https';
import http from 'node:http';
import { randomBytes, createHash } from 'node:crypto';

const base = (process.argv[2] || '').replace(/\/+$/, '');
if (!base) {
  console.error('usage: node tools/dav-e2e.mjs <collection-url>   (with DAV_USER / DAV_PASSWORD set)');
  process.exit(2);
}
const user = process.env.DAV_USER;
const password = process.env.DAV_PASSWORD;
if (!user || !password) {
  console.error('set DAV_USER and DAV_PASSWORD first');
  process.exit(2);
}

const parsedBase = new URL(base);
const secure = parsedBase.protocol === 'https:';
const agent = secure ? https : http;
const authorization = 'Basic ' + Buffer.from(`${user}:${password}`).toString('base64');

let passed = 0;
const failures = [];
function check(ok, what, detail) {
  if (ok) {
    passed++;
    console.log(`  ok    ${what}${detail ? '  (' + detail + ')' : ''}`);
  } else {
    failures.push(what + (detail ? ': ' + detail : ''));
    console.log(`  FAIL  ${what}${detail ? '  (' + detail + ')' : ''}`);
  }
}

function request(method, path, { body, headers = {}, timeout = 30000 } = {}) {
  const url = new URL(base + path);
  const options = {
    host: url.hostname,
    port: url.port || (secure ? 443 : 80),
    method: method || 'GET',
    path: url.pathname + url.search,
    headers: {
      Authorization: authorization,
      'User-Agent': 'dav-e2e/1.0',
      Accept: '*/*',
      Host: url.host,
      ...headers,
    },
    rejectUnauthorized: true,
    // Android 4.4 can only do TLS 1.2, so restrict to that: if this works, the app's
    // handshake has a suite available.
    minVersion: 'TLSv1.2',
    maxVersion: 'TLSv1.2',
  };
  if (body !== undefined) {
    const buffer = Buffer.isBuffer(body) ? body : Buffer.from(body, 'utf8');
    options.headers['Content-Length'] = buffer.length;
    options.method = method;
    return new Promise((resolve) => {
      const req = agent.request(options, (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks) }));
      });
      req.on('error', (e) => resolve({ error: e.message }));
      req.setTimeout(timeout, () => req.destroy(new Error('timeout')));
      req.write(buffer);
      req.end();
    });
  }
  return new Promise((resolve) => {
    const req = agent.request(options, (res) => {
      const chunks = [];
      res.on('data', (c) => chunks.push(c));
      res.on('end', () => resolve({ status: res.statusCode, headers: res.headers, body: Buffer.concat(chunks) }));
    });
    req.on('error', (e) => resolve({ error: e.message }));
    req.setTimeout(timeout, () => req.destroy(new Error('timeout')));
    req.end();
  });
}

const PROPFIND_DEPTH1 =
  '<?xml version="1.0" encoding="utf-8"?>'
  + '<D:propfind xmlns:D="DAV:"><D:prop>'
  + '<D:resourcetype/><D:getcontentlength/><D:getlastmodified/>'
  + '<D:getcontenttype/><D:displayname/><D:getetag/>'
  + '</D:prop></D:propfind>';

/** The same multistatus parsing the app does, reduced to what matters here. */
function parseMultistatus(xml) {
  const entries = [];
  const responseBlocks = xml.match(/<[^>]*response[\s>][\s\S]*?<\/[^>]*response>/gi) || [];
  for (const block of responseBlocks) {
    const hrefMatch = block.match(/<[^>]*href[^>]*>([\s\S]*?)</i);
    const href = hrefMatch ? hrefMatch[1].trim() : null;
    if (!href) continue;
    const isCollection = /<[^>]*collection/i.test(block);
    const lengthMatch = block.match(/<[^>]*getcontentlength[^>]*>(\d+)/i);
    const etagMatch = block.match(/<[^>]*getetag[^>]*>([\s\S]*?)</i);
    entries.push({
      href,
      name: decodeURIComponent(href.replace(/\/+$/, '').split('/').pop() || ''),
      collection: isCollection,
      length: lengthMatch ? Number(lengthMatch[1]) : null,
      etag: etagMatch ? etagMatch[1] : null,
    });
  }
  return entries;
}

console.log(`WebDAV end-to-end check`);
console.log(`  base     : ${base}`);
console.log(`  user     : ${user}`);
console.log(`  password : app password from DAV_PASSWORD (${password.length} chars, not printed)`);
console.log(`  tls      : restricted to TLS 1.2, like Android 4.4\n`);

// ---- 1. authenticated listing
console.log('== authenticated PROPFIND (Depth 1) ==');
const listing = await request('PROPFIND', '/', {
  body: PROPFIND_DEPTH1,
  headers: { Depth: '1', 'Content-Type': 'application/xml; charset=utf-8' },
});
if (listing.error) {
  check(false, 'PROPFIND /', listing.error);
} else if (listing.status !== 207) {
  const text = listing.body.toString('utf8').replace(/\s+/g, ' ').slice(0, 300);
  check(false, `PROPFIND / returned ${listing.status}`, text);
} else {
  const entries = parseMultistatus(listing.body.toString('utf8'));
  check(true, 'PROPFIND / returned 207 Multi-Status', `${entries.length} response elements`);
  check(entries.length > 0, 'listing contains at least the collection itself');
  console.log(`        displayname/server: ${listing.headers['server'] || '-'}`);
  const names = entries.map((e) => (e.collection ? e.name + '/' : e.name)).slice(0, 12);
  console.log(`        entries: ${names.join(', ')}`);
  const withSize = entries.filter((e) => !e.collection && e.length !== null);
  check(entries.some((e) => !e.collection) ? withSize.length > 0 : true,
    'file sizes present in the listing',
    `${withSize.length} files reported a length`);
  check(entries.every((e) => e.etag === null || e.etag.length > 0), 'etags parsed where present');

  // ---- 2. download the smallest file we can find (read path)
  // The root of this account holds folders only, so look one level into a few of them.
  let candidate = withSize.sort((a, b) => a.length - b.length)[0] || null;
  let candidateHref = candidate ? candidate.href : null;
  if (!candidate) {
    const folders = entries.filter((e) => e.collection && e.href !== '/' && /\/[^/]+\/?$/.test(e.href)).slice(0, 12);
    console.log(`\n(no files at the root; looking inside ${folders.length} folders for a small one)`);
    let smallest = null;
    for (const folder of folders) {
      const inner = await request('PROPFIND', folder.href, {
        body: PROPFIND_DEPTH1,
        headers: { Depth: '1', 'Content-Type': 'application/xml; charset=utf-8' },
      });
      if (inner.error || inner.status !== 207) continue;
      for (const item of parseMultistatus(inner.body.toString('utf8'))) {
        if (item.collection || item.length === null) continue;
        if (!smallest || item.length < smallest.length) smallest = item;
      }
      if (smallest && smallest.length < 4096) break;
    }
    if (smallest) {
      candidate = smallest;
      candidateHref = smallest.href;
    }
  }
  if (candidate && candidate.length !== null) {
    console.log(`\n== GET a listed file (${candidate.name}, ${candidate.length} bytes) ==`);
    const download = await request('GET', candidateHref, {});
    if (download.error) {
      check(false, 'GET ' + candidate.name, download.error);
    } else {
      check(download.status === 200, `GET ${candidate.name} returned 200`, `got ${download.status}`);
      check(download.body.length === candidate.length,
        'downloaded length matches the listing',
        `listing ${candidate.length}, got ${download.body.length}`);
    }
  } else {
    console.log('\n(no files found to download, skipping the read check)');
  }
}

// ---- 3. write round-trip in an isolated folder
const folder = `_davprobe-${randomBytes(4).toString('hex')}`;
const fileName = 'probe.txt';
const content = `webdav probe ${new Date().toISOString()}\n${randomBytes(16).toString('hex')}\n`;
const expectedHash = createHash('sha256').update(content).digest('hex');

console.log(`\n== write round-trip in ${folder}/ (created and removed by this script) ==`);
let created = false;
try {
  const mkcol = await request('MKCOL', `/${folder}`, {});
  check(mkcol.status === 201 || mkcol.status === 405, `MKCOL /${folder}`, `status ${mkcol.status}`);
  created = mkcol.status === 201 || mkcol.status === 405;

  const put = await request('PUT', `/${folder}/${fileName}`, {
    body: content,
    headers: { 'Content-Type': 'text/plain; charset=utf-8' },
  });
  check(put.status === 201 || put.status === 204, `PUT /${folder}/${fileName}`, `status ${put.status}`);

  const verify = await request('PROPFIND', `/${folder}`, {
    body: PROPFIND_DEPTH1,
    headers: { Depth: '1', 'Content-Type': 'application/xml; charset=utf-8' },
  });
  const verifyEntries = parseMultistatus(verify.body.toString('utf8'));
  const uploaded = verifyEntries.find((e) => e.name === fileName);
  check(!!uploaded, 'uploaded file appears in a fresh listing');
  if (uploaded && uploaded.length !== null) {
    check(uploaded.length === Buffer.byteLength(content), 'server reports the size we uploaded',
      `server ${uploaded.length}, local ${Buffer.byteLength(content)}`);
  }

  const fetchBack = await request('GET', `/${folder}/${fileName}`, {});
  const gotHash = fetchBack.body ? createHash('sha256').update(fetchBack.body).digest('hex') : null;
  check(gotHash === expectedHash, 'downloaded bytes are identical (sha256 match)',
    `${fetchBack.body ? fetchBack.body.length : 0} bytes`);

  // Rename via MOVE, which is how the app renames.
  const moved = await request('MOVE', `/${folder}/${fileName}`, {
    headers: {
      Destination: `${base}/${folder}/renamed.txt`,
      Overwrite: 'T',
      Depth: 'infinity',
    },
  });
  check(moved.status === 201 || moved.status === 204, 'MOVE to renamed.txt', `status ${moved.status}`);

  const afterMove = await request('PROPFIND', `/${folder}`, {
    body: PROPFIND_DEPTH1,
    headers: { Depth: '1', 'Content-Type': 'application/xml; charset=utf-8' },
  });
  const afterMoveEntries = parseMultistatus(afterMove.body.toString('utf8'));
  check(afterMoveEntries.some((e) => e.name === 'renamed.txt'), 'renamed file listed');
  check(!afterMoveEntries.some((e) => e.name === fileName), 'old name gone after MOVE');
} finally {
  if (created) {
    const del = await request('DELETE', `/${folder}`, {});
    check(del.status === 204 || del.status === 200 || del.status === 404,
      `DELETE /${folder} (cleanup)`, `status ${del.status}`);
  }
}

console.log(`\n== result ==`);
console.log(`  passed: ${passed}, failed: ${failures.length}`);
for (const failure of failures) console.log(`  FAIL ${failure}`);
process.exit(failures.length === 0 ? 0 : 1);
