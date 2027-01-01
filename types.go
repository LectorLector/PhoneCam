package main

import "strings"

// System says which one-time steps are done on this computer.
type System struct {
	Driver   bool `json:"driver"`
	Firewall bool `json:"firewall"`
}

// Address is a local address a phone could reach. Kind is wifi, usb or lan.
type Address struct {
	IP   string `json:"ip"`
	Kind string `json:"kind"`
	Name string `json:"name"`
}

// classify sorts a network adapter by its driver description. It returns ""
// for virtual adapters that no phone can reach.
func classify(desc string, ifType uint32) string {
	d := strings.ToLower(desc)
	for _, s := range []string{"remote ndis", "rndis", "apple mobile device", "usbncm", "usb ncm", "cdc ncm"} {
		if strings.Contains(d, s) {
			return "usb"
		}
	}
	for _, s := range []string{"virtual", "vmware", "hyper-v", "wsl", "vpn", "tap-", "wintun", "wireguard", "tailscale", "zerotier", "bluetooth", "loopback", "tunnel", "npcap"} {
		// The computer's own hotspot is a "Wi-Fi Direct Virtual Adapter", and phones do join it.
		if strings.Contains(d, s) && !strings.Contains(d, "wi-fi direct") {
			return ""
		}
	}
	const ieee80211 = 71
	switch ifType {
	case ieee80211:
		return "wifi"
	case 6:
		return "lan"
	}
	return ""
}
