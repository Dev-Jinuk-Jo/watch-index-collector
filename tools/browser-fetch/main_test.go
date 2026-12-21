package main

import (
	"bytes"
	"compress/gzip"
	"context"
	"crypto/x509"
	"encoding/json"
	"errors"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync/atomic"
	"testing"

	"github.com/bogdanfinn/fhttp/httptrace"
)

func TestCaptureHTTP2RedirectAndCompressedDenial(t *testing.T) {
	var requests atomic.Int64
	server := httptest.NewUnstartedServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		requests.Add(1)
		switch r.URL.Path {
		case "/blocked":
			w.Header().Set("Retry-After", "45")
			w.Header().Set("Content-Encoding", "gzip")
			w.Header().Set("Content-Type", "text/html")
			w.Header().Set("Set-Cookie", "visit=do-not-store")
			w.WriteHeader(http.StatusForbidden)
			writer := gzip.NewWriter(w)
			_, _ = writer.Write([]byte("<html>Access denied</html>"))
			_ = writer.Close()
		case "/redirect":
			http.Redirect(w, r, "/blocked", http.StatusFound)
		default:
			w.WriteHeader(http.StatusNotFound)
		}
	}))
	server.EnableHTTP2 = true
	server.StartTLS()
	defer server.Close()
	roots := x509.NewCertPool()
	roots.AddCert(server.Certificate())

	for _, tc := range []struct {
		path   string
		status int
	}{
		{"/redirect", http.StatusFound},
		{"/blocked", http.StatusForbidden},
	} {
		t.Run(tc.path, func(t *testing.T) {
			client, err := newBrowserClient(roots)
			if err != nil {
				t.Fatal(err)
			}
			defer client.CloseIdleConnections()
			ctx, cancel := context.WithCancel(context.Background())
			defer cancel()
			meta := responseMetadata{URL: server.URL + tc.path}
			var body bytes.Buffer
			headers, failure := capture(singleRequestContext(ctx, cancel), client, meta.URL, &body, &meta)
			if failure != nil || meta.Status != tc.status {
				t.Fatalf("metadata = %+v, failure = %+v", meta, failure)
			}
			if tc.path == "/redirect" && !bytes.Contains(headers, []byte("/blocked")) {
				t.Fatalf("redirect location missing from headers")
			}
			if tc.path == "/blocked" {
				if body.String() != "<html>Access denied</html>" || meta.RetryAfter == nil || *meta.RetryAfter != "45" {
					t.Fatalf("denial body or Retry-After was not captured")
				}
				if bytes.Contains(headers, []byte("visit=do-not-store")) {
					t.Fatal("Set-Cookie was persisted")
				}
			}
		})
	}
	if requests.Load() != 2 {
		t.Fatalf("got %d requests, want 2", requests.Load())
	}
}

func TestCaptureLimitsAndArtifactFailure(t *testing.T) {
	var body bytes.Buffer
	failure := streamBody(&body, strings.NewReader(strings.Repeat("x", maxBodyBytes+1)))
	if failure == nil || failure.Code != "BODY_TOO_LARGE" || body.Len() != maxBodyBytes {
		t.Fatalf("body length = %d, error = %+v", body.Len(), failure)
	}
	if _, failure = recordedHeaders(map[string][]string{"X-Large": {strings.Repeat("x", maxHeaderBytes)}}); failure == nil || failure.Code != "HEADERS_TOO_LARGE" {
		t.Fatalf("oversized headers error = %+v", failure)
	}

	dir := t.TempDir()
	if err := run("http://example.invalid", dir); err == nil {
		t.Fatal("non-HTTPS URL succeeded")
	}
	for _, name := range []string{"headers.json", "body.bin", "response.json"} {
		if _, err := os.Stat(filepath.Join(dir, name)); err != nil {
			t.Fatal(err)
		}
	}
	raw, err := os.ReadFile(filepath.Join(dir, "response.json"))
	if err != nil {
		t.Fatal(err)
	}
	var meta responseMetadata
	if err := json.Unmarshal(raw, &meta); err != nil {
		t.Fatal(err)
	}
	if meta.Error == nil || meta.Error.Code != "INVALID_URL" {
		t.Fatalf("metadata = %+v", meta)
	}
}

func TestSecondConnectionCallbackCancelsAndCloses(t *testing.T) {
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	ctx = singleRequestContext(ctx, cancel)
	client, peer := net.Pipe()
	defer client.Close()
	defer peer.Close()
	trace := httptrace.ContextClientTrace(ctx)
	info := httptrace.GotConnInfo{Conn: client}
	trace.GotConn(info)
	if err := ctx.Err(); err != nil {
		t.Fatalf("first connection canceled: %v", err)
	}
	trace.GotConn(info)
	if !errors.Is(ctx.Err(), context.Canceled) {
		t.Fatal("second connection did not cancel")
	}
	if _, err := client.Write([]byte("retry")); err == nil {
		t.Fatal("second connection can still write")
	}
}
