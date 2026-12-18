package main

import (
	"context"
	"database/sql"
	"encoding/json"
	"errors"
	"log"
	"net"
	"net/http"
	"os"
	"os/signal"
	"strconv"
	"strings"
	"syscall"
	"time"
	"unicode/utf8"

	_ "github.com/lib/pq"
)

type Note struct {
	ID        int64     `json:"id,string"`
	Body      string    `json:"body"`
	CreatedAt time.Time `json:"created_at"`
}

func main() {
	port, err := strconv.Atoi(os.Getenv("NARUTAMA_API_PORT"))
	if err != nil || port < 1 || port > 65535 {
		log.Fatal("invalid loopback port")
	}
	dsn := os.Getenv("DATABASE_URL")
	if dsn == "" {
		log.Fatal("DATABASE_URL is required")
	}

	db, err := sql.Open("postgres", dsn)
	if err != nil {
		log.Fatalf("cannot open database: %v", err)
	}
	defer db.Close()
	db.SetMaxOpenConns(8)
	db.SetMaxIdleConns(4)
	db.SetConnMaxIdleTime(2 * time.Minute)

	mux := http.NewServeMux()
	mux.HandleFunc("GET /health/ready", func(w http.ResponseWriter, r *http.Request) {
		ctx, cancel := context.WithTimeout(r.Context(), 2*time.Second)
		defer cancel()
		var id int64
		err := db.QueryRowContext(ctx, "SELECT id FROM notes LIMIT 1").Scan(&id)
		if err != nil && !errors.Is(err, sql.ErrNoRows) {
			writeJSON(w, http.StatusServiceUnavailable, map[string]bool{"ready": false})
			return
		}
		writeJSON(w, http.StatusOK, map[string]bool{"ready": true})
	})

	mux.HandleFunc("GET /api/notes", func(w http.ResponseWriter, r *http.Request) {
		ctx, cancel := context.WithTimeout(r.Context(), 4*time.Second)
		defer cancel()
		rows, err := db.QueryContext(ctx, "SELECT id, body, created_at FROM notes ORDER BY id DESC LIMIT 100")
		if err != nil {
			log.Printf("list notes failed: %v", err)
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "Catatan gagal dimuat."})
			return
		}
		defer rows.Close()
		notes := []Note{}
		for rows.Next() {
			var n Note
			if err := rows.Scan(&n.ID, &n.Body, &n.CreatedAt); err != nil {
				log.Printf("scan note failed: %v", err)
				writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "Catatan gagal dimuat."})
				return
			}
			notes = append(notes, n)
		}
		if err := rows.Err(); err != nil {
			log.Printf("iterate notes failed: %v", err)
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "Catatan gagal dimuat."})
			return
		}
		writeJSON(w, http.StatusOK, notes)
	})

	mux.HandleFunc("POST /api/notes", func(w http.ResponseWriter, r *http.Request) {
		body, ok := readBody(w, r)
		if !ok {
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 4*time.Second)
		defer cancel()
		var n Note
		err := db.QueryRowContext(
			ctx,
			"INSERT INTO notes (body) VALUES ($1) RETURNING id, body, created_at",
			body,
		).Scan(&n.ID, &n.Body, &n.CreatedAt)
		if err != nil {
			log.Printf("insert note failed: %v", err)
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "Catatan gagal disimpan."})
			return
		}
		writeJSON(w, http.StatusCreated, n)
	})

	mux.HandleFunc("PATCH /api/notes/{id}", func(w http.ResponseWriter, r *http.Request) {
		id, ok := parseID(r.PathValue("id"))
		if !ok {
			writeJSON(w, http.StatusNotFound, map[string]string{"error": "Catatan tidak ditemukan."})
			return
		}
		body, ok := readBody(w, r)
		if !ok {
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 4*time.Second)
		defer cancel()
		var n Note
		err := db.QueryRowContext(
			ctx,
			"UPDATE notes SET body = $1 WHERE id = $2 RETURNING id, body, created_at",
			body, id,
		).Scan(&n.ID, &n.Body, &n.CreatedAt)
		if errors.Is(err, sql.ErrNoRows) {
			writeJSON(w, http.StatusNotFound, map[string]string{"error": "Catatan tidak ditemukan."})
			return
		}
		if err != nil {
			log.Printf("update note failed: %v", err)
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "Catatan gagal diperbarui."})
			return
		}
		writeJSON(w, http.StatusOK, n)
	})

	mux.HandleFunc("DELETE /api/notes/{id}", func(w http.ResponseWriter, r *http.Request) {
		id, ok := parseID(r.PathValue("id"))
		if !ok {
			writeJSON(w, http.StatusNotFound, map[string]string{"error": "Catatan tidak ditemukan."})
			return
		}
		ctx, cancel := context.WithTimeout(r.Context(), 4*time.Second)
		defer cancel()
		res, err := db.ExecContext(ctx, "DELETE FROM notes WHERE id = $1", id)
		if err != nil {
			log.Printf("delete note failed: %v", err)
			writeJSON(w, http.StatusInternalServerError, map[string]string{"error": "Catatan gagal dihapus."})
			return
		}
		affected, _ := res.RowsAffected()
		if affected == 0 {
			writeJSON(w, http.StatusNotFound, map[string]string{"error": "Catatan tidak ditemukan."})
			return
		}
		w.Header().Set("Cache-Control", "no-store")
		w.WriteHeader(http.StatusNoContent)
	})

	server := &http.Server{
		Addr:              net.JoinHostPort("127.0.0.1", strconv.Itoa(port)),
		Handler:           mux,
		ReadHeaderTimeout: 3 * time.Second,
		ReadTimeout:       10 * time.Second,
		WriteTimeout:      10 * time.Second,
		IdleTimeout:       15 * time.Second,
	}

	stop := make(chan os.Signal, 1)
	signal.Notify(stop, syscall.SIGINT, syscall.SIGTERM)
	go func() {
		<-stop
		ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
		defer cancel()
		_ = server.Shutdown(ctx)
	}()

	if err := server.ListenAndServe(); err != nil && !errors.Is(err, http.ErrServerClosed) {
		log.Fatal(err)
	}
}

func parseID(raw string) (int64, bool) {
	if raw == "" || strings.HasPrefix(raw, "0") {
		return 0, false
	}
	id, err := strconv.ParseInt(raw, 10, 64)
	return id, err == nil && id > 0
}

func readBody(w http.ResponseWriter, r *http.Request) (string, bool) {
	var incoming struct {
		Body string `json:"body"`
	}
	dec := json.NewDecoder(http.MaxBytesReader(w, r.Body, 8192))
	if err := dec.Decode(&incoming); err != nil {
		var maxErr *http.MaxBytesError
		if errors.As(err, &maxErr) {
			writeJSON(w, http.StatusRequestEntityTooLarge, map[string]string{"error": "Permintaan terlalu besar."})
			return "", false
		}
		writeJSON(w, http.StatusBadRequest, map[string]string{"error": "JSON tidak valid."})
		return "", false
	}
	body := strings.TrimSpace(incoming.Body)
	if body == "" || utf8.RuneCountInString(body) > 500 || strings.ContainsRune(body, '\x00') {
		writeJSON(w, http.StatusUnprocessableEntity, map[string]string{"error": "Catatan harus berisi 1–500 karakter."})
		return "", false
	}
	return body, true
}

func writeJSON(w http.ResponseWriter, status int, value any) {
	w.Header().Set("Content-Type", "application/json")
	w.Header().Set("Cache-Control", "no-store")
	w.WriteHeader(status)
	_ = json.NewEncoder(w).Encode(value)
}
