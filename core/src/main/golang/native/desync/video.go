package desync

import (
	"regexp"
	"strings"
)

// YouTube plays from the servers it assigns to the viewer's address. Which
// cluster that is, redirector.googlevideo.com/report_mapping?di=no tells in one
// line, "<address> => isp-abc1 (<range>)"; the hosts of a cluster are named
// rr<N>---sn-<cluster>.googlevideo.com with the cluster's name in the encoding
// below, seen by comparing the answer with the hosts of a watch page.

var clusterLine = regexp.MustCompile(`=>\s*([a-z0-9]+(?:-[a-z0-9]+)*)`)

// videoServer is a host of the cluster a mapping report names, or "".
func videoServer(report string) string {
	m := clusterLine.FindStringSubmatch(report)
	if m == nil || len(m[1]) > 40 {
		return ""
	}
	return "rr1---sn-" + encodeCluster(m[1]) + ".googlevideo.com"
}

// encodeCluster replaces the i-th character of a-z0-9 by the (5+7i)-th of 0-9a-z.
func encodeCluster(name string) string {
	const from, to = "abcdefghijklmnopqrstuvwxyz0123456789", "0123456789abcdefghijklmnopqrstuvwxyz"
	return strings.Map(func(r rune) rune {
		if i := strings.IndexRune(from, r); i >= 0 {
			return rune(to[(5+7*i)%len(to)])
		}
		return r
	}, name)
}
