//go:build windows

package main

// Modo VPN completo: adaptador Wintun + pila TCP/IP de gVisor (tun2socks) que manda todo por SSH.

import (
	"context"
	"fmt"
	"net"
	"os/exec"
	"strings"
	"syscall"
	"time"

	"gvisor.dev/gvisor/pkg/tcpip/stack"
	wun "golang.zx2c4.com/wireguard/tun"

	"github.com/xjasonlyu/tun2socks/v2/core"
	"github.com/xjasonlyu/tun2socks/v2/core/device"
	"github.com/xjasonlyu/tun2socks/v2/core/device/tun"
	M "github.com/xjasonlyu/tun2socks/v2/metadata"
	"github.com/xjasonlyu/tun2socks/v2/proxy/reject"
	"github.com/xjasonlyu/tun2socks/v2/tunnel"
)

const (
	tunName = "FenixVPN"
	tunIP   = "10.77.77.2"
	tunGW   = "10.77.77.1"
	tunDNS  = "1.1.1.1"
)

// sshProxy implementa proxy.Proxy de tun2socks sobre la sesión SSH.
type sshProxy struct{ s *Session }

func (p *sshProxy) DialContext(ctx context.Context, m *M.Metadata) (net.Conn, error) {
	return p.s.Dial(ctx, m.DestinationAddress())
}

func (p *sshProxy) DialUDP(*M.Metadata) (net.PacketConn, error) {
	return p.s.gw.open(), nil
}

type TunMode struct {
	dev     device.Device
	stk     *stack.Stack
	exclude []string
	gw      string
}

func run(args ...string) (string, error) {
	cmd := exec.Command(args[0], args[1:]...)
	cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true, CreationFlags: 0x08000000}
	out, err := cmd.CombinedOutput()
	return string(out), err
}

// defaultGateway lee la puerta de enlace actual (antes de levantar el túnel).
func defaultGateway() string {
	out, _ := run("route", "print", "-4", "0.0.0.0")
	best, bestMetric := "", 1<<30
	for _, l := range strings.Split(out, "\n") {
		f := strings.Fields(l)
		if len(f) >= 5 && f[0] == "0.0.0.0" && f[1] == "0.0.0.0" && net.ParseIP(f[2]) != nil && f[2] != tunGW {
			var m int
			fmt.Sscan(f[4], &m)
			if m < bestMetric {
				best, bestMetric = f[2], m
			}
		}
	}
	return best
}

func StartTun(s *Session, serverIPs []net.IP, logf func(string, ...any)) (*TunMode, error) {
	gw := defaultGateway()
	if gw == "" {
		return nil, fmt.Errorf("no encontré la puerta de enlace de tu red")
	}
	t := &TunMode{gw: gw}
	// Las IPs del servidor siguen saliendo por tu red normal.
	for _, ip := range serverIPs {
		if _, err := run("route", "add", ip.String(), "mask", "255.255.255.255", gw, "metric", "1"); err == nil {
			t.exclude = append(t.exclude, ip.String())
		}
	}
	wun.WintunTunnelType = "FenixVPN"
	dev, err := tun.Open(tunName, 1500)
	if err != nil {
		t.Stop()
		return nil, fmt.Errorf("no se pudo crear el adaptador VPN (wintun): %w", err)
	}
	t.dev = dev
	tunnel.T().SetProxy(&sshProxy{s})
	tunnel.T().SetUDPTimeout(60 * time.Second)
	if t.stk, err = core.CreateStack(&core.Config{LinkEndpoint: dev, TransportHandler: tunnel.T()}); err != nil {
		t.Stop()
		return nil, err
	}
	steps := [][]string{
		{"netsh", "interface", "ipv4", "set", "address", "name=" + tunName, "source=static", "addr=" + tunIP, "mask=255.255.255.0", "gateway=none"},
		{"netsh", "interface", "ipv4", "set", "dnsservers", "name=" + tunName, "source=static", "address=" + tunDNS, "register=none", "validate=no"},
		{"netsh", "interface", "ipv4", "set", "interface", tunName, "metric=1"},
		{"netsh", "interface", "ipv4", "add", "route", "0.0.0.0/1", tunName, tunGW, "metric=1", "store=active"},
		{"netsh", "interface", "ipv4", "add", "route", "128.0.0.0/1", tunName, tunGW, "metric=1", "store=active"},
	}
	time.Sleep(500 * time.Millisecond)
	for _, st := range steps {
		var out string
		for i := 0; i < 5; i++ {
			if out, err = run(st...); err == nil {
				break
			}
			time.Sleep(600 * time.Millisecond)
		}
		if err != nil && (st[4] == "address" || st[3] == "add") {
			t.Stop()
			return nil, fmt.Errorf("configurando la VPN: %s", strings.TrimSpace(out))
		}
	}
	run("ipconfig", "/flushdns")
	logf("VPN activa: todo el tráfico de la PC va por FenixVPN")
	return t, nil
}

func (t *TunMode) Stop() {
	tunnel.T().SetProxy(&reject.Reject{})
	if t.stk != nil {
		t.stk.Close()
		t.stk.Wait()
	}
	if t.dev != nil {
		t.dev.Close()
	}
	for _, ip := range t.exclude {
		run("route", "delete", ip, "mask", "255.255.255.255", t.gw)
	}
	run("ipconfig", "/flushdns")
}
