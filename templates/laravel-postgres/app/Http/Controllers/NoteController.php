<?php

namespace App\Http\Controllers;

use App\Models\Note;
use Illuminate\Http\JsonResponse;
use Illuminate\Http\RedirectResponse;
use Illuminate\Http\Request;
use Illuminate\Http\Response;

class NoteController extends Controller
{
    public function index(Request $request): Response|JsonResponse
    {
        $query = trim((string) $request->query('q', ''));
        $notesQuery = Note::query()->orderByDesc('id');

        if ($query !== '') {
            $escaped = addcslashes($query, '%_\\');
            $notesQuery->where('body', 'ilike', "%{$escaped}%");
        }

        $notes = $notesQuery
            ->limit(100)
            ->get(['id', 'body', 'created_at', 'updated_at']);

        if ($request->expectsJson() || $request->routeIs('notes.list')) {
            return response()
                ->json([
                    'notes' => $notes->map(fn (Note $note): array => $this->serializeNote($note))->values(),
                    'total' => Note::query()->count(),
                    'token' => csrf_token(),
                ])
                ->header('Cache-Control', 'no-store, no-cache, must-revalidate');
        }

        return response()
            ->view('notes', [
                'notes' => $notes,
                'initialNotes' => $notes->map(fn (Note $note): array => $this->serializeNote($note))->values(),
                'total' => Note::query()->count(),
                'search' => $query,
            ])
            ->header('Cache-Control', 'no-store, no-cache, must-revalidate');
    }

    public function store(Request $request): RedirectResponse|JsonResponse
    {
        $note = Note::create($this->validated($request));

        if ($request->expectsJson()) {
            return response()->json([
                'note' => $this->serializeNote($note),
                'total' => Note::query()->count(),
                'message' => 'Catatan disimpan.',
                'token' => csrf_token(),
            ], 201);
        }

        return to_route('notes.index')->with('status', 'Catatan disimpan.');
    }

    public function update(Request $request, Note $note): RedirectResponse|JsonResponse
    {
        $note->update($this->validated($request));
        $note->refresh();

        if ($request->expectsJson()) {
            return response()->json([
                'note' => $this->serializeNote($note),
                'total' => Note::query()->count(),
                'message' => 'Perubahan disimpan.',
                'token' => csrf_token(),
            ]);
        }

        return to_route('notes.index')->with('status', 'Perubahan disimpan.');
    }

    public function destroy(Request $request, Note $note): RedirectResponse|JsonResponse
    {
        $id = $note->id;
        $note->delete();

        if ($request->expectsJson()) {
            return response()->json([
                'deleted_id' => $id,
                'total' => Note::query()->count(),
                'message' => 'Catatan dihapus.',
                'token' => csrf_token(),
            ]);
        }

        return to_route('notes.index')->with('status', 'Catatan dihapus.');
    }

    private function validated(Request $request): array
    {
        return $request->validate(
            ['body' => ['required', 'string', 'max:500', 'not_regex:/\x00/']],
            [
                'body.required' => 'Isi catatan diperlukan.',
                'body.max' => 'Gunakan maksimal 500 karakter.',
                'body.not_regex' => 'Isi catatan mengandung karakter tidak valid.',
            ],
        );
    }

    private function serializeNote(Note $note): array
    {
        return [
            'id' => $note->id,
            'body' => $note->body,
            'created_at' => $note->created_at?->toIso8601String(),
            'updated_at' => $note->updated_at?->toIso8601String(),
        ];
    }
}
