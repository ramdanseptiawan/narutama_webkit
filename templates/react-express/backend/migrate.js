import { readFile } from 'node:fs/promises';
import { Client } from 'pg';

const connectionString = process.env.MIGRATION_DATABASE_URL;
if (!connectionString) throw new Error('MIGRATION_DATABASE_URL is required');
const client = new Client({ connectionString });
await client.connect();
try {
  await client.query('BEGIN');
  await client.query('SELECT pg_advisory_xact_lock(hashtext($1))', ['narutama:notes:migrations']);
  await client.query(await readFile(new URL('./migrations/001-notes.sql', import.meta.url), 'utf8'));
  await client.query('COMMIT');
} catch (error) {
  await client.query('ROLLBACK');
  throw error;
} finally {
  await client.end();
}
