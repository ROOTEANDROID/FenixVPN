package main

import (
	"context"
	"encoding/json"
	"net"
	"os"
	"sync"
	"time"
)

// Caché de DNS del servidor: al reconectar, una caída momentánea del DNS de la red (típica en
// datos móviles) ya no deja la app sin conexión ("lookup ...: no such host").

var (
	dnsMu    sync.Mutex
	dnsMem   = map[string]string{}
	dnsLoads = map[string]bool{}
)

const lookupTimeout = 6 * time.Second

func loadDNSCache(path string) {
	if path == "" || dnsLoads[path] {
		return
	}
	dnsLoads[path] = true
	b, err := os.ReadFile(path)
	if err != nil {
		return
	}
	m := map[string]string{}
	if json.Unmarshal(b, &m) == nil {
		for k, v := range m {
			if _, ok := dnsMem[k]; !ok {
				dnsMem[k] = v
			}
		}
	}
}

func saveDNSCache(path string) {
	if path == "" {
		return
	}
	if b, err := json.Marshal(dnsMem); err == nil {
		tmp := path + ".tmp"
		if os.WriteFile(tmp, b, 0o600) == nil {
			_ = os.Rename(tmp, path)
		}
	}
}

// resolveCached returns host:port with the host replaced by an IP: a fresh lookup when the network
// DNS answers, else the last IP that worked. Literal IPs and failures with no cache pass through.
func resolveCached(addr, path string) string {
	host, port, err := net.SplitHostPort(addr)
	if err != nil || net.ParseIP(host) != nil {
		return addr
	}
	ctx, cancel := context.WithTimeout(context.Background(), lookupTimeout)
	ips, err := net.DefaultResolver.LookupIPAddr(ctx, host)
	cancel()
	dnsMu.Lock()
	defer dnsMu.Unlock()
	loadDNSCache(path)
	if err == nil && len(ips) > 0 {
		ip := ips[0].IP
		for _, a := range ips {
			if a.IP.To4() != nil {
				ip = a.IP
				break
			}
		}
		s := ip.String()
		if dnsMem[host] != s {
			dnsMem[host] = s
			saveDNSCache(path)
		}
		return net.JoinHostPort(s, port)
	}
	if ip, ok := dnsMem[host]; ok {
		logf("DNS de la red no respondió para %s; uso la última IP conocida %s", host, ip)
		return net.JoinHostPort(ip, port)
	}
	return addr
}
