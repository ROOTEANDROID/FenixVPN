//go:build windows

package main

import (
	_ "embed"
	"encoding/json"
	"fmt"
	"os"
	"os/exec"
	"strconv"
	"strings"
	"sync"
	"syscall"
	"time"

	webview2 "github.com/jchv/go-webview2"
	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)


//go:embed ui.html
var uiHTML string

type App struct {
	mu       sync.Mutex
	w        webview2.WebView
	st       Settings
	profiles []Profile
	offline  bool
	sess     *Session
	lp       *LocalProxy
	tun      *TunMode
	state    string
	logs     []string
	since    time.Time
}

func (a *App) logf(f string, args ...any) {
	line := time.Now().Format("15:04:05") + "  " + fmt.Sprintf(f, args...)
	a.mu.Lock()
	a.logs = append(a.logs, line)
	if len(a.logs) > 200 {
		a.logs = a.logs[len(a.logs)-200:]
	}
	a.mu.Unlock()
	a.emit("log", line)
}

func (a *App) emit(kind string, v any) {
	if a.w == nil {
		return
	}
	b, _ := json.Marshal(map[string]any{"kind": kind, "value": v})
	a.w.Dispatch(func() { a.w.Eval("window.fxEvent && fxEvent(" + string(b) + ")") })
}

func (a *App) setState(s string) {
	a.mu.Lock()
	a.state = s
	if s == "connected" && a.since.IsZero() {
		a.since = time.Now()
	}
	if s == "disconnected" {
		a.since = time.Time{}
	}
	a.mu.Unlock()
	a.emit("state", s)
}

type uiProfile struct {
	Name      string `json:"name"`
	Supported bool   `json:"supported"`
	Locked    bool   `json:"locked"`
}

func (a *App) profileList() []uiProfile {
	out := []uiProfile{}
	for _, p := range a.profiles {
		out = append(out, uiProfile{p.Name, p.Supported(), p.Locked})
	}
	return out
}

func (a *App) Init() map[string]any {
	a.mu.Lock()
	defer a.mu.Unlock()
	pass := ""
	if a.st.Remember {
		pass = unprotect(a.st.PassEnc)
	}
	return map[string]any{
		"version": version, "profiles": a.profileList(), "offline": a.offline,
		"user": a.st.User, "pass": pass, "remember": a.st.Remember, "mode": a.st.Mode, "last": a.st.Last,
		"state": a.state, "logs": a.logs, "admin": isAdmin(),
	}
}

func (a *App) Reload() (map[string]any, error) {
	ps, off, err := LoadProfiles()
	if err != nil {
		return nil, fmt.Errorf("no pude bajar los servidores del panel: %v", err)
	}
	a.mu.Lock()
	a.profiles, a.offline = ps, off
	a.mu.Unlock()
	return map[string]any{"profiles": a.profileList(), "offline": off}, nil
}

func (a *App) Connect(idx int, user, pass, mode string, remember bool) error {
	a.mu.Lock()
	if a.sess != nil {
		a.mu.Unlock()
		return fmt.Errorf("ya hay una conexión activa")
	}
	if idx < 0 || idx >= len(a.profiles) {
		a.mu.Unlock()
		return fmt.Errorf("elegí un servidor")
	}
	p := a.profiles[idx]
	a.st.User, a.st.Mode, a.st.Last, a.st.Remember = strings.TrimSpace(user), mode, p.Name, remember
	if remember {
		a.st.PassEnc = protect(pass)
	} else {
		a.st.PassEnc = ""
	}
	a.st.save()
	a.mu.Unlock()

	if !p.Supported() {
		return fmt.Errorf("ese servidor usa SlowDNS, que todavía no está en Windows")
	}
	u, pw := strings.TrimSpace(user), pass
	if p.User != "" { // la config del panel trae su propio usuario
		u, pw = p.User, p.Pass
	}
	if u == "" || pw == "" {
		return fmt.Errorf("poné tu usuario y contraseña SSH")
	}
	if mode == "vpn" && !isAdmin() {
		return fmt.Errorf("el modo VPN necesita abrir FenixVPN como administrador")
	}
	go a.connect(p, u, pw, mode)
	return nil
}

func (a *App) connect(p Profile, user, pass, mode string) {
	a.setState("connecting")
	a.logf("Conectando a %s…", p.Name)
	target := p.Host
	if (strings.Contains(p.Mode, "payload") || p.Payload != "") && p.Proxy != "" {
		target = p.Proxy
	}
	ips, err := resolve(target)
	if err != nil {
		a.fail(fmt.Errorf("no se pudo encontrar el servidor: %v", err))
		return
	}
	s := NewSession(p, user, pass, ips, a.logf, func(st string) {
		switch st {
		case "auth_error":
			a.logf("Usuario o contraseña incorrectos, o la cuenta venció")
			go a.Disconnect()
		default:
			a.setState(st)
		}
	})
	if err := s.Start(); err != nil {
		s.Close()
		a.fail(err)
		return
	}
	a.mu.Lock()
	a.sess = s
	a.mu.Unlock()
	if mode == "vpn" {
		t, err := StartTun(s, ips, a.logf)
		if err != nil {
			a.Disconnect()
			a.fail(err)
			return
		}
		a.mu.Lock()
		a.tun = t
		a.mu.Unlock()
	} else {
		lp, err := StartLocalProxy(s)
		if err != nil {
			a.Disconnect()
			a.fail(fmt.Errorf("el puerto 10808 está ocupado: %v", err))
			return
		}
		EnableSystemProxy()
		a.mu.Lock()
		a.lp = lp
		a.mu.Unlock()
		a.logf("Proxy activo en %s (navegadores y apps que usan el proxy de Windows)", localProxyAddr)
	}
	a.setState("connected")
}

func (a *App) fail(err error) {
	a.logf("Error: %v", err)
	a.setState("disconnected")
	a.emit("error", err.Error())
}

func (a *App) Disconnect() {
	a.mu.Lock()
	s, lp, t := a.sess, a.lp, a.tun
	a.sess, a.lp, a.tun = nil, nil, nil
	a.mu.Unlock()
	if t != nil {
		t.Stop()
	}
	if lp != nil {
		DisableSystemProxy()
		lp.Close()
	}
	if s != nil {
		s.Close()
		a.logf("Desconectado")
	}
	a.setState("disconnected")
}

func (a *App) CheckUpdate() map[string]any {
	body, err := fetchText(panelURL + "/static/app/windows.json")
	if err != nil {
		return nil
	}
	var v struct {
		Build   int    `json:"build"`
		Version string `json:"version"`
		URL     string `json:"url"`
	}
	if json.Unmarshal([]byte(body), &v) != nil {
		return nil
	}
	cur, _ := strconv.Atoi(buildNum)
	if v.Build > cur && strings.HasPrefix(v.URL, "https://") {
		return map[string]any{"version": v.Version, "url": v.URL}
	}
	return nil
}

func openURL(u string) {
	if strings.HasPrefix(u, "https://") {
		cmd := exec.Command("rundll32", "url.dll,FileProtocolHandler", u)
		cmd.SysProcAttr = &syscall.SysProcAttr{HideWindow: true}
		cmd.Start()
	}
}

func isAdmin() bool { return windows.GetCurrentProcessToken().IsElevated() }

func msgBox(text string) {
	t, _ := windows.UTF16PtrFromString(text)
	c, _ := windows.UTF16PtrFromString("FenixVPN")
	windows.MessageBox(0, t, c, windows.MB_ICONWARNING)
}

// Si FenixVPN se cerró de golpe con el modo proxy, deja el proxy de Windows apagado.
func cleanLeftoverProxy() {
	k, err := registry.OpenKey(registry.CURRENT_USER, inetKey, registry.QUERY_VALUE|registry.SET_VALUE)
	if err != nil {
		return
	}
	defer k.Close()
	if srv, _, _ := k.GetStringValue("ProxyServer"); srv == localProxyAddr {
		k.SetDWordValue("ProxyEnable", 0)
		refreshInet()
	}
}

func main() {
	name, _ := windows.UTF16PtrFromString("Local\\FenixVPN-unica")
	if _, err := windows.CreateMutex(nil, false, name); err == windows.ERROR_ALREADY_EXISTS {
		msgBox("FenixVPN ya está abierto.")
		return
	}
	cleanLeftoverProxy()

	a := &App{st: loadSettings(), state: "disconnected"}
	a.profiles, a.offline, _ = LoadProfiles()

	w := webview2.NewWithOptions(webview2.WebViewOptions{
		AutoFocus: true,
		DataPath:  dataDir() + `\webview`,
		WindowOptions: webview2.WindowOptions{Title: "FenixVPN", Width: 420, Height: 700, IconId: 1, Center: true},
	})
	if w == nil {
		msgBox("Falta Microsoft Edge WebView2 Runtime. Instalalo desde https://go.microsoft.com/fwlink/p/?LinkId=2124703 y volvé a abrir FenixVPN.")
		openURL("https://go.microsoft.com/fwlink/p/?LinkId=2124703")
		return
	}
	defer w.Destroy()
	a.w = w
	w.SetSize(420, 700, webview2.HintFixed)
	w.Bind("fxInit", a.Init)
	w.Bind("fxReload", a.Reload)
	w.Bind("fxConnect", a.Connect)
	w.Bind("fxDisconnect", func() { go a.Disconnect() })
	w.Bind("fxUpdate", a.CheckUpdate)
	w.Bind("fxOpen", openURL)
	w.SetHtml(uiHTML)
	w.Run()
	a.w = nil
	a.Disconnect()
	os.Exit(0)
}
