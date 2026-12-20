package main

// Conexión hasta el servidor SSH: TCP (o TLS) + payload estilo inyector, igual que la app Android.

import (
	"bufio"
	"bytes"
	"crypto/tls"
	"errors"
	"fmt"
	"net"
	"regexp"
	"strconv"
	"strings"
	"time"
)

const userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36"

type chunk struct {
	data  []byte
	delay time.Duration
}

var splitRe = regexp.MustCompile(`(?i)\[(split|delay_split|instant_split)\]`)

func substitute(tpl, host string, port int) string {
	hp := host + ":" + strconv.Itoa(port)
	raw := "CONNECT " + hp + " HTTP/1.0"
	out := strings.ReplaceAll(strings.ReplaceAll(tpl, "\r\n", "\n"), "\n", "\r\n")
	pairs := [][2]string{
		{"[real_raw]", raw + "\r\n\r\n"}, {"[raw]", raw}, {"[netdata]", raw}, {"[method]", "CONNECT"},
		{"[host_port]", hp}, {"[ssh]", hp}, {"[host]", host}, {"[port]", strconv.Itoa(port)},
		{"[protocol]", "HTTP/1.1"}, {"[ua]", userAgent}, {"[crlf]", "\r\n"}, {"[lfcr]", "\n\r"},
		{"[lf]", "\n"}, {"[cr]", "\r"},
	}
	for _, p := range pairs {
		re := regexp.MustCompile(`(?i)` + regexp.QuoteMeta(p[0]))
		out = re.ReplaceAllLiteralString(out, p[1])
	}
	return out
}

func expandPayload(tpl, host string, port int) []chunk {
	text := substitute(tpl, host, port)
	var out []chunk
	var delay time.Duration
	last := 0
	for _, m := range splitRe.FindAllStringSubmatchIndex(text, -1) {
		if part := text[last:m[0]]; part != "" {
			out = append(out, chunk{[]byte(part), delay})
		}
		switch strings.ToLower(text[m[2]:m[3]]) {
		case "delay_split":
			delay = time.Second
		case "instant_split":
			delay = 0
		default:
			delay = 200 * time.Millisecond
		}
		last = m[1]
	}
	if tail := text[last:]; tail != "" {
		out = append(out, chunk{[]byte(tail), delay})
	}
	return out
}

// bufConn lee a través de un bufio.Reader (lo que quedó después de la respuesta HTTP).
type bufConn struct {
	net.Conn
	r *bufio.Reader
}

func (c *bufConn) Read(b []byte) (int, error) { return c.r.Read(b) }

// dialTransport abre el camino crudo hasta sshd. ips: IPs ya resueltas del destino (para no resolver por el túnel).
func dialTransport(p Profile, ips []net.IP, logf func(string, ...any)) (net.Conn, error) {
	host, port := p.Host, p.Port
	usesPayload := strings.Contains(p.Mode, "payload") || p.Payload != ""
	if usesPayload && p.Proxy != "" && p.ProxyPort > 0 {
		host, port = p.Proxy, p.ProxyPort
	}
	var conn net.Conn
	var err error
	d := net.Dialer{Timeout: 15 * time.Second, KeepAlive: 30 * time.Second}
	if len(ips) == 0 {
		ips, _ = resolve(host)
	}
	for _, ip := range ips {
		if conn, err = d.Dial("tcp", net.JoinHostPort(ip.String(), strconv.Itoa(port))); err == nil {
			break
		}
	}
	if conn == nil {
		if err == nil {
			err = errors.New("no se pudo resolver " + host)
		}
		return nil, err
	}
	if tc, ok := conn.(*net.TCPConn); ok {
		tc.SetNoDelay(true)
	}
	logf("Conectado a %s:%d", hostLabel(p, host), port)

	if strings.HasPrefix(p.Mode, "ssl") {
		sni := p.SNI
		if sni == "" {
			sni = p.Host
		}
		cfg := &tls.Config{InsecureSkipVerify: true, MinVersion: tls.VersionTLS10}
		if net.ParseIP(sni) == nil {
			cfg.ServerName = sni
		}
		tc := tls.Client(conn, cfg)
		tc.SetDeadline(time.Now().Add(15 * time.Second))
		if err := tc.Handshake(); err != nil {
			conn.Close()
			return nil, fmt.Errorf("TLS: %w", err)
		}
		tc.SetDeadline(time.Time{})
		conn = tc
		logf("TLS listo")
	}

	br := bufio.NewReaderSize(conn, 32<<10)
	if usesPayload && p.Payload != "" {
		chunks := expandPayload(p.Payload, p.Host, p.Port)
		for _, c := range chunks {
			if c.delay > 0 {
				time.Sleep(c.delay)
			}
			if _, err := conn.Write(c.data); err != nil {
				conn.Close()
				return nil, err
			}
		}
		logf("Payload enviado (%d partes)", len(chunks))
		// Respuestas HTTP del proxy/websocket (puede haber más de una, ej. 200 y luego 101).
		wait := 15 * time.Second
		for i := 0; i < 4; i++ {
			conn.SetReadDeadline(time.Now().Add(wait))
			head, err := br.Peek(5)
			if err != nil || string(head) != "HTTP/" {
				break
			}
			status, _ := br.ReadString('\n')
			for {
				l, err := br.ReadString('\n')
				if err != nil || l == "\r\n" || l == "\n" {
					break
				}
			}
			logf("Respuesta: %s", strings.TrimSpace(status))
			wait = 3 * time.Second
		}
		conn.SetReadDeadline(time.Time{})
	}
	// Descarta basura antes del banner "SSH-".
	conn.SetReadDeadline(time.Now().Add(20 * time.Second))
	skipped := 0
	for skipped < 64<<10 {
		b, err := br.Peek(4)
		if err != nil {
			conn.Close()
			return nil, errors.New("el servidor no mandó el saludo SSH (revisá payload o servidor)")
		}
		if bytes.Equal(b, []byte("SSH-")) {
			break
		}
		l, _ := br.ReadSlice('\n')
		skipped += len(l)
	}
	conn.SetReadDeadline(time.Time{})
	return &bufConn{conn, br}, nil
}

func hostLabel(p Profile, h string) string {
	if p.Locked {
		return "servidor protegido"
	}
	return h
}

func resolve(host string) ([]net.IP, error) {
	if ip := net.ParseIP(host); ip != nil {
		return []net.IP{ip}, nil
	}
	all, err := net.LookupIP(host)
	var v4 []net.IP
	for _, ip := range all {
		if ip.To4() != nil {
			v4 = append(v4, ip.To4())
		}
	}
	if len(v4) == 0 && err == nil {
		err = errors.New("sin IPv4 para " + host)
	}
	return v4, err
}
