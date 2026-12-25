package desync

// Probes of automatic strategy selection: does a strategy carry a service?
//
// What a probe has to look like comes from measurements on a filtered network
// (docs/desync-strategy-selection.md):
//
//   - The size of the ClientHello decides. With a post-quantum key share it
//     spans two TCP segments, without one it fits a single segment, and there
//     are strategies that carry only one of the two. Apps send either: YouTube
//     for Android sends the large one. Every host is asked with both.
//   - Data, not headers. A connection can freeze after 8-16 KB, so a probe reads
//     a body of a known minimum size, and only a 2xx answer counts.
//   - The service's main page is not the service. Video, attachments and the
//     gateway have hosts of their own, each with its own probe.
//   - Video comes from the server YouTube assigns to the network, often a cache
//     inside the provider's. Its long name and its place before the filter make
//     strategies fail there that carry every other host. The probe asks YouTube
//     which one it is (video.go) and connects to that one.
//   - The freeze belongs to the server's address, whatever the strategy. A probe
//     therefore dials one address at a time and keeps what it learned; the
//     outbound then dials the addresses that carry data (steer).
//
// A candidate is first asked for small answers of every host, which tells most
// that do not work apart for a few kilobytes; only one that gets them all
// downloads.

import (
	"context"
	"errors"
	"net/netip"
	"net/url"
	"sort"
	"strings"
	"sync"
	"time"

	lib "github.com/Nemu-x/desync"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/common/utils"
	C "github.com/metacubex/mihomo/constant"
)

const (
	// probeBytes is read by a probe, twice what a freezing network lets
	// through; sweepBytes is enough to tell a freezing address.
	probeBytes = 64 << 10
	sweepBytes = 32 << 10
	probeStall = 2 * time.Second

	// probeTimeout bounds one connection of a probe, reachTimeout one that
	// asks for a small answer.
	probeTimeout = 7 * time.Second
	reachTimeout = 4 * time.Second

	// maxAddresses of one host are tried.
	maxAddresses = 6
	// probeConcurrency bounds the connections of all probes together.
	probeConcurrency = 6
)

// Check is one thing a service has to deliver.
type Check struct {
	URL string
	// MinBytes is the least the body has; a shorter one is not this file.
	MinBytes int64
	// Redirects accepts 3xx too: for main pages that send a client without
	// cookies elsewhere. Such an answer shows the strategy gets through, not
	// that data flows.
	Redirects bool
	// AnyStatus accepts every answer below 500: for a host the user named,
	// whose main page may well be a 404. The certificate is verified, so the
	// answer is the server's, not the network's.
	AnyStatus bool
	// Optional: a host that cannot be connected to at all while others can
	// does not count. For hosts the user named.
	Optional bool
	// Video continues with the video server that the answer names (video.go).
	Video bool
	// WebSocket opens a WebSocket at URL; the server's first message has to
	// contain Greeting.
	WebSocket bool
	Greeting  string
}

// reach is the small variant of p: any answer of its host. A probe that is
// small already is itself.
func (p Check) reach() Check {
	if p.MinBytes == 0 && (p.Video || p.WebSocket) {
		return p
	}
	return Check{URL: "https://" + p.host() + "/generate_204", AnyStatus: true}
}

// name of p in the log.
func (p Check) name() string {
	if p.Video {
		return "video server"
	}
	return p.host()
}

func (p Check) host() string {
	u, err := url.Parse(p.URL)
	if err != nil {
		return ""
	}
	return u.Hostname()
}

var (
	success, _   = utils.NewUnsignedRanges[uint16]("200-299")
	redirects, _ = utils.NewUnsignedRanges[uint16]("200-399")
	anyAnswer, _ = utils.NewUnsignedRanges[uint16]("200-499")

	probeSlots = make(chan struct{}, probeConcurrency)
)

// outcome of one connection or one probe.
type outcome int

const (
	// passed: the data arrived.
	passed outcome = iota
	// frozen: an answer began and stopped arriving.
	frozen
	// refused: the server answered with something else (an error page, a body
	// that is too short). Neither the strategy nor the address is at fault.
	refused
	// blocked: connected, but no answer came: the strategy did not get through.
	blocked
	// unreachable: no connection, or no address.
	unreachable
	// busy: the strategy's own queue of fakes was full, which says nothing.
	busy
)

func (o outcome) String() string {
	return [...]string{"passed", "frozen", "wrong answer", "blocked", "unreachable", "busy"}[o]
}

// transferFunc is adapter.ProxyTransferWith; lookupFunc resolves a host as the
// candidate's own connections do. Both are replaced in tests.
type (
	transferFunc func(ctx context.Context, p C.ProxyAdapter, target *url.URL, o adapter.TransferOptions) (adapter.TransferResult, error)
	lookupFunc   func(ctx context.Context, c *candidate, host string) ([]netip.Addr, error)
)

func classify(r adapter.TransferResult, err error) outcome {
	switch {
	case err == nil:
		return passed
	case errors.Is(err, lib.ErrFakeBusy):
		return busy
	case errors.Is(err, adapter.ErrTransferShort):
		return refused
	case r.Status != 0:
		var te *adapter.TransferError
		if errors.As(err, &te) {
			return frozen
		}
		return refused
	case r.Connected:
		return blocked
	default:
		return unreachable
	}
}

// facts is what probes learned about a service's addresses on one network.
type facts struct {
	mu   sync.Mutex
	good map[netip.Addr]bool
	bad  map[netip.Addr]bool
	// lent are the domains whose own addresses all freeze and that were seen
	// to answer on an address of the service's other hosts.
	lent map[string]bool
	at   time.Time
}

func newFacts(now time.Time) *facts {
	return &facts{good: map[netip.Addr]bool{}, bad: map[netip.Addr]bool{}, lent: map[string]bool{}, at: now}
}

func (f *facts) learn(a netip.Addr, o outcome) {
	f.mu.Lock()
	defer f.mu.Unlock()
	switch o {
	case passed:
		f.good[a] = true
		delete(f.bad, a)
	case frozen:
		if !f.good[a] {
			f.bad[a] = true
		}
	}
}

func (f *facts) lend(domain string) {
	f.mu.Lock()
	f.lent[domain] = true
	f.mu.Unlock()
}

// sorted drops the frozen addresses and puts the ones that carry data first.
func (f *facts) sorted(ips []netip.Addr) []netip.Addr {
	f.mu.Lock()
	defer f.mu.Unlock()
	var good, unknown []netip.Addr
	for _, ip := range ips {
		switch {
		case f.good[ip]:
			good = append(good, ip)
		case !f.bad[ip]:
			unknown = append(unknown, ip)
		}
	}
	out := append(good, unknown...)
	if len(out) > maxAddresses {
		out = out[:maxAddresses]
	}
	return out
}

// spare are addresses that carry data, of the family of like.
func (f *facts) spare(like []netip.Addr) []netip.Addr {
	f.mu.Lock()
	defer f.mu.Unlock()
	return sameFamily(f.good, like)
}

func sameFamily(pool map[netip.Addr]bool, like []netip.Addr) []netip.Addr {
	var out []netip.Addr
	for ip := range pool {
		for _, l := range like {
			if l.Is4() == ip.Is4() {
				out = append(out, ip)
				break
			}
		}
	}
	// The order must not depend on the map.
	sort.Slice(out, func(i, j int) bool { return out[i].Less(out[j]) })
	return out
}

// steer is the address choice for connections, or nil when no address of the
// service freezes and DNS can be followed as it is.
func (f *facts) steer(domains []string) func(string, []netip.Addr) []netip.Addr {
	f.mu.Lock()
	defer f.mu.Unlock()
	if len(f.bad) == 0 {
		return nil
	}
	good, bad, lent := cloneSet(f.good), cloneSet(f.bad), cloneSet(f.lent)
	return func(host string, ips []netip.Addr) []netip.Addr {
		var carry, unknown []netip.Addr
		for _, ip := range ips {
			ip = ip.Unmap()
			switch {
			case good[ip]:
				carry = append(carry, ip)
			case !bad[ip]:
				unknown = append(unknown, ip)
			}
		}
		switch {
		case len(carry)+len(unknown) == len(ips):
			return ips // nothing here freezes
		case len(carry) > 0:
			return carry
		case len(unknown) > 0:
			return unknown
		case lent[domainOf(host, domains)]:
			return sameFamily(good, ips)
		}
		return ips
	}
}

// domainOf is the entry of domains that covers host, the most specific one.
func domainOf(host string, domains []string) string {
	best := ""
	for _, d := range domains {
		if (host == d || strings.HasSuffix(host, "."+d)) && len(d) > len(best) {
			best = d
		}
	}
	return best
}

func cloneSet[K comparable](m map[K]bool) map[K]bool {
	out := make(map[K]bool, len(m))
	for k, v := range m {
		out[k] = v
	}
	return out
}

// checker runs the probes of one route on one network.
type checker struct {
	route    *route
	facts    *facts
	transfer transferFunc
	lookup   lookupFunc
	// busyDelay is before a strategy whose queue was full is asked again.
	busyDelay time.Duration

	mu    sync.Mutex
	bytes int64
}

// verdict of one candidate.
type verdict struct {
	passed, total int
	// score orders candidates that do not pass everything.
	score int
	// connected: some probe reached a server. Without it the network is down
	// or the service is blocked by address, and other strategies cannot help.
	connected bool
	// busy: some probe could not run at all.
	busy bool
	// unproven: small answers arrived, downloads were not tried.
	unproven bool
	// first problem, for the log.
	problem string
}

func (v verdict) full() bool { return v.total > 0 && v.passed == v.total }

func (v verdict) partial() bool { return v.score > 0 && !v.full() }

func (v *verdict) note(host, what string) {
	if v.problem == "" {
		v.problem = host + ": " + what
	}
}

// ask is how a probe connects.
type ask struct {
	classic bool // the small ClientHello
	bytes   int64
	timeout time.Duration
	keep    int
}

// connect runs one connection of a probe to one address.
func (k *checker) connect(ctx context.Context, c *candidate, p Check, addr netip.Addr, a ask) (outcome, []byte) {
	target, err := url.Parse(p.URL)
	if err != nil {
		return unreachable, nil
	}
	select {
	case probeSlots <- struct{}{}:
		defer func() { <-probeSlots }()
	case <-ctx.Done():
		return unreachable, nil
	}
	ctx, cancel := context.WithTimeout(ctx, a.timeout)
	defer cancel()
	minBytes := p.MinBytes
	if minBytes > a.bytes {
		minBytes = a.bytes
	}
	expected := success
	switch {
	case p.AnyStatus:
		expected = anyAnswer
	case p.Redirects:
		expected = redirects
	}
	r, err := k.transfer(ctx, c.proxy, target, adapter.TransferOptions{
		Expected: expected, MinBytes: minBytes, MaxBytes: a.bytes, Stall: probeStall,
		Address: addr, ClassicHello: a.classic, Inner: true, Keep: a.keep, WebSocket: p.WebSocket,
	})
	k.mu.Lock()
	k.bytes += r.Bytes
	k.mu.Unlock()
	o := classify(r, err)
	if o == passed && p.WebSocket && !strings.Contains(string(r.Body), p.Greeting) {
		o = refused
	}
	return o, r.Body
}

// connectFree is connect, once more after a pause when the strategy was busy.
func (k *checker) connectFree(ctx context.Context, c *candidate, p Check, addr netip.Addr, a ask) (outcome, []byte) {
	o, body := k.connect(ctx, c, p, addr, a)
	if o != busy {
		return o, body
	}
	select {
	case <-ctx.Done():
		return o, nil
	case <-time.After(k.busyDelay):
	}
	return k.connect(ctx, c, p, addr, a)
}

// probe runs p through c, address by address, until one carries the data.
func (k *checker) probe(ctx context.Context, c *candidate, p Check, a ask) (outcome, []byte) {
	ips, err := k.lookup(ctx, c, p.host())
	if err != nil || len(ips) == 0 {
		return unreachable, nil
	}
	last, noAnswer := frozen, 0
	for _, ip := range k.facts.sorted(ips) {
		if ctx.Err() != nil {
			return unreachable, nil
		}
		o, body := k.connectFree(ctx, c, p, ip, a)
		if ctx.Err() != nil {
			return unreachable, nil
		}
		// A small answer does not show that the address carries data.
		if o == frozen || p.MinBytes >= sweepBytes {
			k.facts.learn(ip, o)
		}
		switch o {
		case passed, refused, busy:
			return o, body
		case blocked, unreachable:
			// Another address may be up, but a strategy that does not get
			// through will not do so on the next six either.
			last = o
			if noAnswer++; noAnswer == 2 || o == blocked && p.MinBytes == 0 {
				return last, nil
			}
		case frozen:
			last = o
			if p.MinBytes >= sweepBytes {
				k.sweep(ctx, c, p, k.facts.sorted(ips))
			}
		}
	}
	return last, nil
}

// sweep classifies addresses the facts say nothing about, all at once.
func (k *checker) sweep(ctx context.Context, c *candidate, p Check, ips []netip.Addr) {
	var wg sync.WaitGroup
	for _, ip := range ips {
		k.facts.mu.Lock()
		known := k.facts.good[ip] || k.facts.bad[ip]
		k.facts.mu.Unlock()
		if known {
			continue
		}
		wg.Add(1)
		go func(ip netip.Addr) {
			defer wg.Done()
			if o, _ := k.connect(ctx, c, p, ip, ask{classic: true, bytes: sweepBytes, timeout: probeTimeout}); ctx.Err() == nil {
				k.facts.learn(ip, o)
			}
		}(ip)
	}
	wg.Wait()
}

// borrow tries p on the addresses of the service's other hosts, after every
// address of its own froze. Only for services whose servers answer for all of
// its hosts: a YouTube video server has nobody to stand in for it, although
// Google's front ends accept its name and answer with an empty success.
func (k *checker) borrow(ctx context.Context, c *candidate, p Check) outcome {
	domain := domainOf(p.host(), k.route.domains)
	if !k.route.shared || domain == "" {
		return frozen
	}
	ips, err := k.lookup(ctx, c, p.host())
	if err != nil {
		return frozen
	}
	for i, ip := range k.facts.spare(ips) {
		if i == 2 {
			break
		}
		if o, _ := k.connect(ctx, c, p, ip, ask{classic: true, bytes: probeBytes, timeout: probeTimeout}); o == passed {
			k.facts.lend(domain)
			return passed
		}
	}
	return frozen
}

// reach asks for the small answer of p's host.
func (k *checker) reach(ctx context.Context, c *candidate, p Check, classic bool) outcome {
	a := ask{classic: classic, bytes: 4 << 10, timeout: reachTimeout}
	if !p.Video {
		o, _ := k.probe(ctx, c, p.reach(), a)
		return o
	}
	a.keep = 1 << 10
	o, body := k.probe(ctx, c, p, a)
	if o != passed {
		return o
	}
	host := videoServer(string(body))
	if host == "" {
		return passed // YouTube changed the answer; the host itself is reachable
	}
	if ips, err := k.lookup(ctx, c, host); err != nil || len(ips) == 0 {
		return passed
	}
	o, _ = k.probe(ctx, c, Check{URL: "https://" + host + "/generate_204"}, a)
	return o
}

// check runs the probes of the route through c. light is for a choice that
// passed them all before: half the data, and no survey of addresses.
func (k *checker) check(ctx context.Context, c *candidate, light bool) verdict {
	if !light {
		if v := k.reachAll(ctx, c); !v.full() || ctx.Err() != nil {
			v.unproven = true
			return v
		}
	}
	return k.deliver(ctx, c, light)
}

// deliver is the part of check that downloads.
func (k *checker) deliver(ctx context.Context, c *candidate, light bool) verdict {
	v := verdict{total: len(k.route.probes)}
	probes := k.route.probes
	results := make([]outcome, len(probes))
	a := ask{classic: true, bytes: probeBytes, timeout: probeTimeout}
	if light {
		a.bytes = sweepBytes
	}
	var wg sync.WaitGroup
	for i, p := range probes {
		if p.Video || p.WebSocket {
			if !light {
				continue // done by reachAll
			}
			wg.Add(1)
			go func(i int, p Check) {
				defer wg.Done()
				if results[i] = k.reach(ctx, c, p, true); results[i] == passed {
					results[i] = k.reach(ctx, c, p, false)
				}
			}(i, p)
			continue
		}
		wg.Add(1)
		go func(i int, p Check) {
			defer wg.Done()
			results[i], _ = k.probe(ctx, c, p, a)
		}(i, p)
	}
	wg.Wait()

	data := false
	for i, p := range probes {
		if results[i] == frozen && ctx.Err() == nil {
			results[i] = k.borrow(ctx, c, p)
		}
		v.count(p, results[i])
		data = data || results[i] == passed && !p.Video && !p.WebSocket
	}
	if !data {
		v.score = 0 // small answers alone are no service
	}
	k.leaveOut(&v, results)
	if light || !v.full() || ctx.Err() != nil {
		return v
	}

	// Hosts with addresses of their own and nothing public to download.
	for _, host := range k.route.hosts {
		v.total++
		if k.host(ctx, c, host) {
			v.passed++
			v.score++
		} else {
			v.note(host, "every address freezes")
		}
	}
	return v
}

func (v *verdict) count(p Check, o outcome) {
	v.connected = v.connected || o != unreachable
	v.busy = v.busy || o == busy
	if o == passed {
		v.passed++
		v.score++
	} else {
		v.note(p.name(), o.String())
	}
}

// leaveOut takes the optional probes nobody answered out of the count.
func (k *checker) leaveOut(v *verdict, results []outcome) {
	if !v.connected {
		return
	}
	for i, p := range k.route.probes {
		if p.Optional && results[i] == unreachable {
			v.total--
		}
	}
}

// reachAll asks every host for a small answer, with both sizes of the
// ClientHello. The first probe goes ahead: a strategy that does not carry the
// main page needs no further look.
func (k *checker) reachAll(ctx context.Context, c *candidate) verdict {
	probes := k.route.probes
	small, large := make([]outcome, len(probes)), make([]outcome, len(probes))
	var wg sync.WaitGroup
	run := func(i int) {
		for _, classic := range []bool{true, false} {
			wg.Add(1)
			go func(classic bool) {
				defer wg.Done()
				o := k.reach(ctx, c, probes[i], classic)
				if classic {
					small[i] = o
				} else {
					large[i] = o
				}
			}(classic)
		}
	}
	v := verdict{total: len(probes)}
	if len(probes) > 0 {
		run(0)
		wg.Wait()
		if small[0] == blocked && large[0] == blocked {
			v.connected = true
			v.note(probes[0].name(), blocked.String())
			return v
		}
	}
	for i := 1; i < len(probes); i++ {
		run(i)
	}
	wg.Wait()
	for i, p := range probes {
		if small[i] != passed || large[i] == passed {
			v.count(p, small[i])
			if large[i] == passed && small[i] != passed {
				v.score++
			}
			continue
		}
		v.count(p, large[i])
		v.score++
		if v.problem == p.name()+": "+large[i].String() {
			v.problem = p.name() + ", large ClientHello: " + large[i].String()
		}
	}
	k.leaveOut(&v, small)
	return v
}

// host classifies the addresses of host with the route's last download, which
// the servers of all its hosts answer, and finds the host another address when
// every one of its own freezes.
func (k *checker) host(ctx context.Context, c *candidate, host string) bool {
	ips, err := k.lookup(ctx, c, host)
	if err != nil || len(ips) == 0 {
		return true // DNS trouble is not the strategy's
	}
	for i := len(k.route.probes) - 1; i >= 0; i-- {
		if p := k.route.probes[i]; p.MinBytes >= sweepBytes {
			k.sweep(ctx, c, p, k.facts.sorted(ips))
			break
		}
	}
	if len(k.facts.sorted(ips)) > 0 {
		return true
	}
	return k.borrow(ctx, c, Check{URL: "https://" + host + "/", AnyStatus: true}) == passed
}
