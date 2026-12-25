package desync

import (
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"net/netip"
	"os"
	"time"

	"github.com/metacubex/mihomo/log"
)

// The choices per network survive a restart in a file next to the config. A
// key names the network and the probes only as a hash; every entry has the
// strategy it is about and a time of its own.

const rememberVersion = 2

type rememberedFile struct {
	Version int                   `json:"version"`
	Routes  map[string]remembered `json:"routes"`
}

type remembered struct {
	Candidate string       `json:"candidate"`
	Strategy  string       `json:"strategy"`
	At        time.Time    `json:"at"`
	Good      []netip.Addr `json:"good,omitempty"`
	Bad       []netip.Addr `json:"bad,omitempty"`
	Lent      []string     `json:"lent,omitempty"`
	FactsAt   time.Time    `json:"factsAt"`
}

func hashKey(key string) string {
	sum := sha256.Sum256([]byte(key))
	return hex.EncodeToString(sum[:12])
}

// load reads the file once. A file that does not parse is as good as none.
func (s *selection) load(path string) {
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.path == path {
		return
	}
	s.path = path
	data, err := os.ReadFile(path)
	if err != nil {
		return
	}
	var f rememberedFile
	if json.Unmarshal(data, &f) != nil || f.Version != rememberVersion {
		return
	}
	now := time.Now()
	for key, r := range f.Routes {
		if _, ok := s.known[key]; ok || r.Candidate == "" || r.At.After(now) {
			continue
		}
		facts := newFacts(r.FactsAt)
		if now.Sub(r.FactsAt) > factsAge || r.FactsAt.After(now) {
			facts = newFacts(now)
		} else {
			facts.fill(r)
		}
		s.known[key] = memory{candidate: r.Candidate, strategy: r.Strategy, facts: facts, at: r.At}
	}
	s.forget()
}

func (f *facts) fill(r remembered) {
	for _, a := range r.Good {
		f.good[a] = true
	}
	for _, a := range r.Bad {
		f.bad[a] = true
	}
	for _, d := range r.Lent {
		f.lent[d] = true
	}
}

// save writes the file; s.mu is held. The file is small and written after a
// check, so at most every few minutes per route.
func (s *selection) save() {
	if s.path == "" {
		return
	}
	f := rememberedFile{Version: rememberVersion, Routes: map[string]remembered{}}
	for key, m := range s.known {
		r := remembered{Candidate: m.candidate, Strategy: m.strategy, At: m.at}
		m.facts.mu.Lock()
		r.FactsAt = m.facts.at
		r.Good, r.Bad = keys(m.facts.good), keys(m.facts.bad)
		r.Lent = keys(m.facts.lent)
		m.facts.mu.Unlock()
		f.Routes[key] = r
	}
	data, err := json.Marshal(f)
	if err == nil {
		err = os.WriteFile(s.path+".tmp", data, 0o600)
	}
	if err == nil {
		err = os.Rename(s.path+".tmp", s.path)
	}
	if err != nil {
		log.Debugln("[desync] the selection is not kept: %s", err)
	}
}

func keys[K comparable](m map[K]bool) []K {
	out := make([]K, 0, len(m))
	for k := range m {
		out = append(out, k)
	}
	return out
}
