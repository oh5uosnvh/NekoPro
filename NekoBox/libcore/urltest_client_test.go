package libcore

import (
	"context"
	"errors"
	"net"
	"net/http"
	"testing"
	"time"

	"github.com/sagernet/sing-box/adapter"
	M "github.com/sagernet/sing/common/metadata"
)

type probeTestManager struct {
	adapter.OutboundManager
	proxy, fallback adapter.Outbound
}

func (m probeTestManager) Outbound(tag string) (adapter.Outbound, bool) {
	if tag == "proxy" && m.proxy != nil {
		return m.proxy, true
	}
	return nil, false
}
func (m probeTestManager) Default() adapter.Outbound { return m.fallback }

type blockingProbe struct {
	adapter.Outbound
	entered chan M.Socksaddr
	done    chan error
}

func (d blockingProbe) DialContext(ctx context.Context, network string, dest M.Socksaddr) (net.Conn, error) {
	d.entered <- dest
	<-ctx.Done()
	d.done <- ctx.Err()
	return nil, ctx.Err()
}
func TestProbeRouterAndCancellationReachDial(t *testing.T) {
	for _, explicit := range []bool{true, false} {
		cancel := NewLatencyCancellation()
		budget, stop := cancel.withTimeout(time.Second)
		d := blockingProbe{entered: make(chan M.Socksaddr, 1), done: make(chan error, 1)}
		m := probeTestManager{fallback: d}
		if explicit {
			m.proxy = d
			m.fallback = nil
		}
		client := createProxyHttpClient(budget, m, time.Second)
		req, err := http.NewRequestWithContext(budget, http.MethodGet, "http://probe.invalid:8080", nil)
		if err != nil {
			t.Fatal(err)
		}
		result := make(chan error, 1)
		go func() { _, err := client.Do(req); result <- err }()
		select {
		case dest := <-d.entered:
			if dest.Fqdn != "probe.invalid" || dest.Port != 8080 {
				t.Fatal(dest)
			}
		case <-time.After(time.Second):
			t.Fatal("route not used")
		}
		cancel.Cancel()
		if err := <-result; !errors.Is(err, context.Canceled) {
			t.Fatal(err)
		}
		select {
		case e := <-d.done:
			if !errors.Is(e, context.Canceled) {
				t.Fatal(e)
			}
		case <-time.After(time.Second):
			t.Fatal("detached HTTP dial was not canceled")
		}
		stop()
		client.CloseIdleConnections()
	}
}
func TestProbeMissingRouteDoesNotDirectDial(t *testing.T) {
	ctx, stop := context.WithTimeout(context.Background(), time.Second)
	defer stop()
	client := createProxyHttpClient(ctx, probeTestManager{}, time.Second)
	defer client.CloseIdleConnections()
	_, err := client.Transport.(*http.Transport).DialContext(ctx, "tcp", "127.0.0.1:1")
	if err == nil || err.Error() != "URL test: missing default outbound" {
		t.Fatalf("missing route error: %v", err)
	}
}
