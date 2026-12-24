# Styx

Standalone Android VPN (Kotlin + Jetpack Compose). UI follows the current
FlClash/prism_ui design language recreated originally — floating glass dock,
continuous squircle corners, tone-level surfaces, iOS type scale, check-badge
selection, snapping sheets, no ripple; no Flutter fork, no FlClash code.
Version 0.2.0,
package `com.styx.app`, arm64-v8a only.

## Methods

- **VLESS** — VLESS-over-WebSocket+TLS to your own Cloudflare Worker, via a
  scanned clean IP (SNI/Host = worker host), optional TLS fragment.
- **Psiphon over VLESS** — Psiphon tunnel core chained through the VLESS worker.
- **WARP WireGuard** — Aether core, scanned endpoint.
- **WARP MASQUE** — Aether core, scanned endpoint IP + SNI pair, H3→H2
  tactic ladder with per-network tactic memory.
- **Psiphon over WARP WG** — Psiphon chained through Aether WireGuard.
- **Psiphon over MASQUE** — Psiphon chained through Aether MASQUE using the
  scanned IP+SNI pair.

Upstream proxies (SOCKS5 / HTTP / VLESS-WS) live in the app and chain after
the tunnel (`dialerProxy` in Xray, `--upstream` for Aether). They are never
put in the worker.

## Architecture

Xray (libv2ray AAR) fronts the TUN for every method; Aether and Psiphon run
as child processes exposing loopback SOCKS5 ports.

```
TUN -> Xray "proxy" outbound
  VLESS:          -> VLESS-WS outbound -> worker (clean IP, SNI=host)
  Psiphon/VLESS:  -> SOCKS 1821 (Psiphon) -> upstream socks5://127.0.0.1:10808
                     -> Xray chain-in -> VLESS outbound -> worker
  WARP WG/MASQUE: -> SOCKS 1819 (Aether) -> WARP
  Psiphon/WG:     -> SOCKS 1821 (Psiphon) -> upstream socks5://127.0.0.1:1819
                     -> Aether (WireGuard) -> WARP
  Psiphon/MASQUE: -> SOCKS 1821 (Psiphon) -> upstream socks5://127.0.0.1:1819
                     -> Aether (MASQUE, scanned IP+SNI) -> WARP
  upstream proxy: VLESS dials it via dialerProxy; Aether dials chain-in
                     (10808) which routing sends to the upstream outbound
Health check: SOCKS inbound 10809, always routed to "proxy".
```

Connection is automated: first run or a failed last config triggers a scan,
applies the best result, and connects; a failed direct attempt rescans once
and retries. MASQUE methods walk an H3→H2 tactic ladder (remembered winner
first per network type). The Dashboard shows live connection steps (scan →
core start → handshake → verify exit IP/colo → connected), plain-word failure
reasons, and a real download speed test through the live config. The
**Slow?** button while connected terminates, rescans (IP+SNI pair on MASQUE),
and reconnects.

Scanners (original implementation, Asha-grade depth):

- **Clean IPs** — modes Quick (random Cloudflare ranges), Custom (count,
  concurrency, timeout, ports, CIDR ranges incl. built-in Cloudflare ranges),
  Test List (paste + file import), PoP discovery (reachable colos). Staged
  probe: repeat TCP (latency/jitter/loss) → TLS with worker SNI →
  `/cdn-cgi/trace` colo confirmation. If ranges are blocked, smart fallback
  resolves Cloudflare-fronted domains to candidate IPs. Live progress,
  cancel, inline results with Clear, working-only filter, sort by speed,
  copy/apply-best/export, colo tags, ping tags on the right (green ≤500 ms,
  amber ≤1000 ms, red >1000 ms). Scan settings/results/last-best persist.
- **WARP endpoints** — QUIC version-negotiation liveness on UDP/443 +
  WireGuard probe (WG servers rarely answer invalid initiations, so QUIC VN
  is the real signal; Aether validates on connect).
- **MASQUE IP + SNI (paired)** — endpoint IP scan over WARP ranges (QUIC/H3
  liveness + TLS/H2 probe), then SNI scan (built-in + custom candidates)
  against the best IP with ALPN h2 and HTTP/2 preface+SETTINGS verification,
  ranked IP+SNI pairs, path-MTU hint from QUIC packet-size probing, apply
  pair to the MASQUE methods; auto-connect and Slow? use/rescan the pair.

## Worker deployment

Fully automated from the app with a Cloudflare API token: verify token, list
accounts, read the workers.dev subdomain, upload a generated slim
VLESS-over-WS worker (single UUID + path baked in, direct outbound only, no
KV, no admin password), enable the subdomain route. The deployed script is
obfuscated per deploy by the app's own generator: random identifier names,
XOR-encoded string table (no readable UUID, WS path or protocol strings),
shuffled helpers and dead branches — every deployment's script looks
different with identical semantics. The token is stored
encrypted with an Android Keystore AES-256-GCM key; upstream passwords too.

Token permissions:

- **Workers Scripts: Edit** (deployment)
- **Account Analytics: Read** (worker usage card)

## Worker usage card

Profiles (per deployed worker) and Dashboard (selected worker): requests
today (UTC day, matching the free-quota reset), errors, CPU p50, progress vs
100,000 requests/day with 80%/95% warning colors, reset countdown, and a
last-7-days bar chart. Data comes from the Cloudflare GraphQL Analytics API
(`workersInvocationsAdaptive`, filtered by script name + account) with the
same stored token. Refreshes on screen open and via the refresh button; last
values are cached. If the token lacks Account Analytics: Read, the card says
so plainly instead of showing an error.

## Cores

Fetched at build time by `scripts/fetch-cores.sh`, pinned + SHA-256 verified,
not committed:

| Core | Source | Pin |
| --- | --- | --- |
| Xray | 2dust/AndroidLibXrayLite `libv2ray.aar` | v26.12.22, sha256 `6dd2e2a0…330e0` |
| Aether | CluvexStudio/Aether android-arm64 | v2.5.0, sha256 `24e5ada7…c5f` |
| Psiphon | `pt/psiphon-tunnel-core` inside the Aether bundle | same archive |

Aether/Psiphon binaries are packaged as `libaether.so` / `libpsiphon.so`
(legacy JNI packaging so they extract executable) and run as processes.

Licenses of the bundled cores apply to distribution (Xray MPL-2.0, Aether
AGPL-3.0, Psiphon GPL-3.0). The UI is original code in FlClash style.

## Build

```bash
bash scripts/fetch-cores.sh
cd android && ./gradlew :app:testDebugUnitTest :app:assembleDebug
```

Or push to GitHub: `.github/workflows/build-android.yml` fetches cores, runs
unit tests, builds the debug APK, and uploads the `styx-debug-apk` artifact.
Note: if the GitHub App lacks workflows-write permission, the workflow file
must be pasted manually in the GitHub UI once.

## What to test on device (v0.2.0)

1. Install the APK (arm64), grant VPN permission.
2. Profiles → Deploy worker with a Cloudflare token (Workers Scripts: Edit +
   Account Analytics: Read); check the usage card fills in.
3. Connect with each method: VLESS, Psiphon over VLESS, WARP WG, WARP MASQUE,
   Psiphon over WARP WG, Psiphon over MASQUE. Watch the connection steps and
   Logs on failure.
4. Run each scanner manually (clean-IP Quick/Custom/Test List/PoP, MASQUE
   IP+SNI pair); check colo/ping tags, Apply best, copy/export, and the
   speed test while connected.
5. While connected, tap **Slow?** — it should terminate, rescan, reconnect.
6. Add an upstream proxy (SOCKS5/HTTP/VLESS link), select it, reconnect.
7. Background the app / lock the phone; disconnect from the notification.

## Known limits (v0.2.0)

- arm64-v8a only. IPv4 TUN only (no IPv6 route yet).
- No live tunnel has been exercised yet — cores are wired and compiled, but
  VLESS/WARP/Psiphon behavior on a real network is a first device test.
- WARP endpoint scan proves QUIC liveness, not a full WireGuard handshake.
- MASQUE SNI verification proves TLS + HTTP/2 SETTINGS acceptance for that
  name; only Aether connecting proves MASQUE CONNECT-UDP is accepted.
- Speed test runs through the live config's SOCKS inbound, so it needs an
  active connection; the result is attached to the applied scan row.
- Upstream VLESS links: WebSocket transport only (REALITY etc. rejected).
