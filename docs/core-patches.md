# Core patch series

The mihomo core stays an unmodified upstream checkout (`core/src/foss/golang/clash`, pinned to a
release tag). The few behaviours ClashFest needs on top of it live as a patch series in
`core/patches/mihomo/` and are applied to the submodule working tree at build time. There is no
ClashFest fork of mihomo, and there must not be one: a patch that stops being small enough to
rebase in minutes is a sign to upstream it or drop it.

## How it is applied

`:core:applyCorePatches` runs before every Go build (`externalGolangBuild*`) and before the Go
test task. It treats the submodule tree as a state machine:

| Tree state | Action |
|---|---|
| the series reverse-applies, last patch first | series already applied, nothing to do |
| tree clean, the series applies in name order | apply the series in name order |
| anything else | fail and name the offending patch |

The series is a stack: a patch may build on lines an earlier one changed (0004 on 0001), so the
checks replay it in order on a scratch index (`GIT_INDEX_FILE`) rather than checking each patch
alone against the tree.

So a core bump that moves the patched lines stops the build at this task instead of shipping an
unpatched `libclash.so`. Local edits in the files a patch touches also stop it; stash them or
`git -C core/src/foss/golang/clash checkout -- <file>`. Other files in the submodule may be
modified freely: CI and the F-Droid recipe overwrite the embedded Root CA bundle before building.

`:core:revertCorePatches` undoes the series and runs on `clean`. The submodule therefore shows as
modified while a build tree is set up; never commit the applied patches into the submodule.

Tests that ship inside a patch run with the Go test task (`:core:goTestNativeSnapshot`, which runs
`go test` on `component/tls`, `component/ca`, `component/sniffer`, `component/fragment`, `dns`, `tunnel`,
`transport/openvpn`, `transport/xdrive`, `transport/vless/muxcool`, `transport/muxcool`, `transport/xhttp`, `transport/gun`, `transport/jls`,
`transport/vmess`, `transport/finalmask/...` (each package listed), `common/convert`, `common/net`,
`common/sockopt`, `component/powersave`, `component/geodata`, `component/updater`, `component/resource`,
`adapter`, `adapter/outbound`, `adapter/provider`, `rules/provider`, `listener`, `listener/tproxy`, `tunnel/statistic`,
`adapter/outboundgroup`, `config` and `hub/route` from the `cfa` module, plus the desync library's
`presets` catalog), against the patched tree. The `config` tests use testify, so `cfa`'s `go.sum` carries its checksums although
`go.mod` does not require it; `go mod tidy` may drop them again, and
`go mod download github.com/stretchr/testify` in `core/src/main/golang` restores them. Engine-oracle tests for
the config surface a patch adds live in `cfa/native/snapshot` (`core_patch_oracle_test.go`).

The subscription User-Agent names the Citrus release whose client options the series covers
(`citrus/v1.0.0-beta.4`): `CitrusCompat` in `cfa/native/features`, which Gradle also
hands to Kotlin as `BuildConfig.CITRUS_COMPAT`. The package references the code of the patches behind the claim, so
building without one of them fails instead of advertising what is not compiled in.

## Rules for a patch

- One concern per patch, numbered, with a header comment in the code explaining why it exists.
- Keep it configurable from the bridge where that is cheap: the Kotlin side sets package-level
  state at core start instead of baking policy into the patch.
- Ship a test with it when the change is logic rather than a constant.
- Record the upstream issue or PR in this file, and the condition under which the patch is deleted.

## When a core bump breaks a patch

1. The build fails in `applyCorePatches` naming the patch.
2. `git -C core/src/foss/golang/clash apply --3way core/patches/mihomo/<patch>` and fix the
   conflict; regenerate the patch with `git diff` from a tree that has only the earlier patches
   applied (stage them, then diff the working tree against the index).
3. If upstream fixed the problem, delete the patch and its entry below.
4. If the area was rewritten, keep the submodule on the previous tag until the patch is redone.
   The tag is pinned; nothing forces a bump.

## Current series

### 0001 REALITY: configurable client version

mihomo sends the constant `1.8.2` as the client version in the REALITY session id. Xray
servers configured with `minClientVer` reject it and silently fall back to the cover site. The
patch turns the constant into `tlsC.RealityClientVersion`, default = the Xray release the core
was last validated against. Only `minClientVer` / `maxClientVer` depend on this value.

Lab (Xray 24.12.31, 25.7.25, 26.4.13, 26.9.9 in Docker): servers with `minClientVer: 25.1.1`
fail on stock, pass with the patch; servers without a bound are unaffected.

Upstream: MetaCubeX considers this out of scope. Delete when mihomo makes the version
configurable or tracks Xray releases.

### 0002 REALITY: adaptive X25519MLKEM768

Xray generations disagree about the post-quantum key share: 24.x servers silently drop a
hybrid ClientHello (5 s timeout), 26.9.8+ servers reject a classic one, 25.x and 26.4 accept
both, and a server never tells which it is. The patch adds `tlsC.SetRealityMLKEMPolicy`
(Auto / On / Off) and, in Auto, remembers the outcome per server address and public key:
classic first, flip after one failure, pin after one success, re-flip after three failures of a
pinned verdict (servers get upgraded). A per-proxy `support-x25519mlkem768: true` still forces
the hybrid share, `false` keeps it out (0063).

In `metacubex/utls` 1.8.8 only the chrome specs carried the hybrid share (`HelloChrome_131`,
`HelloChrome_133`); since v1.9.0-alpha.1 (mihomo v1.19.34) `firefox` (Firefox 148) and `safari`
(Safari 26.3) carry it too, while ios, edge and the older pinned parrots still cannot offer it. When a hybrid handshake is
wanted and the configured fingerprint cannot produce one, the patch uses chrome for that
handshake, because the alternative is a node that can never connect to a 26.9.8+ server. 0023
narrows that: firefox and safari now switch to their own current browser hello instead; chrome
stays the fallback only for the families that have none.

Lab: stock core fails `26.9.9 classic` and `24.12.31 hybrid`; with the patch in Auto every
server passes, the one wrong guess against 26.9.9 costs ~200 ms (the classic attempt fails
fast, the retry succeeds in the same request). XHTTP + REALITY goes through the same
handshake and behaves the same. A real 32-node subscription (tcp+vision and xhttp, chrome and
firefox fingerprints, older Xray) passes 32/32 on both the stock and the patched core.

Upstream: mihomo PR #2983 proposed always sending the hybrid share and was closed. Delete when
mihomo negotiates this itself.

### 0003 VLESS over XDrive (client)

Client side of the XDrive transport from Citrus (getmikan/Citrus PR #139, commit 8874a50c): VLESS
streams are carried through files in a remote storage folder (Google Drive or a generic HTTP
storage described by a `template`), multiplexed with Mux.Cool. Config surface: `network: xdrive`
plus `xdrive-opts` (`service`, `remote-folder`, `secrets`, `template`, `fronting`, timing knobs).
XDrive requires VLESS `encryption` (not `none`), rejects `flow`, outer TLS security modes
(REALITY / ShadowTLS / ...), `smux`, and any UDP packet encoding other than `xudp`; all of it fails
at config validation, not at dial time.

Brought: `transport/xdrive` (MPL-2.0 code adapted from Xray-core, SPDX headers and `LICENSE`
kept verbatim), `transport/vless/muxcool`, `adapter/outbound/vless_xdrive.go` and the hooks in
`adapter/outbound/vless.go` / `adapter/parser.go`, with their unit tests. Left out: the
inbound/listener side. Adapted to vanilla: TLS comes from `transport/vmess` (Citrus moved it to
`transport/v2ray`), and the go1.21 built-in `min` is replaced because mihomo's `go.mod` is still
`go 1.20`. No new module requirements.

`service: local` (a folder on the device, meant for tests) is defused by the Android build:
`xdrive.AllowLocalService` is `runtime.GOOS != "android"`, and while it is off such a node still
passes config validation (one bad node must not fail a whole subscription, and the engine
validates a fetched subscription before the app's hardener runs), but its storage refuses every
operation. Building the proxy creates no folder or file, and every TCP or UDP dial through it fails
with `xdrive service local (a folder on the device) is disabled in this build`. Because the check
sits in the storage the proxy is built with, it covers every source of proxies, including remote
and file proxy-providers (`type: http` / `file`) that the engine fetches at runtime and that never
pass through the app's hardener. Host builds (the Go tests) keep local storage on; the oracle tests
switch it off and check that the config is accepted, that dials fail with that error, and that the
`remote-folder` is never created (`core_patch_xdrive_local_oracle_test.go`). On top of that,
ClashFest's `YamlHardener` turns such nodes (in `proxies:` and inline `proxy-providers` payloads,
under any key spelling the decoder accepts) into REJECT and drops `xdrive-config` listeners in
Strict and Compat, so a node from the subscription itself shows up as disabled rather than as a
proxy that fails on every dial.

Delete when mihomo ships XDrive itself, or when ClashFest stops covering Citrus
(the bridge's `cfa/native/features` imports this package, so dropping the patch breaks the build
until the reference is removed there too).

### 0004 REALITY: per-proxy client version

`reality-opts.client-version: "26.9.9"` overrides the global client version from 0001 for that
proxy only; empty keeps the global one, which is still read at handshake time so the app's
`setRealityPolicy` reaches every proxy without an override. A malformed value (anything but
`x.y.z` with parts 0..255) fails config validation. The idea is from Citrus commit 9c9b0856, the
implementation is ours on top of 0001/0002: no ML-KEM-by-default (`mldsa65-verify` of the same
commit is 0006), and the adaptive ML-KEM policy from 0002 is untouched.

Upstream: same status as 0001. Delete together with 0001.

### 0005 Proxy groups of type chain

`type: chain` lists the hops of a cascade in order (`proxies: [entry, ..., exit]`). Ported from Citrus
commit 8d97eb8c. At load time
`config/chain.go` (`expandChains`, called at the top of `parseProxies`) wires every hop after
the first to the hop before it with `dialer-proxy`: a proxy itself, every member of a group and
every provider in its `use`, the first hop of a nested chain. Configs without a chain group are
not touched. The config is rejected on a missing or repeated hop, a loop (also one the wiring
would create), a `dialer-proxy` (or provider `override.dialer-proxy`) already set to something
else, two chains that disagree, a built-in or an `include-all` group after the first hop.

At runtime `adapter/outboundgroup/chain.go` dials the last hop. Its health check tests the whole
chain and, when that fails, tests hops 1..k to name the first broken hop (a provider health check
can take a `Checker` for this, `adapter/provider/healthcheck.go`). `/proxies` shows `hops`
(`ChainHop`: name, position, alive), `chainAlive`, `failedHop`, `failedHopPosition` and
`chainError`; the group type is `Chain` (`constant.ChainGroup`), which Kotlin decodes as
`Proxy.Type.Chain`.

Left out from Citrus: the Prometheus metrics, the `chain.health` event-bus event, the relay
error message rewording and the listener changes of the same commit. Citrus' `config/chain_test.go`
comes along minus the metrics and event assertions (it runs real SOCKS5 / Shadowsocks inbounds on
loopback). Engine-oracle tests in `cfa/native/snapshot`: `core_patch_chain_oracle_test.go`
(3-hop chain, group and provider hops wired, loops and conflicts rejected) and
`chain_user_layer_oracle_test.go`.

Interaction with the user layer: ClashFest's proxy-chain edit (`UserLayer.proxyChain`) also writes
`dialer-proxy`. If it sets another dialer on a proxy that a subscription chain must wire, the
composed config is rejected by the engine, and the update-path gate (`MergeEngineVerdict.gate`)
writes the clean subscription and logs the engine error, which names the chain, the proxy and
both dialers (`ChainUserLayerGateTest` + the Go fixture oracle). The user sees only the generic
"update engine warning" flag, not which edit was dropped.

Upstream: mihomo removed `relay` groups in favour of `dialer-proxy`; nothing equivalent exists.
Delete when mihomo ships a chain group, or when ClashFest stops covering Citrus
(`cfa/native/features` references `outboundgroup.Chain`).

### 0006 REALITY: mldsa65-verify

`reality-opts.mldsa65-verify` is the client side of Xray's `mldsa65Verify` (share link `pqv`): an
Xray server with `mldsa65Seed` signs HMAC-SHA512(authKey, public key || ClientHello || ServerHello)
with ML-DSA-65 and puts the signature in the first extension of its temporary certificate. With the
key set, a certificate without a valid signature fails REALITY authentication. Without the patch the
key is accepted and ignored, so the client believes it pins the server while it does not. A malformed
key (not unpadded base64url, not 1952 bytes) fails config validation.

From Citrus commit 9c9b0856, without the X25519MLKEM768-by-default part of that commit. Brings one
module, `github.com/metacubex/mldsa` v0.1.1 (pure Go, BSD, ~2.1k lines, a backport of Go's
`crypto/mldsa`, needs only `golang.org/x/crypto` which the core already has); it is in `go.mod` /
`go.sum` of both `cfa` and `foss`. The submodule's own `go.mod` is not patched: the `replace` makes the
main modules' requirement the one that counts. `component/tls/reality_mldsa65_test.go` checks the
key and signature against circl's vectors (what Xray uses) and the certificate check with and without
the key. Referenced in `cfa/native/features`.

Upstream: mihomo has no ML-DSA verification for REALITY. Delete when it does.

### 0007 TLS: Xray client-fingerprint names

`client-fingerprint` accepts the names Xray-core uses (`hellofirefox_148`, `hellochrome_131`,
`helloios_14`, `randomizednoalpn`, ..., case-insensitive; `unsafe` and `hellogolang` mean no uTLS).
Vanilla logs an unknown name and dials with Go's own ClientHello, the one hello a censor can single
out. The names map to the nearest parrot of `metacubex/utls` (the table of Citrus commit 9c9b0856,
written for v1.8.8). Since mihomo v1.19.34 (utls v1.9.0-alpha.1) `hellofirefox_148` and
`hellosafari_26_3` map to the real Firefox 148 and Safari 26.3 parrots; before, they fell back to
Firefox 120 and Safari 16.0. Aliases only, no utls fork. The
table lives in `component/tls/utls_xray_names.go` and never shadows a mihomo name. No
reference in `cfa/native/features`: there is no exported symbol to tie it to, and vanilla accepts the config.

Upstream: none. Delete when mihomo accepts Xray's names.

### 0008 TLS: comma-separated pins and names

`fingerprint` (certificate pin) and `name-cert-verify` take comma-separated lists, any match is
enough, like Xray's `pinnedPeerCertSha256` and `verifyPeerCertByName`. Vanilla rejects a list at
validation. Cherry-picked from Citrus commit a93079f5 (the files were identical to v1.19.32), with
its `component/ca/list_test.go`. Advertised as `pin-list`.

Upstream: none. Delete when mihomo accepts lists.

### 0009 ECH: Xray echConfigList forms

`ech-opts.config` also takes the `ECH CONFIGS` PEM of `xray tls ech --pem` and a base64 list wrapped
over several lines; `ech-opts.query-server` names the DNS server (nameserver syntax, `h2c://` taken as
`https://`) to fetch the HTTPS record from, with a cache per proxy, instead of the proxy-server
resolver. Vanilla rejects the PEM and ignores `query-server`. Citrus commit c6fabc31, file
copied whole (identical base), with `adapter/outbound/ech_test.go` (loopback DoH / UDP servers only).
Advertised as `ech-xray`.

Upstream: none. Delete when mihomo reads these forms.

### 0010 OpenVPN: server identity and tls-version-min

`verify-x509-name` / `verify-x509-type` (`subject`, the default, `name`, `name-prefix`) and
`verify-server-name` check the server certificate like OpenVPN's `--verify-x509-name` and an HTTPS
client; `tls-version-min` (`1.2` / `1.3`) bounds the control channel. Vanilla ignores all four, so a
`.ovpn` that pins the server name is accepted while any certificate of the same CA is trusted: another
client of the same VPN can impersonate the server. A proxy without either check logs a warning. From
Citrus commits dff9504c and 23772468 (identical base); the tests come from Citrus with a CA added to
the config-error cases (without it they failed for the missing CA, not for the value) plus a
`tls-version-min` case. This is the largest of the small patches (207 lines of code, 160 of tests);
it is kept because ignoring the identity keys is a silent security downgrade.

Upstream: none. Delete when mihomo verifies the server identity.

### 0011 QUIC: disable-mtu-discovery for hysteria2 and masque

Citrus commit 993e6429, 10 lines: the option already exists on tuic / shadowquic upstream. hysteria2
applies it in the dial callback because sing-quic overwrites the field per OS.

Upstream: none for these two types. Delete when mihomo adds it.

### 0012 tcp-connect-timeout

Top-level `tcp-connect-timeout` (milliseconds, 100..600000, default 5000 = mihomo's constant) is the
budget of a new tunnel TCP connection, handshake and retries included; slow chains and lossy mobile
links need more. Citrus PR #29 (through 0906f57e) minus its controller `PATCH /configs` support.

Upstream: none. Delete when mihomo makes the dial budget configurable.

### 0013 sniffer.skip-threshold

How many failed sniffs a destination may collect before it is not sniffed for 10 minutes (was the
constant 5; `-1` never skips, max 254). Citrus commit 9710dee3, adapted to vanilla's dispatcher, with
its test.

Upstream: none. Delete when mihomo makes it configurable.

### 0014 dns.serve-expired

`dns.serve-expired` (default `true`), `serve-expired-ttl` (seconds, 0 = no limit, at most 30 days) and
`serve-expired-client-timeout` (milliseconds, at most the DNS query timeout): `false` resolves an
expired entry before answering; a TTL stops serving entries expired longer ago; a client timeout waits
that long for a fresh answer and answers stale only when none comes (RFC 8767, unbound style). The
defaults are mihomo's behaviour, and the zero value of `dns.Config` / `Resolver` keeps it too, so the
other users of `dns.NewResolver` (ECH query resolver, WireGuard, Tailscale) are unchanged; the
vanilla code path runs untouched unless an option is set. Ours on the idea of Citrus PR #31
(`DisableServeExpired` instead of Citrus' `ServeExpired` for that reason), with our own test.

Upstream: none. Delete when mihomo has an equivalent.

### 0015-0021 Desync (from SlothClash)

`github.com/Nemu-x/desync` reshapes how the client's own first TLS ClientHello leaves its socket
(TLS record and TCP write splits, low-TTL fakes, disorder, out-of-band byte, a low-TTL UDP burst). The
seven patches are SlothClash's, copied byte for byte and renumbered: source Nemu-x/SlothClash branch
`feat/desync-outbound-patch` (PR #116) at commit `675b36fb`, `core/patches/mihomo/`.

| ClashFest | SlothClash | What |
|---|---|---|
| 0015 | 0017 `direct-desync` | optional `desync` mapping on a named `direct` outbound |
| 0016 | 0018 `probe-error-details` | URL-test errors kept in controller responses and logged |
| 0017 | 0019 `desync-dns-udp` | `dns-fallback` to the profile resolver, UDP burst with counters |
| 0018 | 0020 `desync-auto-diagnostics` | authenticated UDP probe, activity counters (`hub/route`) |
| 0019 | 0021 `desync-stable-udp-binding` | `udp.stable-binding` for Discord voice |
| 0020 | 0022 `desync-profile-reserve` | reserve probes, `reject-quic` |
| 0021 | 0023 `desync-outbound` | `type: desync`, the first-class outbound |

The comments inside the code still say "SlothClash core patch 00NN" with SlothClash's numbers; the
table maps them. The controller endpoints 0016/0018/0020 add to `hub/route` are compiled in but not
reachable on Android (the external controller is stripped, `native/config/process.go`); their tests run
in `goTestNativeSnapshot`. Status for the app comes through the bridge instead (below).

`type: desync` is a DIRECT connection whose first TLS ClientHello is transformed; keys, units and the
`desync` object of its JSON are Citrus' `type: desync` (getmikan/Citrus#172), plus SlothClash's
`dns-fallback`, `reject-quic` and `udp.stable-binding`. What a device can do is decided by the library
at config validation: an option the platform lacks fails the proxy instead of falling back to plain
DIRECT. Kotlin decodes the adapter type as `Proxy.Type.Desync`;
`cfa/native/features` references `outbound.NewDesync` and `C.Desync`.

**Library version.** The patches and `core/src/main/golang/go.mod` pin desync `v0.3.1`
(since 0067; `v0.3.0` came with 0058). It carries the `presets` catalog the bridge serves (v0.2.0) and the
Android fix of v0.2.1: apps may not read `SIOCOUTQNSD`, so `split-wait: sent`, `disorder` and `fake` read unsent bytes from `TCP_INFO`
(Linux 4.6+) and are decided per socket. `PlatformCapabilities()` lists them in `Conditional`; the
outbound (0021) accepts them and notes that they are verified per connection, and a socket
without the field fails its connection before anything is sent. That note and the auto-ttl notes are
logged once per process for each distinct text (`sync.Map`, `TestDesyncNoteLogsOnce`): the config is
parsed on every load, validation and snapshot, and an automatic desync-only profile has dozens of
desync proxies. ClashFest builds with the version that
`core/src/main/golang/go.mod` requires (the `replace` of mihomo makes the main module's requirement
win). To bump:
edit that require line, then sync both modules with the `go list -mod=mod` commands of
docs/core-update.md (step 3), which also update `core/src/foss/golang/go.mod` / `go.sum`; never
`go mod tidy`. `Clash.desyncCapabilities().libraryVersion` reports the linked version at runtime.

**Bridge** (`cfa/native/desync`, exports in `native/desync.go`, Kotlin models in
`core/.../model/Desync.kt`):

| Kotlin | Go export | Returns |
|---|---|---|
| `Clash.desyncCapabilities()` | `desyncCapabilities` | `desync.PlatformCapabilities()` with `conditional`, plus `probed`: `desync.ProbeCapabilities` of a loopback connection, once per process |
| `Clash.desyncPresets()` | `desyncPresets` | the `presets` catalog usable here (filtered by the probe, else the platform report), options as the outbound's YAML keys |
| `Clash.desyncServices()` | `desyncServices` | services a desync-only profile can route (`native/desync/services.go`) |
| `Clash.queryDesyncStatus()`, `IClashManager.queryDesyncStatus()` | `queryDesyncStatus` | the `desync` object of every desync proxy of the running config |
| `Clash.generateDesyncOnlyConfig(request)` | `generateDesyncOnlyConfig` | a profile: one desync proxy per service, `MATCH,DIRECT`, engine-validated |

Upstream: none; mihomo has no desync outbound. Delete 0015-0020 when ClashFest generates only
`type: desync` and SlothClash drops the named `direct.desync` outbounds; delete 0021 when mihomo
carries an equivalent outbound (the bridge and `cfa/native/features` then need the matching change).

### 0022 Desync: loop test under CMFA

`component/loopback` disables the loopback detector in CMFA builds, and ClashFest's Go tests compile
with the `cmfa` tag, so 0021's `TestDesyncRejectsLoop` (written for desktop) skips there. Test-only.
Delete when the test in 0021 handles CMFA itself.

### 0023 REALITY: current Firefox and Safari hellos for the hybrid share

Xray 26.9.8+ forwards a REALITY ClientHello without X25519MLKEM768 to the cover site. Before this
patch, 0002 sent chrome's hello whenever a hybrid handshake was wanted and the configured
fingerprint had no hybrid share, so a proxy set to firefox or safari silently changed its
fingerprint. With the patch a firefox-family fingerprint switches to Firefox 148 and a safari-family
one to Safari 26.3 for such a handshake; ios, edge and the randomized families have no
post-quantum parrot and still borrow chrome's. Only the handshakes that need the hybrid share are
affected (forced, policy On, or Auto after the classic hello failed). The default client version
moves from `26.9.9` to `26.10.29` (a per-proxy `client-version` still wins; 0028 moves it again).

Since mihomo v1.19.34 `metacubex/utls` v1.9.0-alpha.1 ships both parrots, and `firefox` / `safari`
themselves are Firefox 148 / Safari 26.3, so they carry the share and never switch. The patch now
matters only for a proxy pinned to an older parrot of those families (`firefox120`, `safari16`,
`hellofirefox_105`, ...), and `component/tls/reality_pq_specs.go` just names the library's
`HelloFirefox_148` / `HelloSafari_26_3`. Up to v1.19.33 it carried the two parrots as
`ClientHelloSpec` data from `metacubex/utls` branch `v1.9.0-mod-meta` (`a6a364a`), applied through
`HelloCustom` + `ApplyPreset` with Firefox's X25519 share rewritten to the hybrid's key; the released
parrots are the same specs (checked field by field, Firefox's key reuse now done by utls itself).

Tests in the patch: both hellos pass the XTLS/REALITY key-share gate (one hybrid share, X25519 only
after it) and the X25519 key the server will use is the client's auth key; Firefox reuses the key,
Safari does not; hellos are fresh per handshake; firefox120, firefox105 and safari16 have no share and
switch to a hello that has it; chrome / ios / edge / randomized get no switch. The same patch is
SlothClash's 0024.

Upstream: MetaCubeX/mihomo#3319 (closed: no unreleased utls). The data half is gone with v1.19.34;
delete the rest with 0002.

### 0024 Transfer test: GET /proxies/{name}/transfer

The delay test (`adapter.URLTest`) is a HEAD over HTTP/1.1 and passes once the response headers
arrive. Some networks let a TLS connection through and then freeze it after the first tens of
kilobytes: Discord on Beeline completes the desync handshake and stops after ~16 KB, while `/delay`
stays green. The transfer test sends GET with ALPN `h2,http/1.1` and `Accept-Encoding: identity`,
verifies the certificate against the system roots, follows no redirect, and reads the body.

Query: `url` (https only), `timeout` (1-60000 ms), `expected` (status filter, as for `/delay`),
`min-bytes` (default 0), `max-bytes` (1-1048576, default 1048576), `stall` (100 ms to the timeout,
default 3000). It passes when `max-bytes` arrived, or the body ended after at least `min-bytes`, with
no pause longer than `stall`. Success: `{"delay","elapsed","bytes","status","protocol"}`. A stall or
a short body is 503 `{"message","bytes"}`, the deadline 504. Tests: `hub/route/proxy_transfer_test.go`
(HTTP/2, freeze after 16 KB, short body, status, deadline, parameters).

The same file is SlothClash's 0025 (the comment in `proxy_transfer.go` names that number); our
0016/0018/0020 equal its 0018/0020/0022, so it applies unchanged. A freeze tied to the server's IP
(Cloudflare) defeats every strategy; the test then reports "not working" instead of a false
"working".

Upstream: none. Delete when the clients no longer need transfer-level probes.

### 0025 Transfer test for in-process callers

ClashFest only. `route.ProxyTransfer` exposes 0024's test (any status accepted, returns the body
bytes) to callers in the process. Automatic desync selection used it up to 1.5.1; it now calls
`adapter.ProxyTransferWith` (0064), see `docs/desync-strategy-selection.md`.

Upstream: none. Delete with 0024.

### 0026 TLS: Chrome 155 fingerprint (`chrome155`)

`client-fingerprint: chrome155` (and Xray's `hellochrome_155`, any case) sends the Chrome 155
ClientHello, the fingerprint Xray-core 26.11.9 made its default (XTLS/Xray-core#7135) and Citrus
v1.0.0-beta.3 calls `chrome`. Against Chrome 133 it adds a GREASE value and the ML-DSA schemes
0x0904/0x0905/0x0906 to `signature_algorithms` (advertised only, nothing verifies an ML-DSA
certificate) and the `trust_anchors` extension (0xca34) with 28 Chrome Root Store IDs. The profile is
the one of refraction-networking/utls 6ebdceb2 (also getmikan/utls a6dee38a); the patch carries it as
a `ClientHelloSpec` in `component/tls/chrome155.go`, applied through `HelloCustom` + `ApplyPreset`, so
`metacubex/utls` stays the release mihomo pins (v1.9.0-alpha.1 since v1.19.34, which still stops at
Chrome 133) with no fork or `replace`. Adapted from
Rerowros/veles `component/tls/chrome155.go` (GPL-3.0). `chrome133` (Citrus' pinned name) is added
as an alias of mihomo's Chrome 133.

**`chrome` stays Chrome 133** (mihomo's meaning). Citrus and Veles map `chrome` to Chrome 155; in
ClashFest the non-vanilla hello is sent only when the config names it, no layer of ours owns
`chrome`, and a `chrome` node therefore behaves exactly as on a stock core. A panel that wants Chrome
155 sends `chrome155` to clients that name Citrus v1.0.0-beta.3 or newer in the User-Agent
(`cfa/native/features` references `tlsC.HelloChrome155`). Revisit when mihomo moves `chrome` itself.

utls cannot build a hello for an ID it does not know, so every uTLS client must be created through
`tlsC.UClient`: the patch routes REALITY (`GetRealityConn`) and JLS (`transport/jls`, the only direct
`utls.UClient` caller outside `component/tls`) through it. A config with a session cache gets
`PreferSkipResumptionOnNilExtension` on a copy (utls panics on a cached TLS 1.3 session for a
`HelloCustom` spec without `pre_shared_key`), and a spec utls refuses falls back to Chrome 133 with
a warning.

With REALITY, chrome155 carries the X25519MLKEM768 share itself, so 0002's adaptive choice works
unchanged: Auto removes the hybrid share for a classic attempt (`BuildRemovedX25519MLKEM768HandshakeState`
works on the custom spec) and keeps it after a flip; no chrome swap happens. 0023 does not touch it
(its post-quantum hellos are for firefox and safari only).

Tests: `chrome155_test.go` compares 20 generated hellos per name with the Chrome 155.0.8059.40
capture in `testdata/chrome155_clienthello.hex` (from utls, SHA-256 of the handshake
`235618e3…439a`): version, session id, cipher suites, extension set, every extension body except
GREASE values, key-share shape, GREASE ECH length family and total size. Also: `chrome` and
`chrome133` stay Chrome 133, a session cache does not panic, REALITY with policy On passes the
XTLS/REALITY key-share gate as Chrome 155 and with Off has no hybrid share, and no package outside
`component/tls` calls `utls.UClient` directly (AST walk).

Upstream: none. Delete when mihomo moves to a utls release that ships `HelloChrome_155` (then map
the names to it).

### 0027 REALITY: the ML-KEM memo learns only from answers

0002's memo counted every failed handshake as a refusal. A timeout, an EOF or a cancelled request
(a phone changing networks, a health check cut short) then flipped a server to the other key share,
which it may not accept. Xray of either generation does not fail a hello it does not accept: it
relays the client to its cover site, whose certificate then fails REALITY authentication. The patch
classifies each handshake (`realityClassify`, adapted from Rerowros/veles, GPL-3.0, which itself
adapted 0002):

| Outcome | When | Memo |
|---|---|---|
| OK | authenticated | pin the variant (as before) |
| Refused | completed without REALITY authentication, or failed after a ServerHello (x509, alert) | count towards a flip (as before) |
| Silent | context cancelled or expired, timeout, EOF, closed socket, or any failure before a ServerHello | no flip, no unpin; counted |
| None | failed after authentication | ignored |

After 3 silent handshakes in a row (`realityMemoFlipAfter`) the next attempt probes the other key
share once: its success pins it, its failure is a stale attempt and changes nothing. That still finds
a server that drops the wrong hello instead of relaying it (the 24.x behaviour seen in the 0002
lab), which a rule of "only a relayed certificate counts" never would.

Compared with SlothClash #136 (same problem, merged 2026-11-02): SlothClash moves the memo only when
a certificate chain arrived and failed REALITY verification, and ignores everything else, including
silence; its own known limitation is a server that closes instead of relaying, which Auto then never
learns. 0027 keeps an equally strict "refused" signal (relay, then a certificate that is not
REALITY's, or an answer after a ServerHello) and adds the bounded probe for the silent case.
SlothClash also stopped swapping a fingerprint without the hybrid share for chrome; ClashFest keeps
0002's swap (a node that can never reach a 26.9.8+ server is worse than a borrowed hello), but now
compares the whole hello ID: `chrome120` and the other old chrome parrots share the `Chrome` client
name with `chrome`, so before 0027 they skipped the swap and sent a classic hello while the memo
believed it offered ML-KEM. The same rule covers `random`: its per-process pick may be ios, which has
no hybrid share and borrows chrome's.

`realityReportMLKEM(ok bool)` stays as a wrapper (OK / Refused), so 0002's tests are unchanged.
`reality_mlkem_outcome_test.go` (from Veles' tests): the classification table, silence keeps a
pinned and an unpinned verdict, one probe after three silent handshakes, a failed probe keeps the
pin, a successful probe pins, stale silence is ignored, answers reset the silent count, and loopback
handshakes against a server that closes and one that never answers until the deadline (memo
unchanged), and against a plain TLS site (refused, flip) after which the next hello passes the Xray
key-share gate for chrome, chrome155 (still Chrome 155), firefox, safari, edge, ios and chrome120.

Upstream: same as 0002. Delete with 0002.

### 0028 REALITY: default client version 26.11.9

`tlsC.RealityClientVersion` defaults to `26.11.9` (was `26.10.29` since 0023), the Xray release the
series was last checked against and the version Citrus v1.0.0-beta.3 reports. Only servers with
`minClientVer` / `maxClientVer` look at it: a `minClientVer: 26.11.9` server now passes, a
`maxClientVer` below 26.11.9 refuses (as it does any newer client). The setting in **Settings →
Network** and a per-proxy `reality-opts.client-version` (0004) still win. The bridge now returns to
the core default when the setting is cleared (`native/reality.ClientVersion`); before, clearing it
kept the last value set in that process.

Upstream: same as 0001. Delete with 0001.

Lab for 0026-0028 (2026-11-11, Docker, plain mihomo binaries for linux/amd64, policy Auto; three
requests per proxy through VLESS + REALITY + vision; a local TLS 1.3 site as the REALITY target):

| Server (Xray) | chrome, chrome155, hellochrome_155, firefox, safari, ios, chrome120 | chrome155 + `support-x25519mlkem768` |
|---|---|---|
| 26.11.9, and 26.11.9 with `minClientVer: 26.11.9` | patched: all OK on the first request; stock: all fail | patched OK, stock fails |
| 25.7.25 | patched: all OK; stock: OK except chrome155 / hellochrome_155 (unknown names, no uTLS) | patched OK, stock fails |
| 24.12.31 | patched: all OK; stock: OK except chrome155 / hellochrome_155 | both fail (forced hybrid; the server relays it to the cover site) |

Citrus `test/interop` (`TestMihomoClientCitrusServer`, Citrus 22da58f1 as server) with the patched core:
30 of 31 pass; the negative control `vless-reality-require-mlkem-client-classic` connects, because
Auto flips to the hybrid share after the refused classic hello (the stock core passes all 31). A
ClashFest-only set of 25 more cases (the fingerprints above in Auto against a Citrus server with and
without `require-x25519mlkem768`, forced chrome155, `min-client-ver: 26.11.9` passes and
`max-client-ver: 26.11.8` refuses, chrome155 over WebSocket and XHTTP TLS, XHTTP packet-up with the
data in a header or a cookie for 0029) passes 25/25 on the patched core and 9/25 on stock.

### 0029 XHTTP: default uplink data key

With `xhttp-opts.uplink-data-placement: header` or `cookie` and no `uplink-data-key`, vanilla sends
the packet-up payload under the names `-0`, `-1`, ..., which no Xray-compatible server reads, so
such a node never works. The patch falls back to Xray's defaults (`X-Data` for headers, `x_data` for
cookies) on both sides (`GetNormalizedUplinkDataKey`). A config that sets the key is unchanged.
SlothClash's 0028, byte for byte, with its `transport/xhttp/uplink_data_key_test.go`.

Upstream: none yet. Delete when mihomo defaults the key.

### 0030 XDrive: Mux.Cool and storage TLS fixes from Citrus

Later Citrus fixes to the code 0003 brought, as SlothClash took them into its xdrive patch
(834b9ab9): a stream's write deadline or a cancelled dial fails that stream only, not the Mux.Cool
session (Citrus 6f580ef9, a2cfd331); a session whose connection stalls on one frame for 30 s fails
(d447a87a); a session without streams closes after 16 s, as in Xray, instead of polling the storage
(94f62093); a test of the cancelled-dial path (b1835036); the storage HTTPS client verifies against
`component/ca` (custom certificates, the embedded bundle) instead of a bare `tls.Config`
(d3a24184). `transport/vless/muxcool/client.go` now equals Citrus v1.0.0-beta.3 (b0f91a16) except for the
Go 1.20 `min`. Not taken from SlothClash's version: its refusal of unknown `template` keys (a
SlothClash-only change; Citrus ignores them, and an error there would fail the whole profile at
validation).

Upstream: with 0003. Delete with 0003.

### 0031 REALITY: `mlkem-client-fingerprint`

`reality-opts.mlkem-client-fingerprint: firefox` replaces `client-fingerprint` for the handshakes that
offer X25519MLKEM768: forced by `support-x25519mlkem768`, by the policy On, or chosen by 0002's memo in
Auto. Classic handshakes keep `client-fingerprint`. Networks treat ClientHello fingerprints differently,
so a node can keep `chrome` for its classic handshakes and send another browser's hybrid hello where
the server needs one. Adapted from Rerowros/veles (GPL-3.0), patch P7 there.

The value must name a fingerprint whose hello carries the hybrid share
(`tlsC.FingerprintSupportsX25519MLKEM768`, read from the utls spec: `chrome`, `chrome133`,
`chrome155`, `firefox`, `safari` and their Xray names); `edge`, `chrome120`, `firefox120`, `none` or an
unknown name are ignored with a warning (0040; they failed config validation before). `random` is picked once per process like
`client-fingerprint: random`; when the pick has no share (ios), chrome is used. The fingerprint is
chosen before 0023's and 0002's substitutions, which then have nothing to substitute. Without the key
nothing changes; vanilla ignores it. Feature token `mlkem-fingerprint`.

Tests: `reality_mlkem_fingerprint_test.go` (which fingerprints carry the share; the hello on the wire
is Firefox's for a forced or policy-On handshake and the configured chrome for policy Off; without the
key chrome stays chrome and firefox120 still takes 0023's Firefox hello),
`adapter/outbound/reality_mlkem_fingerprint_test.go` (parsing, `random`), and the engine oracle
`core_patch_reality_mlkem_fingerprint_oracle_test.go`.

Upstream: none. Delete with 0002.

### 0032 REALITY: chrome when `client-fingerprint` is unset

REALITY needs uTLS, and vanilla fails every dial of a REALITY proxy without `client-fingerprint`
(`REALITY is based on uTLS, please set a client-fingerprint`); Xray clients default to chrome. The patch
uses `chrome` (Chrome 133 in ClashFest, see 0026) for such a proxy, in `transport/vmess.StreamTLSConn`,
the only REALITY dial path (TCP, XHTTP, gRPC). `none` and Xray's `unsafe` / `hellogolang` still fail as
before. Only proxies that could never connect change. RealityCompat already fills the fingerprint in for
inline proxies when it rewrites them; the core default also covers proxy-providers. From
Rerowros/veles (GPL-3.0).

Tests: `transport/vmess/tls_reality_fingerprint_test.go` (an unset fingerprint sends chrome's REALITY
hello, `none` still fails; the first fails on a stock tree).

Upstream: none. Delete when mihomo defaults the fingerprint.

Lab for 0031-0032 (2026-11-11, Docker, plain mihomo v1.19.34 binaries for linux/amd64, policy Auto,
three requests per proxy through VLESS + REALITY; vision on TCP, XHTTP packet-up and gRPC on 26.11.9):

| Proxy | Xray 26.11.9 | 25.7.25 | 24.12.31 |
|---|---|---|---|
| no `client-fingerprint` (TCP, XHTTP, gRPC on 26.11.9) | patched OK, stock fails | patched OK, stock fails | patched OK, stock fails |
| `chrome` + `mlkem-client-fingerprint: firefox` | patched OK, stock fails | both OK | both OK |
| `edge` + `mlkem-client-fingerprint: safari` | patched OK, stock fails | both OK | both OK |
| `chrome` + forced + `mlkem-client-fingerprint: firefox` | both OK | both OK | both fail (forced hybrid) |

Citrus `test/interop` with the patched core against a Citrus 22da58f1 server: the ClashFest set gets
`require-x25519mlkem768` servers reached by chrome + `mlkem-client-fingerprint: firefox`, edge + safari
and firefox forced with `chrome155`, a classic server with the key set, and both servers without any
`client-fingerprint`.

### 0033 `fragment-opts`: split the first ClientHello of a proxy connection

`fragment-opts` on any proxy splits the start of every TCP connection the proxy dials, following Xray's
finalmask `fragment` (`packets`, `length`, `delay`, `max-split`; the same names and ranges, so a panel
can pass Xray's values). `packets: tlshello` (the default) re-frames the first write, when it is a whole
TLS ClientHello record, into several TLS records of `length` bytes of payload (`delay: 0` sends them
in one write, a non-zero delay as separate writes with pauses); `packets: N-M` cuts writes N..M into
raw pieces of `length` bytes. Everything after that passes through; UDP is untouched. The wrap sits in
`BasicOption.NewDialer`, so it covers every proxy type and transport (TCP, WebSocket, gRPC, XHTTP,
REALITY, plain TLS) and also a `dialer-proxy` hop. An invalid block is dropped with a warning and the proxy loads without fragmentation (0040; it
failed the proxy at validation before). A
VLESS / VMess share link with Xray's `fm` parameter holding a TCP `fragment` mask becomes
`fragment-opts`; a malformed `fm` is ignored rather than failing the subscription. Without the key
nothing changes; vanilla ignores it. Feature token `fragment`.

This is the per-proxy, Xray-compatible knob; desync (0015-0021) stays the tool for direct connections.
Ported from Rerowros/veles `component/fragment` (GPL-3.0), patch P19 there, with its tests:
`component/fragment` (parsing, merged and delayed TLS records, TCP segments, a loopback model of a
middlebox that blocks a ClientHello it can read whole, by record and by segment), `adapter`
(validation), `adapter/outbound` (the dialer is wrapped only when set), `common/convert` (`fm`). Engine
oracle: `core_patch_fragment_oracle_test.go`.

Lab (2026-11-11, Docker, Xray 26.11.9, 25.7.25 and 24.12.31 with VLESS + REALITY + vision, 26.11.9 also
over XHTTP and gRPC): `tlshello` merged, `tlshello` with a 2-5 ms delay and `packets: 1-1` all connect
on every server (three requests each, policy Auto). Citrus `test/interop` against a Citrus 22da58f1
server: REALITY with the three modes, VLESS + WebSocket + uTLS and Trojan + Go TLS with `tlshello`.

Upstream: none. Delete when mihomo ships an equivalent.

### 0034 gRPC: frame reader without recursion

`transport/gun` read the next frame header by calling itself once per frame, so a peer that sends a
stream of empty frames grew the stack without bound until the process died (a fatal stack overflow,
which no `recover` catches), and it trusted the payload length of a frame beyond the gRPC message that
carries it. The reader is now a loop, and a payload length larger than its gRPC message (or than an
`int`) is `ErrInvalidLength`. Valid streams read exactly as before; the client and the server side of
gRPC share this reader. From Rerowros/veles (GPL-3.0), with its `transport/gun/gun_test.go` (200 000
empty frames under a 1 MB stack limit, oversized lengths, payloads split across reads).

Upstream: none yet. Delete when mihomo's reader loops.

### 0035 XHTTP: read and write deadlines that do not close an idle connection

Vanilla's XHTTP connection had one timer for both directions: `SetReadDeadline` and
`SetWriteDeadline` both reset it, and when it fired the whole connection was closed, even if nothing
was reading or writing. A multiplexer on top (`smux` with yamux sets a write deadline ahead of its
writes and leaves it in place) therefore saw idle sessions torn down. The connection now keeps one
deadline per direction, as `net.Conn` does: an operation started after its deadline fails with
`os.ErrDeadlineExceeded`, one still blocked when the deadline passes is ended by closing the connection
(the only way to unblock the HTTP body), and an idle connection stays open. `Close` runs once. From
Rerowros/veles (GPL-3.0), which took it from getmikan/Citrus `transport/xhttp/conn.go`; tests from
Veles' `transport/xhttp/conn_test.go`. Veles' parallel packet-up uploads (its P5/P8) are 0038.

Upstream: none yet. Delete when mihomo's XHTTP connection keeps per-direction deadlines.

### 0036 Share links: no credentials in the skip warning

When a `vless://` or `vmess://` line of a base64 subscription (`ConvertsV2Ray`, used for proxy-providers
and the app's import) cannot be converted, vanilla logs the whole line at warning level: the UUID, the
REALITY public key and short id, passwords in the query. The warning now names only the server and the
node name (`skip vless link to <host> (<name>): <reason>`). The proxies produced are unchanged. From
Rerowros/veles (GPL-3.0), with its `common/convert/redact_test.go`.

Upstream: none yet. Delete when mihomo stops logging the line.

### 0037 VLESS: `mux.cool` client (Xray Mux.Cool and XUDP)

An opt-in `mux.cool` block on a `vless` proxy carries its TCP streams and its UDP (as XUDP) over pooled
Mux.Cool carriers, as an Xray client's outbound `mux` does; each carrier is one VLESS request with the
Mux command. Same keys and defaults as Rerowros/veles and SlothClash, so configs written for either load
unchanged:

```yaml
mux.cool:
  enabled: true
  max-concurrency: 8        # sessions at once per carrier
  max-connections: 128      # sessions over a carrier's lifetime
  max-carriers: 0           # carriers at once, 0 = no limit
  xudp-concurrency: 0       # > 0: a separate pool of that width for UDP
  xudp-proxy-udp443: reject # reject (QUIC falls back to TCP) | allow | skip (plain VLESS UDP)
```

Without the block, or with `enabled: false`, nothing changes: the VLESS outbound sends the Mux command
only for the carrier dial the wrapper marks in its context (keyed to that dial's metadata), so a plain dial
to `v1.mux.cool` or a `dialer-proxy` hop that inherits the context stays a TCP request. Since 0040 a warning
(before it, a config error) drops `mux.cool` on a non-vless proxy, with a Vision `flow`, with enabled `smux`, and with
`network: xdrive` (0003 already runs its own TCP-only Mux.Cool client, `transport/vless/muxcool`; the two
stay separate). `udp: false` still disables UDP. Config only, nothing in the app UI. Feature token
`mux-cool`.

Origin: Rerowros/veles P15, client side, at f3d6ddaf (v1.19.33-veles.3, which adds the packet-session
fix: a packet session stays alive after its dial). Veles credits P15 to legiz-ru/Prizrak-Core (branch
`v1-19-34`, author Jolymmiles, commits 8ab053b11ea8, 321b7c1a2615, 88ff3e6e8223, 00806cdf91f4,
9090c2c0ee19). Veles and Prizrak-Core are both GPL-3.0, like mihomo and ClashFest; the files carry no
headers and there is no NOTICE, the attribution is in the patch header. Brought: `transport/muxcool`
(codec, session, packet session, pool, worker, carrier limiter), `adapter/outbound/muxcool.go` and the
`mux.cool` hook in `adapter/parser.go` and `adapter/outbound/vless.go`. Left out: the server side
(`server*.go`, `listener/sing`) and the tests that need it or an Xray binary. The patch is the same code
as SlothClash's 0039; only the patch numbers in comments differ.

Tests: Veles' client tests in `transport/muxcool` (codec vectors and malformed frames, sessions, packet
sessions, worker, pool with `max-carriers`, an Xray-compatible echo server in process) and in `adapter`,
`adapter/outbound` (wrapper, parser, Vision refused); added on top: the Mux command only for the marked
carrier, `mux.cool` over xdrive refused. Engine oracle: `core_patch_muxcool_oracle_test.go`.

Lab (2026-11-11, Docker, Xray 26.11.9, 25.7.25 and 24.12.31 with a plain VLESS TCP inbound, core built for
windows/amd64 from the patched and the stock tree, a counting relay in front of Xray per proxy; SlothClash's
`tests/reality-lab/muxcool_test.go`): 8 concurrent 1 MiB streams come back intact over one carrier; UDP joins
that carrier as XUDP; UDP/443 rides it with `allow`, opens nothing and logs the reason with `reject`, goes
over one plain VLESS connection with `skip`. A proxy without the key opens 8 connections, and so does the
stock core with the key.

Delete when mihomo ships a Mux.Cool client for VLESS.

### 0038 XHTTP: packet-up keeps up to 8 uploads in flight

Vanilla's packet-up sent one upload request and waited for its response before the next, so a session
uploaded at most `sc-max-each-post-bytes` per round trip and less behind anything that adds latency.
Xray's client does not wait: it starts a request every `sc-min-posts-interval-ms` and the server puts the
requests back in order by seq. With the patch the next request starts once the headers of the previous
one are written (so the server sees the seqs in order), the bodies go out side by side, and the request
with seq N waits for the response of seq N-8: at most 8 are unanswered, all within a window of 8 seqs.
`sc-min-posts-interval-ms` now paces the requests rather than the writes, as in Xray: the first write and
a write after a pause go out at once instead of after the interval, and the interval counts from when
the previous request went out, so writes batch up as before while the pipeline is full. With
`alpn: [http/1.1]` every unanswered request would hold a connection and a TLS or REALITY handshake of its
own, so there packet-up still waits for each response (as Citrus does) and only the pacing changes.
Request sizes are unchanged; stream-one, stream-up and the download are untouched. On by default, no
setting.

The window is one of seqs, not a plain count, because a server answers an upload once it has queued it,
not once it has used it: with a count, seq 0 stuck behind seven answered uploads would let seqs 8-14 go
out and overflow the reorder buffer. With the window the server never holds more than 7 uploads out of
order. Limits checked on the server side: Xray 24.12.31, 25.7.25 and 26.11.9 queue up to
`scMaxBufferedPosts` (default 30) and fail the session with more than that out of order; mihomo's and
Citrus' servers the same; Citrus also answers 503 to more than `sc-max-buffered-posts` uploads in progress
before the client has authenticated. A server configured below 7 (Xray) or 8 (Citrus) breaks the
patched client, as it breaks Xray's own client, which has no cap at all. `sc-max-each-post-bytes` is
not changed by the patch, so a server's limit on it applies as before.

A failed upload fails the session: the other requests in flight are canceled and the next `Write`
returns the error, as before. `Close` sends the buffered tail, waits up to a second for the responses in
flight, then cancels the rest.

The same window of 8 seqs, the pacing and the HTTP/1.1 exception as SlothClash's packet-up patch. One
difference: SlothClash, like Xray's client, starts the next request once the previous one is written
in full; ClashFest starts it once the previous one's headers are written, so the bodies share the
connection. Behind a proxy that gives each request a small flow-control window that is the difference
between one window per round trip and eight (nginx row below).

After Rerowros/veles (GPL-3.0) P5/P8: Veles releases a request's slot when its body is written and keeps
a separate window of 24 unanswered seqs; ClashFest uses one window of 8 for both, which stays below the
smallest server buffers seen in the lab. Tests (`transport/xhttp/packet_up_pipelining_test.go`, test
server adapted from Veles): order and reassembly over h2 and HTTP/1.1, POST bodies and GET with the
data in headers (HTTP/1.1 one request at a time); the cap of 8 while the server holds every response;
the seq window against a reorder buffer of 7; the interval pacing requests, not writes; a refused
upload failing the session; `Close` while requests are stuck (no goroutine left, later writes fail);
`Close` delivering the tail; throughput with a 100 ms response delay (about 6x); the whole client against
mihomo's server handler. They pass with `-race`; on a stock tree
they do not compile (no `newPacketUpWriter`).

Lab (2026-11-11, Docker, plain mihomo v1.19.34 linux/amd64 builds of the series without and with 0038,
`tc netem` delay on the client's link, 16 MiB POSTed through the tunnel to a hash endpoint, three runs,
Mbit/s; VLESS + REALITY + XHTTP packet-up h2 unless noted; every run's hash matched):

| Server | 50 ms stock | 50 ms 0038 | 100 ms stock | 100 ms 0038 |
|---|---|---|---|---|
| Xray 24.12.31 (`xPaddingBytes: 0-1000`) | 68 | 106 | 41 | 53 |
| Xray 25.7.25 | 69 | 105 | 41 | 53 |
| Xray 26.11.9 | 70 | 102 | 41 | 53 |
| Xray 26.11.9, `scMaxBufferedPosts: 7` | 70 | 101 | 41 | 51 |
| Citrus `dev` (e268c1cd) | 70 | 101 | 41 | 51 |
| Citrus, `sc-max-buffered-posts: 8` | 70 | 101 | 41 | 51 |
| nginx 1.27 (TLS, h2) in front of Xray 26.11.9 | 9.4 | 53 | 4.8 | 26 |
| nginx 1.27, client `alpn: [http/1.1]` | 64 | 92 | 38 | 47 |
| control: stream-one to Xray 26.11.9 | 106 | 106 | 53 | 53 |

Direct to a Go server the patch reaches what one TCP connection carries (the stream-one row); behind
nginx, whose HTTP/2 gives each request a 64 KB window, the bodies run side by side and gain 5x. Over
HTTP/1.1 the gain is the round trip no longer added to the interval. With no added delay both builds are
bound by the 30 ms interval (213-231 Mbit/s stock, 251-254 patched). The nginx HTTP/1.1 proxy has no
`client-fingerprint`: uTLS hellos offer h2 in ALPN, nginx picks it and an `alpn: [http/1.1]` client then
fails on both builds. Citrus `test/interop` with the patched core against Citrus `dev` (e268c1cd):
`TestMihomoClientCitrusServer` as documented for 0002 (the negative control connects), and a
ClashFest-only set uploading 16 MiB over REALITY h2, TLS h2, HTTP/1.1 and h3, with
`sc-max-buffered-posts: 8`, small posts and the data in headers and cookies: all pass.

Delete when mihomo itself pipelines packet-up uploads.

### 0039 Snell v6: warning for `mode: unsafe-raw`

mihomo v1.19.34 brought Snell v6 with three modes. `unsafe-raw` drops the crypto as well as the
traffic shaping: it never uses the PSK, so there is no authentication and no encryption. Traffic to
such a server is plaintext, and an `unsafe-raw` listener is an open proxy to anyone who reaches its
port. Citrus refuses the mode for that reason (`transport/snell/v6.go`: "it does not use the psk, use
default or unshaped").

ClashFest keeps it accepted, as vanilla does, so a subscription with such a node still loads, but the
core logs one warning per proxy and per listener when the config loads:

- outbound, in `adapter/outbound` `NewSnell` after the mode is parsed: `snell <name>: mode unsafe-raw
  does not use the psk: no authentication and no encryption, traffic to this server is plaintext; use
  mode default or unshaped`;
- inbound, in `listener` `ParseListener` after the listener is built: `snell inbound <name>: ... this
  listener is an open proxy and its traffic is plaintext; ...`.

`default`, `unshaped` (and no `mode`) and Snell before v6 do not warn. The warning goes to the core
log only; the app shows no dialog and no translated text for it.

Tests in the patch (`adapter/outbound`, `listener`, both in `:core:goTestNativeSnapshot`): v6
proxies and listeners with no mode, `default`, `unshaped` and `unsafe-raw`, plus a v4 one, are all
built; the log, read through `log.Subscribe`, has exactly one warning for the `unsafe-raw` one and
none for the others. Both fail on the series without the patch. The same patch body is SlothClash
core patch 0042.

Delete when mihomo warns about or refuses `unsafe-raw` itself.

### 0040 Proxy options: unusable values are ignored, not fatal

`fragment-opts` (0033), `mux.cool` (0037), `reality-opts.client-version` (0004) and
`reality-opts.mlkem-client-fingerprint` (0031) failed the whole profile when a value could not apply,
so one such node made the engine reject a subscription that vanilla, which ignores keys it does not
know, loads. Each is now dropped with a warning in the core log and the proxy loads without it:

- `fragment-opts` that does not decode or parse: no fragmentation (`[Proxy] <name>: ignore unsupported
  fragment-opts: ...`); the caller's mapping is copied, not modified;
- `mux.cool` with invalid options, on a non-vless proxy, with a Vision `flow`, with enabled `smux` or
  with `network: xdrive`, and a non-map `mux.cool`: no MuxCool wrapper (`[Proxy] <name>: ignore mux.cool: ...`);
- an invalid `client-version`: the global REALITY client version;
- an unknown `mlkem-client-fingerprint` or one without the X25519MLKEM768 share: the default ML-KEM
  handshake.

`reality-opts.mldsa65-verify` (0006) stays a config error: it pins the server, and dropping it would
weaken the check. The warning goes to the core log only.

Origin: Rerowros/veles v1.19.34-veles.1 (ff6de754), adapted to this series. Tests: `adapter`
(fragment-opts and mux.cool load, warn, no wrapper), `adapter/outbound` (the REALITY fields stay unset);
the engine oracles of 0004, 0031, 0033 and 0037 now expect these configs to be accepted.

Delete when the patches it softens are dropped.

### 0041 finalmask on vless and trojan

Xray-core's `finalmask` (streamSettings) as a `finalmask` block on `vless` and `trojan` proxies and
inbounds: a chain of masks between the socket and TLS, written as in Xray (first entry outermost,
`settings` nesting optional).
Xray's camelCase keys (`maxSplit`, `randRange`) are read as the kebab-case of the options
(`max-split`, `rand-range`) at every depth, so a block copied verbatim from Xray JSON decodes
completely. Remnawave (3.4+) serves it to mihomo clients with a Host Mapper operation on the host:
`{"mihomo": [{"op": "copy", "from": "$host.streamOverrides.finalMask", "to": "finalmask"}]}`;
its mihomo generator does not emit `finalmask` on its own.

With REALITY, `fragment` with `packets: tlshello` and pieces too small for the first TLS record to
hold the SNI (about 150 bytes for Firefox) is refused by the server: Xray-core 26.11.9 fails the
same way against the same server (measured 2026-11-19). Split TCP segments instead
(`packets: "1-1"`).

- `tcp`: `header-custom`, `fragment`, `sudoku`, `xmc`. `fragment` runs on `component/fragment` (0033);
  per-piece `lengths` / `delays` lists of more than one entry are refused.
- `udp`: `noise`, `header-custom`, `sudoku`, `udphop`, `xdns`, `xicmp`; used only by `network: xhttp`
  with `alpn: [h3]`.

Masks open their sockets through the proxy's dialer, so `protect()`, interface binding and
`dialer-proxy` apply. `xicmp` opens ICMP sockets itself and is refused under `cmfa` (they would
escape `VpnService.protect()` and loop into the tunnel). A block that cannot be used (bad option,
unknown mask, UDP masks on another network, `xicmp`, any mask on `network: xdrive` (0003), whose
connections go to a storage service and not through the masks) does not fail the profile (in the spirit of
0040): the proxy loads, logs `[Proxy] <name>: unusable finalmask, the proxy will not connect`, and
every dial fails, so it never goes out without its masks.

Origin: Prizrak-Core v1.19.34-r4 (634043dc), adapted: its `transport/fragment` replaced by ours, the
Xray interop test that needs a utls fork dropped, graceful errors and the `xicmp` guard added. Tests:
`transport/finalmask/...`, `adapter` (parse, unusable block loads and fails its dials),
`config` (the oracle's blocks through `parseProxies`, every proxy dialed: a valid block must fail
in the network, not as an unusable finalmask, which loading alone cannot tell apart),
`adapter/outbound`, `listener/inbound` loopback tests (run by hand: the Go test task runs only `listener`); engine
oracle `core_patch_finalmask_oracle_test.go`. Feature token `finalmask`.

Not ported yet: VLESS over mKCP with the UDP chain (7583dd0a), xdns DoH resolvers (8b42dafe,
9cec8374; the h3 variant needs a QUIC-parrot change in quic-go), the share-link `fm` beyond
`fragment` (0033).

Delete when mihomo ships finalmask.

### 0042 finalmask: the compact xdns spelling

`<domain>[:<method>]+udp://<server>` resolvers and `<domain>[:<method>]` zones, as the first Xray xdns
(v26.1.31 to v26.9.9) and panels of that time write them, with that client's wire (DNSTT framing,
polls doubling from 500 ms to 10 s, resolver rotation); the structured form speaks the current wire.
The two spellings do not mix; compact zones on an inbound are refused.

Origin: Prizrak-Core v1.19.34-r4 (586bc431, eb5b04df). Tests: `transport/finalmask/xdns`,
`transport/finalmask/option`. Delete with 0041.

Superseded by 0060: the compact form is refused, its wire is gone.

### 0043 TLS: `firefox156` / `firefox160`

Firefox 156 and 160 send the same fresh ClientHello: Firefox 148 without the ECDSA CBC suites and the
FFDHE groups, with a GREASE ECH payload of 240 bytes. metacubex/utls v1.9.0-alpha.1 stops at 148, so
the spec is data in `component/tls` (`firefox160.go`), applied through `HelloCustom` like `chrome155`
(0026; `customHello` now serves both). The GREASE ECH enc is drawn uniformly per connection, as NSS
does, instead of the X25519 public key utls would put there (whose last byte never has the top bit
set). Names `firefox156`, `firefox160`, Xray `hellofirefox_156`, `hellofirefox_160`; `firefox` stays
Firefox 148.

Origin: Prizrak-Core v1.19.34-r4 (fingerprints of its utls fork, 36e99b0, f7b2359), with its browser
captures as fixtures. Tests: `component/tls` (byte-for-byte against the captures except key shares
and GREASE ECH contents, enc uniformity, a TLS 1.3 handshake with a session cache, REALITY key-share
gate under policy On/Off); engine oracle. Feature token `firefox160`.

Known gap: utls keeps only the private key of the first classical key share, so a server that picks
P-256 from Firefox's X25519 + P-256 shares fails the handshake (refraction-networking/utls#402, fixed
upstream in #416, not in metacubex/utls). REALITY and common TLS servers pick X25519.

Delete when mihomo moves to a utls release with these profiles.

### 0044 Power modes for background work

`component/powersave`: one process-wide mode the app sets through the bridge (`setPowerMode`).

| Mode | Android state | Health checks (`interval` of groups and providers) | Provider refresh | Traffic speed tick |
|---|---|---|---|---|
| Active (default) | in use | as configured | as configured | every second |
| Background | screen off | at most every 30 minutes | as configured | paused while nothing is transferred |
| Idle | Doze | none | waits | paused while nothing is transferred |

Back in Active, a check that became overdue runs at once. Connections, their keep-alives, checks after
a failed dial and checks the user starts are the same in every mode.

Origin: legiz-ru/Prizrak-Core 70d9da33 (GPL-3.0). Not ported: closing idle Hysteria2 / TUIC sessions
and dropping DoQ / DoH3 keep-alives in Idle, because they end sessions that still carry traffic state.
Tests: `component/powersave`, `adapter/provider`, `component/resource`, `tunnel/statistic`.

### 0045 TLS: fingerprint policy

What the generic `client-fingerprint` names mean (`setFingerprintPolicy`):

| Name | Compatibility (core default) | Modern (app default) |
|---|---|---|
| `chrome`, `hellochrome_auto` | Chrome 133 | Chrome 155 (0026) |
| `firefox`, `hellofirefox_auto` | Firefox 148 | Firefox 160 (0043) |
| `auto` | Chrome 155 | Chrome 155 |

Every other name means the same under both: versioned ones (`chrome133`, `chrome155`, `firefox160`, ...),
`safari`, `ios`, `edge`, `android`, `360`, `qq`, `random`, `randomized`. The policy never adds a
fingerprint: a proxy without `client-fingerprint` and without REALITY keeps Go's TLS, a proxy without TLS
is not touched, and the YAML of the profile is not rewritten. A new profile enters the Modern map only
with a byte comparison against a browser capture (`chrome155_test.go`, `firefox160_test.go`).
Restls resolves names through its own library and keeps that library's meaning.

`EffectiveFingerprint(name)` returns the profile behind a name (`chrome 155`) for diagnostics.

After getmikan/Citrus #228 and SlothClash; own code. Tests: `component/tls`; engine oracle.

### 0046 `geox-sha256`

Optional SHA-256 pins for `geoip`, `geosite`, `mmdb`, `asn`. A download that does not match is refused
and the file on disk stays. A file that is already there is checked too when it has a pin: one that
does not match is downloaded again.

Origin: SlothClash 0027, after Citrus 395e8d4b and 85e07053. Tests: `component/geodata`, `config`.

### 0047 `tls.ca-roots` and `tls.ca-denylist`

`ca-roots: system | bundle | both` picks the root store for the core's own TLS clients,
`ca-denylist: true` distrusts roots known for state interception. Without the keys trust is what it was.
Certificates in `tls.custom-certifactes` are exempt from the denylist.

Origin: SlothClash 0026, after Citrus 6183f272, 6b5ce5b9 and d3a24184. Unlike there, no Mozilla bundle
is added: `bundle` is mihomo's embedded one, which CI fills. Where it is empty (F-Droid and local builds)
`bundle` reads the certificates of the Android system image, without those a user or a device policy
installed; anywhere else that build refuses it. `cfa/native/snapshot.ParseUnapplied` puts the roots of the
running config back after another config is only looked at. Tests: `component/ca`, `config`; engine oracle.

### 0048 WebSocket control frame limit

A ping or close frame that claims more than the 125 bytes of RFC 6455 ends the connection; before, the
claimed length was allocated up front. Origin: Citrus 5b49664c (#218). Tests: `transport/vmess`.

### 0049 UDP listeners do not share a port by accident

On Linux and Android two UDP sockets with SO_REUSEADDR can bind the same port, and the later one takes the
datagrams, whoever opened it. UDP listeners (`dns.listen`, tproxy) use SO_REUSEPORT, which the kernel
only grants to sockets of the same user. Origin: Citrus 68cfd08c (#215, Miroshka000). Tests:
`common/sockopt`, `dns`, `listener/tproxy`.

### 0050 Relay: batched copies through a small buffer

Origin: SlothClash 0038, after Citrus 6c1d881e, d23b8008, 415e7791, 316b3af7, 8c11680f and b00599ab, in the
form of veles f3d6ddaf. Tests and benchmarks: `common/net`.

### 0051 `fallback-urls` for HTTP providers

A list (or one string) on `proxy-providers` and `rule-providers` of `type: http`, tried in order when
`url` does not answer. With every address dead the cached file stays in use. These are download addresses
and have nothing to do with `health-check.url`. The refresh goes through the same route as `url`
(`proxy:` or the rules). The app's own provider refresh at import (`cfa/native/config.fetchProviders`)
follows the list as well, and writes a file only when the download is complete.

At most 8 addresses and three timeouts in all. `Authorization` and `Cookie` headers go to the host of `url`
only. An HTML page (a block or login page with status 200) is a failure when there is another address; other
wrong content fails to parse and the cache stays.

Download errors of every provider, with or without `fallback-urls`, name only the scheme and host of an
address: a subscription token in the path or query no longer reaches the log, the API answer or the app
(`resource.RedactURLs`; the app's own subscription fetch uses it too).

Origin: legiz-ru/Prizrak-Core 63de05b7 and e10c5622 (GPL-3.0); limits, header rule, HTML check and the
redaction from Citrus 877f6abe and c13727e8 (getmikan). Tests: `component/resource`,
`adapter/provider`, `rules/provider`; engine oracle.

### 0052 `min-bytes` and `stall` for url-test and fallback

```yaml
proxy-groups:
  - name: Auto
    type: url-test
    url: https://example.com/64k.bin   # must return at least min-bytes
    interval: 300
    min-bytes: 65536                   # capped at 256 KiB
    stall: 3000                        # ms without data that count as frozen
```

Catches a node that passes the latency test and then freezes after the first tens of KiB. Off unless
`min-bytes` is set. Only the node the group would use is tested, only while the group carries traffic, every
10 minutes (30 in Background, none in Idle, 0044); after two freezes in a row it is passed over for 30
minutes. When every live node is marked the marks are ignored.

There is one transfer engine: `adapter/transfer.go`, also behind the transfer test of 0024 / 0025. The
options follow Rerowros/veles 02c91175 (GPL-3.0), which tests every member. Tests: `adapter`,
`adapter/outboundgroup`; engine oracle.

### 0053 `/connections/failed`

`GET` returns the last 128 distinct connections whose dial failed, the oldest first (`failedTotal`, `connections[]` with
`metadata`, `start`, `chains`, `providerChains`, `rule`, `rulePayload`, `error`, `durationMs`, `count`);
`?limit=n` keeps the newest n and `DELETE` clears them. The names are those of Citrus 7eeb44fa; `count` and the
process in `metadata` are ours. Unlike Citrus the list is always on and there is no `failed-connections` key.
The app reads the same list through the bridge. In memory only. Inbound users are left out, URLs inside an
error are cut to scheme and host, and passwords, keys and UUIDs in it are masked.
After veles `tunnel/statistic/failed.go` (GPL-3.0); own code. Tests: `tunnel/statistic`, `hub/route`.

### 0054 Geodata downloads through the app

`geodata.SetFetcher` hands the download of `geoip.metadb`, `geoip.dat`, `geosite.dat` and `ASN.mmdb` to
`cfa/native/geofetch`: the configured address, then its mirrors on GitHub and jsDelivr, with progress and
cancellation. The APK carries no database, so this is how one arrives when a rule first needs it. The
data is checked (0046, format) before it replaces the file, and the replacement is a rename. Without
SetFetcher the engine downloads as before. Tests: `component/geodata`, `component/updater`,
`cfa/native/geofetch`.

### 0055 Request headers for the origin only

`HttpRequest(..., WithOriginOnlyHeaders(names...))` drops the named headers when a redirect leaves the
host of the request; net/http does that for credentials only. The app uses it for
`X-Client-Fingerprint-Policy` on subscription fetches, so a third-party host never sees it.

Origin: own. Tests: `component/http`.

### 0056 Desync: stable-binding keeps UDP to several peers

A session with `udp.stable-binding` (0019) could write to the peer of its first datagram only.
Datagrams to another peer, a discovery request with a new SSRC and everything past the limits
(64 sockets, 8 members) were lost; past 256 sessions the dial failed. The shared socket now carries
its voice association only, and the rest goes through a socket of the session's own that closes with
it. A new SSRC keeps the port unless other sessions use the socket. The `binding` diagnostics gain
`ownSockets` and `fallbacks`. Sharing still applies to `Discord.exe` only, so Android is unaffected.

Origin: Citrus 2d33a5d1 (getmikan/Citrus #239). Tests: `adapter/outbound`.

### 0057 Desync: the profile probe dials like a connection

The probe of 0020 ignored `hosts`, and for a voice peer with a known name it sent the name to the
server instead of the peer's address. It now dials what a connection of the application would.

Origin: Citrus 2a564b1b (getmikan/Citrus #239). Its main defect, dialing with metadata from before
the route was chosen, never existed here. Tests: `hub/route`.

### 0058 Desync v0.3.0

On Linux and Android a `fake` could leave with the real ClientHello when the packet waited in a local
queue (Wi-Fi, a busy qdisc), and then did nothing, without an error. The library now keeps the decoy in
place for another 20 ms after the kernel reports the packet sent, so every connection with a `fake` takes
about that much longer. The probe timeouts of the generated groups (5 s) and of the transfer check (10 s)
stay as they are. All 64 fake slots busy no longer fails a connection at once: it waits for one, at most
`fake.timeout`.

New optional keys, named as in Citrus: `record-version: "0x0304"` (0x0301 to 0x0304, the version in the
headers of the TLS records that carry the ClientHello) and `fake.hold` in milliseconds (below
`fake.timeout`, default 20). `GET /proxies` shows both. Positions that can cut no ClientHello still load
and are named in a warning.

Measured on a Moto razr 40 over Wi-Fi with the hello of a test client, by what arrived first at the peer:

| Load on the Wi-Fi link | v0.2.1 | v0.3.0, 20 ms | `hold: 60` | `hold: 120` |
|---|---|---|---|---|
| none | 1 of 100 decoys | 100 of 100 | | |
| four downloads | | 19 of 30 | | |
| four uploads | 0 of 112 | 0 of 27 | 6 of 15 | 15 of 15 |

So on a busy uplink the default is too short; `fake.hold: 120` costs that much more per connection.

The library's `controller` package, whose waiting also changed, is not used here: strategies are chosen as
`docs/desync-strategy-selection.md` describes.

Origin: Citrus 886b6c7b (getmikan/Citrus #248). Tests: `adapter/outbound`, `cfa/native/desync`.

### 0059 finalmask: lengths, bounds and lifetimes

Follow-up to 0041. Every UDP mask returns a datagram within the reader's buffer, and the chain checks it
once more; a datagram a mask cannot read is dropped with a warning. `header-custom` and `noise` remember
4096 peers at most, each with its own lock in `noise`. `Close` and deadlines end every wait (exchanges,
delays, resolver dials), and a failed read or answer concerns one datagram, not the connection.

- `header-custom`: operations, arguments, variables and sizes are checked when the config is read. The
  length of `slice`, `pad` and `truncate` has to be written as a number.
- `udphop`: `intervalRemote` without `intervalLocal` changes the remote on the socket it has; the socket
  comes from the proxy's `ListenPacket`, so `protect()` applies. Xray's `remoteIPs` is read as `remote-ips`.
- `xdns`: a client whose answers cannot hold a QUIC packet (1200 bytes) is unusable as in 0041, and the
  error names `edns0: 4096` or the record type. New option `alphabet`.

Not covered: `xmc` with Xray 26.12.22 (works with 26.9.9 to 26.11.9).

Origin: getmikan/Citrus 0409af6b (feat/finalmask), adapted; the check around the chain is ours. Tests:
`transport/finalmask/...` (fuzz targets in `xdns` and `option`), `adapter`, `adapter/outbound`; against a
real server `XRAY_BIN=... go test ./adapter -run TestXrayFinalMask`. Delete with 0041.

### 0060 finalmask: the compact xdns names the structured form

The compact spelling (0042) belongs to the first Xray xdns, which carries a packet whole in one query
name: 223 bytes at most. QUIC, all that runs on the UDP masks here, needs 1200, so such a proxy never
connected. It now loads with a warning and every dial fails with the structured form to write instead,
made from its own entries:

    domains: [{names: ["t.example.com"], types: [28], edns0: 4096}], resolvers: [{addrs: ["udp://1.1.1.1:53"]}]

The server has to run the current xdns too (checked with Xray 26.10.29, 26.11.9, 26.12.22). The
structured form is unchanged; the wire code of 0042 is removed. Tests: `transport/finalmask/xdns`,
`transport/finalmask/option`, `adapter`, `config`. Delete with 0041.

### 0061 TUN: a limit for UDP sessions

Every UDP source behind the TUN held a socket and goroutines until its idle timeout, so an app with
thousands of sources could use up the descriptors of the process. `tun.udp-session-limit` bounds the
sessions with a TUN inbound; absent or 0 means 4096, a negative value is a config error. A session
holds its slot from before the dial until dial and Close have returned. At the limit the least
recently used session is closed; a new one waits up to 5 s for a slot. A Close that hangs keeps its
slot, for up to a quarter of all slots. A change applies without recreating the device, also through
`PATCH /configs`. Other inbounds are not limited, and a dial the limiter gave up is not listed as a
failed connection (0053).

The limit covers the TUN the app creates. For a profile without the key the app sets a quarter of
its descriptor limit, at most 4096.

Origin: Citrus 3fb3bcd2, ad483162, eb7f5443 (getmikan/Citrus #232, #236). Tests: `tunnel`,
`component/nat`, `config`, `hub/executor`, `hub/route`, `listener/config`.

### 0062 Providers: no secrets to other hosts, no bad content over a good copy

Of the headers a provider configures, a fallback address or redirect target on another host gets
`User-Agent`, `Accept` and `Accept-Language` only. A redirect to another origin, https to http
included, also drops `Referer` and the origin-only headers (0055). Download errors name scheme and
host, not the path and token.

An answer counts once it has been parsed. An empty one, a web page, one over `size-limit` or one in
another format is a failure: the next of `fallback-urls` (0051) is tried and the cached copy stays.
Rule providers refuse YAML without `payload`, pages, JSON or YAML as text rules, and lists without
one valid line; an empty `payload:` and a list of comments stay valid. A parser panic is an error,
and a cached page from an earlier version is downloaded again. Not detected: a body cut without a
length whose rest is valid, and plain text such as "Forbidden" in a text rule set.

Origin: own code, with Citrus c13727e8, 60ff8ba9, 7f316f1c and SlothClash core patch 0053. Tests:
`component/resource`, `component/http`, `rules/provider`, `adapter/provider`.

### 0063 REALITY: `support-x25519mlkem768: false` means off

An explicit `false` was overruled once 0002 had learned that the server wants the hybrid key share. It now
keeps X25519MLKEM768 and its draft out of every ClientHello of the proxy. A server that insists on the share
(Xray 26.9.8 and later by default) then refuses the proxy, so remove the key there; mihomo's sample config
ships `false`. Without the key the choice is automatic, as in 0002.

Origin: own code. Tests: `component/tls`, `adapter/outbound`; against real
servers `core/src/test/compat/clashfest_mlkem_test.go`: copy it into `test/interop` of a Citrus checkout and
run `MIHOMO_BIN=... CITRUS_BIN=... go test -tags interop -run ClashFestRealityMLKEM ./...`.

### 0064 What automatic desync selection needs of the core

`adapter.ProxyTransferWith` is the transfer test (0024, 0052) with options: a given address, a ClientHello
without the post-quantum key share, the start of the body, a WebSocket up to the server's first message. The
desync outbound takes a choice among the addresses DNS gave (`SetSteer`) and counts the connections of
applications (`Dials`). The select group reads and writes its choice atomically.

Origin: own code. Used by `docs/desync-strategy-selection.md`. Tests: `hub/route`, `adapter/outbound`,
`adapter/outboundgroup`. Delete with 0021.

### 0065 REJECT answers UDP on the TUN

A `REJECT` dropped UDP without a word, `reject-quic` of a desync proxy (0022) included. An app that tries
QUIC first repeated its packets for four seconds and more on every new server before it used TCP. The TUN now
answers with ICMP "port unreachable", at most 100 times a second. `REJECT-DROP` stays silent. The packet is
written to the TUN device, so it works with every stack; Linux, Android and Windows only.

Measured on a Moto razr 40 (Android 15, system stack): a refused socket gets its error after 1 ms, and the
YouTube app sends one QUIC packet per server instead of five.

Origin: own code. Tests: `listener/sing_tun`, `tunnel`. Delete if upstream answers rejected UDP.

### 0066 Geodata updates driven by the app

The engine's own updater is a ticker that never looks at the network, and only the desktop `main` starts it, so
`geo-auto-update: true` did nothing here. The app starts the updates now (`GeoUpdateModule`), and the core tells it:

- how long until a database is as old as `geo-update-interval`, and it updates only those that are due. A database
  the running config does not use is not looked at (what other profiles asked for while they were checked no longer
  counts), nor is one that `geox-sha256` pins;
- an update can be ended without touching a download that a profile waits for;
- a source with nothing newer marks the database as current; its date stayed old, so every start downloaded it again;
- rules look up MMDB and ASN while the file is replaced. The database was closed before the write, and a rule could
  ask a closed one. If the new one cannot be opened, the old one stays instead of ending the process.

An update on request with no profile running takes the databases on the device, and says so if there are none.

The app adds: only while the VPN runs, only over an unmetered network unless the setting allows metered ones, never
in roaming, 30 s after the network came up, and after a failure 15 minutes later, doubling up to 8 hours.

Origin: own code. Tests: `component/updater`, `component/geodata`, `cfa/native/geofetch`, `cfa/native/snapshot`,
`GeoUpdatePlanTest`.

### 0067 Desync v0.3.1, and a full fake queue is no failure

- A `fake` whose hop limit reaches a server a few hops away replaces the ClientHello there. On Linux and Android
  the library now sees it, fails that connection with `ErrFakeReachedServer` and sends the next ones to the same
  network without a decoy. Two presets are new, `tlsrec-dense` and `tlsrec-dense-disorder-1`; the IDs and the order
  of the others are unchanged (`TestCatalogKeepsItsIDs`), and neither repeats one of ours.
- A delay test that ended with `ErrFakeBusy` waited behind the fakes of other connections. The proxy was marked as
  failed for it; now its state and history stay as they were. The selector already treated the error that way.

Origin: the health check is getmikan/Citrus#253 (Nemu-x). Tests: `adapter`, `cfa/native/desync`.

### 0068 Desync: connect again when the fake reached the server

The connections that find out that the decoy arrived are lost, so the first ones to a close server failed. The
outbound now opens one more, with a new socket to the same address, and sends the ClientHello again. It does so
once, and only for `ErrFakeReachedServer`: not after a timeout, a reset, a TLS error or a full queue, and not when
the application has read anything. Data that follows the hello, such as TLS early data, is sent once.

Measured with a test build of Citrus with this change on a Moto razr 40 over Wi-Fi, eight connections at a time to
servers the decoy reaches: 41 of 48 with `fake`, against 12 of 48 with v0.3.0. Without desync it was 45 of 48, the
rest being TCP timeouts of that network.

**Known limit, [Nemu-x/desync#27](https://github.com/Nemu-x/desync/issues/27).** With a single `fake` and a round
trip of about 20 to 28 ms, up to 1.6 % of the connections that start before the network is remembered are not
recognized (none at 10 and 60 ms; Linux namespaces, not a real network). The write succeeds, the TLS handshake then
fails, and the connection is not repeated, since nothing proves why. Later ones work. The likely cause is a delayed
acknowledgement that meets the kernel's retransmission; it is not proven. `split` with `fake` had no such failure in
2,700; after `disorder` the arrival sometimes cannot be proven either; Windows detects nothing. The fix belongs into
the library and is planned for 0.3.2, so `fake.hold` and the timeouts keep their defaults here.

Origin: getmikan/Citrus#252 (Nemu-x), with this core's dial options and loop detection. Tests: `adapter/outbound`,
those with a real decoy on Linux only.

### 0069 UDP listeners: an atomic closed flag

The read loop of the Shadowsocks and the tunnel UDP listener looked at a plain `closed` flag after a failed read,
while `Close` set it from another goroutine: a data race. The effect is small, at worst one more read after `Close`.
Only profiles with such a listener use the code; options and behaviour stay the same.

Origin: getmikan/Citrus#254 (Nemu-x), unchanged. Tests: `listener/shadowsocks`, `listener/tunnel`; the race itself
shows only with `-race`. Delete when upstream has the change.

### 0070 Sudoku v2 HTTP mask: no silent connections

Over plain HTTP the mask could lose a carried connection with all its streams. The client sometimes opened a
connection and then sent the request over another one that had just become free. The server takes a client that is
silent for a second for a probe and hangs up, and a push sent at that moment cannot be repeated. The client now dials
when the first bytes are written. The server looks once more, for at most 50 ms, at what arrived in time while it was
too busy to read. HTTPS, HTTP/3, options, defaults and the wire format are unchanged, and either side helps alone.

Measured in Citrus with its `Concurrent` test, 2,000 runs under `-race` and load: 12 failures instead of 107. Without
`-race` the old code did not fail in 24,000 runs, so this is rare in practice.

Origin: getmikan/Citrus#255 (Nemu-x), unchanged. Tests: `transport/sudoku/tsudoku` and its `httpht`. Delete when
upstream has the change.

### 0071 Health check history without races

`Queue.Pop` and `Queue.Last` looked at the length before they took the lock. Two consumers of the last item could
both pass that check, and the second one panicked. The history of a proxy was kept in three steps, add, count, drop
the oldest, so tests of the same proxy at the same time could each drop a record where one was enough. Groups that
share a proxy do test it at the same time. Both checks are under the lock now, and `PutBounded` does the three steps
in one.

Origin: Rerowros/veles 02c91175 (Rerowros) for the queue. Tests: `common/queue`, `adapter`, run by CI with the race
detector too. Delete when upstream has the change.

### 0072 XHTTP server: one download per session

A second download of a session that already has one ran a second inner handler on the same upload queue, and the two
took packets from each other. The server answers it with 409 and leaves the first one alone. Other sessions run
beside it, and an ID is free again once its session has ended. Only profiles with an XHTTP listener use the code: the
client, which opens one download per session, is unchanged, and so is the wire format.

Origin: getmikan/Citrus 8fb9ce87 (Nemu-x), only this part of the commit. Tests: `transport/xhttp`, also with the race
detector. Delete when upstream has the change.

### 0073 DNS: a network change resets every server

`Resolver.ResetConnection` closed the connections of `nameserver`, `fallback` and `default-nameserver`. A server named
only in `nameserver-policy` or `proxy-server-nameserver-policy` kept its DoT, DoH or DoQ connection from the old
network, so after a switch between Wi-Fi and mobile data the names of that policy waited for a timeout. Those servers
are reset as well now, and a server that several lists or domains share is reset once. A DoT query that began before
the reset no longer puts its connection back among the idle ones, and the servers learned from DHCP are read under
their lock.

The app asks for the reset in `NetworkObserveModule`. It used to do so only when the list of system DNS servers
changed; it now does so for another network with the same list too (`DnsResetGate`).

Origin: getmikan/Citrus `fix/dns-policy-reset` (Nemu-x); the app's part is ClashFest's. Tests: `dns`, also with the race
detector, with those of Citrus and one against a local DoT server for every kind of server list; `DnsResetGateTest`.
Delete when upstream resets the policies.

### 0074 VLESS encryption: the ticket ends by the wall clock

With `0rtt` in `encryption` the client keeps a ticket for as long as the server allows, 600 seconds for example. It
compared the monotonic clock, which stops while the phone sleeps, so after the sleep it used a ticket the server had
dropped long ago, and the first connections failed. The end of a ticket is a time of day now, as on the server.

Origin: getmikan/Citrus 3db2cf55 (Nemu-x), unchanged. Test: `transport/vless/encryption`; it checks the stored time,
not a sleep. Delete when upstream has the change.

### 0075 XHTTP packet-up: a lost upload ends the connection

When an upload request failed on the way, a CDN answering 502 for example, only the next write returned the error. An
application that had sent its request and waited for the answer never wrote again, and the server waited for the
missing part, so both hung for good. After a lost upload a read that gets nothing for 30 seconds fails now. The
download still delivers whatever the server sends until then.

Origin: getmikan/Citrus a4a1c43f (Nemu-x), fitted to the pipelined writer of 0038. Tests: `transport/xhttp`, also with
the race detector. Delete when upstream has the change.

### 0076 Proxy groups: only failures of the server count

After a few failed dials a group checks all of its servers. A dial that its caller canceled counted too (a DNS server
that lost the race, a session that ended), and so did `ErrFakeBusy` of desync, which means this device was busy. Neither
does now; an expired deadline still counts. The counters are changed under their lock, a group runs one check at a time,
and failures that come during a check do not start the next one. `powersave` is not touched.

A test also pins that a group with only dead servers, nested or not, stays on them and never turns to `DIRECT`. That is
for groups without any proxy (`empty-fallback`), as in upstream.

Origin: Rerowros/veles 753da24 (P54), only these parts. Tests: `adapter/outboundgroup`, also with the race detector.
Delete when upstream has the change.

### 0077 DNS: a lost UDP query is sent again

A plain UDP query was sent once, so one lost packet, common right after a switch between Wi-Fi and mobile data, cost the
whole timeout of five seconds and ended in an error. The same datagram goes out again after one second and after two, no
more. An answer, a caller that gave up and a closed connection end that, so nothing is repeated in the background.

Origin: Rerowros/veles 753da24 (P57); the limit is ours. Tests: `dns`, also with the race detector. Delete when upstream
repeats queries.

### 0078 DNS server: no wake-ups without a query

With `dns.listen` in the profile the UDP server woke up every two seconds, the default read timeout of `miekg/dns`, to
wait again. The timeout is a day now. Stopping the server does not wait for it. Without `dns.listen` nothing changes:
the DNS of the TUN does not use this server.

Origin: Rerowros/veles 753da24 (P72), only the timeout. Test: `dns`, also with the race detector. Delete when upstream
has the change.

### 0079 XHTTP: a closed connection is freed at once

The HTTP/2 client keeps a pointer to a closed connection in its ping timer (45 s) and its idle timer (300 s), and
through it the whole TLS state, about 60 KB each as measured by veles. The transport hands it a thin wrapper now that
lets go of the connection when it is closed.

`TestPacketUpCloseDuringWrite` covers a `Close` while another goroutine writes, which panics in some forks. The writer
of 0038 never did.

Origin: Rerowros/veles 753da24 (P63, the test after P53). Tests: `transport/xhttp`, also with the race detector. Delete
when upstream has the change.

### 0080 Failed connections: the proxy a load-balance group used

The list of failed connections (0053) asked the groups after the failure what they use. A `load-balance` group picks
anew for every connection, so the list named another proxy than the one that failed. The error of the dial carries the
proxy now, through nested groups as well, and a connection that fails in a deferred handshake carries its chain. The
text of the error does not change.

Origin: getmikan/Citrus bff12aca (Nemu-x), fitted to 0053. Test: `tunnel`, also with the race detector. Delete together
with 0053.

### 0081 mux.cool: no new streams on a dead or stuck connection

For nodes with `mux-cool` (0037). After a network change the old TCP connection is dead but not closed, and every new
stream joined it until the kernel gave up. New streams now skip a connection that has not answered for five seconds
after a stream was opened on it, and one whose reading is held up by a paused download; they come back once it answers.
At the limit of `max-carriers` such a connection is still used rather than waiting for a free place.

The read loop no longer waits for its own `End` frames when the uplink is full, nor for a stream that was closed
already, so one stream does not stop the others.

Left out: veles closes a stream that nobody reads for 30 seconds. That would end a paused download.

Origin: Rerowros/veles 753da24 (P45, P55), the client side. Tests: `transport/muxcool`, also with the race detector.
Delete together with 0037.

### 0082 XHTTP: `Close` keeps the end of an upload

In `stream-one` and `stream-up`, `Write` returned when the HTTP client had read the data, not when it had written it.
`Close` resets the stream, so a connection closed right after its last write could lose that data. `Write` returns now
once the client asks for more, which it does after writing. That is no proof that the server has read it.

In `packet-up` (0038) data accepted between the last flush and the end of the writer was never sent. The last flush and
the refusal of later writes are one step now.

Origin: getmikan/Citrus 3459bb4f (Nemu-x), fitted to 0038. Tests: `transport/xhttp`, also with the race detector. Delete
when upstream has the change.

### 0083 The sniffer and the core's own connections

The sniffer looks at connections of clients only. Those the core opens itself go where the config says.

Origin: own code.

### 0084 Shadowsocks: the length of a datagram

The length of a datagram is checked before it is decrypted.

Origin: own code.

### Looked at and left out (2026-12-24)

- QUIC session resumption (veles `quic_resumption.go`): saves certificate bytes on a reconnect, not a
  round trip, and was not measured here.
- The HTTP/2 flow governor of Prizrak-Core (`transport/xhttp/h2flow.go`): 2400 lines that rewrite flow
  control inside the TLS stream; no measurement on a phone to justify them.
- Desync `stable-binding` (Citrus `desync_binding.go`): already in the series (0015-0021). It pools
  only sessions of `Discord.exe`, so on Android every session uses its own ordinary socket. A pooled
  session refuses a second destination by design; relaxing the process match needs that solved first.

## Citrus compatibility suite

Panels that build configs for Citrus (getmikan/Citrus, a mihomo fork) may ship keys vanilla mihomo
does not know. `cfa/native/snapshot/citrus_compat_test.go` runs Citrus' own client-side examples
through `ValidateBytes` offline and reports, per case, whether the engine accepts it, rejects it, or
accepts it while silently ignoring a key Citrus reads. It runs in `:core:goTestNativeSnapshot`; for
the per-case log:

```bash
cd core/src/main/golang
go test -tags foss,with_gvisor,cmfa ./native/snapshot/ -run TestCitrusCompat -v
```

Fixtures are in `cfa/native/snapshot/testdata/citrus/` (GPL-3.0 like ClashFest; every file names its
Citrus commit, source path and lines, and lists what ClashFest changed, such as placeholders replaced
or geo rules dropped because they would download geodata):

- `config-*.yaml`: the client-side sections of Citrus `docs/config.yaml`. Listeners, inbound users,
  limits, metrics, controller, `allow-lan`/`authentication`/`tls` are server or controller material
  and left out. `config-proxies.yaml` and `config-rules.yaml` are split by the test into one case per
  proxy / rule, so one gap cannot hide another.
- `citrus-*.yaml`: Citrus-only options that `docs/config.yaml` shows commented out, uncommented into a
  minimal profile; `citrus-xray-fingerprints.yaml` holds every Xray fingerprint name of Citrus
  `component/tls/utls.go`, `citrus-ech-xray.yaml` the ECH forms of commit c6fabc31.
- `site-*.yaml`: the YAML blocks of `site/src/content/docs/**/*.mdx` (RU and EN pages hold the same
  blocks, deduplicated; the metrics, user-limits and user-stats blocks are server-only and skipped).
- `interop-citrus-clients.yaml`: the client objects of the Citrus-client cases in
  `test/interop/interop_test.go`, with the generated keys replaced by dummies.

`manifest.json` gives each case an outcome and the Citrus-only keys it declares (`citrus-only`, paths
like `dns.serve-expired` or, for split proxies, relative to the proxy). A key counts as read when
validation fails after the value is replaced by a mapping or by a sequence; one the engine skips
passes both (`TestCitrusCompatProbe` checks the probe on a known and an unknown key). The
`client-fingerprint` of every proxy is also looked up, because vanilla falls back to Go's TLS on an
unknown name instead of failing. The test fails on a case without a manifest entry, on an `accept`
case that is rejected or has an ignored key not listed as `harmless`, and on an `unsupported` /
`deferred` case that no longer shows a gap (so the manifest cannot go stale).

### Refreshing from a newer Citrus commit

1. In a Citrus clone, `git diff <recorded>..<new> -- docs/config.yaml site/src/content/docs
   test/interop component/tls/utls.go` (the recorded commit is in `manifest.json` and in each header).
2. Copy changed client-side sections and newly documented client options into the fixtures, keeping
   the header format (commit, path and lines, ClashFest changes); new commented-out options get a
   `citrus-*.yaml` of their own. Never copy listeners, users or controller material.
3. Bump `citrus` in `manifest.json` and, for a release, `CitrusCompat` in `cfa/native/features`
   (the User-Agent token), run the test, and give every new or changed case an outcome. A gap
   is ported as a small patch of its own only within the rules above; otherwise it is `deferred:`
   with the reason and size, or `unsupported:` when the owner decided against it.

### Outcomes at Citrus 648e4eb7 (v1.0.0-beta.4)

The only client option beta.4 adds is `fragment-opts` on VLESS, Trojan and AnyTLS, with the keys and
meaning of core patch 0033 (`site-fragment`); the rest of its changes is server-side. The fixtures
that did not change keep the beta.3 commit b0f91a16 in their headers.

164 cases: 159 `accept`, 4 `unsupported`, 1 `deferred` (with mihomo v1.19.36 and the series up to 0057).
Every fixture header names the tag commit b0f91a16; the examples there are the same as at the release
candidate 22da58f1 the suite was first synced to (same counts). `config-tun` now carries the TUN
`dns-mode` and Windows forwarding comments of that version (comments only, no new key).
Citrus `test/interop` `TestMihomoClientCitrusServer` against the v1.0.0-beta.3 release binary
(linux-amd64, checked against its `checksums.txt`; 2026-11-11, Docker): 30 of 31 with the series up to
0038, the failing one the negative control documented for 0002; stock mihomo v1.19.34 31 of 31.

| Fixture | Outcome | Notes |
|---|---|---|
| `config-general` | accept | `geox-sha256` (0046); the example's empty pins are no pin |
| `config-tun`, `-sniffer`, `-tunnels`, `-groups` | accept | |
| `config-dns` | accept | `serve-expired*` read (0014) |
| `config-proxies` (49 proxies) | accept | placeholders of the example replaced; `vless-xdrive` is 0003 |
| `config-rules` (9 rules) | accept | |
| `config-rules#PROTOCOL,bittorrent,REJECT` | unsupported | PROTOCOL rule comes with a mihomo release |
| `site-chains`, `site-getting-started` | accept | chain group is 0005 |
| `citrus-reality-mldsa65-verify` | accept | 0006 |
| `interop-citrus-clients` (18) | accept | 0006 mldsa65; XHTTP over h3 (3 modes), XDrive local / template (0003), Citrus client vs sing-box (REALITY vision, Hysteria2) |
| `citrus-xray-fingerprints` (53 names) | accept | 0007; `hellochrome_155` is 0026 |
| `citrus-chrome-pinned` (`chrome155`, `chrome133`) | accept | 0026; `chrome` stays Chrome 133 in ClashFest |
| `citrus-reality-client-version` | accept | `client-version: 26.11.9` (0004) with `chrome155` (0026) |
| `citrus-tls-pin-lists` | accept | 0008 |
| `citrus-ech-xray` (PEM, query-server) | accept | 0009 |
| `citrus-openvpn-identity` | accept | 0010 |
| `citrus-quic-disable-mtu-discovery` | accept | 0011 |
| `citrus-tcp-connect-timeout` | accept | 0012 |
| `citrus-sniffer-skip-threshold` | accept | 0013 |
| `citrus-dns-serve-expired` | accept | 0014 |
| `citrus-desync`, `site-desync` | accept | 0021; checked on Windows and Linux (`split-wait: sent` is unsupported on macOS) |
| `site-fragment` | accept | 0033; Citrus refuses `packets: 1-3` and `fragment-opts` without TLS, ClashFest takes both. ClashFest drops a bad block with a warning, so the probe cannot see the keys being read; the patch's own `parser_fragment_test.go` checks that |
| `citrus-xdrive-template` | accept | 0003; Citrus #168 refuses `template` / `local` in http proxy-providers, ClashFest refuses only `local`, at dial time on Android |
| `citrus-ws-early-data`, `citrus-xhttp-uplink-get` | accept | vanilla reads these keys |
| `citrus-ssh-host-key` | accept | `skip-host-key-check` ignored, harmless: vanilla never checks or warns without `host-key` |
| `citrus-dns-sdns` | unsupported | DNSCrypt `sdns://`, not wanted |
| `citrus-sniffer-bittorrent` | unsupported | feeds only the PROTOCOL rule |
| `citrus-log-format` | unsupported | server-only (stdout log format); ignored |
| `citrus-trusttunnel-timers` | deferred | needs Citrus' trusttunnel client rework (64970360, eb219944), ~110 lines in a transport ~3000 lines apart from vanilla; HTTP/2 ping / handshake timers only; ignored |
| `citrus-snell-v6` | accept | vanilla since mihomo v1.19.34, the same code as Citrus b0f91a16 `transport/snell`; the example's `psk: yourpsk` is replaced, v6 needs 12-255 bytes on both. Vanilla also accepts `mode: unsafe-raw` (no PSK, no encryption), which Citrus refuses; ClashFest accepts it with a load-time warning (0039); not in the Citrus docs, so not a case |
| `citrus-geox-sha256` | accept | core patch 0046 |
| `site-security` (`tls.ca-roots`, `tls.ca-denylist`) | accept | core patch 0047; off unless configured, on by default in Citrus |

Silently ignored by this core: `skip-host-key-check` (harmless), `log-format`,
`log-timestamp-format`, trusttunnel `ping-interval` / `ping-timeout` / `handshake-timeout`.

Not testable by validation, so not in the suite, and not taken by decision: Citrus' X25519MLKEM768 on
by default, its XHTTP defaults (`x-padding-header`, XMUX `reuse-settings`), `chrome` meaning Chrome
155 (0026) and the removed protocols (vmess, SSR, hysteria v1, TUIC v4, stream ciphers, which
ClashFest keeps). Server-only items of beta.3 are not in the suite: `mux-option.max-streams`, grace
access, fallbacks, egress guard, PROXY protocol, `fallback-page`, the XDrive inbound.
