package shadowsocksr

import (
	"bytes"
	"context"
	"net"
	"slices"

	mihomo "github.com/metacubex/mihomo/adapter/outbound"
	MC "github.com/metacubex/mihomo/constant"
	"github.com/sagernet/sing-box/adapter"
	"github.com/sagernet/sing-box/adapter/outbound"
	"github.com/sagernet/sing-box/common/dialer"
	C "github.com/sagernet/sing-box/constant"
	"github.com/sagernet/sing-box/log"
	"github.com/sagernet/sing-box/option"
	"github.com/sagernet/sing/common/buf"
	"github.com/sagernet/sing/common/bufio"
	E "github.com/sagernet/sing/common/exceptions"
	M "github.com/sagernet/sing/common/metadata"
	N "github.com/sagernet/sing/common/network"
)

func RegisterOutbound(registry *outbound.Registry) {
	outbound.Register[option.ShadowsocksROutboundOptions](registry, C.TypeShadowsocksR, NewOutbound)
}

type Outbound struct {
	outbound.Adapter
	dialer N.Dialer
	server M.Socksaddr
	proxy  *mihomo.ShadowSocksR
	logger log.ContextLogger
}

func NewOutbound(ctx context.Context, _ adapter.Router, logger log.ContextLogger, tag string, options option.ShadowsocksROutboundOptions) (adapter.Outbound, error) {
	server := options.ServerOptions.Build()
	if !server.IsValid() || server.Port == 0 {
		return nil, E.New("missing SSR server or port")
	}
	d, err := dialer.New(ctx, options.DialerOptions, options.ServerIsDomain())
	if err != nil {
		return nil, err
	}
	if options.Obfs == "" {
		options.Obfs = "plain"
	}
	if options.Protocol == "" {
		options.Protocol = "origin"
	}
	networks := options.Network.Build()
	proxy, err := mihomo.NewShadowSocksR(mihomo.ShadowSocksROption{
		Name: tag, Server: server.AddrString(), Port: int(server.Port),
		Cipher: options.Method, Password: options.Password,
		Obfs: options.Obfs, ObfsParam: options.ObfsParam,
		Protocol: options.Protocol, ProtocolParam: options.ProtocolParam,
		UDP: slices.Contains(networks, N.NetworkUDP),
	})
	if err != nil {
		return nil, err
	}
	return &Outbound{
		Adapter: outbound.NewAdapterWithDialerOptions(C.TypeShadowsocksR, tag, networks, options.DialerOptions),
		dialer:  d, server: server, proxy: proxy, logger: logger,
	}, nil
}

func (h *Outbound) DialContext(ctx context.Context, network string, destination M.Socksaddr) (net.Conn, error) {
	network = N.NetworkName(network)
	if !slices.Contains(h.Network(), network) {
		return nil, E.Extend(N.ErrUnknownNetwork, network)
	}
	if network == N.NetworkUDP {
		pc, err := h.ListenPacket(ctx, destination)
		if err != nil {
			return nil, err
		}
		return bufio.NewBindPacketConn(pc, destination), nil
	}
	ctx, metadata := adapter.ExtendContext(ctx)
	metadata.Outbound = h.Tag()
	metadata.Destination = destination
	h.logger.InfoContext(ctx, "outbound connection to ", destination)
	conn, err := h.dialer.DialContext(ctx, N.NetworkTCP, h.server)
	if err != nil {
		return nil, err
	}
	meta := &MC.Metadata{NetWork: MC.TCP, DstIP: destination.Addr, Host: destination.Fqdn, DstPort: destination.Port}
	stream, err := h.proxy.StreamConnContext(ctx, conn, meta)
	if err != nil {
		conn.Close()
		return nil, err
	}
	return stream, nil
}

func (h *Outbound) ListenPacket(ctx context.Context, destination M.Socksaddr) (net.PacketConn, error) {
	if !slices.Contains(h.Network(), N.NetworkUDP) {
		return nil, E.Extend(N.ErrUnknownNetwork, N.NetworkUDP)
	}
	ctx, metadata := adapter.ExtendContext(ctx)
	metadata.Outbound = h.Tag()
	metadata.Destination = destination
	h.logger.InfoContext(ctx, "outbound packet connection to ", destination)
	// Keep server DNS, detours and Android socket protection inside sing-box.
	// Encode the target domain on the wire without resolving it on the device.
	conn, err := h.dialer.DialContext(ctx, N.NetworkUDP, h.server)
	if err != nil {
		return nil, err
	}
	return &packetConn{PacketConn: h.proxy.WrapPacketConn(bufio.NewUnbindPacketConnWithAddr(conn, h.server)), server: h.server}, nil
}

type packetConn struct {
	net.PacketConn
	server M.Socksaddr
}

func (c *packetConn) WriteTo(payload []byte, addr net.Addr) (int, error) {
	var packet bytes.Buffer
	destination := M.SocksaddrFromNet(addr)
	if err := M.SocksaddrSerializer.WriteAddrPort(&packet, destination); err != nil {
		return 0, err
	}
	packet.Write(payload)
	if _, err := c.PacketConn.WriteTo(packet.Bytes(), c.server); err != nil {
		return 0, err
	}
	return len(payload), nil
}

func (c *packetConn) ReadFrom(payload []byte) (int, net.Addr, error) {
	// The wire packet includes cipher overhead and an address before the payload.
	buffer := buf.NewSize(65535)
	defer buffer.Release()
	packet := buffer.FreeBytes()
	n, _, err := c.PacketConn.ReadFrom(packet)
	if err != nil {
		return 0, nil, err
	}
	reader := bytes.NewReader(packet[:n])
	source, err := M.SocksaddrSerializer.ReadAddrPort(reader)
	if err != nil {
		return 0, nil, err
	}
	return copy(payload, packet[n-reader.Len():n]), source, nil
}
