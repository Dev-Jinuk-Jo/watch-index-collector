package main

import (
	"context"
	"encoding/json"
	"errors"
	"flag"
	"fmt"
	"io"
	"net"
	"net/url"
	"os"
	"path/filepath"
	"strings"
	"time"

	browserhttp "github.com/bogdanfinn/fhttp"
)

const (
	maxBodyBytes   = 16 << 20
	maxHeaderBytes = 64 << 10
)

type responseMetadata struct {
	URL         string        `json:"url"`
	Status      int           `json:"status"`
	ContentType string        `json:"contentType"`
	RetryAfter  *string       `json:"retryAfter"`
	ElapsedMs   int64         `json:"elapsedMs"`
	PeakRSSBytes int64        `json:"peakRssBytes,omitempty"`
	Error       *captureError `json:"error"`
}

type captureError struct {
	Code    string `json:"code"`
	Message string `json:"message"`
	cause   error
}

type requester interface {
	Do(*browserhttp.Request) (*browserhttp.Response, error)
}

func main() {
	target := flag.String("url", "", "validated official HTTPS URL")
	dir := flag.String("output-dir", "", "existing empty directory for response artifacts")
	flag.Parse()
	if flag.NArg() != 0 || *dir == "" {
		flag.Usage()
		os.Exit(2)
	}
	if err := run(*target, *dir); err != nil {
		fmt.Fprintln(os.Stderr, "browser-fetch did not complete")
		os.Exit(1)
	}
}

func run(target, dir string) error {
	entries, err := os.ReadDir(dir)
	if err != nil || len(entries) != 0 {
		return errors.New("output directory must exist and be empty")
	}

	body, err := os.OpenFile(filepath.Join(dir, "body.bin"), os.O_WRONLY|os.O_CREATE|os.O_EXCL, 0600)
	if err != nil {
		return err
	}
	meta := responseMetadata{URL: target}
	headers := []byte("{}")
	started := time.Now()
	parsed, err := url.Parse(target)
	if err != nil || !validURL(parsed) {
		meta.Error = &captureError{"INVALID_URL", "Expected a public HTTPS URL without credentials or fragments.", err}
	} else {
		var capturedHeaders []byte
		capturedHeaders, meta.Error = runRequest(parsed, body, &meta)
		if capturedHeaders != nil {
			headers = capturedHeaders
		}
	}
	if cerr := body.Close(); cerr != nil && meta.Error == nil {
		meta.Error = &captureError{"OUTPUT_ERROR", "Could not close the response body artifact.", cerr}
	}
	meta.ElapsedMs = time.Since(started).Milliseconds()
	meta.PeakRSSBytes = peakRSSBytes()
	return saveResponse(dir, headers, meta)
}

func validURL(target *url.URL) bool {
	if target == nil || target.Scheme != "https" || target.Opaque != "" || target.User != nil || target.Fragment != "" {
		return false
	}
	port := target.Port()
	return target.Hostname() != "" && (port == "" || port == "443")
}

func runRequest(target *url.URL, body io.Writer, meta *responseMetadata) ([]byte, *captureError) {
	client, err := newBrowserClient(nil)
	if err != nil {
		return nil, &captureError{"TRANSPORT_ERROR", "Could not initialize browser transport.", err}
	}
	defer client.CloseIdleConnections()
	ctx, cancel := context.WithTimeout(context.Background(), requestTimeout)
	defer cancel()
	return capture(singleRequestContext(ctx, cancel), client, target.String(), body, meta)
}

func capture(ctx context.Context, client requester, target string, body io.Writer, meta *responseMetadata) ([]byte, *captureError) {
	req, err := browserhttp.NewRequestWithContext(ctx, browserhttp.MethodGet, target, nil)
	if err != nil {
		return nil, &captureError{"INVALID_URL", "Could not form the HTTPS request.", err}
	}
	req.Header = chromeHeaders()
	resp, err := client.Do(req)
	if err != nil {
		return nil, requestError(err)
	}
	defer resp.Body.Close()

	meta.Status = resp.StatusCode
	meta.ContentType = resp.Header.Get("Content-Type")
	if retryAfter := resp.Header.Get("Retry-After"); retryAfter != "" {
		meta.RetryAfter = &retryAfter
	}
	headers, failure := recordedHeaders(resp.Header)
	if failure != nil {
		return nil, failure
	}

	reader := resp.Body
	encoding := strings.ToLower(strings.TrimSpace(resp.Header.Get("Content-Encoding")))
	if encoding != "" && encoding != "identity" && !resp.Uncompressed {
		switch encoding {
		case "gzip", "deflate", "br":
			reader = browserhttp.DecompressBodyByType(resp.Body, encoding)
		default:
			return headers, &captureError{"UNSUPPORTED_CONTENT_ENCODING", "Unsupported response Content-Encoding.", fmt.Errorf("content encoding %q", encoding)}
		}
	}
	return headers, streamBody(body, reader)
}

func recordedHeaders(original browserhttp.Header) ([]byte, *captureError) {
	headers := make(browserhttp.Header)
	for name, values := range original {
		if !strings.EqualFold(name, "Set-Cookie") && !strings.EqualFold(name, "Set-Cookie2") {
			headers[name] = values
		}
	}
	encoded, err := json.Marshal(headers)
	if err != nil {
		return nil, &captureError{"OUTPUT_ERROR", "Could not encode response headers.", err}
	}
	if len(encoded)+1 > maxHeaderBytes {
		return nil, &captureError{"HEADERS_TOO_LARGE", "Response headers exceeded the 64 KiB artifact limit.", nil}
	}
	return append(encoded, '\n'), nil
}

func streamBody(out io.Writer, body io.Reader) *captureError {
	_, err := io.CopyN(out, body, maxBodyBytes)
	if errors.Is(err, io.EOF) {
		return nil
	}
	if err == nil {
		_, err = io.CopyN(io.Discard, body, 1)
		if errors.Is(err, io.EOF) {
			return nil
		}
		if err == nil {
			return &captureError{"BODY_TOO_LARGE", "Decoded response exceeded the 16 MiB body limit.", nil}
		}
	}
	if isTimeout(err) {
		return &captureError{"TIMEOUT", "Request timed out while receiving the body.", err}
	}
	return &captureError{"BODY_READ_ERROR", "Could not store the complete response body.", err}
}

func requestError(err error) *captureError {
	if isTimeout(err) {
		return &captureError{"TIMEOUT", "Request timed out before receiving response headers.", err}
	}
	return &captureError{"TRANSPORT_ERROR", "HTTPS request failed before receiving response headers.", err}
}

func isTimeout(err error) bool {
	var networkError net.Error
	return errors.Is(err, context.DeadlineExceeded) || (errors.As(err, &networkError) && networkError.Timeout())
}

func saveResponse(dir string, headers []byte, meta responseMetadata) error {
	if err := os.WriteFile(filepath.Join(dir, "headers.json"), headers, 0600); err != nil {
		return err
	}
	if meta.Error != nil && meta.Error.cause != nil {
		var chain strings.Builder
		for err := meta.Error.cause; err != nil; err = errors.Unwrap(err) {
			fmt.Fprintf(&chain, "%T: %v\n", err, err)
		}
		if err := os.WriteFile(filepath.Join(dir, "error.log"), []byte(chain.String()), 0600); err != nil {
			return err
		}
	}
	encoded, err := json.Marshal(meta)
	if err != nil {
		return err
	}
	if err := os.WriteFile(filepath.Join(dir, "response.json"), append(encoded, '\n'), 0600); err != nil {
		return err
	}
	if meta.Error != nil {
		return errors.New(meta.Error.Code)
	}
	return nil
}
