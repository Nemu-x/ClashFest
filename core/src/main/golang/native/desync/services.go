package desync

// Services a desync-only profile can route. This file is the only place that
// maps a service ID to its domains: the UI lists Services() and sends IDs back
// to GenerateConfig, so adding a service here is the whole change.
//
// Domains are matched with DOMAIN-SUFFIX, so a domain also covers its
// subdomains. Only names the service's clients reach over TLS belong here:
// desync reshapes the TLS ClientHello and does nothing for other traffic.

// Service is one routable service.
type Service struct {
	ID      string   `json:"id"`
	Name    string   `json:"name"`
	Domains []string `json:"domains"`
	// TestURL is an HTTPS page of the service, its only probe without Probes.
	TestURL string `json:"testUrl"`
	// Probes are what a strategy has to deliver before automatic selection
	// calls it working (probe.go): one per kind of content that has a host of
	// its own, the main page first.
	Probes []Check `json:"-"`
	// ProbeHosts are further hosts whose addresses are checked with the last
	// download: they share its servers and have no public file of their own.
	ProbeHosts []string `json:"-"`
	// SharedServers: any server of the service answers for every host of it,
	// so a host whose own addresses freeze can use another's.
	SharedServers bool `json:"-"`
}

var services = []Service{
	{ID: "youtube", Name: "YouTube", TestURL: "https://www.youtube.com/generate_204", Probes: []Check{
		{URL: "https://www.youtube.com/", MinBytes: probeBytes},
		{URL: "https://i.ytimg.com/vi/aqz-KE-bpKQ/maxresdefault.jpg", MinBytes: probeBytes},
		{URL: "https://redirector.googlevideo.com/report_mapping", MinBytes: probeBytes},
		{URL: "https://redirector.googlevideo.com/report_mapping?di=no", Video: true},
	}, Domains: []string{
		"youtube.com", "youtu.be", "yt.be", "youtube-nocookie.com", "youtubekids.com",
		"googlevideo.com", "ytimg.com", "ggpht.com",
		"youtubei.googleapis.com", "youtube.googleapis.com", "yt3.googleusercontent.com",
	}},
	{ID: "discord", Name: "Discord", TestURL: "https://discord.com/api/v9/gateway", Probes: []Check{
		{URL: "https://discord.com/login", MinBytes: sweepBytes},
		// The list of blocked domains every client downloads.
		{URL: "https://cdn.discordapp.com/bad-domains/updated_hashes.json", MinBytes: probeBytes},
		// Messages come over this WebSocket; the server greets first.
		{URL: "https://gateway.discord.gg/?v=10&encoding=json", WebSocket: true, Greeting: `"op":10`},
	}, SharedServers: true, ProbeHosts: []string{"gateway.discord.gg", "media.discordapp.net"}, Domains: []string{
		"discord.com", "discord.gg", "discord.media", "discord.co", "discord.dev", "discord.new",
		"discord.gift", "discordapp.com", "discordapp.net", "discordcdn.com", "discordstatus.com", "dis.gd",
	}},
	{ID: "instagram", Name: "Instagram", TestURL: "https://www.instagram.com/", Domains: []string{
		"instagram.com", "cdninstagram.com", "ig.me", "instagr.am",
	}},
	{ID: "facebook", Name: "Facebook", TestURL: "https://www.facebook.com/", Domains: []string{
		"facebook.com", "facebook.net", "fb.com", "fb.me", "fbcdn.net", "fbsbx.com", "messenger.com", "m.me",
	}},
	{ID: "twitter", Name: "X (Twitter)", TestURL: "https://x.com/", Domains: []string{
		"x.com", "twitter.com", "twimg.com", "t.co",
	}},
	{ID: "telegram", Name: "Telegram (web)", TestURL: "https://telegram.org/", Domains: []string{
		"telegram.org", "telegram.me", "t.me", "telesco.pe", "telegra.ph",
	}},
	{ID: "linkedin", Name: "LinkedIn", TestURL: "https://www.linkedin.com/", Domains: []string{
		"linkedin.com", "licdn.com", "lnkd.in",
	}},
}

// Services returns a copy of the service table, in display order.
func Services() []Service {
	out := make([]Service, len(services))
	for i, s := range services {
		s.Domains = append([]string(nil), s.Domains...)
		out[i] = s
	}
	return out
}

func serviceByID(id string) (Service, bool) {
	for _, s := range services {
		if s.ID == id {
			return s, true
		}
	}
	return Service{}, false
}
