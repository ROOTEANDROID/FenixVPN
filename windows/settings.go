//go:build windows

package main

import (
	"encoding/base64"
	"encoding/json"
	"os"
	"path/filepath"
	"unsafe"

	"golang.org/x/sys/windows"
)

type Settings struct {
	User     string `json:"user"`
	PassEnc  string `json:"pass_enc,omitempty"`
	Remember bool   `json:"remember"`
	Mode     string `json:"mode"`
	Last     string `json:"last"`
}

func settingsPath() string { return filepath.Join(dataDir(), "ajustes.json") }

func loadSettings() Settings {
	st := Settings{Mode: "vpn", Remember: true}
	if b, err := os.ReadFile(settingsPath()); err == nil {
		json.Unmarshal(b, &st)
	}
	return st
}

func (st Settings) save() {
	b, _ := json.MarshalIndent(st, "", "  ")
	os.WriteFile(settingsPath(), b, 0o600)
}

// La contraseña se guarda cifrada con DPAPI (solo tu usuario de Windows la puede leer).
func protect(s string) string {
	if s == "" {
		return ""
	}
	in := windows.DataBlob{Size: uint32(len(s)), Data: &[]byte(s)[0]}
	var out windows.DataBlob
	if err := windows.CryptProtectData(&in, nil, nil, 0, nil, windows.CRYPTPROTECT_UI_FORBIDDEN, &out); err != nil {
		return ""
	}
	defer windows.LocalFree(windows.Handle(unsafe.Pointer(out.Data)))
	return base64.StdEncoding.EncodeToString(unsafe.Slice(out.Data, out.Size))
}

func unprotect(s string) string {
	raw, err := base64.StdEncoding.DecodeString(s)
	if err != nil || len(raw) == 0 {
		return ""
	}
	in := windows.DataBlob{Size: uint32(len(raw)), Data: &raw[0]}
	var out windows.DataBlob
	if err := windows.CryptUnprotectData(&in, nil, nil, 0, nil, windows.CRYPTPROTECT_UI_FORBIDDEN, &out); err != nil {
		return ""
	}
	defer windows.LocalFree(windows.Handle(unsafe.Pointer(out.Data)))
	return string(unsafe.Slice(out.Data, out.Size))
}
