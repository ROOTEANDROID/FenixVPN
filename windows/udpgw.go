package main

// UDP por badvpn-udpgw (127.0.0.1:7300 en la VPS) a través de un canal SSH.
// Trama: [largo u16 LE][flags u8][conid u16 LE][ip][puerto u16 BE][datos].

import (
	"context"
	"encoding/binary"
	"errors"
	"io"
	"net"
	"os"
	"strconv"
	"sync"
	"time"
)

const (
	gwFlagKeepalive = 1 << 0
	gwFlagIPv6      = 1 << 3
)

type udpGateway struct {
	s    *Session
	port int

	mu     sync.Mutex
	conn   net.Conn
	conns  map[uint16]*gwPacketConn
	nextID uint16
	wmu    sync.Mutex
}

func newUDPGateway(s *Session, port int) *udpGateway {
	return &udpGateway{s: s, port: port, conns: map[uint16]*gwPacketConn{}, nextID: 1}
}

func (g *udpGateway) ensure() (net.Conn, error) {
	g.mu.Lock()
	defer g.mu.Unlock()
	if g.conn != nil {
		return g.conn, nil
	}
	c, err := g.s.Dial(context.Background(), net.JoinHostPort("127.0.0.1", itoa(g.port)))
	if err != nil {
		return nil, err
	}
	g.conn = c
	go g.reader(c)
	go g.keepalive(c)
	return c, nil
}

func (g *udpGateway) reset() {
	g.mu.Lock()
	if g.conn != nil {
		g.conn.Close()
		g.conn = nil
	}
	g.mu.Unlock()
}

func (g *udpGateway) drop(c net.Conn) {
	g.mu.Lock()
	if g.conn == c {
		g.conn = nil
	}
	g.mu.Unlock()
	c.Close()
}

func (g *udpGateway) keepalive(c net.Conn) {
	for {
		time.Sleep(10 * time.Second)
		g.mu.Lock()
		alive := g.conn == c
		g.mu.Unlock()
		if !alive {
			return
		}
		if err := g.write(c, []byte{3, 0, gwFlagKeepalive, 0, 0}); err != nil {
			g.drop(c)
			return
		}
	}
}

func (g *udpGateway) write(c net.Conn, b []byte) error {
	g.wmu.Lock()
	defer g.wmu.Unlock()
	c.SetWriteDeadline(time.Now().Add(10 * time.Second))
	_, err := c.Write(b)
	return err
}

func (g *udpGateway) reader(c net.Conn) {
	defer g.drop(c)
	hdr := make([]byte, 2)
	buf := make([]byte, 65535)
	for {
		if _, err := io.ReadFull(c, hdr); err != nil {
			return
		}
		n := int(binary.LittleEndian.Uint16(hdr))
		if n < 3 {
			if _, err := io.ReadFull(c, buf[:n]); err != nil {
				return
			}
			continue
		}
		if _, err := io.ReadFull(c, buf[:n]); err != nil {
			return
		}
		flags := buf[0]
		id := binary.LittleEndian.Uint16(buf[1:3])
		ipLen := 4
		if flags&gwFlagIPv6 != 0 {
			ipLen = 16
		}
		if n < 3+ipLen+2 {
			continue
		}
		ip := net.IP(append([]byte(nil), buf[3:3+ipLen]...))
		port := int(binary.BigEndian.Uint16(buf[3+ipLen:]))
		data := append([]byte(nil), buf[3+ipLen+2:n]...)
		g.mu.Lock()
		pc := g.conns[id]
		g.mu.Unlock()
		if pc != nil {
			pc.push(gwPacket{data, &net.UDPAddr{IP: ip, Port: port}})
		}
	}
}

func (g *udpGateway) open() *gwPacketConn {
	g.mu.Lock()
	defer g.mu.Unlock()
	for g.conns[g.nextID] != nil || g.nextID == 0 {
		g.nextID++
	}
	id := g.nextID
	g.nextID++
	pc := &gwPacketConn{g: g, id: id, in: make(chan gwPacket, 64), closed: make(chan struct{})}
	g.conns[id] = pc
	return pc
}

type gwPacket struct {
	data []byte
	from *net.UDPAddr
}

// gwPacketConn es un net.PacketConn para una sesión UDP (un conid en udpgw).
type gwPacketConn struct {
	g        *udpGateway
	id       uint16
	in       chan gwPacket
	closed   chan struct{}
	once     sync.Once
	deadline time.Time
	dmu      sync.Mutex
}

func (p *gwPacketConn) push(pk gwPacket) {
	select {
	case p.in <- pk:
	default: // cola llena: se descarta, como UDP
	}
}

func (p *gwPacketConn) ReadFrom(b []byte) (int, net.Addr, error) {
	p.dmu.Lock()
	dl := p.deadline
	p.dmu.Unlock()
	var timer <-chan time.Time
	if !dl.IsZero() {
		t := time.NewTimer(time.Until(dl))
		defer t.Stop()
		timer = t.C
	}
	select {
	case pk := <-p.in:
		return copy(b, pk.data), pk.from, nil
	case <-p.closed:
		return 0, nil, net.ErrClosed
	case <-timer:
		return 0, nil, os.ErrDeadlineExceeded
	}
}

func (p *gwPacketConn) WriteTo(b []byte, addr net.Addr) (int, error) {
	ua, ok := addr.(*net.UDPAddr)
	if !ok {
		var err error
		if ua, err = net.ResolveUDPAddr("udp", addr.String()); err != nil {
			return 0, err
		}
	}
	c, err := p.g.ensure()
	if err != nil {
		return 0, err
	}
	ip := ua.IP.To4()
	flags := byte(0)
	if ip == nil {
		ip, flags = ua.IP.To16(), gwFlagIPv6
	}
	if ip == nil {
		return 0, errors.New("dirección inválida")
	}
	body := 3 + len(ip) + 2 + len(b)
	f := make([]byte, 2+body)
	binary.LittleEndian.PutUint16(f, uint16(body))
	f[2] = flags
	binary.LittleEndian.PutUint16(f[3:], p.id)
	copy(f[5:], ip)
	binary.BigEndian.PutUint16(f[5+len(ip):], uint16(ua.Port))
	copy(f[7+len(ip):], b)
	if err := p.g.write(c, f); err != nil {
		p.g.drop(c)
		return 0, err
	}
	return len(b), nil
}

func (p *gwPacketConn) Close() error {
	p.once.Do(func() {
		close(p.closed)
		p.g.mu.Lock()
		delete(p.g.conns, p.id)
		p.g.mu.Unlock()
	})
	return nil
}

func (p *gwPacketConn) LocalAddr() net.Addr { return &net.UDPAddr{IP: net.IPv4zero, Port: int(p.id)} }
func (p *gwPacketConn) SetDeadline(t time.Time) error {
	return p.SetReadDeadline(t)
}
func (p *gwPacketConn) SetReadDeadline(t time.Time) error {
	p.dmu.Lock()
	p.deadline = t
	p.dmu.Unlock()
	return nil
}
func (p *gwPacketConn) SetWriteDeadline(time.Time) error { return nil }

func itoa(i int) string {
	return strconv.Itoa(i)
}
