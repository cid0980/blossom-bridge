package main

import (
	"reflect"
	"testing"
)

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
	tests := []struct {
		name string
		raw  string
		want []string
	}{
		{
			name: "Android IPv4 and IPv6 precede public fallbacks",
			raw:  "192.0.2.53,2001:db8::53,192.0.2.53",
			want: []string{
				"192.0.2.53:53", "[2001:db8::53]:53",
				"1.1.1.1:53", "8.8.8.8:53", "9.9.9.9:53",
			},
		},
		{
			name: "empty uses public fallback",
			raw:  "  ",
			want: []string{"1.1.1.1:53", "8.8.8.8:53", "9.9.9.9:53"},
		},
		{
			name: "loopback entries are discarded before public fallbacks",
			raw:  "127.0.0.1,::1,[::1]:53",
			want: []string{"1.1.1.1:53", "8.8.8.8:53", "9.9.9.9:53"},
		},
		{
			name: "invalid entries use public fallbacks",
			raw:  "not-an-ip,192.0.2.53:bad-port",
			want: []string{"1.1.1.1:53", "8.8.8.8:53", "9.9.9.9:53"},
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
