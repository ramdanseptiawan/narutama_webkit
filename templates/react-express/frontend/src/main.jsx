import { useEffect, useState } from 'react';
import { createRoot } from 'react-dom/client';
import './style.css';

async function request(path = '', options) {
  const response = await fetch(`/api/notes${path}`, options);
  if (!response.ok) {
    const result = await response.json().catch(() => ({}));
    throw new Error(result.error ?? 'Layanan catatan belum siap.');
  }
  if (response.status !== 204) return response.json();
}

function Notes() {
  const [notes, setNotes] = useState([]);
  const [editing, setEditing] = useState(null);
  const [body, setBody] = useState('');
  const [error, setError] = useState('');
  const [loading, setLoading] = useState(true);
  const [saving, setSaving] = useState(false);

  async function load() {
    setLoading(true);
    setError('');
    try {
      setNotes(await request());
    } catch (failure) {
      setError(failure.message);
    } finally {
      setLoading(false);
    }
  }

  useEffect(() => { void load(); }, []);

  function reset() {
    setEditing(null);
    setBody('');
  }

  async function save(event) {
    event.preventDefault();
    setSaving(true);
    setError('');
    try {
      const note = await request(editing ? `/${editing}` : '', {
        method: editing ? 'PATCH' : 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ body }),
      });
      setNotes((current) => editing
        ? current.map((item) => item.id === editing ? note : item)
        : [note, ...current].slice(0, 100));
      reset();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setSaving(false);
    }
  }

  async function remove(id) {
    setSaving(true);
    setError('');
    try {
      await request(`/${id}`, { method: 'DELETE' });
      setNotes((current) => current.filter((item) => item.id !== id));
      if (editing === id) reset();
    } catch (failure) {
      setError(failure.message);
    } finally {
      setSaving(false);
    }
  }

  return (
    <main>
      <header><span>Narutama</span><h1>Catatan</h1></header>
      <form onSubmit={save}>
        <label htmlFor="body">{editing ? 'Edit catatan' : 'Catatan baru'}</label>
        <textarea id="body" rows={3} maxLength={500} value={body} required
          disabled={saving} onChange={(event) => setBody(event.target.value)} />
        <div className="actions">
          <button disabled={saving || loading || !body.trim()}>{editing ? 'Simpan perubahan' : 'Simpan catatan'}</button>
          {editing && <button className="secondary" type="button" disabled={saving} onClick={reset}>Batal</button>}
        </div>
      </form>
      {error && <p role="alert" className="error">{error} <button type="button" className="secondary" onClick={load} disabled={saving}>Muat ulang</button></p>}
      <section aria-labelledby="notes-title" aria-busy={loading}>
        <h2 id="notes-title">Catatan tersimpan</h2>
        {loading && <p role="status">Memuat catatan…</p>}
        {!loading && !error && notes.length === 0 && <p>Belum ada catatan.</p>}
        <ul>
          {notes.map((note) => (
            <li key={note.id}>
              <p>{note.body}</p>
              <div className="actions">
                <button className="secondary" disabled={saving} onClick={() => {
                  setEditing(note.id);
                  setBody(note.body);
                  document.getElementById('body')?.focus();
                }}>Edit</button>
                <button className="secondary" disabled={saving} onClick={() => remove(note.id)}>Hapus</button>
              </div>
            </li>
          ))}
        </ul>
      </section>
    </main>
  );
}

createRoot(document.getElementById('root')).render(<Notes />);
