import express from 'express';
import { Pool } from 'pg';

const connectionString = process.env.DATABASE_URL;
if (!connectionString) throw new Error('DATABASE_URL is required');

const app = express();
const pool = new Pool({ connectionString, connectionTimeoutMillis: 2000, query_timeout: 4000 });
pool.on('error', (error) => console.error('Idle database connection failed', error.code));
app.disable('x-powered-by');
app.use(express.json({ limit: '8kb' }));
app.use('/api', (_request, response, next) => {
  response.set('Cache-Control', 'no-store');
  next();
});

app.get('/health/ready', async (_request, response) => {
  try {
    await pool.query('SELECT id FROM notes LIMIT 1');
    response.json({ ready: true });
  } catch {
    response.status(503).json({ ready: false });
  }
});

app.get('/api/notes', async (_request, response) => {
  const result = await pool.query('SELECT id, body, created_at FROM notes ORDER BY id DESC LIMIT 100');
  response.json(result.rows);
});

app.post('/api/notes', async (request, response) => {
  const body = noteBody(request.body);
  if (body === null) return response.status(422).json({ error: 'Catatan harus berisi 1–500 karakter.' });
  const result = await pool.query(
    'INSERT INTO notes (body) VALUES ($1) RETURNING id, body, created_at', [body],
  );
  response.status(201).json(result.rows[0]);
});

app.patch('/api/notes/:id', async (request, response) => {
  const id = noteId(request.params.id);
  const body = noteBody(request.body);
  if (id === null) return response.status(404).json({ error: 'Catatan tidak ditemukan.' });
  if (body === null) return response.status(422).json({ error: 'Catatan harus berisi 1–500 karakter.' });
  const result = await pool.query(
    'UPDATE notes SET body = $1 WHERE id = $2 RETURNING id, body, created_at', [body, id],
  );
  if (!result.rowCount) return response.status(404).json({ error: 'Catatan tidak ditemukan.' });
  response.json(result.rows[0]);
});

app.delete('/api/notes/:id', async (request, response) => {
  const id = noteId(request.params.id);
  if (id === null) return response.status(404).json({ error: 'Catatan tidak ditemukan.' });
  const result = await pool.query('DELETE FROM notes WHERE id = $1', [id]);
  if (!result.rowCount) return response.status(404).json({ error: 'Catatan tidak ditemukan.' });
  response.status(204).end();
});

app.use((_request, response) => response.status(404).json({ error: 'Rute tidak ditemukan.' }));
app.use((error, _request, response, next) => {
  if (response.headersSent) return next(error);
  if (error.type === 'entity.too.large') return response.status(413).json({ error: 'Permintaan terlalu besar.' });
  if (error.type === 'entity.parse.failed') return response.status(400).json({ error: 'JSON tidak valid.' });
  console.error('Notes API request failed', error.code ?? error.name);
  response.status(500).json({ error: 'Catatan gagal diproses.' });
});

const host = process.env.HOST ?? '127.0.0.1';
if (host !== '127.0.0.1') throw new Error('The notes API requires IPv4 loopback');
const port = Number(process.env.PORT ?? 8081);
if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Invalid port');
const server = app.listen(port, host);
for (const signal of ['SIGINT', 'SIGTERM']) {
  process.once(signal, () => server.close(() => void pool.end()));
}

function noteBody(value) {
  const body = typeof value?.body === 'string' ? value.body.trim() : '';
  return body && [...body].length <= 500 && !body.includes('\0') ? body : null;
}

function noteId(value) {
  return /^[1-9]\d{0,18}$/.test(value) && BigInt(value) <= 9223372036854775807n ? value : null;
}
