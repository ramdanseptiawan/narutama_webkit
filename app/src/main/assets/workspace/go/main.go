package main

import (
	"encoding/json"
	"errors"
	"log"
	"net"
	"net/http"
	"os"
	"slices"
	"strconv"
	"strings"
	"sync"
	"time"
	"unicode/utf8"
)

type Note struct {
	ID   string `json:"id"`
	Body string `json:"body"`
}

type store struct {
	mu    sync.Mutex
	Notes []Note `json:"notes"`
	Next  int    `json:"next"`
}

func main() {
	port, err := strconv.Atoi(os.Getenv("NARUTAMA_API_PORT"))
	if err != nil || port < 1 || port > 65535 {
		log.Fatal("invalid loopback port")
	}

	data := &store{Notes: []Note{}, Next: 1}
	if bytes, err := os.ReadFile(".narutama/notes.json"); err == nil {
		if err := json.Unmarshal(bytes, data); err != nil {
			log.Fatal("cannot read the existing note store")
		}
	} else if !errors.Is(err, os.ErrNotExist) {
		log.Fatal("cannot open the note store")
	}

	mux := http.NewServeMux()
	mux.HandleFunc("GET /health/ready", func(w http.ResponseWriter, _ *http.Request) {
		write(w, http.StatusOK, map[string]bool{"ready": true})
	})
	mux.HandleFunc("GET /api/notes", func(w http.ResponseWriter, _ *http.Request) {
		data.mu.Lock()
		defer data.mu.Unlock()
		write(w, http.StatusOK, data.Notes)
	})
	mux.HandleFunc("POST /api/notes", func(w http.ResponseWriter, r *http.Request) {
		body, ok := readBody(w, r)
		if !ok {
			return
		}
		data.mu.Lock()
		defer data.mu.Unlock()
		note := Note{ID: strconv.Itoa(data.Next), Body: body}
		updated := append(slices.Clone(data.Notes), note)
		if !data.save(updated, data.Next+1) {
			write(w, http.StatusInternalServerError, map[string]string{"error": "cannot store note"})
			return
		}
		write(w, http.StatusCreated, note)
	})
	mux.HandleFunc("PATCH /api/notes/{id}", func(w http.ResponseWriter, r *http.Request) {
		body, ok := readBody(w, r)
		if !ok {
			return
		}
		data.change(w, r.PathValue("id"), &body)
	})
	mux.HandleFunc("DELETE /api/notes/{id}", func(w http.ResponseWriter, r *http.Request) {
		data.change(w, r.PathValue("id"), nil)
	})

	server := &http.Server{
		Addr: net.JoinHostPort("127.0.0.1", strconv.Itoa(port)), Handler: mux,
		ReadHeaderTimeout: 3 * time.Second, ReadTimeout: 10 * time.Second,
		WriteTimeout: 10 * time.Second, IdleTimeout: 15 * time.Second,
	}
	log.Fatal(server.ListenAndServe())
}

func (s *store) change(w http.ResponseWriter, id string, body *string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	idx := slices.IndexFunc(s.Notes, func(note Note) bool { return note.ID == id })
	if idx < 0 {
		write(w, http.StatusNotFound, map[string]string{"error": "note not found"})
		return
	}
	next := slices.Clone(s.Notes)
	if body == nil {
		next = slices.Delete(next, idx, idx+1)
	} else {
		next[idx].Body = *body
	}
	if !s.save(next, s.Next) {
		write(w, http.StatusInternalServerError, map[string]string{"error": "cannot store note"})
		return
	}
	if body == nil {
		w.WriteHeader(http.StatusNoContent)
	} else {
		write(w, http.StatusOK, next[idx])
	}
}

func (s *store) save(notes []Note, next int) bool {
	bytes, err := json.Marshal(&store{Notes: notes, Next: next})
	if err != nil || os.WriteFile(".narutama/notes.tmp", bytes, 0600) != nil ||
		os.Rename(".narutama/notes.tmp", ".narutama/notes.json") != nil {
		return false
	}
	s.Notes, s.Next = notes, next
	return true
}

func readBody(w http.ResponseWriter, r *http.Request) (string, bool) {
	var incoming struct {
		Body string `json:"body"`
	}
	err := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192)).Decode(&incoming)
	body := strings.TrimSpace(incoming.Body)
	if err != nil || body == "" || utf8.RuneCountInString(body) > 500 {
		write(w, http.StatusUnprocessableEntity, map[string]string{"error": "body must contain 1–500 characters"})
		return "", false
	}
	return body, true
}

func write(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}
