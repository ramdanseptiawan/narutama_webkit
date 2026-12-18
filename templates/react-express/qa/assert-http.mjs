import assert from 'node:assert/strict';
import { appendFile, readFile, writeFile } from 'node:fs/promises';

const origin = 'http://127.0.0.1:8080';
const request = (path, options) => fetch(new URL(path, origin), options);
const json = (method, body) => ({
  method, headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body),
});

async function assertHmr() {
  const client = await (await request('/@vite/client')).text();
  const token = client.match(/const wsToken = "([^"]+)"/)?.[1];
  assert.ok(token, 'Missing Vite WebSocket token');
  const sourcePath = 'frontend/src/main.jsx';
  const original = await readFile(sourcePath);
  const address = `ws://127.0.0.1:8080/__vite_hmr?token=${encodeURIComponent(token)}`;
  const socket = new WebSocket(address, 'vite-hmr');
  let timeout;
  try {
    await new Promise((resolve, reject) => {
      timeout = setTimeout(() => reject(new Error('Vite HMR did not respond')), 10000);
      socket.addEventListener('error', () => reject(new Error('Vite WebSocket failed')), { once: true });
      socket.addEventListener('message', ({ data }) => {
        const event = JSON.parse(data);
        if (event.type === 'connected') {
          // Changing the file is sufficient to exercise the watcher and gateway upgrade.
          appendFile(sourcePath, '\n// narutama-hmr-probe\n').catch(reject);
        }
        if (event.type === 'update' || event.type === 'full-reload') resolve();
      });
    });
  } finally {
    clearTimeout(timeout);
    socket.close();
    await writeFile(sourcePath, original);
  }
}

const phase = process.argv[2];
if (phase === 'write') {
  assert.match(await (await request('/route/react')).text(), /<div id="root">/);
  const entry = await (await request('/src/main.jsx')).text();
  const viteDependency = entry.match(/["'](\/node_modules\/\.vite\/deps\/[^"']+)["']/)?.[1];
  assert.ok(viteDependency, 'Vite optimized URL was not found');
  assert.equal((await request(viteDependency)).status, 200);
  for (const path of ['/.env', '/.git/config', '/health/ready', '/api/.env']) {
    assert.equal((await request(path)).status, 404, path);
  }
  assert.equal((await request('/api/notes', json('POST', { body: ' ' }))).status, 422);
  await assertHmr();
  const created = await request('/api/notes', json('POST', { body: 'Narutama G0' }));
  assert.equal(created.status, 201);
  const { id } = await created.json();
  const updated = await request(`/api/notes/${id}`, json('PATCH', { body: 'Bertahan setelah restart' }));
  assert.equal(updated.status, 200);
  assert.equal((await updated.json()).body, 'Bertahan setelah restart');
  await writeFile('/tmp/narutama-qa-note-id', id);
} else if (phase === 'recover') {
  const id = await readFile('/tmp/narutama-qa-note-id', 'utf8');
  const result = await request('/api/notes');
  assert.equal(result.status, 200);
  const notes = await result.json();
  assert.equal(notes.find((note) => note.id === id)?.body, 'Bertahan setelah restart');
  assert.equal((await request(`/api/notes/${id}`, { method: 'DELETE' })).status, 204);
  assert.deepEqual(await (await request('/api/notes')).json(), []);
} else {
  throw new Error('Expected QA phase write or recover');
}
