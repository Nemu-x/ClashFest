// Package features names the Citrus release whose client surface this
// libclash.so covers, for the subscription User-Agent: panels can then serve
// what vanilla mihomo would reject.
//
// The claim is tied at compile time to the code behind it, so a build without
// the core patches fails here instead of advertising what is not there (see
// docs/core-patches.md).
package features

import (
	// "ech-xray": ech-opts in the Xray forms (ECH CONFIGS PEM, query-server), core patch 0009.
	// "fragment": fragment-opts on a proxy, core patch 0033.
	// "desync": outbounds of type desync (github.com/Nemu-x/desync), core patch 0021.
	"github.com/metacubex/mihomo/adapter/outbound"
	// "chain": proxy groups of type chain, core patch 0005.
	"github.com/metacubex/mihomo/adapter/outboundgroup"
	// "ca-roots": tls.ca-roots and tls.ca-denylist, core patch 0047.
	// "pin-list": comma-separated fingerprint pins and name-cert-verify names, core patch 0008.
	"github.com/metacubex/mihomo/component/ca"
	// "mldsa65": reality-opts.mldsa65-verify, core patch 0006.
	// "chrome155": client-fingerprint chrome155 / hellochrome_155, core patch 0026.
	// "mlkem-fingerprint": reality-opts.mlkem-client-fingerprint, core patch 0031.
	// "firefox160": client-fingerprint firefox156 / firefox160 / hellofirefox_160, core patch 0043.
	tlsC "github.com/metacubex/mihomo/component/tls"
	// "geox-sha256": pins of the geodata databases, core patch 0046.
	"github.com/metacubex/mihomo/config"
	// "desync": the adapter type the outbound registers, core patch 0021.
	C "github.com/metacubex/mihomo/constant"
	// "mux-cool": the mux.cool block on vless proxies (Xray Mux.Cool and XUDP), core patch 0037.
	"github.com/metacubex/mihomo/transport/muxcool"
	// "finalmask": the Xray finalmask block on vless and trojan proxies, core patch 0041.
	"github.com/metacubex/mihomo/transport/finalmask"
	// "xdrive": VLESS over XDrive, core patch 0003.
	"github.com/metacubex/mihomo/transport/xdrive"
)

var (
	_ *outboundgroup.Chain
	_ xdrive.Config
	_ = tlsC.ParseRealityMldsa65Verify
	_ = tlsC.HelloChrome155
	_ = tlsC.HelloFirefox160
	_ = finalmask.Broken
	_ = tlsC.FingerprintSupportsX25519MLKEM768
	_ = ca.NewFingerprintNameVerifier
	_ = ca.ParseRootSource
	_ config.GeoXSHA256
	_ = outbound.ECHOptions{QueryServer: ""}
	_ = outbound.NewDesync
	_ = outbound.NewMuxCool
	_ = muxcool.NewPool
	_ = outbound.BasicOption{}.FragmentOpts
	_ = C.Desync
)

// CitrusCompat is the latest Citrus release (getmikan/Citrus) whose client
// options the compat suite in native/snapshot covers. It is not our core
// version; bump it together with the suite (docs/core-patches.md).
const CitrusCompat = "v1.0.0-beta.4"
