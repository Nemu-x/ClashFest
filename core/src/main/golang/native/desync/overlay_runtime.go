package desync

// The desync routes of a running config, for the selection (selector.go).
//
// Two kinds of config have them. A desync-only profile (generate.go) has a
// select group of candidates per route. The overlay (overlay.go) adds a hidden
// select group per route to a subscription, whose members are the candidates
// and every outbound the subscription's rules can name; such a route starts on
// the outbound those rules pick for the service (the engine's rules, matched
// for the service's host with the overlay's rules skipped), so traffic flows
// exactly as without the overlay until a strategy is known to work.

import (
	"net/url"
	"sort"
	"strings"

	"github.com/metacubex/mihomo/adapter/outbound"
	C "github.com/metacubex/mihomo/constant"
)

// findRoutes finds the groups named desync-* whose candidate members are desync
// proxies named after the group (candidateName). Fallback groups are those of
// desync-only profiles generated before 1.6.
func findRoutes(proxies map[string]C.Proxy, rules []C.Rule) []*route {
	groups := map[string]bool{}
	var routes []*route
	for name, p := range proxies {
		if !strings.HasPrefix(name, "desync-") || p.Type() != C.Selector && p.Type() != C.Fallback {
			continue
		}
		g, ok := p.Adapter().(interface{ Proxies() []C.Proxy })
		if !ok {
			continue
		}
		r := &route{group: p, name: name}
		others := false
		for _, m := range g.Proxies() {
			if m.Type() != C.Desync || !strings.HasPrefix(m.Name(), name+"~") {
				others = true
				continue
			}
			if d, ok := outbound.AsDesync(m.Adapter()); ok {
				r.candidates = append(r.candidates, &candidate{name: m.Name(), proxy: m, out: d})
			}
		}
		if len(r.candidates) == 0 {
			continue
		}
		if others {
			groups[name] = true
			r.fallback = "DIRECT" // replaced below
		}
		routes = append(routes, r)
	}
	sort.Slice(routes, func(i, j int) bool { return routes[i].name < routes[j].name })
	for _, r := range routes {
		host := routeHost(r.name, rules)
		r.domains = routeDomains(r.name, rules)
		r.probes, r.hosts = probesOf(r)
		if s, ok := serviceOfRoute(r.name); ok {
			r.shared = s.SharedServers
		}
		if r.fallback != "" {
			r.fallback = subscriptionTarget(host, groups, rules, proxies)
		}
	}
	return routes
}

func routeDomains(routeName string, rules []C.Rule) []string {
	var out []string
	for _, r := range rules {
		if r.Adapter() == routeName && r.RuleType() == C.DomainSuffix {
			out = append(out, r.Payload())
		}
	}
	return out
}

func serviceOfRoute(routeName string) (Service, bool) {
	for _, s := range services {
		if ProxyName(s.ID) == routeName {
			return s, true
		}
	}
	return Service{}, false
}

// routeHost is the host the route is checked for: the service's test URL,
// else the first domain the route's rules name.
func routeHost(routeName string, rules []C.Rule) string {
	if s, ok := serviceOfRoute(routeName); ok {
		if u, err := url.Parse(s.TestURL); err == nil && u.Hostname() != "" {
			return u.Hostname()
		}
	}
	for _, r := range rules {
		if r.Adapter() == routeName && r.RuleType() == C.DomainSuffix {
			return r.Payload()
		}
	}
	return ""
}

// subscriptionTarget is the outbound the config's rules pick for a TLS
// connection to host, the overlay's own rules skipped. Rules that need the
// destination IP or the process do not match a bare host; PASS goes on to the
// next rule as in the engine. Without a match the engine uses DIRECT.
func subscriptionTarget(host string, overlay map[string]bool, rules []C.Rule, proxies map[string]C.Proxy) string {
	metadata := &C.Metadata{NetWork: C.TCP, Host: host, DstPort: 443}
	helper := C.RuleMatchHelper{ResolveIP: func() {}, FindProcess: func() {}}
	for _, rule := range rules {
		if overlay[rule.Adapter()] {
			continue
		}
		if w, ok := rule.(C.RuleWrapper); ok && w.IsDisabled() {
			continue
		}
		matched, name := rule.Match(metadata, helper)
		if !matched {
			continue
		}
		p := proxies[name]
		if p == nil || p.Type() == C.Pass {
			continue
		}
		return name
	}
	return "DIRECT"
}
