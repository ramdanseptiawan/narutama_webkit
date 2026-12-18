import assert from 'node:assert/strict';
import { PassThrough } from 'node:stream';
import { createConnection } from 'node:net';
import { request as http } from 'node:http';
import { mkdtemp, mkdir, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { once } from 'node:events';
import { test } from 'node:test';
import { generateKeyPair, SignJWT } from 'jose';
import { loadReactSnapshot, startDemoGate } from './gate.mjs';

const hostname = 'demo.example.test';
const team = 'sample-team';
const audience = 'e'.repeat(64);
const email = 'client@example.test';
const issuer = `https://${team}.cloudflareaccess.com`;
const { privateKey, publicKey } = await generateKeyPair('RS256');
const signed = ({ claims = { email }, audienceTag = audience, expiry = '5m' } = {}) =>
  new SignJWT(claims).setProtectedHeader({ alg: 'RS256' })
    .setIssuer(issuer).setAudience(audienceTag).setExpirationTime(expiry).sign(privateKey);

const snapshot = new Map([
  ['/', { body: Buffer.from('<h1>Revision A</h1>'), type: 'text/html' }],
  ['/api/notes', { body: Buffer.from('[]'), type: 'application/json' }],
]);

async function fixture(t) {
  const control = new PassThrough();
  const clock = { value: 0 };
  const session = await startDemoGate({
    hostname, team, audience, identities: [email], snapshot, control,
    now: () => clock.value, keyResolver: publicKey,
  });
  t.after(session.revoke);
  return { ...session, clock, control };
}

function request(port, { host = hostname, token, path = '/', method = 'GET' } = {}) {
  return new Promise((resolve, reject) => {
    const headers = { Host: host };
    if (token) headers['Cf-Access-Jwt-Assertion'] = token;
    const client = http({ host: '127.0.0.1', port, method, path, headers, agent: false }, async (res) => {
      const chunks = [];
      try {
        for await (const chunk of res) chunks.push(chunk);
        resolve({ status: res.statusCode, body: Buffer.concat(chunks).toString(), headers: res.headers });
      } catch (error) {
        reject(error);
      }
    });
    client.on('error', reject);
    client.end();
  });
}

test('demo serves only the selected snapshot to an allowed Access identity', async (t) => {
  const { port } = await fixture(t);
  const token = await signed();
  const ok = await request(port, { token });
  assert.equal(ok.body, '<h1>Revision A</h1>');
  assert.equal(ok.headers['cache-control'], 'no-store');
  assert.equal((await request(port, { token, path: '/api/notes' })).body, '[]');
  assert.equal((await request(port)).status, 403);
  assert.equal((await request(port, { token: 'invalid' })).status, 403);
  assert.equal((await request(port, { token: await signed({ audienceTag: 'f'.repeat(64) }) })).status, 403);
  assert.equal((await request(port, { token: await signed({ expiry: '0s' }) })).status, 403);
  assert.equal((await request(port, { token: await signed({ claims: { email: 'other@example.test' } }) })).status, 403);
  assert.equal((await request(port, { token, host: 'elsewhere.example.test' })).status, 404);
  for (const path of ['/admin', '/.env', '/health/ready', '/assets/../index.html']) {
    assert.equal((await request(port, { token, path })).status, 404);
  }
  assert.equal((await request(port, { token, path: '/api/notes', method: 'POST' })).status, 405);
});

test('revoking the lease disconnects an open socket and closes the listener', async (t) => {
  const { port, control } = await fixture(t);
  const socket = createConnection(port, '127.0.0.1');
  await once(socket, 'connect');
  const closed = once(socket, 'close');
  control.end();
  await closed;
  await assert.rejects(request(port, { token: await signed() }), { code: 'ECONNREFUSED' });
});

test('a request after the lease deadline drops its connection', async (t) => {
  const { port, clock } = await fixture(t);
  clock.value = 30 * 60_000;
  await assert.rejects(request(port, { token: await signed() }), { code: 'ECONNRESET' });
});

test('compiled files and sample data stay fixed after loading a snapshot', async (t) => {
  const dist = await mkdtemp(join(tmpdir(), 'narutama-demo-'));
  t.after(() => rm(dist, { recursive: true, force: true }));
  await mkdir(join(dist, 'assets'));
  await writeFile(join(dist, 'index.html'), '<h1>Revision A</h1>');
  await writeFile(join(dist, 'assets', 'index-A.js'), 'console.log("demo");');
  await writeFile(join(dist, 'assets', 'index-A.js.map'), '{}');
  const files = await loadReactSnapshot(dist, ['Contoh klien']);
  await writeFile(join(dist, 'index.html'), '<h1>Revision B</h1>');
  assert.equal(files.get('/').body.toString(), '<h1>Revision A</h1>');
  assert.equal(files.has('/assets/index-A.js'), true);
  assert.equal(files.has('/assets/index-A.js.map'), false);
  assert.deepEqual(JSON.parse(files.get('/api/notes').body), [{ id: '1', body: 'Contoh klien' }]);
});
