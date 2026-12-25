package desync

import (
	"context"
	"errors"
	"fmt"
	"net/netip"
	"net/url"
	"os"
	"path/filepath"
	"slices"
	"strings"
	"sync"
	"testing"
	"time"

	lib "github.com/Nemu-x/desync"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/adapter/outboundgroup"
	"github.com/metacubex/mihomo/component/powersave"
	"github.com/metacubex/mihomo/config"
	C "github.com/metacubex/mihomo/constant"
)

// conn is what the network under test sees of one connection.
type conn struct {
	strategy string // preset name
	host     string
	addr     string
	classic  bool
	path     string // with the query
	ws       bool
}

// testNet is a network: answers are the outcome of a connection.
type testNet struct {
	mu           sync.Mutex
	dns          map[string][]string
	answer       func(conn) outcome
	conns        []conn
	active, peak int
	// gate, when set, holds every connection until it is closed or canceled.
	gate chan struct{}
}

func (n *testNet) set(f func(conn) outcome) {
	n.mu.Lock()
	n.answer = f
	n.mu.Unlock()
}

func (n *testNet) seen() []conn {
	n.mu.Lock()
	defer n.mu.Unlock()
	return append([]conn(nil), n.conns...)
}

func (n *testNet) transfer(ctx context.Context, p C.ProxyAdapter, target *url.URL, o adapter.TransferOptions) (adapter.TransferResult, error) {
	_, strategy, _ := strings.Cut(p.Name(), "~")
	c := conn{strategy, target.Hostname(), o.Address.String(), o.ClassicHello, target.RequestURI(), o.WebSocket}
	n.mu.Lock()
	n.conns = append(n.conns, c)
	n.active++
	n.peak = max(n.peak, n.active)
	gate := n.gate
	n.mu.Unlock()
	defer func() {
		n.mu.Lock()
		n.active--
		n.mu.Unlock()
	}()
	if gate != nil {
		select {
		case <-gate:
		case <-ctx.Done():
			return adapter.TransferResult{Connected: true}, ctx.Err()
		}
	}
	n.mu.Lock()
	out := n.answer(c)
	n.mu.Unlock()
	if out == frozen && (c.ws || o.MaxBytes < 8<<10) {
		out = passed // a small answer arrives before the freeze
	}
	switch out {
	case passed:
		r := adapter.TransferResult{Connected: true, Status: 200, Bytes: o.MaxBytes}
		switch {
		case c.ws:
			r.Status, r.Body = 101, []byte(`{"t":null,"s":null,"op":10,"d":{"heartbeat_interval":41250}}`)
		case o.Keep > 0:
			r.Body = []byte("192.0.2.200 => isp-abc1 (192.0.2.0/24)")
		}
		return r, nil
	case frozen:
		return adapter.TransferResult{Connected: true, Status: 200, Bytes: 16 << 10},
			&adapter.TransferError{Err: adapter.ErrTransferStalled, Bytes: 16 << 10}
	case refused:
		return adapter.TransferResult{Connected: true, Status: 403}, errors.New("HTTP 403 did not match the expected status")
	case blocked:
		return adapter.TransferResult{Connected: true}, context.DeadlineExceeded
	}
	if out == busy {
		return adapter.TransferResult{Connected: true}, fmt.Errorf("tls: %w", lib.ErrFakeBusy)
	}
	return adapter.TransferResult{}, errors.New("network is unreachable")
}

func (n *testNet) lookup(_ context.Context, _ *candidate, host string) ([]netip.Addr, error) {
	n.mu.Lock()
	defer n.mu.Unlock()
	list, ok := n.dns[host]
	if !ok {
		list = []string{"192.0.2.1"}
	}
	var out []netip.Addr
	for _, a := range list {
		out = append(out, netip.MustParseAddr(a))
	}
	return out, nil
}

func always(o outcome) func(conn) outcome { return func(conn) outcome { return o } }

// fast makes the selection's waits short.
var fast = timing{
	recheckWorking: 20 * time.Millisecond, backoffFirst: 20 * time.Millisecond, backoffLimit: 20 * time.Millisecond,
	searchBudget: 5 * time.Second, searchPause: time.Millisecond, confirmDelay: time.Millisecond, retryDelay: 5 * time.Millisecond,
	returnSpacing: 5 * time.Millisecond, busyDelay: time.Millisecond,
}

type rig struct {
	*testing.T
	net     *testNet
	sel     *selection
	proxies map[string]C.Proxy
	rules   []C.Rule
}

func newRig(t *testing.T, cfg *config.Config, answer func(conn) outcome) *rig {
	t.Helper()
	n := &testNet{dns: map[string][]string{}, answer: answer}
	r := &rig{T: t, net: n, sel: newSelection(n.transfer, n.lookup), proxies: cfg.Proxies, rules: cfg.Rules}
	r.sel.times = fast
	t.Cleanup(func() {
		r.sel.stop()
		r.sel.running.Wait()
	})
	return r
}

func (r *rig) start() { r.sel.start(findRoutes(r.proxies, r.rules)) }

func (r *rig) now(route string) string {
	return r.proxies[route].Adapter().(*outboundgroup.Selector).Now()
}

func (r *rig) route(name string) RouteStatus {
	for _, s := range r.sel.status() {
		if s.Name == name {
			return s
		}
	}
	r.Fatalf("no route %s", name)
	return RouteStatus{}
}

func (r *rig) checked(name string) RouteStatus {
	r.Helper()
	waitFor(r.T, name+" checked", func() bool { return r.route(name).Checked })
	return r.route(name)
}

func desyncOnly(t *testing.T, services ...string) *config.Config {
	t.Helper()
	y, err := generateConfig(Request{Services: services}, testCatalog(t))
	if err != nil {
		t.Fatal(err)
	}
	raw, err := config.UnmarshalRawConfig([]byte(y))
	if err != nil {
		t.Fatal(err)
	}
	cfg, err := config.ParseRawConfig(raw)
	if err != nil {
		t.Fatal(err)
	}
	return cfg
}

const (
	dy = "desync-youtube"
	dd = "desync-discord"
)

func TestSelectionRunsWithoutAStatusRead(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(passed))
	r.start()
	waitFor(t, "a decision", func() bool { d, _ := r.sel.decision(dy); return d.working })
	if got := r.now(dy); got != candidateName(dy, AutoCandidates[0]) {
		t.Fatalf("uses %s", got)
	}
	before := len(r.net.seen())
	for i := 0; i < 20; i++ {
		r.sel.status()
	}
	time.Sleep(20 * time.Millisecond)
	if after := len(r.net.seen()); after != before {
		t.Fatalf("reading the status opened %d connections", after-before)
	}
}

// The measured case: a strategy that only the large ClientHello gets through.
func TestAStrategyForTheLargeHelloOnlyIsNotChosen(t *testing.T) {
	r := newRig(t, desyncOnly(t, "discord"), func(c conn) outcome {
		if c.strategy == "oob-1" || !c.classic {
			return passed
		}
		return blocked
	})
	r.start()
	if s := r.checked(dd); !s.Working || s.Now != candidateName(dd, "oob-1") {
		t.Fatalf("%+v", s)
	}
}

func TestHeadersThenAFreezeIsNotWorking(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(frozen))
	r.start()
	if s := r.checked(dy); s.Working || s.Partial {
		t.Fatalf("%+v", s)
	}
}

func TestTheMainPageAloneIsPartial(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), func(c conn) outcome {
		switch {
		case !strings.HasSuffix(c.host, "googlevideo.com"):
			return passed
		case c.strategy == "tlsrec-3s":
			return passed
		}
		return blocked
	})
	r.start()
	if s := r.checked(dy); !s.Working || s.Now != candidateName(dy, "tlsrec-3s") {
		t.Fatalf("the strategy that carries video was not found: %+v", s)
	}

	r = newRig(t, desyncOnly(t, "youtube"), func(c conn) outcome {
		if strings.HasSuffix(c.host, "googlevideo.com") {
			return blocked
		}
		return passed
	})
	r.start()
	if s := r.checked(dy); s.Working || !s.Partial {
		t.Fatalf("page without video: %+v", s)
	}
}

func TestAnErrorPageIsNotSuccess(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(refused))
	r.start()
	if s := r.checked(dy); s.Working || s.Partial {
		t.Fatalf("%+v", s)
	}
}

func TestABusyStrategyIsNotAFailedOne(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(passed))
	r.start()
	r.checked(dy)
	first := r.now(dy)
	n := 2
	r.net.set(func(conn) outcome {
		if n > 0 {
			n--
			return busy
		}
		return passed
	})
	use(t, r, first)
	seen := len(r.net.seen())
	waitFor(t, "another check", func() bool { return len(r.net.seen()) > seen+3 })
	time.Sleep(20 * time.Millisecond)
	if s := r.route(dy); !s.Working || s.Now != first {
		t.Fatalf("%+v", s)
	}
}

func TestClassify(t *testing.T) {
	stalled := &adapter.TransferError{Err: adapter.ErrTransferStalled, Bytes: 9}
	short := &adapter.TransferError{Err: fmt.Errorf("%w: x", adapter.ErrTransferShort), Bytes: 9}
	for _, tt := range []struct {
		r    adapter.TransferResult
		err  error
		want outcome
	}{
		{adapter.TransferResult{Status: 200, Connected: true}, nil, passed},
		{adapter.TransferResult{Status: 200, Connected: true}, stalled, frozen},
		{adapter.TransferResult{Status: 200, Connected: true}, short, refused},
		{adapter.TransferResult{Status: 403, Connected: true}, errors.New("HTTP 403"), refused},
		{adapter.TransferResult{Connected: true}, context.DeadlineExceeded, blocked},
		{adapter.TransferResult{}, context.DeadlineExceeded, unreachable},
		{adapter.TransferResult{Connected: true}, fmt.Errorf("x: %w", lib.ErrFakeBusy), busy},
	} {
		if got := classify(tt.r, tt.err); got != tt.want {
			t.Errorf("classify(%+v, %v) = %v, want %v", tt.r, tt.err, got, tt.want)
		}
	}
}

// Discord as measured: every strategy works, most addresses freeze.
func TestFrozenAddressesAreAvoided(t *testing.T) {
	r := newRig(t, desyncOnly(t, "discord"), func(c conn) outcome {
		if c.addr == "192.0.2.136" || c.addr == "192.0.2.234" {
			return passed
		}
		return frozen
	})
	r.net.dns = map[string][]string{
		"discord.com":          {"192.0.2.128", "192.0.2.135", "192.0.2.136"},
		"cdn.discordapp.com":   {"192.0.2.129", "192.0.2.130"},
		"gateway.discord.gg":   {"192.0.2.133", "192.0.2.234"},
		"media.discordapp.net": {"192.0.2.131"},
	}
	r.start()
	if s := r.checked(dd); !s.Working {
		t.Fatalf("%+v", s)
	}
	r.sel.mu.Lock()
	rt := r.sel.routes[0]
	f := r.sel.known[rt.key("")].facts
	r.sel.mu.Unlock()
	steer := f.steer(rt.domains)
	if steer == nil {
		t.Fatal("no steering")
	}
	for _, tt := range []struct{ host, dns, want string }{
		{"discord.com", "192.0.2.128 192.0.2.136 192.0.2.135", "192.0.2.136"},
		// all of its own freeze: an address that was seen to serve the domain
		{"cdn.discordapp.com", "192.0.2.129 192.0.2.130", "192.0.2.136 192.0.2.234"},
		{"images-ext-1.discordapp.net", "192.0.2.131", "192.0.2.136 192.0.2.234"},
		{"gateway.discord.gg", "192.0.2.133 192.0.2.234", "192.0.2.234"},
		// addresses nobody checked are left as they are
		{"support.discord.com", "198.51.100.4", "198.51.100.4"},
		{"gateway.discord.gg", "192.0.2.133 198.51.100.4", "198.51.100.4"},
		// a domain that was never seen on a borrowed address keeps its own
		{"discord.media", "192.0.2.129", "192.0.2.129"},
	} {
		var ips []netip.Addr
		for _, a := range strings.Fields(tt.dns) {
			ips = append(ips, netip.MustParseAddr(a))
		}
		var got []string
		for _, ip := range steer(tt.host, ips) {
			got = append(got, ip.String())
		}
		if strings.Join(got, " ") != tt.want {
			t.Errorf("%s (%s) -> %v, want %s", tt.host, tt.dns, got, tt.want)
		}
	}
}

func TestNoSteeringWhereNothingFreezes(t *testing.T) {
	f := newFacts(time.Now())
	f.learn(netip.MustParseAddr("192.0.2.1"), passed)
	f.learn(netip.MustParseAddr("192.0.2.2"), blocked)
	if f.steer(nil) != nil {
		t.Fatal("DNS answers are narrowed without a reason")
	}
}

func TestANetworkChangeDuringAProbeStartsOver(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(blocked))
	r.sel.networkChanged("wifi")
	r.net.gate = make(chan struct{})
	r.start()
	waitFor(t, "a probe", func() bool { return len(r.net.seen()) > 0 })

	r.net.mu.Lock()
	old := r.net.gate
	r.net.gate = nil
	r.net.answer = always(passed)
	r.net.mu.Unlock()
	r.sel.networkChanged("lte")
	close(old)
	if s := r.checked(dy); !s.Working {
		t.Fatalf("%+v", s)
	}
}

func TestAResultOfAnEarlierGenerationIsDropped(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(passed))
	r.start()
	r.checked(dy)
	r.sel.mu.Lock()
	rt := r.sel.routes[0]
	stale := &loop{selection: r.sel, route: rt, generation: r.sel.generation - 1, facts: newFacts(time.Now())}
	r.sel.mu.Unlock()
	last := rt.candidates[len(rt.candidates)-1]
	if r.sel.decide(stale, decision{checked: true, candidate: last.name}, last) {
		t.Fatal("a stale decision was accepted")
	}
	if s := r.route(dy); !s.Working || s.Now == last.name {
		t.Fatalf("%+v", s)
	}
}

func TestAReloadStopsTheProbesOfTheOldConfig(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(passed))
	r.net.gate = make(chan struct{})
	r.start()
	waitFor(t, "a probe", func() bool { return len(r.net.seen()) > 0 })
	r.sel.start(nil)
	n := len(r.net.seen())
	time.Sleep(30 * time.Millisecond)
	if got := len(r.net.seen()); got > n+probeConcurrency {
		t.Fatalf("%d connections after the reload", got-n)
	}
	if len(r.sel.status()) != 0 {
		t.Fatal("routes of the old config are still reported")
	}
}

func TestOneFailedCheckDoesNotDropAWorkingStrategy(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(passed))
	r.start()
	r.checked(dy)
	first := r.now(dy)

	// The network goes away for one connection attempt, then comes back.
	failures := 1
	r.net.set(func(conn) outcome {
		if failures > 0 {
			failures--
			return blocked
		}
		return passed
	})
	use(t, r, first)
	n := len(r.net.seen())
	waitFor(t, "another check", func() bool { return len(r.net.seen()) > n+3 })
	time.Sleep(20 * time.Millisecond)
	if s := r.route(dy); !s.Working || s.Now != first {
		t.Fatalf("%+v", s)
	}
}

func TestALostNetworkIsNotAVerdict(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(passed))
	r.sel.times.retryDelay = time.Hour // stay in the doubt
	r.start()
	r.checked(dy)
	first := r.now(dy)
	r.net.set(always(unreachable))
	use(t, r, first)
	n := len(r.net.seen())
	waitFor(t, "a failed check", func() bool { return len(r.net.seen()) > n+3 })
	time.Sleep(20 * time.Millisecond)
	if s := r.route(dy); !s.Working || s.Now != first {
		t.Fatalf("%+v", s)
	}
	for _, c := range r.net.seen()[n:] {
		if c.strategy != AutoCandidates[0] && c.strategy != AutoCandidates[1] {
			t.Fatalf("tried %s although no server was reachable", c.strategy)
		}
	}
}

func TestAStrategyThatStopsWorkingIsReplaced(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(passed))
	r.start()
	r.checked(dy)
	r.net.set(func(c conn) outcome {
		if c.strategy == "tlsrec-1s" {
			return passed
		}
		return blocked
	})
	use(t, r, r.now(dy))
	waitFor(t, "the next strategy", func() bool { return r.now(dy) == candidateName(dy, "tlsrec-1s") })
}

// use counts an application connection, so that the route is checked again.
func use(t *testing.T, r *rig, name string) {
	t.Helper()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	m := &C.Metadata{NetWork: C.TCP, Type: C.TUN, DstIP: netip.MustParseAddr("192.0.2.1"), DstPort: 443}
	d, _ := outbound.AsDesync(r.proxies[name].Adapter())
	before := d.Dials()
	_, _ = d.DialContext(ctx, m)
	if d.Dials() == before {
		t.Fatal("the dial was not counted")
	}
}

func TestAnUnusedRouteIsNotCheckedAgain(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(passed))
	r.start()
	r.checked(dy)
	n := len(r.net.seen())
	time.Sleep(100 * time.Millisecond)
	if got := len(r.net.seen()); got != n {
		t.Fatalf("%d connections for a route nobody uses", got-n)
	}
	use(t, r, r.now(dy))
	waitFor(t, "a check after use", func() bool { return len(r.net.seen()) > n })
}

func TestPowerSaveHoldsTheChecks(t *testing.T) {
	t.Cleanup(func() { powersave.Set(powersave.Active) })
	powersave.Set(powersave.Idle)
	r := newRig(t, desyncOnly(t, "youtube"), always(blocked))
	r.start()
	time.Sleep(50 * time.Millisecond)
	if n := len(r.net.seen()); n != 0 {
		t.Fatalf("%d connections while the device is idle", n)
	}
	// Screen off: the first check runs, the repeats wait for the screen.
	powersave.Set(powersave.Background)
	r.checked(dy)
	time.Sleep(60 * time.Millisecond)
	n := len(r.net.seen())
	time.Sleep(60 * time.Millisecond)
	if got := len(r.net.seen()); got != n {
		t.Fatalf("%d connections with the screen off", got-n)
	}
	r.net.set(always(passed))
	powersave.Set(powersave.Active)
	waitFor(t, "work after the wake-up", func() bool { return r.route(dy).Working })
}

func TestAKnownNetworkAppliesItsChoiceAtOnce(t *testing.T) {
	onlyOOB := func(c conn) outcome {
		if c.strategy == "oob-1" {
			return passed
		}
		return blocked
	}
	r := newRig(t, desyncOnly(t, "youtube"), onlyOOB)
	r.sel.networkChanged("home")
	r.start()
	r.checked(dy)

	r.net.set(always(passed))
	r.sel.networkChanged("lte")
	r.checked(dy)
	if got := r.now(dy); got != candidateName(dy, AutoCandidates[0]) {
		t.Fatalf("on the other network: %s", got)
	}

	r.net.mu.Lock()
	r.net.gate = make(chan struct{})
	r.net.mu.Unlock()
	r.sel.networkChanged("home")
	if s := r.route(dy); !s.Working || s.Now != candidateName(dy, "oob-1") {
		t.Fatalf("back home before any probe: %+v", s)
	}
}

func TestTheMemoryFollowsTheProfile(t *testing.T) {
	a := findRoutes(desyncOnly(t, "youtube").Proxies, nil)[0]
	b := findRoutes(desyncOnly(t, "youtube").Proxies, nil)[0]
	if a.key("n") != b.key("n") || a.key("n") == a.key("m") {
		t.Fatal("the key must depend on the network and not on the parse")
	}
	other, err := outbound.NewDesync(outbound.DesyncOption{Name: b.candidates[0].name, TLSRec: "1+s", Split: "30+s"})
	if err != nil {
		t.Fatal(err)
	}
	first := a.candidates[0]
	m := memory{candidate: first.name, strategy: first.strategy()}
	if b.remembered(m) != b.candidates[0] {
		t.Fatal("the same strategy was not recognized")
	}
	b.candidates[0].out = other
	if a.key("n") != b.key("n") || b.remembered(m) != nil {
		t.Fatal("a choice was taken for a strategy with other options")
	}
	b.candidates = b.candidates[1:]
	if b.remembered(m) != nil {
		t.Fatal("a strategy that is gone was chosen")
	}
}

// An update of the library that adds strategies: the choices made before it
// are applied at once, without a search.
func TestTheChoiceSurvivesANewCatalog(t *testing.T) {
	path := filepath.Join(t.TempDir(), "selection.json")
	routes := func(r *rig, without ...string) []*route {
		found := findRoutes(r.proxies, r.rules)
		for _, rt := range found {
			var kept []*candidate
			for _, c := range rt.candidates {
				if !slices.Contains(without, strings.TrimPrefix(c.name, rt.name+"~")) {
					kept = append(kept, c)
				}
			}
			if len(kept) != len(rt.candidates)-len(without) {
				t.Fatalf("%v are not in the catalog", without)
			}
			rt.candidates = kept
		}
		return found
	}
	before := newRig(t, desyncOnly(t, "youtube"), only("tlsrec-3s"))
	before.sel.load(path)
	before.sel.networkChanged("home")
	before.sel.start(routes(before, "tlsrec-dense", "oob-1"))
	before.checked(dy)
	before.sel.stop()
	before.sel.running.Wait()

	after := newRig(t, desyncOnly(t, "youtube"), always(passed))
	after.net.gate = make(chan struct{})
	after.sel.load(path)
	after.sel.networkChanged("home")
	after.start()
	if s := after.route(dy); !s.Working || s.Now != candidateName(dy, "tlsrec-3s") {
		t.Fatalf("%+v", s)
	}
}

func TestOfflineKeepsTheChoiceAndSendsNothing(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(passed))
	r.sel.networkChanged("home")
	r.start()
	r.checked(dy)
	r.sel.networkChanged("")
	n := len(r.net.seen())
	time.Sleep(20 * time.Millisecond)
	if s := r.route(dy); !s.Working || len(r.net.seen()) != n {
		t.Fatalf("%+v, %d connections", s, len(r.net.seen())-n)
	}
	r.sel.networkChanged("home")
	waitFor(t, "a check on return", func() bool { return len(r.net.seen()) > n })
}

func TestDesyncOnlyNeverFallsToDirect(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(blocked))
	r.start()
	if s := r.checked(dy); s.Working || !strings.HasPrefix(s.Now, dy+"~") || s.Overlay {
		t.Fatalf("%+v", s)
	}
}

func TestOverlayGoesTheSubscriptionsWayUntilAStrategyWorks(t *testing.T) {
	_, cfg := composeTestOverlay(t)
	r := newRig(t, cfg, func(c conn) outcome {
		if c.strategy == "tlsrec-1s-split-1" && strings.Contains(c.host, "discord") {
			return passed
		}
		if strings.Contains(c.host, "youtube") {
			return passed // the page alone: not enough to leave the VPN
		}
		return blocked
	})
	gate := make(chan struct{})
	r.net.gate = gate
	r.start()
	if a, b := r.now(dd), r.now(dy); a != "Proxy" || b != "Video" {
		t.Fatalf("starts on %s and %s, want the subscription's Proxy and Video", a, b)
	}
	close(gate)
	waitFor(t, "discord on its candidate", func() bool { return r.now(dd) == candidateName(dd, "tlsrec-1s-split-1") })
	if s := r.checked(dy); s.Working || !s.Partial || !s.Overlay || s.Now != "Video" {
		t.Fatalf("youtube: %+v", s)
	}
	r.net.set(always(blocked))
	use(t, r, r.now(dd))
	waitFor(t, "discord back on Proxy", func() bool { return r.now(dd) == "Proxy" })
}

func TestConcurrencyIsBounded(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube", "discord", "instagram", "twitter"), func(conn) outcome {
		time.Sleep(time.Millisecond) // with the lock held: connections pile up
		return passed
	})
	r.start()
	for _, name := range []string{dy, dd, "desync-instagram", "desync-twitter"} {
		r.checked(name)
	}
	r.net.mu.Lock()
	defer r.net.mu.Unlock()
	if r.net.peak > probeConcurrency || r.net.peak < 3 {
		t.Fatalf("%d connections at once", r.net.peak)
	}
}

func only(strategies ...string) func(conn) outcome {
	return func(c conn) outcome {
		for _, s := range strategies {
			if c.strategy == s {
				return passed
			}
		}
		return blocked
	}
}

// The measured case behind the "page opens, video does not" reports: one
// strategy carries every host but the video server in the provider's network.
func TestTheAssignedVideoServerDecides(t *testing.T) {
	server := "rr1---sn-" + encodeCluster("isp-abc1") + ".googlevideo.com"
	r := newRig(t, desyncOnly(t, "youtube"), func(c conn) outcome {
		if c.host == server && c.strategy != disorderSNI {
			return blocked
		}
		return passed
	})
	r.net.dns[server] = []string{"192.0.2.200"}
	r.start()
	if s := r.checked(dy); !s.Working || s.Now != candidateName(dy, disorderSNI) {
		t.Fatalf("%+v", s)
	}
	sizes := map[bool]bool{}
	for _, c := range r.net.seen() {
		if c.host == server {
			if c.addr != "192.0.2.200" {
				t.Fatalf("the video server was asked at %s", c.addr)
			}
			sizes[c.classic] = true
		}
	}
	if len(sizes) != 2 {
		t.Fatal("the video server has to answer both sizes of the ClientHello")
	}
}

func TestVideoServerNames(t *testing.T) {
	// A public pair: sn-4g5ednr7 is a Google cluster in Frankfurt.
	if got := videoServer("192.0.2.1 => fra16s80 (192.0.2.0/24)"); got != "rr1---sn-4g5ednr7.googlevideo.com" {
		t.Fatal(got)
	}
	for _, s := range []string{"", "<!DOCTYPE html>", "192.0.2.1 => (x)", "a => " + strings.Repeat("x", 41)} {
		if got := videoServer(s); got != "" {
			t.Errorf("%q -> %s", s, got)
		}
	}
	seen := map[string]bool{}
	for _, c := range "abcdefghijklmnopqrstuvwxyz0123456789" {
		seen[encodeCluster(string(c))] = true
	}
	if len(seen) != 36 {
		t.Fatalf("the encoding maps 36 characters to %d", len(seen))
	}
}

// A video server's name answers on Google's front ends too, with nothing
// behind it: YouTube's hosts never borrow addresses.
func TestVideoHostsAreNotLentAddresses(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), func(c conn) outcome {
		if c.host == "redirector.googlevideo.com" && c.addr == "192.0.2.50" {
			return frozen
		}
		return passed
	})
	r.net.dns["redirector.googlevideo.com"] = []string{"192.0.2.50"}
	r.start()
	if s := r.checked(dy); s.Working || !s.Partial {
		t.Fatalf("%+v", s)
	}
}

func TestTheGatewayHasToGreet(t *testing.T) {
	r := newRig(t, desyncOnly(t, "discord"), func(c conn) outcome {
		if c.ws {
			return blocked
		}
		return passed
	})
	r.start()
	if s := r.checked(dd); s.Working || !s.Partial {
		t.Fatalf("Discord without its gateway: %+v", s)
	}
	k := &checker{route: r.sel.routes[0], facts: newFacts(time.Now()), lookup: r.net.lookup,
		transfer: func(context.Context, C.ProxyAdapter, *url.URL, adapter.TransferOptions) (adapter.TransferResult, error) {
			return adapter.TransferResult{Connected: true, Status: 101, Body: []byte(`{"op":9}`)}, nil
		}}
	p := Check{URL: "https://gateway.discord.gg/", WebSocket: true, Greeting: `"op":10`}
	if o := k.reach(context.Background(), k.route.candidates[0], p, true); o != refused {
		t.Fatalf("another message: %v", o)
	}
}

func TestTheWholeCatalogIsTriedInOrder(t *testing.T) {
	auto := autoCandidates(testCatalog(t))
	last := auto[len(auto)-1].Name
	r := newRig(t, desyncOnly(t, "youtube"), only(last))
	r.sel.times.searchBudget = 0 // one candidate at a stretch
	r.start()
	waitFor(t, "the last candidate", func() bool { return r.now(dy) == candidateName(dy, last) })
	if s := r.route(dy); !s.Working {
		t.Fatalf("%+v", s)
	}
	var order []string
	for _, c := range r.net.seen() {
		if len(order) == 0 || order[len(order)-1] != c.strategy {
			order = append(order, c.strategy)
		}
	}
	if len(order) != len(auto) {
		t.Fatalf("tried %v", order)
	}
	for i, p := range auto {
		if order[i] != p.Name {
			t.Fatalf("tried %v", order)
		}
	}
}

func TestANewChoiceHasToPassTwice(t *testing.T) {
	first := AutoCandidates[0]
	n := 0
	r := newRig(t, desyncOnly(t, "youtube"), nil)
	r.net.set(func(c conn) outcome {
		if c.strategy == first {
			if n++; n > 12 { // passes the first round only
				return blocked
			}
		}
		return passed
	})
	r.start()
	if s := r.checked(dy); !s.Working || s.Now != candidateName(dy, AutoCandidates[1]) {
		t.Fatalf("%+v after %d connections", s, n)
	}
}

func TestTheBackoffGrows(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(blocked))
	l := &loop{selection: r.sel, route: findRoutes(r.proxies, r.rules)[0], slots: make(chan struct{}, 1), facts: newFacts(time.Now())}
	r.sel.times.backoffFirst, r.sel.times.backoffLimit = time.Minute, 30*time.Minute
	var got []string
	for i := 0; i < 7; i++ {
		got = append(got, l.check(context.Background()).String())
	}
	if want := "1m0s 2m0s 4m0s 8m0s 16m0s 30m0s 30m0s"; strings.Join(got, " ") != want {
		t.Fatalf("%v, want %s", got, want)
	}
}

func TestTheReturnFromTheSubscriptionTakesSeveralPasses(t *testing.T) {
	_, cfg := composeTestOverlay(t)
	r := newRig(t, cfg, always(passed))
	r.sel.times.returnSpacing = 60 * time.Millisecond
	r.start()
	r.checked(dd)
	r.net.set(always(blocked))
	use(t, r, r.now(dd))
	waitFor(t, "discord on Proxy", func() bool { return r.now(dd) == "Proxy" })
	r.net.set(always(passed))
	back := time.Now()
	waitFor(t, "discord on a strategy", func() bool { return r.now(dd) != "Proxy" })
	if d := time.Since(back); d < 2*r.sel.times.returnSpacing {
		t.Fatalf("back after %s", d)
	}
}

func TestNoCandidatesAndNoProbesAreHarmless(t *testing.T) {
	r := newRig(t, desyncOnly(t, "youtube"), always(passed))
	rt := findRoutes(r.proxies, r.rules)[0]
	for _, empty := range []*route{{name: "a", group: rt.group, probes: rt.probes}, {name: "b", group: rt.group, candidates: rt.candidates}} {
		l := &loop{selection: r.sel, route: empty, slots: make(chan struct{}, 1), facts: newFacts(time.Now())}
		if l.check(context.Background()) <= 0 {
			t.Fatal("no pause")
		}
	}
	if len(r.net.seen()) != 0 {
		t.Fatal("connections without anything to check")
	}
}

func TestTheChoiceSurvivesARestart(t *testing.T) {
	path := filepath.Join(t.TempDir(), "selection.json")
	run := func(answer func(conn) outcome, edit func(*memory)) *rig {
		r := newRig(t, desyncOnly(t, "youtube", "discord"), answer)
		r.sel.load(path)
		if edit != nil {
			for k, m := range r.sel.known {
				edit(&m)
				r.sel.known[k] = m
			}
		}
		r.sel.networkChanged("home")
		return r
	}
	r := run(only("oob-1"), nil)
	r.start()
	r.checked(dy)
	r.checked(dd)
	r.sel.stop()
	r.sel.running.Wait()
	raw, err := os.ReadFile(path)
	if err != nil || strings.Contains(string(raw), "home") {
		t.Fatalf("%v %s", err, raw)
	}

	// Applied before any probe, and every route has a time of its own.
	r = run(always(passed), nil)
	r.net.gate = make(chan struct{})
	times := map[time.Time]bool{}
	for _, m := range r.sel.known {
		times[m.at] = true
	}
	if len(times) != 2 {
		t.Fatalf("%d times for two routes", len(times))
	}
	r.start()
	if s := r.route(dy); !s.Working || s.Now != candidateName(dy, "oob-1") {
		t.Fatalf("%+v", s)
	}
	r.sel.stop() // its connections hold the slots all selections share

	// An old choice is only the first to be tried.
	r = run(always(passed), func(m *memory) { m.at = time.Now().Add(-25 * time.Hour) })
	r.start()
	if s := r.route(dy); s.Working {
		t.Fatalf("an old choice was trusted: %+v", s)
	}
	if s := r.checked(dy); s.Now != candidateName(dy, "oob-1") || r.net.seen()[0].strategy != "oob-1" {
		t.Fatalf("%+v", s)
	}

	if err := os.WriteFile(path, []byte("{broken"), 0o600); err != nil {
		t.Fatal(err)
	}
	r = run(always(passed), nil)
	r.start()
	if s := r.checked(dy); !s.Working {
		t.Fatalf("after a broken file: %+v", s)
	}
}

func TestCustomDomains(t *testing.T) {
	y, err := generateConfig(Request{CustomDomains: []string{"a.test", "b.test", "c.test", "d.test", "e.test"}}, testCatalog(t))
	if err != nil {
		t.Fatal(err)
	}
	raw, _ := config.UnmarshalRawConfig([]byte(y))
	cfg, err := config.ParseRawConfig(raw)
	if err != nil {
		t.Fatal(err)
	}
	// One domain has no web server; it says nothing about the strategies.
	r := newRig(t, cfg, func(c conn) outcome {
		switch {
		case c.host == "b.test":
			return unreachable
		case c.host == "c.test" && c.strategy != "tlsrec-1s":
			return blocked
		}
		return passed
	})
	r.start()
	if s := r.checked(CustomProxyName); !s.Working || s.Now != candidateName(CustomProxyName, "tlsrec-1s") {
		t.Fatalf("%+v", s)
	}
	for _, c := range r.net.seen() {
		if c.host == "e.test" {
			t.Fatal("more domains checked than the limit")
		}
	}
}
