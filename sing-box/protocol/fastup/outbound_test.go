package fastup

import (
	"context"
	"crypto/sha256"
	"encoding/hex"
	"io"
	"net"
	"strconv"
	"testing"
	"time"

	mg "github.com/oh5uosnvh/fastup-mod/fastup"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	M "github.com/sagernet/sing/common/metadata"
)

func TestTrojanFastupMarkerWire(t *testing.T) {
	for _, mpw := range []string{"fixture-magic", ""} {
		t.Run("mpw="+mpw, func(t *testing.T) { testTrojanWire(t, "fixture-user#FASTUP", mpw, true) })
	}
}

func TestOrdinaryTrojanIgnoresMpwWithoutMarker(t *testing.T) {
	for _, mpw := range []string{"fixture-magic", ""} {
		t.Run("mpw="+mpw, func(t *testing.T) { testTrojanWire(t, "fixture-user", mpw, false) })
	}
}

func testTrojanWire(t *testing.T, password, mpw string, modified bool) {
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer ln.Close()
	_, p, _ := net.SplitHostPort(ln.Addr().String())
	port, _ := strconv.Atoi(p)
	opts := option.TrojanOutboundOptions{ServerOptions: option.ServerOptions{Server: "127.0.0.1", ServerPort: uint16(port)}, Password: password, Mpw: mpw}
	ob, err := newOutbound(context.Background(), nil, log.NewNOPFactory().Logger(), "fixture", opts)
	if err != nil {
		t.Fatal(err)
	}
	scope := adapter.NewScope(context.Background(), log.NewNOPFactory().Logger())
	defer scope.Close()
	if err = scope.Start("fixture", ob.(adapter.Lifecycle), adapter.StartStateInitialize); err != nil {
		t.Fatal(err)
	}
	got := make(chan []byte, 1)
	go func() {
		c, err := ln.Accept()
		if err != nil {
			got <- nil
			return
		}
		defer c.Close()
		c.SetDeadline(time.Now().Add(3 * time.Second))
		p := make([]byte, 58)
		if _, err = io.ReadFull(c, p); err != nil {
			got <- nil
			return
		}
		got <- p
	}()
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	// FastUP starts a multiplex session; inspect the enclosing Trojan handshake.
	dialDone := make(chan struct{})
	go func() {
		defer close(dialDone)
		c, err := ob.DialContext(ctx, "tcp", M.ParseSocksaddr("fixture.invalid:80"))
		if err == nil {
			if !modified {
				c.Write([]byte("fixture"))
			}
			c.Close()
		}
	}()
	effective := password
	if modified {
		effective = mg.DerivePassword("fixture-user", opts.Mpw)
	}
	sum := sha256.Sum224([]byte(effective))
	expected := hex.EncodeToString(sum[:]) + "\r\n"
	if string(<-got) != expected {
		t.Fatal("FastUP marker or password derivation mismatch")
	}
	cancel()
	<-dialDone
	if opts.Multiplex != nil {
		t.Fatal("modified caller options")
	}
}
