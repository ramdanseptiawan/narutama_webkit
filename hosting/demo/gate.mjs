import { createServer, request as httpRequest } from 'node:http';
import { readdir, readFile, lstat } from 'node:fs/promises';
import { join } from 'node:path';
import { createRemoteJWKSet, jwtVerify } from 'jose';

const ttlOptions = [15, 30, 60];
const headers = {
  'Cache-Control': 'no-store',
  'Content-Security-Policy': "default-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'",
  'X-Content-Type-Options': 'nosniff',
};
const mime = {
  js: 'text/javascript; charset=utf-8',
  css: 'text/css; charset=utf-8',
  png: 'image/png',
  jpg: 'image/jpeg',
  webp: 'image/webp',
  woff2: 'font/woff2',
};
const assetPattern = /^\/assets\/[\w-]+\.(?:js|css|png|jpg|webp|woff2)$/;

export async function loadReactSnapshot(distPath, exampleNotes) {
  const files = new Map();
  let bytes = 0;
  async function add(path, name, type) {
    const info = await lstat(name);
    if (!info.isFile() || bytes + info.size > 16 * 1024 * 1024) {
      throw new Error(`Invalid demo asset: ${path}`);
    }
    const body = await readFile(name);
    bytes += body.length;
    if (bytes > 16 * 1024 * 1024) throw new Error('Demo assets exceed the size limit');
    files.set(path, { body, type });
  }
  await add('/', join(distPath, 'index.html'), 'text/html; charset=utf-8');
  const assets = join(distPath, 'assets');
  if (!(await lstat(assets)).isDirectory()) throw new Error('Expected a snapshot assets directory');
  for (const filename of await readdir(assets)) {
    const path = `/assets/${filename}`;
    if (assetPattern.test(path)) await add(path, join(assets, filename), mime[filename.split('.').at(-1)]);
  }
  if (!Array.isArray(exampleNotes) || exampleNotes.length > 100) throw new Error('Invalid demo note list');
  const notes = exampleNotes.map((body, index) => {
    if (typeof body !== 'string' || !body.trim() || [...body].length > 500) {
      throw new Error('Invalid demo note');
    }
    return { id: String(index + 1), body };
  });
  files.set('/api/notes', { body: Buffer.from(JSON.stringify(notes)), type: 'application/json; charset=utf-8' });
  return files;
}

const hopByHop = new Set([
  'connection', 'keep-alive', 'proxy-authenticate', 'proxy-authorization',
  'proxy-connection', 'te', 'trailer', 'upgrade',
]);
const maxProxyBodyBytes = 16 * 1024 * 1024;

export function proxyToUpstream(clientReq, clientRes, { upstreamPort, externalOrigin, proto = 'http' }) {
  return new Promise((resolve) => {
    let settled = false;
    const done = () => {
      if (settled) return;
      settled = true;
      resolve();
    };
    const upstreamOrigin = `http://127.0.0.1:${upstreamPort}`;
    const extLower = externalOrigin.toLowerCase();
    const reqHeaders = {};
    for (const [key, value] of Object.entries(clientReq.headers)) {
      const lower = key.toLowerCase();
      if (value === undefined || hopByHop.has(lower) || lower === 'host') continue;
      reqHeaders[lower] = value;
    }
    reqHeaders.host = `127.0.0.1:${upstreamPort}`;
    if (typeof reqHeaders.origin === 'string' && reqHeaders.origin.toLowerCase() === extLower) {
      reqHeaders.origin = upstreamOrigin;
    }
    if (typeof reqHeaders.referer === 'string') {
      const refLower = reqHeaders.referer.toLowerCase();
      if (refLower === extLower || refLower.startsWith(`${extLower}/`)) {
        reqHeaders.referer = upstreamOrigin + reqHeaders.referer.slice(externalOrigin.length);
      }
    }
    const remote = clientReq.socket?.remoteAddress;
    if (remote) {
      reqHeaders['x-forwarded-for'] = reqHeaders['x-forwarded-for']
        ? `${reqHeaders['x-forwarded-for']}, ${remote}`
        : remote;
    }
    if (clientReq.headers.host) reqHeaders['x-forwarded-host'] = clientReq.headers.host;
    reqHeaders['x-forwarded-proto'] = proto;

    const upstreamReq = httpRequest({
      host: '127.0.0.1',
      port: upstreamPort,
      method: clientReq.method,
      path: clientReq.url || '/',
      headers: reqHeaders,
      timeout: 25_000,
    }, (upstreamRes) => {
      const resHeaders = {};
      for (const [key, value] of Object.entries(upstreamRes.headers)) {
        const lower = key.toLowerCase();
        if (value === undefined || hopByHop.has(lower) || lower === 'transfer-encoding') continue;
        resHeaders[lower] = value;
      }
      if (typeof resHeaders.location === 'string') {
        const loc = resHeaders.location;
        for (const prefix of [upstreamOrigin, `http://localhost:${upstreamPort}`]) {
          if (loc.startsWith(prefix) && (loc.length === prefix.length || loc[prefix.length] === '/')) {
            resHeaders.location = externalOrigin + loc.slice(prefix.length);
            break;
          }
        }
      }
      if (!resHeaders['x-content-type-options']) resHeaders['x-content-type-options'] = 'nosniff';
      if (!clientRes.headersSent && !clientRes.destroyed) {
        clientRes.writeHead(upstreamRes.statusCode ?? 502, resHeaders);
      }
      upstreamRes.pipe(clientRes);
      upstreamRes.once('error', () => {
        if (!clientRes.destroyed) clientRes.destroy();
        done();
      });
      clientRes.once('finish', done);
      clientRes.once('close', done);
    });

    upstreamReq.on('timeout', () => upstreamReq.destroy(new Error('Upstream timeout')));
    upstreamReq.on('error', () => {
      if (!clientRes.headersSent && !clientRes.destroyed) {
        clientRes.writeHead(502, { 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'no-store' })
          .end('Server lokal tidak merespons.');
      } else if (!clientRes.destroyed) {
        clientRes.destroy();
      }
      done();
    });
    clientReq.once('aborted', () => {
      upstreamReq.destroy();
      done();
    });

    let received = 0;
    clientReq.on('data', (chunk) => {
      received += chunk.length;
      if (received > maxProxyBodyBytes) {
        clientReq.destroy();
        upstreamReq.destroy();
        if (!clientRes.headersSent && !clientRes.destroyed) {
          clientRes.writeHead(413, { 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'no-store' })
            .end('Ukuran permintaan terlalu besar.');
        }
        done();
      }
    });
    clientReq.pipe(upstreamReq);
  });
}

export async function startDemoGate({
  hostname, team, audience, identities, snapshot, upstreamPort, control, ttlMinutes = 30,
  now, keyResolver, port = 0,
}) {
  const isProxy = Number.isInteger(upstreamPort) && upstreamPort >= 1 && upstreamPort <= 65535;
  if (!/^(?=.{1,253}$)(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z][a-z0-9-]*$/i.test(hostname ?? '') ||
      !/^[a-z0-9][a-z0-9-]{0,62}$/.test(team ?? '') ||
      !/^[a-f0-9]{64}$/i.test(audience ?? '') ||
      !ttlOptions.includes(ttlMinutes) ||
      !Array.isArray(identities) || !identities.length ||
      !identities.every((email) => typeof email === 'string' && /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email)) ||
      typeof now !== 'function' || !control || control.destroyed || control.readableEnded ||
      (!isProxy && (!snapshot?.has('/') || !snapshot?.has('/api/notes')))) {
    throw new Error('Invalid demo configuration');
  }
  const issuer = `https://${team}.cloudflareaccess.com`;
  const keys = keyResolver ?? createRemoteJWKSet(new URL('/cdn-cgi/access/certs', issuer), {
    timeoutDuration: 2500,
  });
  const allowed = new Set(identities.map((email) => email.toLowerCase()));
  const duration = ttlMinutes * 60_000;
  const deadline = now() + duration;
  const sockets = new Set();
  let revoked = false;
  let inFlight = 0;
  const timer = setTimeout(revoke, duration);
  timer.unref();

  const maxInFlight = isProxy ? 64 : 12;
  const server = createServer({
    maxHeaderSize: 16384,
    headersTimeout: isProxy ? 10000 : 3000,
    requestTimeout: isProxy ? 30000 : 5000,
    keepAliveTimeout: isProxy ? 5000 : 1000,
  }, async (request, response) => {
    response.setTimeout(isProxy ? 30000 : 3000, () => response.destroy());
    if (revoked || now() >= deadline) return revoke();
    if (request.headers.host?.toLowerCase() !== hostname.toLowerCase()) {
      return response.writeHead(404, headers).end();
    }
    if (!isProxy) {
      if (request.method !== 'GET' && request.method !== 'HEAD') {
        return response.writeHead(405, { ...headers, Allow: 'GET, HEAD' }).end();
      }
      if (request.headers['transfer-encoding'] ||
          (request.headers['content-length'] && request.headers['content-length'] !== '0')) {
        return response.writeHead(400, { ...headers, Connection: 'close' }).end();
      }
    }
    const token = request.headers['cf-access-jwt-assertion'];
    if (typeof token !== 'string' || !token || inFlight >= maxInFlight) {
      return response.writeHead(inFlight >= maxInFlight ? 503 : 403, headers).end();
    }
    inFlight++;
    try {
      const { payload } = await jwtVerify(token, keys, {
        issuer, audience, requiredClaims: ['exp', 'email'], algorithms: ['RS256'],
      });
      if (typeof payload.email !== 'string' || !allowed.has(payload.email.toLowerCase())) {
        return response.writeHead(403, headers).end();
      }
      if (revoked || now() >= deadline) return revoke();
      if (response.destroyed) return;

      if (isProxy) {
        await proxyToUpstream(request, response, {
          upstreamPort,
          externalOrigin: `https://${hostname}`,
          proto: 'https',
        });
        return;
      }

      const url = request.url;
      const query = url.indexOf('?');
      const path = query < 0 ? url : url.slice(0, query);
      const file = snapshot.get(path);
      if (!file) return response.writeHead(404, headers).end();
      response.writeHead(200, {
        ...headers,
        'Content-Type': file.type,
        'Content-Length': file.body.length,
      }).end(request.method === 'HEAD' ? undefined : file.body);
    } catch {
      if (!response.destroyed && !response.headersSent) response.writeHead(403, headers).end();
    } finally {
      inFlight--;
    }
  });
  server.maxConnections = isProxy ? 64 : 24;
  server.on('connection', (socket) => {
    sockets.add(socket);
    socket.once('close', () => sockets.delete(socket));
    if (revoked) socket.destroy();
  });
  server.on('upgrade', (_request, socket) => socket.destroy());
  server.on('connect', (_request, socket) => socket.destroy());

  function revoke() {
    if (revoked) return;
    revoked = true;
    clearTimeout(timer);
    control.removeListener('end', revoke);
    control.removeListener('close', revoke);
    control.removeListener('error', revoke);
    server.close();
    for (const socket of sockets) socket.destroy();
  }

  control.once('end', revoke);
  control.once('close', revoke);
  control.once('error', revoke);
  control.resume();
  try {
    await new Promise((resolve, reject) => {
      server.once('error', reject);
      server.once('close', () => reject(new Error('Demo closed before activation')));
      server.listen(port, '127.0.0.1', resolve);
    });
    if (revoked) throw new Error('Demo closed before activation');
    return { port: server.address().port, revoke };
  } catch (error) {
    revoke();
    throw error;
  }
}
