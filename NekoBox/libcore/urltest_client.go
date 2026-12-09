package libcore

import (
	"context"
	"crypto/tls"
	"errors"
	"github.com/sagernet/sing-box/adapter"
	M "github.com/sagernet/sing/common/metadata"
	"net"
	"net/http"
	"time"
)

func createProxyHttpClient(probeCtx context.Context, manager adapter.OutboundManager, timeout time.Duration) *http.Client {
	if timeout <= 0 {
		timeout = 5 * time.Second
	}
	transport := &http.Transport{
		DialContext: func(ctx context.Context, network, addr string) (net.Conn, error) {
			// net/http can detach its dial from request cancellation for reuse.
			// This transport is private to one probe, so also bind dials to its budget.
			deadline, ok := probeCtx.Deadline()
			if !ok {
				deadline = time.Now().Add(timeout)
			}
			ctx, cancel := context.WithDeadline(ctx, deadline)
			defer cancel()
			stop := context.AfterFunc(probeCtx, cancel)
			defer stop()
			if err := probeCtx.Err(); err != nil {
				return nil, err
			}
			if manager == nil {
				var d net.Dialer
				return d.DialContext(ctx, network, addr)
			}
			destination := M.ParseSocksaddr(addr)
			if proxyOut, ok := manager.Outbound("proxy"); ok {
				return proxyOut.DialContext(ctx, network, destination)
			}
			fallback := manager.Default()
			if fallback == nil {
				return nil, errors.New("URL test: missing default outbound")
			}
			return fallback.DialContext(ctx, network, destination)
		},
		TLSHandshakeTimeout:   timeout,
		ResponseHeaderTimeout: timeout,
		DisableKeepAlives:     false,
		MaxIdleConns:          2,
		IdleConnTimeout:       timeout,
	}
	if roots := currentRootCAs(); roots != nil {
		transport.TLSClientConfig = &tls.Config{RootCAs: roots}
	}
	client := &http.Client{
		Transport: transport,
	}
	return client
}
