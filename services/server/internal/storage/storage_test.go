package storage

import (
	"context"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/minio/minio-go/v7"

	"github.com/HoldMyTrack/platform/services/server/internal/storage/storagetest"
)

// A listing that fails is an error, so a purge never takes a prefix as emptied and deletes the
// rows that point at objects it never removed; once listing works, the same call removes them.
func TestRemoveByPrefixReportsAFailedListing(t *testing.T) {
	mem := storagetest.New()
	var failListing atomic.Bool
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		listing := r.Method == http.MethodGet && r.URL.Path == "/test/" && !r.URL.Query().Has("location")
		if failListing.Load() && listing {
			w.Header().Set("Content-Type", "application/xml")
			w.WriteHeader(http.StatusForbidden)
			io.WriteString(w, `<Error><Code>AccessDenied</Code><Message>listing refused</Message></Error>`)
			return
		}
		mem.ServeHTTP(w, r)
	}))
	t.Cleanup(srv.Close)
	store, err := New(srv.URL, "test", "test", "test")
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	if err := store.Put(ctx, "raw/u1/a.gpx", strings.NewReader("track"), 5); err != nil {
		t.Fatal(err)
	}

	failListing.Store(true)
	if err := store.RemoveByPrefix(ctx, "raw/u1/"); err == nil {
		t.Fatal("a failed listing reported success")
	}
	failListing.Store(false)
	if err := store.RemoveByPrefix(ctx, "raw/u1/"); err != nil {
		t.Fatalf("listing works again: %v", err)
	}
	// minio's Get is lazy: a missing object errors on the first read.
	rc, err := store.Get(ctx, "raw/u1/a.gpx")
	if err == nil {
		_, err = io.ReadAll(rc)
		rc.Close()
	}
	if err == nil {
		t.Fatal("the object is still there")
	}
}

// A store that stops reading a request's body fails the request instead of holding it forever:
// the transport's response timeout starts only once the body is written.
func TestARequestTheStoreStopsReadingFails(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			t.Cleanup(func() { c.Close() }) // accepted, never read
		}
	}()
	defer func(r int) { minio.MaxRetry = r }(minio.MaxRetry)
	minio.MaxRetry = 1

	store, err := newStore("http://"+ln.Addr().String(), "test", "test", "test", 200*time.Millisecond)
	if err != nil {
		t.Fatal(err)
	}
	// Larger than the socket buffers, so the write stalls.
	body := strings.Repeat("x", 64<<20)
	done := make(chan error, 1)
	go func() {
		done <- store.Put(context.Background(), "raw/u1/a.gpx", strings.NewReader(body), int64(len(body)))
	}()
	select {
	case err := <-done:
		if err == nil {
			t.Fatal("a put the store never read reported success")
		}
	case <-time.After(30 * time.Second):
		t.Fatal("a put the store stopped reading is still waiting")
	}
}

// A request whose body keeps moving succeeds however long it takes, on a connection that sat
// idle first: the transport's read waiting on that connection must not run out meanwhile.
func TestASlowRequestThatKeepsMovingSucceeds(t *testing.T) {
	defer func(r int) { minio.MaxRetry = r }(minio.MaxRetry)
	minio.MaxRetry = 1
	const stall = 400 * time.Millisecond
	mem := storagetest.New()
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		r.Body = io.NopCloser(&slowReader{r: r.Body, slow: 60})
		mem.ServeHTTP(w, r)
	}))
	t.Cleanup(srv.Close)
	store, err := newStore(srv.URL, "test", "test", "test", stall)
	if err != nil {
		t.Fatal(err)
	}
	ctx := context.Background()
	if err := store.Put(ctx, "raw/u1/a.gpx", strings.NewReader("track"), 5); err != nil {
		t.Fatal(err)
	}
	time.Sleep(stall * 3 / 4) // idle, most of the stall timeout

	body := strings.Repeat("x", 4<<20)
	if err := store.Put(ctx, "raw/u1/b.gpx", strings.NewReader(body), int64(len(body))); err != nil {
		t.Fatalf("a slow put that kept moving failed: %v", err)
	}
}

// slowReader takes 10ms over each of its first slow reads, 32 KiB at most, about 600ms in all
// for slow: 60, then reads at full speed. The client's writes keep going while the socket
// buffers fill; the full-speed end drains them, which on loopback hold megabytes, before the
// stall timeout runs out after the client's last write.
type slowReader struct {
	r    io.Reader
	slow int
}

func (s *slowReader) Read(p []byte) (int, error) {
	if s.slow == 0 {
		return s.r.Read(p)
	}
	s.slow--
	time.Sleep(10 * time.Millisecond)
	return io.ReadFull(s.r, p[:min(len(p), 32<<10)])
}
