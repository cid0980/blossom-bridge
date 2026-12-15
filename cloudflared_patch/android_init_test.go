package main

import (
	"reflect"
	"testing"
)

var expectedPublicResolvers = []string{
	"1.1.1.1:53", "8.8.8.8:53", "9.9.9.9:53",
	"[2606:4700:4700::1111]:53", "[2001:4860:4860::8888]:53", "[2620:fe::fe]:53",
}

func TestNormalizeDNSServer(t *testing.T) {
	tests := []struct {
		input string
		want  string
	}{
		{"192.0.2.53", "192.0.2.53:53"},
		{" 192.0.2.53:5353 ", "192.0.2.53:5353"},
		{"2001:db8::53", "[2001:db8::53]:53"},
		{"[2001:db8::53]", "[2001:db8::53]:53"},
		{"fe80::1%wlan0", "[fe80::1%wlan0]:53"},
		{"[fe80::1%wlan0]:5353", "[fe80::1%wlan0]:5353"},
		{"127.0.0.1", ""},
		{"::1", ""},
		{"0.0.0.0", ""},
		{"ff02::1", ""},
		{"", ""},
		{"not-an-ip", ""},
		{"192.0.2.53:bad-port", ""},
	}
	for _, test := range tests {
		t.Run(test.input, func(t *testing.T) {
			if got := normalizeDNSServer(test.input); got != test.want {
				t.Fatalf("normalizeDNSServer(%q) = %q, want %q", test.input, got, test.want)
			}
		})
	}
}

func TestParseDNSServers(t *testing.T) {
	withAndroidDNS := append([]string{"192.0.2.53:53", "[2001:db8::53]:53"}, expectedPublicResolvers...)
	tests := []struct {
		name string
		raw  string
		want []string
	}{
		{
			name: "Android IPv4 and IPv6 precede public fallbacks",
			raw:  "192.0.2.53,2001:db8::53,192.0.2.53",
			want: withAndroidDNS,
		},
		{
			name: "empty uses IPv4 and IPv6 public fallbacks",
			raw:  "  ",
			want: expectedPublicResolvers,
		},
		{
			name: "loopback entries are discarded before public fallbacks",
			raw:  "127.0.0.1,::1,[::1]:53",
			want: expectedPublicResolvers,
		},
		{
			name: "invalid entries use public fallbacks",
			raw:  "not-an-ip,192.0.2.53:bad-port",
			want: expectedPublicResolvers,
		},
	}
	for _, test := range tests {
		t.Run(test.name, func(t *testing.T) {
			if got := parseDNSServers(test.raw); !reflect.DeepEqual(got, test.want) {
				t.Fatalf("parseDNSServers(%q) = %#v, want %#v", test.raw, got, test.want)
			}
		})
	}
}
