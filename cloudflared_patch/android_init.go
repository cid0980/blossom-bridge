package main

import (
	"context"
	"net"
	"os"
	"strconv"
	"strings"
	"sync/atomic"
	"time"
)

// normalizeDNSServer converts an IP address from Android's LinkProperties into
// the host:port form net.Dialer requires. Android may supply bare IPv4, bare
// IPv6 (including scoped link-local IPv6), or an address with an explicit port.
func normalizeDNSServer(raw string) string {
	server := strings.TrimSpace(raw)
	if server == "" {
		return ""
	}
	if strings.HasPrefix(server, "[") && strings.HasSuffix(server, "]") {
		server = server[1 : len(server)-1]
	}
	if host, port, err := net.SplitHostPort(server); err == nil {
		portNumber, portErr := strconv.Atoi(strings.TrimSpace(port))
		if !validDNSIP(host) || portErr != nil || portNumber < 1 || portNumber > 65535 {
			return ""
		}
		return net.JoinHostPort(host, strconv.Itoa(portNumber))
	}
	if !validDNSIP(server) {
		return ""
	}
	return net.JoinHostPort(server, "53")
}

func validDNSIP(host string) bool {
	address := host
	hasZone := false
	if zone := strings.LastIndex(address, "%"); zone >= 0 {
		if zone == 0 || zone == len(address)-1 {
			return false
		}
		address = address[:zone]
		hasZone = true
	}
	ip := net.ParseIP(address)
	if ip == nil || ip.IsLoopback() || ip.IsUnspecified() || ip.IsMulticast() {
		return false
	}
	// Zone identifiers are only meaningful for IPv6 addresses.
	return !hasZone || ip.To4() == nil
}

func parseDNSServers(raw string) []string {
	servers := make([]string, 0, 8)
	seen := make(map[string]struct{})
	appendUnique := func(candidate string) {
		server := normalizeDNSServer(candidate)
		if server == "" {
			return
		}
		if _, exists := seen[server]; exists {
			return
		}
		seen[server] = struct{}{}
		servers = append(servers, server)
	}
	for _, candidate := range strings.Split(raw, ",") {
		appendUnique(candidate)
	}
	for _, fallback := range []string{
		"1.1.1.1", "8.8.8.8", "9.9.9.9",
		"2606:4700:4700::1111", "2001:4860:4860::8888", "2620:fe::fe",
	} {
		appendUnique(fallback)
	}
	return servers
}

// ChatService passes usable active-network DNS servers through CONNECTWIN_DNS.
// Public resolvers are appended as fallbacks. Do not trust Android's
// /etc/resolv.conf here: on some devices it points at a localhost stub (::1 or
// 127.0.0.1) that has no DNS listener for this standalone Go process. The app
// also exports AndroidCAStore certificates through SSL_CERT_FILE.
func init() {
	raw := os.Getenv("CONNECTWIN_DNS")
	servers := parseDNSServers(raw)
	var nextServer atomic.Uint32
	net.DefaultResolver = &net.Resolver{
		PreferGo: true,
		Dial: func(ctx context.Context, network, _ string) (net.Conn, error) {
			d := net.Dialer{Timeout: 4 * time.Second}
			proto := "udp"
			if strings.HasPrefix(network, "tcp") {
				proto = "tcp"
			}
			start := int(nextServer.Add(1)-1) % len(servers)
			var lastErr error
			for offset := 0; offset < len(servers); offset++ {
				server := servers[(start+offset)%len(servers)]
				conn, err := d.DialContext(ctx, proto, server)
				if err == nil {
					return conn, nil
				}
				lastErr = err
			}
			return nil, lastErr
		},
	}
}
