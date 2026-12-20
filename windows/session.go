package main

// Sesión SSH con reconexión automática. El resto del programa pide conexiones con Dial().

import (
	"context"
	"errors"
	"net"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/ssh"
)

type Session struct {
	prof       Profile
	user, pass string
	ips        []net.IP
	logf       func(string, ...any)
	onState    func(state string)

	mu      sync.Mutex
	client  *ssh.Client
	ready   chan struct{}
	ctx     context.Context
	cancel  context.CancelFunc
	authErr error
	gw      *udpGateway
}

func NewSession(p Profile, user, pass string, ips []net.IP, logf func(string, ...any), onState func(string)) *Session {
	ctx, cancel := context.WithCancel(context.Background())
	s := &Session{prof: p, user: user, pass: pass, ips: ips, logf: logf, onState: onState, ready: make(chan struct{}), ctx: ctx, cancel: cancel}
	udpPort := p.Udpgw
	if udpPort == 0 {
		udpPort = 7300
	}
	s.gw = newUDPGateway(s, udpPort)
	return s
}

// Start conecta la primera vez (devuelve error si falla) y después mantiene la sesión viva.
func (s *Session) Start() error {
	c, err := s.connect()
	if err != nil {
		return err
	}
	s.setClient(c)
	go s.loop(c)
	return nil
}

func (s *Session) connect() (*ssh.Client, error) {
	conn, err := dialTransport(s.prof, s.ips, s.logf)
	if err != nil {
		return nil, err
	}
	pass := s.pass
	cfg := &ssh.ClientConfig{
		User: s.user,
		Auth: []ssh.AuthMethod{
			ssh.Password(pass),
			ssh.KeyboardInteractive(func(_, _ string, qs []string, _ []bool) ([]string, error) {
				a := make([]string, len(qs))
				for i := range a {
					a[i] = pass
				}
				return a, nil
			}),
		},
		HostKeyCallback: ssh.InsecureIgnoreHostKey(),
		ClientVersion:   "SSH-2.0-FenixVPN_" + version,
		Timeout:         20 * time.Second,
	}
	conn.SetDeadline(time.Now().Add(25 * time.Second))
	cc, chans, reqs, err := ssh.NewClientConn(conn, s.prof.Host, cfg)
	if err != nil {
		conn.Close()
		if strings.Contains(err.Error(), "unable to authenticate") {
			return nil, errAuth
		}
		return nil, err
	}
	conn.SetDeadline(time.Time{})
	s.logf("Sesión SSH iniciada como %s", s.user)
	return ssh.NewClient(cc, chans, reqs), nil
}

var errAuth = errors.New("usuario o contraseña SSH incorrectos, o la cuenta venció")

func (s *Session) setClient(c *ssh.Client) {
	s.mu.Lock()
	s.client = c
	close(s.ready)
	s.mu.Unlock()
	s.onState("connected")
}

func (s *Session) loop(c *ssh.Client) {
	for {
		done := make(chan struct{})
		go s.keepalive(c, done)
		c.Wait()
		close(done)
		s.mu.Lock()
		s.client = nil
		s.ready = make(chan struct{})
		s.mu.Unlock()
		s.gw.reset()
		if s.ctx.Err() != nil {
			return
		}
		s.onState("reconnecting")
		s.logf("Se cortó la conexión, reconectando…")
		backoff := 2 * time.Second
		for {
			select {
			case <-s.ctx.Done():
				return
			case <-time.After(backoff):
			}
			nc, err := s.connect()
			if err == nil {
				c = nc
				s.setClient(c)
				break
			}
			s.logf("Reintento falló: %v", err)
			if err == errAuth {
				s.onState("auth_error")
				s.Close()
				return
			}
			if backoff < 15*time.Second {
				backoff += 3 * time.Second
			}
		}
	}
}

func (s *Session) keepalive(c *ssh.Client, done chan struct{}) {
	t := time.NewTicker(15 * time.Second)
	defer t.Stop()
	fails := 0
	for {
		select {
		case <-done:
			return
		case <-t.C:
			res := make(chan error, 1)
			go func() { _, _, err := c.SendRequest("keepalive@openssh.com", true, nil); res <- err }()
			select {
			case <-res:
				fails = 0
			case <-time.After(10 * time.Second):
				fails++
			}
			if fails >= 2 {
				c.Close()
				return
			}
		}
	}
}

func (s *Session) current(ctx context.Context) (*ssh.Client, error) {
	for {
		s.mu.Lock()
		c, ready := s.client, s.ready
		s.mu.Unlock()
		if c != nil {
			return c, nil
		}
		select {
		case <-ready:
		case <-s.ctx.Done():
			return nil, errors.New("desconectado")
		case <-ctx.Done():
			return nil, ctx.Err()
		}
	}
}

// Dial abre un canal direct-tcpip por la sesión SSH (el servidor resuelve los nombres).
func (s *Session) Dial(ctx context.Context, addr string) (net.Conn, error) {
	ctx, cancel := context.WithTimeout(ctx, 30*time.Second)
	defer cancel()
	c, err := s.current(ctx)
	if err != nil {
		return nil, err
	}
	type r struct {
		c   net.Conn
		err error
	}
	ch := make(chan r, 1)
	go func() { cn, err := c.Dial("tcp", addr); ch <- r{cn, err} }()
	select {
	case x := <-ch:
		return x.c, x.err
	case <-ctx.Done():
		go func() {
			if x := <-ch; x.c != nil {
				x.c.Close()
			}
		}()
		return nil, ctx.Err()
	}
}

func (s *Session) Close() {
	s.cancel()
	s.mu.Lock()
	c := s.client
	s.mu.Unlock()
	if c != nil {
		c.Close()
	}
	s.gw.reset()
}
