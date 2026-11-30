package x365

// Wire-format regression tests for the request and response byte layout.

import (
	"bytes"
	"encoding/binary"
	"testing"

	"github.com/gofrs/uuid/v5"
	"github.com/sagernet/sing/common/buf"
	M "github.com/sagernet/sing/common/metadata"
)

// fixtureRequest is a synthetic request with a fixed UUID and IPv4 address.
// The expected bytes lock down field ordering and header length.
var fixtureRequest = []byte{
	0x58, 0x33, 0x36, 0x35, // X365
	0x01, // version
	0x01, // command TCP
	0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77,
	0x88, 0x99, 0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0xff, // uuid
	0x14, 0x66, // port 5222 BE
	0x01,                   // atyp IPv4
	0xc0, 0x00, 0x02, 0x01, // 192.0.2.1
}

// TestEncodeRequestFixture reproduces the synthetic payload byte for byte.
func TestEncodeRequestFixture(t *testing.T) {
	key, err := uuid.FromString("00112233-4455-6677-8899-aabbccddeeff")
	if err != nil {
		t.Fatalf("uuid: %v", err)
	}
	dest := M.ParseSocksaddr("192.0.2.1:5222")

	buffer := buf.New()
	defer buffer.Release()
	if err := encodeRequest(buffer, key, CommandTCP, dest); err != nil {
		t.Fatalf("encode: %v", err)
	}
	got := buffer.Bytes()

	if len(got) != 29 {
		t.Fatalf("length = %d, want 29 (expected header length)", len(got))
	}
	if !bytes.Equal(got, fixtureRequest) {
		t.Fatalf("mismatch\n got %x\nwant %x", got, fixtureRequest)
	}
}

// TestNoSyntheticPrologue verifies the request begins with the protocol header.
func TestNoSyntheticPrologue(t *testing.T) {
	key, _ := uuid.FromString("00112233-4455-6677-8899-aabbccddeeff")
	var stream bytes.Buffer
	if err := WriteRequest(&stream, key, CommandTCP, M.ParseSocksaddr("192.0.2.1:5222"), nil); err != nil {
		t.Fatal(err)
	}
	if !bytes.Equal(stream.Bytes(), fixtureRequest) {
		t.Fatalf("first write = %x, expected request %x", stream.Bytes(), fixtureRequest)
	}
}

// TestHeaderLayout locks every field offset named in the protocol comment.
func TestHeaderLayout(t *testing.T) {
	key, _ := uuid.FromString("00112233-4455-6677-8899-aabbccddeeff")
	dest := M.ParseSocksaddr("192.0.2.1:5222")

	buffer := buf.New()
	defer buffer.Release()
	if err := encodeRequest(buffer, key, CommandTCP, dest); err != nil {
		t.Fatalf("encode: %v", err)
	}
	b := buffer.Bytes()

	if !bytes.Equal(b[0:4], []byte("X365")) {
		t.Fatalf("magic = %x, want X365", b[0:4])
	}
	if b[4] != Version {
		t.Fatalf("version = %#x, want %#x", b[4], Version)
	}
	if b[5] != CommandTCP {
		t.Fatalf("command = %#x, want %#x", b[5], CommandTCP)
	}
	if !bytes.Equal(b[6:22], key[:]) {
		t.Fatalf("uuid = %x", b[6:22])
	}
	if port := binary.BigEndian.Uint16(b[22:24]); port != 5222 {
		t.Fatalf("port = %d, want 5222 (offset 22, BEFORE atyp)", port)
	}
	if b[24] != 0x01 {
		t.Fatalf("atyp = %#x, want 0x01 ipv4", b[24])
	}
	if !bytes.Equal(b[25:29], []byte{192, 0, 2, 1}) {
		t.Fatalf("addr = %v", b[25:29])
	}
}

// TestDomainDestination covers the vmess domain encoding (atyp 0x02).
func TestDomainDestination(t *testing.T) {
	key, _ := uuid.FromString("00112233-4455-6677-8899-aabbccddeeff")
	dest := M.ParseSocksaddr("example.test:443")

	buffer := buf.New()
	defer buffer.Release()
	if err := encodeRequest(buffer, key, CommandTCP, dest); err != nil {
		t.Fatalf("encode: %v", err)
	}
	b := buffer.Bytes()

	if binary.BigEndian.Uint16(b[22:24]) != 443 {
		t.Fatalf("port = %d", binary.BigEndian.Uint16(b[22:24]))
	}
	if b[24] != 0x02 {
		t.Fatalf("atyp = %#x, want 0x02 domain", b[24])
	}
	if b[25] != 12 || string(b[26:38]) != "example.test" {
		t.Fatalf("domain section = %v", b[25:38])
	}
}

// TestUDPCommand checks command byte 2 and ipv4 trailer.
func TestUDPCommand(t *testing.T) {
	dest := M.ParseSocksaddr("1.1.1.1:8443")
	buffer := buf.New()
	defer buffer.Release()
	if err := encodeRequest(buffer, [16]byte{1}, CommandUDP, dest); err != nil {
		t.Fatalf("encode: %v", err)
	}
	b := buffer.Bytes()
	if b[5] != CommandUDP {
		t.Fatalf("command = %#x, want 0x02", b[5])
	}
	if binary.BigEndian.Uint16(b[22:24]) != 8443 {
		t.Fatalf("port = %d", binary.BigEndian.Uint16(b[22:24]))
	}
	if !bytes.Equal(b[25:29], []byte{1, 1, 1, 1}) {
		t.Fatalf("addr = %v", b[25:29])
	}
}

// TestResponseConsumesFiveBytes guards the classic off-by-one: reading only
// the 4 magic bytes leaves a stray byte that shifts the whole relay stream.
func TestResponseConsumesFiveBytes(t *testing.T) {
	r := bytes.NewReader([]byte{'X', '3', '6', '5', 0x00, 0xAA, 0xBB})
	if err := ReadResponse(r); err != nil {
		t.Fatalf("valid response rejected: %v", err)
	}
	rest := make([]byte, 2)
	if _, err := r.Read(rest); err != nil || rest[0] != 0xAA || rest[1] != 0xBB {
		t.Fatalf("stream shifted after response read: %v %x", err, rest)
	}
}

// TestBadResponseMagic rejects a non-x365 upstream (e.g. a REALITY fallback
// that leaked through as plaintext).
func TestBadResponseMagic(t *testing.T) {
	r := bytes.NewReader([]byte("HTTP/1.1 "))
	if err := ReadResponse(r); err == nil {
		t.Fatal("expected error for non-X365 response")
	}
}

// TestUDPWriteZeroRejected mirrors the official core's "x365 udp: write zero".
func TestUDPWriteZeroRejected(t *testing.T) {
	pc := &PacketConn{destination: M.ParseSocksaddr("1.1.1.1:53")}
	pc.requestWritten = true
	if _, err := pc.Write(nil); err == nil {
		t.Fatal("expected error writing empty datagram after handshake")
	}
}
