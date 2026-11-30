package v2rayxhttp

import (
	"context"
	"io"
	"net"
	"testing"
	"time"

	http "github.com/metacubex/http"
	"github.com/metacubex/mihomo/transport/xhttp"
	"github.com/sagernet/sing-box/common/dialer"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
)

func TestXHTTPTransportRoundTrip(t *testing.T) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	handler, err := xhttp.NewServerHandler(xhttp.ServerOption{Config: xhttp.Config{Path: "/fixture", Mode: "stream-one"}, ConnHandler: func(c net.Conn) {
		defer c.Close()
		var p [4]byte
		if _, err := io.ReadFull(c, p[:]); err == nil && string(p[:]) == "ping" {
			c.Write([]byte("pong"))
		}
	}})
	if err != nil {
		t.Fatal(err)
	}
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	seen := make(chan bool, 1)
	server := &http.Server{Handler: http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		seen <- r.Header.Get("X-Fixture") == "yes"
		handler.ServeHTTP(w, r)
	})}
	go server.Serve(ln)
	defer server.Close()
	d, err := dialer.New(ctx, option.DialerOptions{}, false)
	if err != nil {
		t.Fatal(err)
	}
	c, err := NewClient(ctx, d, M.ParseSocksaddr(ln.Addr().String()), option.V2RayXHTTPOptions{Host: ln.Addr().String(), Path: "/fixture", Mode: "stream-one", Headers: map[string]string{"X-Fixture": "yes"}}, nil)
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	conn, err := c.DialContext(ctx)
	if err != nil {
		t.Fatal(err)
	}
	defer conn.Close()
	if _, err = conn.Write([]byte("ping")); err != nil {
		t.Fatal(err)
	}
	var p [4]byte
	if _, err = io.ReadFull(conn, p[:]); err != nil || string(p[:]) != "pong" {
		t.Fatalf("bad response %v", err)
	}
	if !<-seen {
		t.Fatal("header not forwarded")
	}
}
