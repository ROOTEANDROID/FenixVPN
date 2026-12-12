# FenixVPN

App VPN para Android: SSH (directo, payload HTTP/WebSocket, SSL/SNI, SSL + payload, SlowDNS) con UDP por BadVPN UDPGW, y Xray (VMess, VLESS, Trojan), Hysteria2.

Software libre bajo GPL-3.0 (ver `LICENSE`).

## Basado en
- Amier VPN / Cassanova Tunnel (amiercassanova-21/apk-cassanova-tunnel) — GPL-3.0
- v2rayNG de 2dust — GPL-3.0
- Xray-core vía AndroidLibXrayLite — MPL-2.0
- hev-socks5-tunnel — MIT
- JSch (mwiede) — BSD
- dnstt (fork Mygod/dnstt) — CC0

## Compilación
GitHub Actions (`.github/workflows/fenix-build.yml`) compila el APK en cada push a `main` y lo publica en Releases (sin firmar; se firma aparte).
