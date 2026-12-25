# Automatic desync strategy selection

How the core decides which strategy a desync route uses. Code: `core/src/main/golang/native/desync`
(`selector.go`, `probe.go`, `video.go`, `remember.go`), core patch 0064. For the outbound itself see
`docs/core-patches.md`, 0015-0021, 0058, 0067 and 0068. A `fake` to a close server has a known limit, described there.

## What was wrong

Up to 1.5.1 a route was a fallback group whose URL test asked for one page of the service. On a filtered
network it chose strategies that open YouTube but play no video, and open Discord but load nothing.
Measured on 2026-12-24 and 25 on a wired connection of a Russian provider, on Windows, with addresses pinned:

1. **The size of the ClientHello decides.** The probe sent Go's hello, 1500 bytes with a post-quantum key
   share, so two TCP segments. `tlsrec-1s` carries that one and not the 300-byte hello of other apps.
2. **The provider's video cache was never asked.** YouTube plays from the cluster it assigns to the
   network, here a cache inside the provider's (`rr5---sn-....googlevideo.com`). Every strategy of the old
   list fails there, while the page, the pictures and `redirector.googlevideo.com` load. The YouTube app
   sends hellos of 1723 to 1846 bytes to it.
3. **Transfers freeze by address.** Discord answers and stops after 8 to 16 KB on most Cloudflare
   addresses, whatever the strategy; a few carry everything.

The desync library is not the cause: 1.5.1, desync 0.2.1 and 0.3.0, and 0.3.0 without patch 0044, 0050 or
0052 gave the same results for these strategies. This was not measured for `fake` on Android, which
changed in 0.3.0.

| 8 connections each, small hello | YouTube page | `redirector` | Discord page | CDN | gateway |
|---|---|---|---|---|---|
| choice of 1.5.1 (every build above) | 0 | 0 | 0 | 0 | 0 |
| `tlsrec` 1+s with a cut after the name | 8 | 8 | 8 | 8 | 8 |

| Assigned video server | small hello | large hello |
|---|---|---|
| all presets of the library, `tlsrec` with any cut | 0 | 0 |
| `fake`, only with TTL 3 (the hops to the filter) | passes | 0 |
| `disorder` with 6 or 7 cuts | 0 | 0 |
| `disorder` with 8 or more small cuts | passes | passes |

The last recipe, ours as `disorder-sni-pieces`, loses the first byte at the first router; ten small segments
arrive before it is sent again. It depends on no hop count. It does not carry Discord, which
`tlsrec-1s-split-64s` does, so each service has its own choice. A cut 20 bytes into the name is not enough
for the 41-byte names of video servers: the rest stays readable.

Measured with the finished selector on a Moto razr 40 (Android 15), Wi-Fi of the same provider, through the VPN:

- a YouTube video in ranges of 500 KB from the assigned server: 16 of 16, eight of them at once;
- handshakes with four assigned video servers: 40 of 40; uploads of 1 to 60 KB: 71 of 72 to YouTube and its servers;
- Discord: a script of 13.6 MB, the CDN and the gateway's WebSocket. Outside the VPN the script timed out.

**Shorts start late there**, 4 to 6 s after a swipe, and some not within 12 s. The app asks a video server for a
quick start of the clip first, gives up after 4.1 s (its own limit, not one of ours), then asks the usual way and
plays. The two requests, traced per connection on the phone:

| Route of the YouTube app | First request, about 8 KB up | Start |
|---|---|---|
| all through a foreign node | answered with 18-22 KB within 0.3 s, media follows | 2.4-3.8 s |
| all through desync | goes to the provider's own video cache: nothing, a few KB, or data the app does not start from | 6.2 s and more |
| video through desync, the rest through a node | goes to a Google cluster, same strategy, answered at once | 2.9-4.8 s |

The usual request to the same cache with the same strategy runs at full speed. So neither the strategy nor a
timeout is what the app waits for: the provider's cache does not serve the quick start. What it answers inside the
TLS stream was not seen, so this is the explanation that fits, not a proof. IPv6 leads to the same cache and
changes nothing, nor did refused QUIC (0065), reachable ad servers or a blocked `redirector.googlevideo.com`.

With a subscription, `redirector.googlevideo.com` through its node brought 1.6-4.0 s in 5 of 9
starts and over 9 s in the other 4. That is not reliable enough for a default rule. A desync-only profile has no
node to do it with.

## What is checked

A candidate has to pass every probe of the service (`services.go`):

- small answers of every host with both sizes of the hello; the first probe goes first;
- downloads of a known minimum size. Only 2xx counts, and a transfer that pauses for 2 s is a freeze;
- YouTube: the assigned video server. `report_mapping?di=no` names the cluster, `encodeCluster` turns it
  into the host name;
- Discord: a WebSocket to the gateway up to its greeting (`op` 10), and the addresses of `gateway` and `media`;
- custom domains: the first four. One that cannot be connected to while others can does not count.

Probes go through the candidate's own outbound, one address at a time, at most six connections at once. An
address that freezes is avoided. If all addresses of a Discord host freeze, one that carried another Discord
host is used; any of them serves all. YouTube never borrows: Google's front ends answer
`generate_204` for the name of a video server and 404 for its video.

The video probe shows that the assigned server accepts connections, not that video data flows: nothing there
can be downloaded without a signed URL.

## What happens with the result

- Candidates: `AutoCandidates`, then the rest of the catalog the device supports. 30 s at a stretch, then a
  pause of 10 s, continuing where it stopped. A new choice has to pass a second round.
- The choice is kept per network and probe list in `desync-selection.json` (hashed keys, a time per entry),
  with the options of its strategy. It ends when those change or the strategy is gone, not when a new version of
  the library adds others; new ones are tried last. On return to a network or after a restart it applies at once and is then verified; after 24 h
  it is only the first to be tried. Android names the network with `NetworkKey`.
- A route in use is checked every 10 minutes with the screen on, unused ones are not. A failed choice is
  tried again before anything changes. `ErrFakeBusy` says nothing about a strategy and never counts as a failure.
- After a search without a result: 1 minute, doubled up to 30.
- A new config, a stop or another network ends the running generation; its late results are dropped.
- Nothing passes: a desync-only profile keeps its best candidate and reports the route as partial or not
  working. It never switches to plain `DIRECT`. On a subscription the route goes the subscription's way, and
  after losing a strategy there it returns after three passed checks 90 s apart.

Ranking, trial budget, second round, backoff, return and persistence follow SlothClash's `internal/desync`.
Not taken: a DIRECT baseline and calibration of voice, which has to be chosen by hand.
