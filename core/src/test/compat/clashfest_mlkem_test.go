//go:build interop

package interop

// ClashFest's own expectations for X25519MLKEM768 in REALITY, added to the
// Citrus interop suite: the core patch series is not stock mihomo here. With
// support-x25519mlkem768 unset it learns what the server takes (core patches
// 0002, 0027); true and false are obeyed (0063). The suite's own case
// vless-reality-require-mlkem-client-classic leaves the key unset and expects
// the refusal of stock mihomo, so it is skipped for this client.

import (
	"encoding/binary"
	"io"
	"net"
	"os"
	"path/filepath"
	"strconv"
	"strings"
	"sync"
	"testing"
	"time"
)

type helloRelay struct {
	sync.Mutex
	hybrid []bool // one per ClientHello, in order
}

// startHelloRelay relays to the server's port and notes for every ClientHello
// whether it names X25519MLKEM768 in key_share or supported_groups.
func startHelloRelay(t *testing.T, port int) (*helloRelay, int) {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { ln.Close() })
	r := &helloRelay{}
	go func() {
		for {
			c, err := ln.Accept()
			if err != nil {
				return
			}
			go r.relay(t, c, port)
		}
	}()
	return r, ln.Addr().(*net.TCPAddr).Port
}

func (r *helloRelay) relay(t *testing.T, c net.Conn, port int) {
	defer c.Close()
	head := make([]byte, 5)
	if _, err := io.ReadFull(c, head); err != nil {
		return
	}
	record := make([]byte, binary.BigEndian.Uint16(head[3:]))
	if _, err := io.ReadFull(c, record); err != nil {
		return
	}
	r.Lock()
	r.hybrid = append(r.hybrid, helloHasGroup(record, 0x11ec))
	r.Unlock()
	s, err := net.Dial("tcp", "127.0.0.1:"+strconv.Itoa(port))
	if err != nil {
		return
	}
	defer s.Close()
	s.Write(append(head, record...))
	go func() { io.Copy(s, c); s.(*net.TCPConn).CloseWrite() }()
	io.Copy(c, s)
}

func helloHasGroup(hello []byte, group uint16) bool {
	p := hello[4+2+32:]
	p = p[1+int(p[0]):]                       // session id
	p = p[2+int(binary.BigEndian.Uint16(p)):] // cipher suites
	p = p[1+int(p[0])+2:]                     // compression, extensions length
	for len(p) >= 4 {
		id, n := binary.BigEndian.Uint16(p), int(binary.BigEndian.Uint16(p[2:]))
		e := p[4 : 4+n]
		p = p[4+n:]
		switch id {
		case 10: // supported_groups
			for e = e[2:]; len(e) >= 2; e = e[2:] {
				if binary.BigEndian.Uint16(e) == group {
					return true
				}
			}
		case 51: // key_share
			for e = e[2:]; len(e) >= 4; e = e[4+int(binary.BigEndian.Uint16(e[2:])):] {
				if binary.BigEndian.Uint16(e) == group {
					return true
				}
			}
		}
	}
	return false
}

func TestClashFestRealityMLKEM(t *testing.T) {
	needMihomo(t)
	keys, other, id := genX25519Go(t), genX25519Go(t), genUUIDGo(t)
	const (
		refusedLog   = "handshake with X25519MLKEM768=false failed, next attempt uses true"
		confirmedLog = "X25519MLKEM768=true confirmed"
	)
	for _, tc := range []struct {
		name    string
		require bool
		mlkem   any // nil: the key is unset
		pub     string
		blocked bool
		check   func(t *testing.T, hybrid []bool, log string)
	}{
		{"require/unset", true, nil, keys.pub, false, func(t *testing.T, hybrid []bool, log string) {
			// one refused classic hello, then the hybrid one, and it stays there
			for i, h := range hybrid {
				if h != (i > 0) {
					t.Errorf("hello %d: hybrid = %v", i, h)
				}
			}
			if a, b := strings.Count(log, refusedLog), strings.Count(log, confirmedLog); len(hybrid) < 2 || a != 1 || b != 1 {
				t.Errorf("%d hellos, %d switches and %d confirmations logged, want one of each", len(hybrid), a, b)
			}
		}},
		{"require/true", true, true, keys.pub, false, allHellos(true)},
		{"require/false", true, false, keys.pub, true, allHellos(false)},
		{"optional/unset", false, nil, keys.pub, false, allHellos(false)},
		{"optional/false", false, false, keys.pub, false, allHellos(false)},
		// the switch gets nobody in whom REALITY did not authenticate
		{"require/unset-wrong-public-key", true, nil, other.pub, true, func(t *testing.T, _ []bool, log string) {
			if strings.Contains(log, " confirmed") {
				t.Error("a server with another key was confirmed")
			}
		}},
	} {
		for _, network := range []string{"tcp", "grpc", "xhttp"} {
			t.Run(tc.name+"/"+network, func(t *testing.T) {
				user := obj{"username": "alice", "uuid": id}
				server := obj{"type": "vless", "users": []obj{user}, "reality-config": obj{
					"dest": targetAddr, "private-key": keys.priv, "short-id": []string{shortID},
					"server-names": []string{realitySNI}, "require-x25519mlkem768": tc.require,
				}}
				opts := obj{"public-key": tc.pub, "short-id": shortID}
				if tc.mlkem != nil {
					opts["support-x25519mlkem768"] = tc.mlkem
				}
				client := obj{"type": "vless", "uuid": id, "network": network, "tls": true, "servername": realitySNI,
					"client-fingerprint": "chrome", "reality-opts": opts}
				switch network {
				case "tcp":
					user["flow"], client["flow"] = "xtls-rprx-vision", "xtls-rprx-vision"
				case "grpc":
					server["grpc-service-name"], client["grpc-opts"] = "gs", obj{"grpc-service-name": "gs"}
				case "xhttp":
					server["xhttp-config"], client["xhttp-opts"] = obj{"path": "/xh", "mode": "auto"}, obj{"path": "/xh", "mode": "stream-one"}
				}
				var relay *helloRelay
				var logPath string
				runServerCase(t, serverCase{server: server, client: client, blocked: tc.blocked}, func(t *testing.T, sport, mp int) {
					var port int
					relay, port = startHelloRelay(t, sport)
					cfg := citrusClient(mp, merge(client, obj{"server": "127.0.0.1", "port": port}))
					cfg["log-level"] = "info"
					dir := caseDir(t, "mihomo-client")
					path := filepath.Join(dir, "config.yaml")
					writeJSON(t, path, cfg)
					logPath = start(t, "mihomo-client", mihomoBin, "-d", dir, "-f", path)
					waitPort(t, mp)
					waitLog(t, logPath, "Start initial compatible provider")
					time.Sleep(time.Second) // the client drops connections until its tunnel runs, and logs nothing
				})
				log, err := os.ReadFile(logPath)
				if err != nil {
					t.Fatal(err)
				}
				relay.Lock()
				defer relay.Unlock()
				t.Logf("hellos (true = X25519MLKEM768): %v", relay.hybrid)
				tc.check(t, relay.hybrid, string(log))
			})
		}
	}
}

func allHellos(want bool) func(*testing.T, []bool, string) {
	return func(t *testing.T, hybrid []bool, _ string) {
		if len(hybrid) == 0 {
			t.Error("no ClientHello seen")
		}
		for i, h := range hybrid {
			if h != want {
				t.Errorf("hello %d: hybrid = %v", i, h)
			}
		}
	}
}
