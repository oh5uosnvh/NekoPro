package speedtest

import (
	"context"
	"io"
	"net/http"
	"net/http/httptrace"
	"strings"
	"testing"
)

type fixtureTransport func(*http.Request) (*http.Response, error)

func (f fixtureTransport) RoundTrip(r *http.Request) (*http.Response, error) { return f(r) }

func TestURLTestKeepsLateCallbacksInTheirOwnSample(t *testing.T) {
	var traces []*httptrace.ClientTrace
	client := &http.Client{Transport: fixtureTransport(func(r *http.Request) (*http.Response, error) {
		trace := httptrace.ContextClientTrace(r.Context())
		traces = append(traces, trace)
		trace.WroteHeaders()
		trace.GotFirstResponseByte()
		if len(traces) == 2 {
			// A late callback from the first request must not share captured state
			// with the second request, even while it is actively measuring.
			done := make(chan struct{})
			go func() {
				defer close(done)
				for i := 0; i < 100; i++ {
					traces[0].WroteHeaders()
				}
			}()
			for i := 0; i < 100; i++ {
				trace.WroteHeaders()
				trace.GotFirstResponseByte()
			}
			<-done
		}
		return &http.Response{StatusCode: 204, Body: io.NopCloser(strings.NewReader(""))}, nil
	})}
	ms, err := UrlTestContext(context.Background(), client, "http://127.0.0.1/generate_204", UrlTestStandard_RTT)
	if err != nil || ms < 0 || len(traces) != 2 || traces[0] == traces[1] {
		t.Fatalf("wanted two isolated RTT samples: ms=%d err=%v samples=%d", ms, err, len(traces))
	}
}
