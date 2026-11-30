package x365

import (
	"testing"

	"github.com/sagernet/sing-box/option"
)

func TestPrepareX365TransportEfanUA(t *testing.T) {
	original := &option.V2RayTransportOptions{Type: "xhttp"}
	original.XHTTPOptions.Headers = map[string]string{"X-Trace": "retained"}
	prepared := prepareX365Transport(original)
	if got := prepared.XHTTPOptions.Headers["User-Agent"]; got != efanXHTTPUserAgent {
		t.Fatalf("unexpected UA %q", got)
	}
	if got := prepared.XHTTPOptions.Headers["X-Trace"]; got != "retained" {
		t.Fatalf("lost user header: %q", got)
	}
	if _, ok := original.XHTTPOptions.Headers["User-Agent"]; ok {
		t.Fatal("mutated original headers")
	}
}

func TestPrepareX365TransportKeepExplicitUA(t *testing.T) {
	original := &option.V2RayTransportOptions{Type: "xhttp"}
	original.XHTTPOptions.Headers = map[string]string{"User-Agent": "custom"}
	if got := prepareX365Transport(original).XHTTPOptions.Headers["User-Agent"]; got != "custom" {
		t.Fatalf("overrode explicitly configured user-agent: %q", got)
	}
}

func TestPrepareX365TransportKeepLowercaseUA(t *testing.T) {
	original := &option.V2RayTransportOptions{Type: "xhttp"}
	original.XHTTPOptions.Headers = map[string]string{"user-agent": "custom-lowercase"}
	got := prepareX365Transport(original).XHTTPOptions.Headers
	if got["user-agent"] != "custom-lowercase" || got["User-Agent"] != "" {
		t.Fatalf("overrode explicitly configured lowercase user-agent: %v", got)
	}
}

func TestPrepareX365TransportOnlyXHTTP(t *testing.T) {
	original := &option.V2RayTransportOptions{Type: "websocket"}
	prepared := prepareX365Transport(original)
	if prepared.XHTTPOptions.Headers != nil || original.XHTTPOptions.Headers != nil {
		t.Fatal("modified non-XHTTP transport")
	}
	if prepareX365Transport(nil) != nil {
		t.Fatal("nil transport must stay nil")
	}
}
