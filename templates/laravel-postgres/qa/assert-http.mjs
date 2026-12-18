import assert from 'node:assert/strict';

const host = 'http://127.0.0.1:8080';
const jar = new Map();

async function request(path, fields) {
  const headers = { Cookie: [...jar.values()].join('; ') };
  const options = { headers, redirect: 'manual' };
  if (fields) {
    options.method = 'POST';
    options.body = new URLSearchParams(fields);
  }
  const response = await fetch(new URL(path, host), options);
  for (const cookie of response.headers.getSetCookie()) {
    const pair = cookie.split(';', 1)[0];
    jar.set(pair.split('=', 1)[0], pair);
  }
  return response;
}

async function page() {
  const response = await request('/');
  assert.equal(response.status, 200);
  const html = await response.text();
  const token = html.match(/name="_token" value="([^"]+)"/)?.[1];
  assert.ok(token, 'Missing CSRF token');
  return { html, token };
}

if (process.argv[2] === 'write') {
  const { token } = await page();
  for (const path of ['/.env', '/.git/config', '/up', '/index.php', '/index.php/source']) {
    assert.equal((await request(path)).status, 404, path);
  }
  assert.equal((await request('/style.css')).headers.get('content-type'), 'text/css');
  assert.equal((await request('/notes', { body: 'missing token' })).status, 419);
  const storeRes = await request('/notes', { _token: token, body: 'Laravel G0' });
  assert.equal(storeRes.status, 302);
  assert.equal(new URL(storeRes.headers.get('location')).href, `${host}/`, 'Redirect must preserve gateway port');
  const created = await page();
  assert.match(created.html, /Laravel G0/);
  const id = created.html.match(/action="\/notes\/(\d+)"/)?.[1];
  assert.ok(id, 'Missing update route');
  const updateRes = await request(`/notes/${id}`, {
    _token: created.token, _method: 'PATCH', body: 'Catatan Laravel bertahan',
  });
  assert.equal(updateRes.status, 302);
  assert.equal(new URL(updateRes.headers.get('location')).href, `${host}/`, 'Update redirect must preserve gateway port');
} else if (process.argv[2] === 'recover') {
  const { html, token } = await page();
  assert.match(html, /Catatan Laravel bertahan/);
  const id = html.match(/action="\/notes\/(\d+)"/)?.[1];
  assert.ok(id, 'Missing delete route');
  const deleteRes = await request(`/notes/${id}`, { _token: token, _method: 'DELETE' });
  assert.equal(deleteRes.status, 302);
  assert.equal(new URL(deleteRes.headers.get('location')).href, `${host}/`, 'Delete redirect must preserve gateway port');
  const afterDelete = await page();
  assert.match(afterDelete.html, /Belum ada catatan/);

  // Verify JSON CRUD contract used by the instant UI
  const jsonHeaders = {
    Accept: 'application/json',
    'Content-Type': 'application/json',
    'X-CSRF-TOKEN': afterDelete.token,
    'X-Requested-With': 'XMLHttpRequest',
    Cookie: [...jar.values()].join('; '),
  };
  const jsonCreate = await fetch(new URL('/notes', host), {
    method: 'POST', headers: jsonHeaders, body: JSON.stringify({ body: 'Catatan JSON' }),
  });
  assert.equal(jsonCreate.status, 201);
  const createdJson = await jsonCreate.json();
  assert.equal(createdJson.note.body, 'Catatan JSON');
  const listRes = await fetch(new URL('/notes', host), { headers: { Accept: 'application/json', Cookie: jsonHeaders.Cookie } });
  assert.equal(listRes.status, 200);
  assert.equal((await listRes.json()).notes.length, 1);
  const jsonDelete = await fetch(new URL(`/notes/${createdJson.note.id}`, host), {
    method: 'DELETE', headers: { ...jsonHeaders, 'X-CSRF-TOKEN': createdJson.token || afterDelete.token },
  });
  assert.equal(jsonDelete.status, 200);
} else {
  throw new Error('Expected QA phase write or recover');
}
