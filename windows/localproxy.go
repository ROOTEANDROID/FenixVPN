package main

// Proxy local mixto (SOCKS5 y HTTP en el mismo puerto) que sale por la sesión SSH.

import (
	"bufio"
	"context"
	"encoding/binary"
	"io"
	"net"
	"net/http"
	"strconv"
	"strings"
	"sync"
	"time"
)

const localProxyAddr = "127.0.0.1:10808"

type LocalProxy struct {
	s  *Session
	ln net.Listener
}

func StartLocalProxy(s *Session) (*LocalProxy, error) {
	ln, err := net.Listen("tcp", localProxyAddr)
	if err != nil {
		return nil, err
	}
	lp := &LocalProxy{s: s, ln: ln}
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go lp.handle(c)
		}
	}()
	return lp, nil
}

func (lp *LocalProxy) Close() { lp.ln.Close() }

func (lp *LocalProxy) handle(c net.Conn) {
	defer c.Close()
	br := bufio.NewReader(c)
	c.SetReadDeadline(time.Now().Add(30 * time.Second))
	first, err := br.Peek(1)
	if err != nil {
		return
	}
	if first[0] == 5 {
		lp.socks5(c, br)
	} else {
		lp.http(c, br)
	}
}

func (lp *LocalProxy) socks5(c net.Conn, br *bufio.Reader) {
	h := make([]byte, 2)
	if _, err := io.ReadFull(br, h); err != nil {
		return
	}
	if _, err := io.ReadFull(br, make([]byte, h[1])); err != nil {
		return
	}
	c.Write([]byte{5, 0})
	req := make([]byte, 4)
	if _, err := io.ReadFull(br, req); err != nil || req[1] != 1 {
		c.Write([]byte{5, 7, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	var host string
	switch req[3] {
	case 1:
		b := make([]byte, 4)
		io.ReadFull(br, b)
		host = net.IP(b).String()
	case 3:
		l, _ := br.ReadByte()
		b := make([]byte, l)
		io.ReadFull(br, b)
		host = string(b)
	case 4:
		b := make([]byte, 16)
		io.ReadFull(br, b)
		host = net.IP(b).String()
	default:
		return
	}
	pb := make([]byte, 2)
	if _, err := io.ReadFull(br, pb); err != nil {
		return
	}
	addr := net.JoinHostPort(host, strconv.Itoa(int(binary.BigEndian.Uint16(pb))))
	rc, err := lp.s.Dial(context.Background(), addr)
	if err != nil {
		c.Write([]byte{5, 5, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	defer rc.Close()
	c.Write([]byte{5, 0, 0, 1, 0, 0, 0, 0, 0, 0})
	c.SetReadDeadline(time.Time{})
	pipe(c, br, rc)
}

func (lp *LocalProxy) http(c net.Conn, br *bufio.Reader) {
	req, err := http.ReadRequest(br)
	if err != nil {
		return
	}
	c.SetReadDeadline(time.Time{})
	if req.Method == http.MethodConnect {
		rc, err := lp.s.Dial(context.Background(), req.Host)
		if err != nil {
			c.Write([]byte("HTTP/1.1 502 Bad Gateway\r\n\r\n"))
			return
		}
		defer rc.Close()
		c.Write([]byte("HTTP/1.1 200 Connection Established\r\n\r\n"))
		pipe(c, br, rc)
		return
	}
	// HTTP plano: una petición por conexión hacia el destino.
	host := req.Host
	if !strings.Contains(host, ":") {
		host += ":80"
	}
	rc, err := lp.s.Dial(context.Background(), host)
	if err != nil {
		c.Write([]byte("HTTP/1.1 502 Bad Gateway\r\n\r\n"))
		return
	}
	defer rc.Close()
	req.Header.Del("Proxy-Connection")
	req.Header.Del("Proxy-Authorization")
	req.Header.Set("Connection", "close")
	req.Close = true
	if err := req.Write(rc); err != nil {
		return
	}
	io.Copy(c, rc)
}

func pipe(c net.Conn, br *bufio.Reader, rc net.Conn) {
	var wg sync.WaitGroup
	wg.Add(1)
	go func() {
		defer wg.Done()
		io.Copy(rc, br)
		if cw, ok := rc.(interface{ CloseWrite() error }); ok {
			cw.CloseWrite()
		}
	}()
	io.Copy(c, rc)
	c.Close()
	rc.Close()
	wg.Wait()
}
