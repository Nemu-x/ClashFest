package desync

// Automatic strategy selection: which candidate each desync route uses.
//
// The core owns it. It starts when a config loads (StartSelection), stops when
// another loads or the core stops, and starts over when the network changes
// (NetworkChanged); reading the status only reads. Loading never waits for it.
//
// Every start is a generation: a probe that ends after its generation did
// changes nothing. What a route settled on is kept per network, strategy
// options and probe list, also over a restart (remember.go), so coming back to
// a network applies the known choice at once and then verifies it.
//
// Candidates are tried in rank order for a bounded time at a stretch; a longer
// search goes on after a pause where it stopped. A new choice has to pass
// twice. A search that found nothing is repeated after a minute, then two, up
// to half an hour.
//
// A route that works is checked again only while it is used and the screen is
// on. One failed check changes nothing by itself: the choice is tried twice
// more before another strategy, or the subscription's route, takes over.
// Changing the choice affects new connections only.
//
// Where nothing works, a desync-only route keeps its best candidate and is
// reported as not working; there is no other way out in such a profile, and
// plain DIRECT is what the network blocks. A route on top of a subscription
// goes the subscription's way until a strategy passes every probe; once a
// strategy failed there, it has to pass for some minutes to get the route back.
//
// The ranked candidates with a trial budget, the second round, the backoff, the
// cool-down before a route returns from the subscription and the persisted last
// known good strategy follow SlothClash's desync selection
// (github.com/Nemu-x/SlothClash, internal/desync).

import (
	"context"
	"fmt"
	"net/netip"
	"net/url"
	"strings"
	"sync"
	"time"

	"github.com/metacubex/mihomo/adapter"
	"github.com/metacubex/mihomo/adapter/outbound"
	"github.com/metacubex/mihomo/component/powersave"
	C "github.com/metacubex/mihomo/constant"
	"github.com/metacubex/mihomo/log"
	"github.com/metacubex/mihomo/tunnel"
)

// timing of the selection; tests have their own.
type timing struct {
	// recheckWorking follows a passed check; backoffFirst, doubled each time
	// up to backoffLimit, a search that found nothing.
	recheckWorking, backoffFirst, backoffLimit time.Duration
	// searchBudget is how long candidates are tried at a stretch, searchPause
	// is before the search goes on.
	searchBudget, searchPause time.Duration
	// confirmDelay is before a candidate is tried again within a check,
	// retryDelay (doubled each time) before the next check of a doubtful one.
	confirmDelay, retryDelay time.Duration
	// A route that left its strategy for the subscription returns after
	// returnChecks passed checks returnSpacing apart.
	returnSpacing time.Duration
	// busyDelay is before a strategy whose queue was full is asked again.
	busyDelay time.Duration
}

var defaultTiming = timing{
	recheckWorking: 10 * time.Minute,
	backoffFirst:   time.Minute,
	backoffLimit:   30 * time.Minute,
	searchBudget:   30 * time.Second,
	searchPause:    10 * time.Second,
	confirmDelay:   2 * time.Second,
	retryDelay:     15 * time.Second,
	returnSpacing:  90 * time.Second,
	busyDelay:      time.Second,
}

const (
	// doubtLimit failed checks in a row end a choice that worked, or a
	// network that seems down.
	doubtLimit   = 2
	returnChecks = 3
	// freshFor is how long a remembered choice is used before it is verified;
	// an older one is only the first to be tried.
	freshFor = 24 * time.Hour
	// factsAge is how long an address stays classified.
	factsAge = 6 * time.Hour
	// memoryLimit networks and routes are remembered.
	memoryLimit = 32
	// routeConcurrency routes are checked at a time.
	routeConcurrency = 2
)

type candidate struct {
	name  string
	proxy C.Proxy
	out   *outbound.Desync
}

// route is one desync route of the running config with a choice to make.
type route struct {
	name       string
	group      C.Proxy
	candidates []*candidate
	// fallback is what the subscription routes the service to; empty in a
	// desync-only profile.
	fallback string
	domains  []string
	probes   []Check
	hosts    []string
	// shared: see Service.SharedServers.
	shared bool
}

// key names what was checked and where. The strategies are not part of it: one
// the library adds must not end the choices already made. That the chosen one
// is still the same is up to remembered.
func (r *route) key(network string) string {
	var b strings.Builder
	fmt.Fprintf(&b, "%s\n%s\n", network, r.name)
	for _, p := range r.probes {
		fmt.Fprintf(&b, "%+v\n", p)
	}
	b.WriteString(strings.Join(r.hosts, ","))
	return hashKey(b.String())
}

// decision is the state of a route as the status reports it.
type decision struct {
	checked, working, partial bool
	// candidate in use, "" for the subscription's route.
	candidate string
}

func (c *candidate) strategy() string {
	if c.out == nil {
		return ""
	}
	return c.out.StrategyKey()
}

// remembered is the candidate m names, nil when it is gone or does something
// else now.
func (r *route) remembered(m memory) *candidate {
	if c := r.candidate(m.candidate); c != nil && c.strategy() == m.strategy {
		return c
	}
	return nil
}

type memory struct {
	candidate string
	strategy  string
	facts     *facts
	at        time.Time
}

// selection is the selector; the package has one, tests make their own.
type selection struct {
	transfer transferFunc
	lookup   lookupFunc
	times    timing
	running  sync.WaitGroup // the loops of all generations

	mu         sync.Mutex
	generation uint64
	cancel     context.CancelFunc
	routes     []*route
	decisions  map[string]decision
	known      map[string]memory
	// path of the file known is kept in; empty for none.
	path string
	// network the device is on; offline when the host says there is none.
	network string
	offline bool
}

func newSelection(transfer transferFunc, lookup lookupFunc) *selection {
	return &selection{transfer: transfer, lookup: lookup, times: defaultTiming, decisions: map[string]decision{}, known: map[string]memory{}}
}

var selector = newSelection(adapter.ProxyTransferWith, func(ctx context.Context, c *candidate, host string) ([]netip.Addr, error) {
	ctx, cancel := context.WithTimeout(ctx, probeTimeout)
	defer cancel()
	ips, err := c.out.LookupTCP(ctx, host)
	for i, ip := range ips {
		ips[i] = ip.Unmap()
	}
	return ips, err
})

// StartSelection takes over the desync routes of the config the engine just
// loaded, in place of those of the config before.
func StartSelection() {
	selector.load(C.Path.Resolve("desync-selection.json"))
	selector.start(findRoutes(tunnel.Proxies(), tunnel.Rules()))
}

// StopSelection stops the checks; called when the core stops.
func StopSelection() { selector.stop() }

// NetworkChanged tells the selection which network the device is on. key names
// it (any string that differs between networks and stays the same when the
// device returns to one); empty means there is none.
func NetworkChanged(key string) { selector.networkChanged(key) }

// Managed reports whether the choice of the group is the selection's.
func Managed(group string) bool {
	selector.mu.Lock()
	defer selector.mu.Unlock()
	return selector.routeNamed(group) != nil
}

func (s *selection) routeNamed(name string) *route {
	for _, r := range s.routes {
		if r.name == name {
			return r
		}
	}
	return nil
}

func (s *selection) start(routes []*route) {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.routes = routes
	s.restart()
}

func (s *selection) stop() {
	s.mu.Lock()
	defer s.mu.Unlock()
	s.routes = nil
	s.network, s.offline = "", false
	s.restart()
}

func (s *selection) networkChanged(key string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if key == "" {
		if !s.offline {
			s.offline = true
			s.end() // the choice stays for when the network is back
		}
		return
	}
	if key == s.network && !s.offline {
		return
	}
	s.network, s.offline = key, false
	if len(s.routes) > 0 {
		log.Infoln("[desync] the network changed, checking the strategies")
	}
	s.restart()
}

// end cancels the running generation.
func (s *selection) end() {
	s.generation++
	if s.cancel != nil {
		s.cancel()
		s.cancel = nil
	}
}

// restart begins a generation with the current routes and network.
func (s *selection) restart() {
	s.end()
	s.decisions = map[string]decision{}
	if len(s.routes) == 0 {
		return
	}
	ctx, cancel := context.WithCancel(context.Background())
	s.cancel = cancel
	slots := make(chan struct{}, routeConcurrency)
	for _, r := range s.routes {
		l := &loop{selection: s, route: r, generation: s.generation, slots: slots, facts: newFacts(time.Now())}
		m, ok := s.known[r.key(s.network)]
		c := r.remembered(m)
		if ok && c != nil && time.Since(m.at) > freshFor {
			l.next, c = r.index(c), nil
		}
		if ok && c != nil {
			l.winner, l.facts = c, m.facts
			s.use(r, c, l.facts)
			s.decisions[r.name] = decision{checked: true, working: true, candidate: c.name}
		} else if r.fallback != "" {
			s.use(r, nil, nil)
		} else {
			s.use(r, r.candidates[0], nil)
		}
		if !s.offline {
			s.running.Add(1)
			go func() {
				defer s.running.Done()
				l.run(ctx)
			}()
		}
	}
}

func (r *route) index(c *candidate) int {
	for i := range r.candidates {
		if r.candidates[i] == c {
			return i
		}
	}
	return 0
}

func (r *route) candidate(name string) *candidate {
	for _, c := range r.candidates {
		if c.name == name {
			return c
		}
	}
	return nil
}

// use points the group at c, or at the subscription's outbound without one,
// and lets c dial the addresses f knows to carry data.
func (s *selection) use(r *route, c *candidate, f *facts) {
	name := r.fallback
	if c != nil {
		name = c.name
	}
	for _, other := range r.candidates {
		if other.out == nil {
			continue
		}
		if other == c && f != nil {
			other.out.SetSteer(f.steer(r.domains))
		} else {
			other.out.SetSteer(nil)
		}
	}
	if g, ok := r.group.Adapter().(interface{ ForceSet(string) }); ok {
		g.ForceSet(name)
	}
}

// decide stores and applies the outcome of a check unless its generation ended.
func (s *selection) decide(l *loop, d decision, c *candidate) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	if l.generation != s.generation {
		return false
	}
	s.decisions[l.route.name] = d
	key := l.route.key(s.network)
	if d.working {
		s.known[key] = memory{candidate: c.name, strategy: c.strategy(), facts: l.facts, at: time.Now()}
		s.forget()
	} else {
		delete(s.known, key)
	}
	s.save()
	if !d.working && l.route.fallback != "" {
		c = nil
	}
	s.use(l.route, c, l.facts)
	return true
}

// prefer uses c for now, without a decision.
func (s *selection) prefer(l *loop, c *candidate) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if l.generation == s.generation {
		s.use(l.route, c, l.facts)
	}
}

func (s *selection) forget() {
	for len(s.known) > memoryLimit {
		oldest := ""
		for k, m := range s.known {
			if oldest == "" || m.at.Before(s.known[oldest].at) {
				oldest = k
			}
		}
		delete(s.known, oldest)
	}
}

func (s *selection) decision(name string) (decision, bool) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.routeNamed(name) == nil {
		return decision{}, false
	}
	return s.decisions[name], true
}

// loop is the life of one route in one generation.
type loop struct {
	selection  *selection
	route      *route
	generation uint64
	slots      chan struct{}

	facts *facts
	// winner is the candidate in use because it passed every probe; doubts
	// counts the checks it, or the network, failed since.
	winner *candidate
	doubts int

	// The search: the candidate to go on with, how many it has tried, whether
	// some of them reached a server or could not run, and the best of them.
	next, tried int
	connected   bool
	unsure      bool
	best        *candidate
	bestVerdict verdict
	bytes       int64
	// searches that found nothing in a row.
	failed int

	// dropped: the route left its strategy for the subscription. returning is
	// the candidate on its way back, after passes checks.
	dropped   bool
	returning *candidate
	passes    int
}

func (l *loop) run(ctx context.Context) {
	// Even with the screen off somebody may wait for a message; only an idle
	// device waits.
	held := func(m powersave.Mode) bool { return m == powersave.Idle }
	for {
		if powersave.WaitWhile(ctx, held) != nil {
			return
		}
		used := l.dials()
		wait := l.check(ctx)
		if ctx.Err() != nil {
			return
		}
		if l.tried == 0 { // else the search is not over
			held = func(m powersave.Mode) bool { return m != powersave.Active }
		}
		for {
			select {
			case <-ctx.Done():
				return
			case <-time.After(wait):
			}
			// An unused route that works needs no traffic to prove it.
			if l.winner == nil || l.doubts > 0 || l.tried > 0 || l.dials() != used {
				break
			}
		}
	}
}

func (l *loop) dials() (n uint64) {
	for _, c := range l.route.candidates {
		if c.out != nil {
			n += c.out.Dials()
		}
	}
	return n
}

// check works on the route and returns when to do so again.
func (l *loop) check(ctx context.Context) time.Duration {
	if len(l.route.candidates) == 0 || len(l.route.probes) == 0 {
		return l.selection.times.backoffLimit
	}
	select {
	case l.slots <- struct{}{}:
		defer func() { <-l.slots }()
	case <-ctx.Done():
		return 0
	}
	if time.Since(l.facts.at) > factsAge {
		l.facts = newFacts(time.Now())
	}
	k := &checker{route: l.route, facts: l.facts, transfer: l.selection.transfer, lookup: l.selection.lookup, busyDelay: l.selection.times.busyDelay}
	defer func() { l.bytes += k.bytes }()

	if l.returning != nil {
		if v := l.try(ctx, k, l.returning, true); v.full() {
			return l.accept(l.returning, v)
		} else if ctx.Err() != nil {
			return 0
		}
		l.returning, l.passes = nil, 0
		return l.nothing()
	}
	if l.winner != nil {
		v := l.try(ctx, k, l.winner, true)
		if !v.full() && pause(ctx, l.selection.times.confirmDelay) {
			v = l.try(ctx, k, l.winner, false)
		}
		if ctx.Err() != nil {
			return 0
		}
		if v.full() {
			l.startOver()
			return l.accept(l.winner, v)
		}
		l.connected, l.unsure = l.connected || v.connected, l.unsure || v.busy
		if !v.connected {
			return l.nothing()
		}
	}
	return l.search(ctx, k)
}

// search tries candidates until one passes, all were tried or time is up.
func (l *loop) search(ctx context.Context, k *checker) time.Duration {
	until := time.Now().Add(l.selection.times.searchBudget)
	for first := true; l.tried < len(l.route.candidates); l.tried, first = l.tried+1, false {
		if !first && time.Now().After(until) {
			l.useBest()
			return l.selection.times.searchPause
		}
		c := l.route.candidates[l.next%len(l.route.candidates)]
		l.next++
		if c == l.winner {
			continue
		}
		v := l.try(ctx, k, c, false)
		if v.full() && pause(ctx, l.selection.times.confirmDelay) {
			v = l.try(ctx, k, c, true)
		}
		if ctx.Err() != nil {
			return 0
		}
		if v.full() {
			l.startOver()
			return l.accept(c, v)
		}
		l.connected, l.unsure = l.connected || v.connected, l.unsure || v.busy
		if l.best == nil || v.score > l.bestVerdict.score {
			l.best, l.bestVerdict = c, v
		}
		if !v.connected {
			break // no server answers any connection: not a matter of strategy
		}
	}
	if l.best != nil && l.bestVerdict.partial() && l.bestVerdict.unproven {
		if v := k.deliver(ctx, l.best, true); v.score == 0 {
			l.bestVerdict = v
		}
		if ctx.Err() != nil {
			return 0
		}
	}
	return l.nothing()
}

func (l *loop) try(ctx context.Context, k *checker, c *candidate, light bool) verdict {
	v := k.check(ctx, c, light)
	if !v.full() && ctx.Err() == nil {
		log.Infoln("[desync] %s: %s passes %d of %d checks; %s", l.route.name, c.name, v.passed, v.total, v.problem)
	}
	return v
}

func pause(ctx context.Context, d time.Duration) bool {
	select {
	case <-ctx.Done():
		return false
	case <-time.After(d):
		return true
	}
}

// startOver ends a search.
func (l *loop) startOver() {
	l.next, l.tried, l.connected, l.unsure, l.best, l.bestVerdict = 0, 0, false, false, nil, verdict{}
}

// accept puts a candidate that passed to use, or lets it wait where the route
// just left a strategy.
func (l *loop) accept(c *candidate, v verdict) time.Duration {
	if l.dropped {
		l.returning = c
		if l.passes++; l.passes < returnChecks {
			return l.selection.times.returnSpacing
		}
	}
	if l.selection.decide(l, decision{checked: true, working: true, candidate: c.name}, c) && c != l.winner {
		log.Infoln("[desync] %s: %s passes %d of %d checks", l.route.name, c.name, v.passed, v.total)
	}
	l.winner, l.doubts, l.failed = c, 0, 0
	l.dropped, l.returning, l.passes = false, nil, 0
	return l.selection.times.recheckWorking
}

// useBest lets a desync-only route work as well as it can during the search.
func (l *loop) useBest() {
	if l.winner == nil && l.route.fallback == "" && l.bestVerdict.partial() {
		l.selection.prefer(l, l.best)
	}
}

// nothing ends a search, or a check that reached no server.
func (l *loop) nothing() time.Duration {
	best, v := l.best, l.bestVerdict
	doubtful := l.winner != nil || !l.connected || l.unsure
	last := l.next - 1
	l.startOver()
	// A choice that worked, a network that lets nothing through and a strategy
	// that was too busy to be tried get the benefit of the doubt before the
	// route is written off.
	if doubtful && l.doubts < doubtLimit {
		if l.winner == nil && last >= 0 {
			l.next = last // the one that reached nobody
		}
		l.doubts++
		return l.selection.times.retryDelay << (l.doubts - 1)
	}
	if l.winner != nil && l.route.fallback != "" {
		l.dropped = true
	}
	if best == nil {
		best = l.winner
	}
	if best == nil {
		best = l.route.candidates[0]
	}
	l.winner, l.doubts = nil, 0
	l.next = l.route.index(best) // the likeliest to come back
	d := decision{checked: true, partial: v.partial()}
	if l.route.fallback == "" {
		d.candidate = best.name
	}
	if l.selection.decide(l, d, best) {
		log.Warnln("[desync] %s: no strategy passes every check (best: %s, %d of %d; %d KB so far)",
			l.route.name, best.name, v.passed, v.total, l.bytes>>10)
	}
	wait := l.selection.times.backoffFirst << l.failed
	if wait >= l.selection.times.backoffLimit {
		return l.selection.times.backoffLimit
	}
	l.failed++
	return wait
}

// maxCustomProbes of the domains a user named are checked.
const maxCustomProbes = 4

// probesOf are the probes of a route: its service's, else the main pages of the
// first domains it routes.
func probesOf(r *route) (probes []Check, hosts []string) {
	if s, ok := serviceOfRoute(r.name); ok {
		if len(s.Probes) > 0 {
			return s.Probes, s.ProbeHosts
		}
		return []Check{{URL: s.TestURL, Redirects: true}}, nil
	}
	for _, d := range r.domains {
		if len(probes) == maxCustomProbes {
			break
		}
		u := url.URL{Scheme: "https", Host: d, Path: "/"}
		probes = append(probes, Check{URL: u.String(), AnyStatus: true, Optional: true})
	}
	return probes, nil
}
