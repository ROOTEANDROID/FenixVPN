# FenixVPN para Windows

Cliente liviano (Go, sin Electron) para Windows 10/11 de 64 bits. Usa la misma suscripción del panel FenixVPN
que la app Android (`/api/fenix/sub/<token>`, perfiles `ssh://` y `cslock://`) y los mismos usuarios SSH de SSHPlus.

- Túnel: TCP o TLS + payload estilo inyector ([crlf], [split], [host]…) → SSH.
- Modo **VPN completo**: adaptador Wintun + pila gVisor (tun2socks); TCP por canales SSH, UDP por badvpn-udpgw (7300).
- Modo **Solo proxy**: SOCKS5/HTTP en 127.0.0.1:10808 y proxy de Windows activado mientras está conectado.
- Interfaz: WebView2. Contraseña guardada con DPAPI.

Compila en GitHub Actions (`.github/workflows/fenix-windows.yml`) y publica `FenixVPN-Setup.exe` en Releases (`win-build-N`).

Licencia GPL-3.0. Usa tun2socks (MIT), golang.org/x/crypto (BSD), go-webview2 (MIT) y wintun.dll (WireGuard LLC, redistribuible).
