//go:build windows

package main

// Proxy del sistema (WinINet: Edge, Chrome y la mayoría de los programas).

import (
	"syscall"

	"golang.org/x/sys/windows/registry"
)

const inetKey = `Software\Microsoft\Windows\CurrentVersion\Internet Settings`

type sysProxyState struct {
	enable   uint64
	server   string
	override string
	saved    bool
}

var prevProxy sysProxyState

func refreshInet() {
	wininet := syscall.NewLazyDLL("wininet.dll")
	set := wininet.NewProc("InternetSetOptionW")
	set.Call(0, 39, 0, 0) // INTERNET_OPTION_SETTINGS_CHANGED
	set.Call(0, 37, 0, 0) // INTERNET_OPTION_REFRESH
}

func EnableSystemProxy() error {
	k, err := registry.OpenKey(registry.CURRENT_USER, inetKey, registry.QUERY_VALUE|registry.SET_VALUE)
	if err != nil {
		return err
	}
	defer k.Close()
	if !prevProxy.saved {
		prevProxy.enable, _, _ = k.GetIntegerValue("ProxyEnable")
		prevProxy.server, _, _ = k.GetStringValue("ProxyServer")
		prevProxy.override, _, _ = k.GetStringValue("ProxyOverride")
		prevProxy.saved = true
	}
	k.SetDWordValue("ProxyEnable", 1)
	k.SetStringValue("ProxyServer", localProxyAddr)
	k.SetStringValue("ProxyOverride", "<local>;localhost;127.*;10.*;192.168.*;172.16.*")
	refreshInet()
	return nil
}

func DisableSystemProxy() {
	if !prevProxy.saved {
		return
	}
	k, err := registry.OpenKey(registry.CURRENT_USER, inetKey, registry.SET_VALUE)
	if err != nil {
		return
	}
	defer k.Close()
	k.SetDWordValue("ProxyEnable", uint32(prevProxy.enable))
	if prevProxy.server != "" {
		k.SetStringValue("ProxyServer", prevProxy.server)
	} else {
		k.DeleteValue("ProxyServer")
	}
	if prevProxy.override != "" {
		k.SetStringValue("ProxyOverride", prevProxy.override)
	}
	prevProxy.saved = false
	refreshInet()
}
