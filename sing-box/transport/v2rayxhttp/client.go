package v2rayxhttp

import (
	"context"
	"net"

	http "github.com/metacubex/http"
	xhttp "github.com/metacubex/mihomo/transport/xhttp"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/common/tls"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

type Client struct{ *xhttp.Client }

func (c *Client) DialContext(ctx context.Context) (net.Conn, error) { return c.Dial(ctx) }
func NewClient(ctx context.Context, dialer N.Dialer, server M.Socksaddr, options option.V2RayXHTTPOptions, tlsConfig tls.Config) (adapter.V2RayClientTransport, error) {
	host := options.Host
	if host == "" {
		host = server.String()
	}
	cfg := &xhttp.Config{Host: host, Path: options.Path, Mode: options.Mode, Headers: options.Headers, NoSSEHeader: options.NoSSEHeader, NoGRPCHeader: options.NoGRPCHeader, XPaddingBytes: options.XPaddingBytes, ScMaxEachPostBytes: options.ScMaxEachPostBytes, ScMinPostsIntervalMs: options.ScMinPostsIntervalMs}
	// Use explicit HTTP/1.1: common/tls remains responsible for authentication,
	// Android protection and the caller's resolver/detour remain in the sing dialer.
	makeTransport := func() http.RoundTripper {
		return xhttp.NewTransport(func(ctx context.Context) (net.Conn, error) { return dialer.DialContext(ctx, N.NetworkTCP, server) }, func(ctx context.Context, c net.Conn, _ bool) (net.Conn, error) {
			if tlsConfig == nil {
				return c, nil
			}
			cloned := tlsConfig.Clone()
			cloned.SetNextProtos([]string{"http/1.1"})
			return tls.ClientHandshake(ctx, c, cloned)
		}, nil, []string{"http/1.1"}, 0, 0)
	}
	c, err := xhttp.NewClient(cfg, makeTransport, nil, false)
	if err != nil {
		return nil, err
	}
	return &Client{c}, nil
}
