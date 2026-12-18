import { createServer } from 'node:http';
import { spawn } from 'node:child_process';
import { readFileSync } from 'node:fs';
import { createInterface } from 'node:readline';
import { proxyToUpstream, startDemoGate } from './gate.mjs';

const approved = JSON.parse(readFileSync('/narutama/share.json', 'utf8'));
const upstreamPort = Number(approved.upstreamPort);
if (!Number.isInteger(upstreamPort) || upstreamPort < 1 || upstreamPort > 65535) {
  throw Error('Port server lokal tidak valid.');
}
const elapsed = () => {
  try {
    const value = Number(readFileSync('/proc/uptime', 'utf8').split(' ')[0]) * 1000;
    if (Number.isFinite(value)) return value;
  } catch {
    // Android SELinux blocks /proc/uptime for untrusted apps; fall back to Node's monotonic clock.
    // The Kotlin supervisor also enforces the lease using SystemClock.elapsedRealtime().
  }
  return performance.now();
};
if (!Number.isFinite(elapsed())) throw Error('Waktu monotonik perangkat tidak tersedia.');

if (approved.mode === 'cloudflare') {
  const input = createInterface({ input: process.stdin, terminal: false });
  const token = await new Promise((resolve, reject) => {
    input.once('line', value => { resolve(value); input.close(); });
    input.once('close', () => reject(Error('Kanal kendali ditutup sebelum autentikasi.')));
  });
  if (!/^[A-Za-z0-9_=+/-]{20,8192}$/.test(token)) throw Error('Token connector tidak valid.');
  const session = await startDemoGate({
    ...approved, upstreamPort, now: elapsed, control: process.stdin, port: 8787,
  });
  const connector = spawn('/narutama/cloudflared', [
    'tunnel', '--no-autoupdate', 'run',
  ], { stdio: 'ignore', env: { ...process.env, TUNNEL_TOKEN: token } });
  const stopConnector = () => {
    session.revoke();
    connector.kill('SIGTERM');
    setTimeout(() => connector.kill('SIGKILL'), 1500).unref();
  };
  process.stdin.once('end', stopConnector);
  process.stdin.once('close', stopConnector);
  process.once('SIGTERM', stopConnector);
  connector.once('spawn', () => console.log('connector=start'));
  connector.once('error', () => { console.error('Connector tidak dapat dimulai.'); stopConnector(); });
  connector.once('exit', () => { session.revoke(); process.stdin.destroy(); });
  setTimeout(stopConnector, approved.ttlMinutes * 60_000).unref();
} else {
  const { address, port, code } = approved;
  const sockets = new Set();
  const hosts = new Set([`${address}:${port}`]);
  const externalOrigin = `http://${address}:${port}`;
  const deadline = elapsed() + 30 * 60_000;
  const server = createServer({
    maxHeaderSize: 16384, headersTimeout: 10000, requestTimeout: 30000, keepAliveTimeout: 5000,
  }, (req, res) => {
    if (elapsed() >= deadline) return close();
    if (!hosts.has(req.headers.host)) return res.writeHead(404).end();

    const path = (req.url || '/').split('?', 1)[0];
    if (path === `/verify/${code}` && req.method === 'GET') {
      console.log('verify=ok');
      return res.writeHead(200, { 'Content-Type': 'text/plain; charset=utf-8', 'Cache-Control': 'no-store' })
        .end('Narutama · koneksi terverifikasi');
    }
    proxyToUpstream(req, res, { upstreamPort, externalOrigin, proto: 'http' });
  });
  function close() {
    server.close();
    for (const socket of sockets) socket.destroy();
    process.stdin.destroy();
  }
  server.maxConnections = 64;
  server.on('connection', socket => {
    sockets.add(socket);
    socket.once('close', () => sockets.delete(socket));
    socket.setTimeout(30000, () => socket.destroy());
  });
  server.on('upgrade', (_req, socket) => socket.destroy());
  server.on('connect', (_req, socket) => socket.destroy());
  server.on('error', error => {
    console.error(`Listener gagal (${error.code ?? 'unknown'}).`);
    close();
  });
  process.stdin.once('end', close);
  process.stdin.once('close', close);
  process.once('SIGTERM', close);
  process.stdin.resume();
  setTimeout(close, 30 * 60_000).unref();
  server.listen(port, address, () => console.log('share=ready'));
}
