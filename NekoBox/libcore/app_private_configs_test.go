package libcore

import (
	"context"
	"os"
	"path/filepath"
	"testing"

	box "github.com/sagernet/sing-box"
	"github.com/sagernet/sing-box/option"
)

// CI sets NEKOPRO_FIXTURE_DIR after the App's actual buildConfig exporter runs.
// Absence is optional locally, but a configured empty/missing directory fails.
func TestAppGeneratedPrivateConfigs(t *testing.T) {
	dir := os.Getenv("NEKOPRO_FIXTURE_DIR")
	if dir == "" {
		t.Skip("App-generated fixture directory not supplied")
	}
	entries, err := os.ReadDir(dir)
	if err != nil {
		t.Fatal("cannot read configured App fixture directory")
	}
	ctx := box.Context(context.Background(), nekoboxAndroidInboundRegistry(), nekoboxAndroidOutboundRegistry(), nekoboxAndroidEndpointRegistry(), nekoboxAndroidDNSTransportRegistry(nil), nekoboxAndroidServiceRegistry(), nekoboxAndroidCertificateProviderRegistry())
	count := 0
	for _, entry := range entries {
		if entry.IsDir() || filepath.Ext(entry.Name()) != ".json" {
			continue
		}
		count++
		t.Run(entry.Name(), func(t *testing.T) {
			raw, err := os.ReadFile(filepath.Join(dir, entry.Name()))
			if err != nil || len(raw) == 0 {
				t.Fatal("empty or unreadable fixture")
			}
			var opts option.Options
			if err = opts.UnmarshalJSONContext(ctx, raw); err != nil {
				t.Fatalf("full App config decode: %v", err)
			}
			if len(opts.Outbounds) == 0 || len(opts.Inbounds) == 0 {
				t.Fatal("fixture is not a complete App config")
			}
		})
	}
	if count == 0 {
		t.Fatal("configured App fixture directory has no JSON files")
	}
}
