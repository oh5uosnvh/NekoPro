// Package fastup selects the private adapter without copying its implementation.
package fastup

import (
	"context"
	"strings"

	mg "github.com/oh5uosnvh/fastup-mod/fastup"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing-box/protocol/trojan"
)

func RegisterOutbound(r *outbound.Registry) { mg.RegisterOutbound(r) }
func RegisterTrojanOutbound(r *outbound.Registry) {
	outbound.Register[option.TrojanOutboundOptions](r, "trojan", newOutbound)
}
func newOutbound(ctx context.Context, router adapter.Router, logger log.ContextLogger, tag string, options option.TrojanOutboundOptions) (adapter.Outbound, error) {
	if !strings.HasSuffix(strings.ToLower(options.Password), "#fastup") {
		return trojan.NewOutbound(ctx, router, logger, tag, options)
	}
	// The reference adapter adds mux/uTLS defaults. Do not mutate caller-owned options.
	if options.Multiplex != nil {
		cloned := *options.Multiplex
		options.Multiplex = &cloned
	}
	if options.TLS != nil {
		cloned := *options.TLS
		options.TLS = &cloned
	}
	return mg.NewOutbound(ctx, router, logger, tag, mg.FastupOutboundOptions{
		TrojanOutboundOptions: options,
		Mpw:                   options.Mpw,
	})
}
