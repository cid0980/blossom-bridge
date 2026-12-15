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
	if zone := strings.LastIndex(address, "%"); zone >= 0 {
		if zone == 0 || zone == len(address)-1 {
			return false
		}
		address = address[:zone]
		ip := net.ParseIP(address)
		return ip != nil && ip.To4() == nil
	}
	return net.ParseIP(address) != nil
}

func parseDNSServers(raw string) []string {
	servers := make([]string, 0, 6)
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
	for _, fallback := range []string{"1.1.1.1", "8.8.8.8", "9.9.9.9"} {
		appendUnique(fallback)
	}
	return servers
}

// Android may not have /etc/resolv.conf. ChatService passes the active
// network's DNS servers through CONNECTWIN_DNS. Public resolvers are appended
// as fallbacks; rotate between servers on each resolver dial so an unreachable
// first server does not mask the rest. The app also exports AndroidCAStore
// certificates through SSL_CERT_FILE.
func init() {
	raw := os.Getenv("CONNECTWIN_DNS")
	if strings.TrimSpace(raw) == "" {
		if _, err := os.Stat("/etc/resolv.conf"); err == nil {
			return
		}
	}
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
