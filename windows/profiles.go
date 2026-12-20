package main

// Perfiles: la misma suscripción que usa la app Android (/api/fenix/sub/<token>).
// Cada línea es ssh://<base64 JSON> o cslock://<base64url AES-256-GCM> con la clave del build.

import (
	"crypto/aes"
	"crypto/cipher"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"net/http"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"time"
)

type Profile struct {
	Name      string
	Mode      string // direct, payload, ssl, ssl_payload, slowdns
	Host      string
	Port      int
	Payload   string
	Proxy     string
	ProxyPort int
	SNI       string
	Udpgw     int
	User      string
	Pass      string
	Locked    bool
}

func (p Profile) Supported() bool { return p.Mode != "slowdns" && p.Host != "" && p.Port > 0 }

func dataDir() string {
	d := os.Getenv("APPDATA")
	if d == "" {
		d = os.TempDir()
	}
	d = filepath.Join(d, "FenixVPN")
	os.MkdirAll(d, 0o700)
	return d
}

var httpClient = &http.Client{Timeout: 20 * time.Second}

func fetchText(url string) (string, error) {
	req, _ := http.NewRequest("GET", url, nil)
	req.Header.Set("User-Agent", "FenixVPN-Windows/"+version)
	res, err := httpClient.Do(req)
	if err != nil {
		return "", err
	}
	defer res.Body.Close()
	if res.StatusCode != 200 {
		return "", fmt.Errorf("el panel respondió %d", res.StatusCode)
	}
	b, err := io.ReadAll(io.LimitReader(res.Body, 4<<20))
	return string(b), err
}

// LoadProfiles baja la suscripción del panel; si no hay internet usa la última guardada.
func LoadProfiles() ([]Profile, bool, error) {
	cache := filepath.Join(dataDir(), "sub.txt")
	body, err := fetchText(panelURL + "/api/fenix/sub/" + panelToken)
	offline := false
	if err == nil {
		os.WriteFile(cache, []byte(body), 0o600)
	} else {
		b, e2 := os.ReadFile(cache)
		if e2 != nil {
			return nil, false, err
		}
		body, offline = string(b), true
	}
	return parseSubscription(body), offline, nil
}

func parseSubscription(body string) []Profile {
	raw, err := base64.StdEncoding.DecodeString(strings.TrimSpace(body))
	if err != nil {
		raw = []byte(body)
	}
	var out []Profile
	for _, line := range strings.Split(string(raw), "\n") {
		line = strings.TrimSpace(line)
		locked := false
		if strings.HasPrefix(line, "cslock://") {
			plain, err := unlock(strings.TrimPrefix(line, "cslock://"))
			if err != nil {
				continue
			}
			line, locked = plain, true
		}
		if !strings.HasPrefix(line, "ssh://") {
			continue // V2Ray y otros: por ahora solo en Android
		}
		if p, err := parseSSH(strings.TrimPrefix(line, "ssh://")); err == nil {
			p.Locked = locked
			out = append(out, p)
		}
	}
	return out
}

func unlock(s string) (string, error) {
	key, err := hex.DecodeString(lockKeyHex)
	if err != nil || len(key) != 32 {
		return "", errors.New("sin clave")
	}
	data, err := base64.RawURLEncoding.DecodeString(strings.TrimRight(s, "="))
	if err != nil || len(data) < 12+16 {
		return "", errors.New("dato inválido")
	}
	block, _ := aes.NewCipher(key)
	gcm, _ := cipher.NewGCM(block)
	plain, err := gcm.Open(nil, data[:12], data[12:], nil)
	return string(plain), err
}

func parseSSH(b64 string) (Profile, error) {
	b64 = strings.TrimSpace(b64)
	raw, err := base64.StdEncoding.DecodeString(b64)
	if err != nil {
		if raw, err = base64.RawStdEncoding.DecodeString(strings.TrimRight(b64, "=")); err != nil {
			return Profile{}, err
		}
	}
	var m map[string]any
	if err := json.Unmarshal(raw, &m); err != nil {
		return Profile{}, err
	}
	s := func(k string) string {
		switch v := m[k].(type) {
		case string:
			return strings.TrimSpace(v)
		case float64:
			return strconv.Itoa(int(v))
		}
		return ""
	}
	n := func(k string) int { i, _ := strconv.Atoi(s(k)); return i }
	p := Profile{
		Name: s("ps"), Mode: strings.ToLower(s("mode")), Host: s("add"), Port: n("port"),
		Payload: s("payload"), Proxy: s("proxy"), ProxyPort: n("proxyPort"), SNI: s("sni"),
		Udpgw: n("udpgw"), User: s("user"), Pass: s("pass"),
	}
	if p.Mode == "" {
		p.Mode = "direct"
	}
	if p.Name == "" {
		p.Name = "Servidor"
	}
	return p, nil
}
