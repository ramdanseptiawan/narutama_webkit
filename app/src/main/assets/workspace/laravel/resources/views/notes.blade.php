<!doctype html>
<html lang="id">
<head>
    <meta charset="utf-8">
    <meta name="viewport" content="width=device-width, initial-scale=1">
    <meta name="csrf-token" content="{{ csrf_token() }}">
    <title>Catatan · Narutama</title>
    <link rel="stylesheet" href="/style.css">
</head>
<body>
<main>
    <header class="topbar">
        <div>
            <span class="eyebrow">Laravel · PostgreSQL</span>
            <h1>Catatan</h1>
            <p class="subtitle">Simpan, cari, edit, dan hapus catatan langsung ke PostgreSQL.</p>
        </div>
        <div class="header-meta">
            <span class="count-pill" id="note-count">{{ $total }} catatan</span>
            <button type="button" class="ghost" id="reload-btn">Muat ulang</button>
        </div>
    </header>

    <div
        id="feedback"
        class="banner{{ $errors->any() ? ' error' : '' }}"
        role="{{ $errors->any() ? 'alert' : 'status' }}"
        aria-live="polite"
        @if (!session('status') && !$errors->any()) hidden @endif
    >{{ $errors->any() ? $errors->first() : session('status') }}</div>

    <section class="card composer" aria-label="Buat catatan baru">
        <form id="create-form" action="{{ route('notes.store', [], false) }}" method="post">
            @csrf
            <div class="field-head">
                <label for="body">Catatan baru</label>
                <span class="char-count" id="create-count">{{ mb_strlen((string) old('body')) }} / 500</span>
            </div>
            <textarea
                id="body"
                name="body"
                rows="3"
                maxlength="500"
                placeholder="Tulis catatan di sini…"
                required
            >{{ old('body') }}</textarea>
            <div class="composer-footer">
                <span class="hint">Tekan Ctrl+Enter untuk menyimpan cepat</span>
                <button type="submit" id="create-submit">Simpan catatan</button>
            </div>
        </form>
    </section>

    <section class="list-section" aria-labelledby="notes-title" id="notes-section">
        <div class="list-head">
            <h2 id="notes-title">Catatan tersimpan</h2>
            <div class="search-wrap" @if ($total === 0) hidden @endif id="search-wrap">
                <input
                    type="search"
                    id="search-input"
                    value="{{ $search ?? '' }}"
                    placeholder="Cari catatan…"
                    aria-label="Cari catatan"
                >
            </div>
        </div>

        <div class="empty-state" id="empty-state" @if ($notes->isNotEmpty()) hidden @endif>
            <p class="empty-title" id="empty-title">Belum ada catatan.</p>
            <p class="empty-sub" id="empty-sub">Tulis catatan pertama kamu di atas lalu klik Simpan catatan.</p>
        </div>

        <ul class="notes-list" id="notes-list" @if ($notes->isEmpty()) hidden @endif>
            @foreach ($notes as $note)
                <li class="note-item" data-id="{{ $note->id }}">
                    <p class="note-body">{{ $note->body }}</p>
                    <div class="note-meta">
                        <span class="note-time">
                            <span class="note-id">#{{ $note->id }}</span>
                            <time datetime="{{ $note->updated_at?->toIso8601String() }}">
                                {{ $note->updated_at?->format('d/m/Y H:i') }}
                            </time>
                            @if ($note->updated_at && $note->created_at && $note->updated_at->gt($note->created_at))
                                <span>· diedit</span>
                            @endif
                        </span>
                        <div class="note-actions">
                            <form class="delete-form" action="{{ route('notes.destroy', $note, false) }}" method="post">
                                @csrf
                                @method('DELETE')
                                <button class="danger" type="submit">Hapus</button>
                            </form>
                        </div>
                    </div>
                    <details class="edit-box">
                        <summary>Edit</summary>
                        <form class="edit-form" action="{{ route('notes.update', $note, false) }}" method="post">
                            @csrf
                            @method('PATCH')
                            <label for="note-{{ $note->id }}">Isi catatan</label>
                            <textarea id="note-{{ $note->id }}" name="body" rows="2" maxlength="500" required>{{ $note->body }}</textarea>
                            <div class="actions">
                                <button type="submit">Simpan perubahan</button>
                                <button type="button" class="secondary cancel-edit">Batal</button>
                            </div>
                        </form>
                    </details>
                </li>
            @endforeach
        </ul>
    </section>
</main>

<script type="application/json" id="initial-notes">@json($initialNotes)</script>
<script>
(() => {
    const createForm = document.getElementById('create-form');
    const bodyInput = document.getElementById('body');
    const createCount = document.getElementById('create-count');
    const createSubmit = document.getElementById('create-submit');
    const feedback = document.getElementById('feedback');
    const notesList = document.getElementById('notes-list');
    const emptyState = document.getElementById('empty-state');
    const emptyTitle = document.getElementById('empty-title');
    const emptySub = document.getElementById('empty-sub');
    const noteCount = document.getElementById('note-count');
    const reloadBtn = document.getElementById('reload-btn');
    const searchWrap = document.getElementById('search-wrap');
    const searchInput = document.getElementById('search-input');
    const csrfMeta = document.querySelector('meta[name="csrf-token"]');

    if (!createForm || !bodyInput || !notesList || !window.fetch) return;

    let csrfToken = csrfMeta?.getAttribute('content') || createForm.querySelector('input[name="_token"]')?.value || '';
    let notes = [];
    try {
        notes = JSON.parse(document.getElementById('initial-notes')?.textContent || '[]');
    } catch {
        notes = [];
    }
    let totalNotes = parseInt(noteCount?.textContent || '0', 10) || notes.length;
    let feedbackTimer = null;
    let freshId = null;

    function syncToken(nextToken) {
        if (!nextToken) return;
        csrfToken = nextToken;
        if (csrfMeta) csrfMeta.setAttribute('content', nextToken);
        document.querySelectorAll('input[name="_token"]').forEach((input) => {
            input.value = nextToken;
        });
    }

    function showFeedback(message, isError = false) {
        if (feedbackTimer) clearTimeout(feedbackTimer);
        feedback.textContent = message;
        feedback.classList.toggle('error', isError);
        feedback.setAttribute('role', isError ? 'alert' : 'status');
        feedback.hidden = false;
        if (!isError) {
            feedbackTimer = setTimeout(() => {
                feedback.hidden = true;
            }, 3500);
        }
    }

    function updateCounter() {
        const len = bodyInput.value.length;
        createCount.textContent = `${len} / 500`;
        createCount.classList.toggle('is-near', len >= 450);
    }

    function formatTime(iso) {
        if (!iso) return '';
        const date = new Date(iso);
        if (Number.isNaN(date.getTime())) return '';
        const diffSec = Math.floor((Date.now() - date.getTime()) / 1000);
        if (diffSec < 10) return 'Baru saja';
        if (diffSec < 60) return `${diffSec} dtk lalu`;
        const diffMin = Math.floor(diffSec / 60);
        if (diffMin < 60) return `${diffMin} mnt lalu`;
        try {
            return new Intl.DateTimeFormat('id-ID', {
                day: '2-digit',
                month: 'short',
                year: 'numeric',
                hour: '2-digit',
                minute: '2-digit',
            }).format(date);
        } catch {
            return date.toLocaleString();
        }
    }

    function isEdited(note) {
        if (!note.created_at || !note.updated_at) return false;
        return new Date(note.updated_at).getTime() - new Date(note.created_at).getTime() > 1000;
    }

    async function apiRequest(url, options = {}, retried = false) {
        const headers = {
            Accept: 'application/json',
            'X-Requested-With': 'XMLHttpRequest',
            ...(options.headers || {}),
        };
        if (options.method && options.method !== 'GET') {
            headers['X-CSRF-TOKEN'] = csrfToken;
        }
        const response = await fetch(url, {
            credentials: 'same-origin',
            cache: 'no-store',
            ...options,
            headers,
        });

        if (response.status === 419 && !retried) {
            const refreshed = await fetch('/notes', {
                credentials: 'same-origin',
                cache: 'no-store',
                headers: { Accept: 'application/json', 'X-Requested-With': 'XMLHttpRequest' },
            });
            if (refreshed.ok) {
                const payload = await refreshed.json().catch(() => null);
                if (payload?.token) {
                    syncToken(payload.token);
                    return apiRequest(url, options, true);
                }
            }
            window.location.reload();
            throw new Error('Sesi diperbarui, silakan coba lagi.');
        }

        const data = await response.json().catch(() => null);
        if (!response.ok) {
            const firstError = data?.errors ? Object.values(data.errors).flat()[0] : null;
            throw new Error(firstError || data?.message || `Permintaan gagal (${response.status}).`);
        }
        if (data?.token) syncToken(data.token);
        return data;
    }

    function buildNoteElement(note) {
        const li = document.createElement('li');
        li.className = 'note-item' + (note.id === freshId ? ' is-fresh' : '');
        li.dataset.id = String(note.id);

        const body = document.createElement('p');
        body.className = 'note-body';
        body.textContent = note.body;
        li.appendChild(body);

        const meta = document.createElement('div');
        meta.className = 'note-meta';

        const timeWrap = document.createElement('span');
        timeWrap.className = 'note-time';

        const idBadge = document.createElement('span');
        idBadge.className = 'note-id';
        idBadge.textContent = `#${note.id}`;
        timeWrap.appendChild(idBadge);

        const timeEl = document.createElement('time');
        if (note.updated_at) timeEl.dateTime = note.updated_at;
        timeEl.textContent = formatTime(note.updated_at || note.created_at);
        timeWrap.appendChild(timeEl);

        if (isEdited(note)) {
            const editedEl = document.createElement('span');
            editedEl.textContent = '· diedit';
            timeWrap.appendChild(editedEl);
        }
        meta.appendChild(timeWrap);

        const actions = document.createElement('div');
        actions.className = 'note-actions';

        const deleteForm = document.createElement('form');
        deleteForm.className = 'delete-form';
        deleteForm.action = `/notes/${note.id}`;
        deleteForm.method = 'post';

        const delToken = document.createElement('input');
        delToken.type = 'hidden';
        delToken.name = '_token';
        delToken.value = csrfToken;
        deleteForm.appendChild(delToken);

        const delMethod = document.createElement('input');
        delMethod.type = 'hidden';
        delMethod.name = '_method';
        delMethod.value = 'DELETE';
        deleteForm.appendChild(delMethod);

        const delBtn = document.createElement('button');
        delBtn.type = 'submit';
        delBtn.className = 'danger';
        delBtn.textContent = 'Hapus';
        deleteForm.appendChild(delBtn);

        let confirming = false;
        let confirmTimer = null;
        const cancelDelBtn = document.createElement('button');
        cancelDelBtn.type = 'button';
        cancelDelBtn.className = 'secondary';
        cancelDelBtn.textContent = 'Batal';
        cancelDelBtn.hidden = true;
        cancelDelBtn.addEventListener('click', () => {
            confirming = false;
            if (confirmTimer) clearTimeout(confirmTimer);
            delBtn.textContent = 'Hapus';
            delBtn.className = 'danger';
            cancelDelBtn.hidden = true;
        });

        deleteForm.addEventListener('submit', async (event) => {
            event.preventDefault();
            if (!confirming) {
                confirming = true;
                delBtn.textContent = 'Yakin hapus?';
                delBtn.className = 'danger-solid';
                cancelDelBtn.hidden = false;
                confirmTimer = setTimeout(() => cancelDelBtn.click(), 4000);
                return;
            }
            if (confirmTimer) clearTimeout(confirmTimer);
            delBtn.disabled = true;
            cancelDelBtn.disabled = true;
            delBtn.textContent = 'Menghapus…';
            try {
                const payload = await apiRequest(`/notes/${note.id}`, { method: 'DELETE' });
                notes = notes.filter((item) => item.id !== note.id);
                totalNotes = typeof payload.total === 'number' ? payload.total : Math.max(0, totalNotes - 1);
                render();
                showFeedback(payload.message || 'Catatan dihapus.');
            } catch (err) {
                delBtn.disabled = false;
                cancelDelBtn.disabled = false;
                cancelDelBtn.click();
                showFeedback(err.message, true);
            }
        });

        actions.appendChild(deleteForm);
        actions.appendChild(cancelDelBtn);
        meta.appendChild(actions);
        li.appendChild(meta);

        const details = document.createElement('details');
        details.className = 'edit-box';

        const summary = document.createElement('summary');
        summary.textContent = 'Edit';
        details.appendChild(summary);

        const editForm = document.createElement('form');
        editForm.className = 'edit-form';
        editForm.action = `/notes/${note.id}`;
        editForm.method = 'post';

        const editToken = document.createElement('input');
        editToken.type = 'hidden';
        editToken.name = '_token';
        editToken.value = csrfToken;
        editForm.appendChild(editToken);

        const editMethod = document.createElement('input');
        editMethod.type = 'hidden';
        editMethod.name = '_method';
        editMethod.value = 'PATCH';
        editForm.appendChild(editMethod);

        const editLabel = document.createElement('label');
        editLabel.htmlFor = `note-${note.id}`;
        editLabel.textContent = 'Isi catatan';
        editForm.appendChild(editLabel);

        const editArea = document.createElement('textarea');
        editArea.id = `note-${note.id}`;
        editArea.name = 'body';
        editArea.rows = 2;
        editArea.maxLength = 500;
        editArea.required = true;
        editArea.value = note.body;
        editForm.appendChild(editArea);

        const editActions = document.createElement('div');
        editActions.className = 'actions';

        const saveEditBtn = document.createElement('button');
        saveEditBtn.type = 'submit';
        saveEditBtn.textContent = 'Simpan perubahan';
        editActions.appendChild(saveEditBtn);

        const cancelEditBtn = document.createElement('button');
        cancelEditBtn.type = 'button';
        cancelEditBtn.className = 'secondary cancel-edit';
        cancelEditBtn.textContent = 'Batal';
        cancelEditBtn.addEventListener('click', () => {
            editArea.value = note.body;
            details.open = false;
        });
        editActions.appendChild(cancelEditBtn);

        editForm.appendChild(editActions);
        editForm.addEventListener('submit', async (event) => {
            event.preventDefault();
            const nextBody = editArea.value.trim();
            if (!nextBody) {
                showFeedback('Isi catatan diperlukan.', true);
                editArea.focus();
                return;
            }
            saveEditBtn.disabled = true;
            cancelEditBtn.disabled = true;
            editArea.disabled = true;
            saveEditBtn.textContent = 'Menyimpan…';
            try {
                const payload = await apiRequest(`/notes/${note.id}`, {
                    method: 'PATCH',
                    headers: { 'Content-Type': 'application/json' },
                    body: JSON.stringify({ body: nextBody }),
                });
                notes = notes.map((item) => (item.id === note.id ? payload.note : item));
                freshId = note.id;
                render();
                showFeedback(payload.message || 'Perubahan disimpan.');
                setTimeout(() => {
                    if (freshId === note.id) {
                        freshId = null;
                        notesList.querySelector(`[data-id="${note.id}"]`)?.classList.remove('is-fresh');
                    }
                }, 1400);
            } catch (err) {
                saveEditBtn.disabled = false;
                cancelEditBtn.disabled = false;
                editArea.disabled = false;
                saveEditBtn.textContent = 'Simpan perubahan';
                showFeedback(err.message, true);
            }
        });

        editArea.addEventListener('keydown', (event) => {
            if ((event.ctrlKey || event.metaKey) && event.key === 'Enter') {
                event.preventDefault();
                editForm.requestSubmit();
            }
        });

        details.appendChild(editForm);
        li.appendChild(details);
        return li;
    }

    function render() {
        const keyword = (searchInput?.value || '').trim().toLowerCase();
        const visible = keyword
            ? notes.filter((note) => note.body.toLowerCase().includes(keyword))
            : notes;

        noteCount.textContent = `${totalNotes} catatan`;
        if (searchWrap) searchWrap.hidden = totalNotes === 0 && !keyword;

        notesList.replaceChildren();
        if (visible.length === 0) {
            notesList.hidden = true;
            emptyState.hidden = false;
            if (keyword) {
                emptyTitle.textContent = 'Catatan tidak ditemukan.';
                emptySub.textContent = `Tidak ada catatan yang cocok dengan "${searchInput.value.trim()}".`;
            } else {
                emptyTitle.textContent = 'Belum ada catatan.';
                emptySub.textContent = 'Tulis catatan pertama kamu di atas lalu klik Simpan catatan.';
            }
            return;
        }

        emptyState.hidden = true;
        notesList.hidden = false;
        const fragment = document.createDocumentFragment();
        visible.forEach((note) => fragment.appendChild(buildNoteElement(note)));
        notesList.appendChild(fragment);
    }

    async function loadNotes(silent = false) {
        if (reloadBtn) {
            reloadBtn.disabled = true;
            reloadBtn.textContent = 'Memuat…';
        }
        try {
            const payload = await apiRequest('/notes');
            notes = Array.isArray(payload.notes) ? payload.notes : [];
            totalNotes = typeof payload.total === 'number' ? payload.total : notes.length;
            render();
            if (!silent) showFeedback('Daftar catatan diperbarui.');
        } catch (err) {
            showFeedback(err.message, true);
        } finally {
            if (reloadBtn) {
                reloadBtn.disabled = false;
                reloadBtn.textContent = 'Muat ulang';
            }
        }
    }

    createForm.addEventListener('submit', async (event) => {
        event.preventDefault();
        const text = bodyInput.value.trim();
        if (!text) {
            showFeedback('Isi catatan diperlukan.', true);
            bodyInput.focus();
            return;
        }
        createSubmit.disabled = true;
        bodyInput.disabled = true;
        createSubmit.textContent = 'Menyimpan…';
        try {
            const payload = await apiRequest('/notes', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ body: text }),
            });
            notes = [payload.note, ...notes.filter((item) => item.id !== payload.note.id)].slice(0, 100);
            totalNotes = typeof payload.total === 'number' ? payload.total : totalNotes + 1;
            freshId = payload.note.id;
            bodyInput.value = '';
            if (searchInput && searchInput.value) searchInput.value = '';
            updateCounter();
            render();
            showFeedback(payload.message || 'Catatan disimpan.');
            setTimeout(() => {
                if (freshId === payload.note.id) {
                    freshId = null;
                    notesList.querySelector(`[data-id="${payload.note.id}"]`)?.classList.remove('is-fresh');
                }
            }, 1400);
        } catch (err) {
            showFeedback(err.message, true);
        } finally {
            createSubmit.disabled = false;
            bodyInput.disabled = false;
            createSubmit.textContent = 'Simpan catatan';
            bodyInput.focus();
        }
    });

    bodyInput.addEventListener('input', updateCounter);
    bodyInput.addEventListener('keydown', (event) => {
        if ((event.ctrlKey || event.metaKey) && event.key === 'Enter') {
            event.preventDefault();
            createForm.requestSubmit();
        }
    });

    reloadBtn?.addEventListener('click', () => loadNotes(false));
    searchInput?.addEventListener('input', render);

    updateCounter();
    render();
    window.addEventListener('pageshow', (event) => {
        if (event.persisted) loadNotes(true);
    });
})();
</script>
</body>
</html>
