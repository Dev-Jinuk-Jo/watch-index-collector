package main

import (
	"context"
	"crypto/x509"
	"errors"
	"net"
	"sync/atomic"
	"time"

	browserhttp "github.com/bogdanfinn/fhttp"
	"github.com/bogdanfinn/fhttp/httptrace"
	tlsclient "github.com/bogdanfinn/tls-client"
	"github.com/bogdanfinn/tls-client/profiles"
)

const requestTimeout = 20 * time.Second

var errRepeatedDial = errors.New("browser transport attempted a second connection")

func newBrowserClient(roots *x509.CertPool) (tlsclient.HttpClient, error) {
	var dialed atomic.Bool
	dialer := &net.Dialer{Timeout: requestTimeout}
	return tlsclient.NewHttpClient(
		tlsclient.NewNoopLogger(),
		tlsclient.WithTimeoutSeconds(int(requestTimeout/time.Second)),
		tlsclient.WithClientProfile(profiles.Chrome_150),
		tlsclient.WithNotFollowRedirects(),
		tlsclient.WithDisableHttp3(),
		tlsclient.WithTransportOptions(&tlsclient.TransportOptions{
			RootCAs:                roots,
			MaxResponseHeaderBytes: maxHeaderBytes,
			DisableCompression:     true,
			DisableKeepAlives:      true,
		}),
		tlsclient.WithDialContext(func(ctx context.Context, network, address string) (net.Conn, error) {
			if !dialed.CompareAndSwap(false, true) {
				return nil, errRepeatedDial
			}
			return dialer.DialContext(ctx, network, address)
		}),
	)
}

func singleRequestContext(ctx context.Context, cancel context.CancelFunc) context.Context {
	var used atomic.Bool
	return httptrace.WithClientTrace(ctx, &httptrace.ClientTrace{
		GotConn: func(info httptrace.GotConnInfo) {
			// fhttp can retry refused HTTP/2 streams on the same connection.
			if !used.CompareAndSwap(false, true) {
				cancel()
				_ = info.Conn.Close()
			}
		},
	})
}

func chromeHeaders() browserhttp.Header {
	return browserhttp.Header{
		"sec-ch-ua":                 {"\"Chromium\";v=\"150\", \"Google Chrome\";v=\"150\", \"Not_A Brand\";v=\"99\""},
		"sec-ch-ua-mobile":          {"?0"},
		"sec-ch-ua-platform":        {"\"macOS\""},
		"upgrade-insecure-requests": {"1"},
		"user-agent":                {"Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/150.0.0.0 Safari/537.36"},
		"accept":                    {"text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"},
		"sec-fetch-site":            {"none"},
		"sec-fetch-mode":            {"navigate"},
		"sec-fetch-user":            {"?1"},
		"sec-fetch-dest":            {"document"},
		"accept-encoding":          {"gzip, deflate, br"},
		"accept-language":          {"ko-KR,ko;q=0.9,en-US;q=0.8,en;q=0.7"},
		browserhttp.HeaderOrderKey: {
			"sec-ch-ua", "sec-ch-ua-mobile", "sec-ch-ua-platform", "upgrade-insecure-requests",
			"user-agent", "accept", "sec-fetch-site", "sec-fetch-mode", "sec-fetch-user",
			"sec-fetch-dest", "accept-encoding", "accept-language",
		},
	}
}
