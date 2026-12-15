<div align="center">

<img src="app/src/main/res/drawable-nodpi/ic_logo.png" width="100" />

# SoildTunnel

### Fast. Private. Uncensored.

A high-performance, censorship-resistant VPN tunnel for Android that defeats
deep packet inspection, ad trackers, and malware — wrapped in a pure-black
liquid-glass interface.

[![Build & Release](https://github.com/CyberRageAnonymous/Soild-Tunnel/actions/workflows/build.yml/badge.svg)](../../actions)
[![License: AGPL-3.0](https://img.shields.io/badge/License-AGPL%20v3-blue.svg)](LICENSE)
[![Platform](https://img.shields.io/badge/Platform-Android-3DDC84.svg)]()
[![Min SDK](https://img.shields.io/badge/API-26%2B-green.svg)]()
[![Version](https://img.shields.io/badge/Version-1.1.8-orange.svg)]()

</div>

---

## What is SoildTunnel?

SoildTunnel is not just another VPN. It is a **censorship circumvention tool**
built specifically for users in heavily restricted networks. It wraps
[Cloudflare WARP](https://www.cloudflare.com/1111/) in a multi-protocol
tunnel engine that adapts to whatever DPI (Deep Packet Inspection) your ISP
throws at it — automatically.

No accounts. No logs. No trackers. One tap and you're free.

---

## Features

### Multi-Protocol Engine

| Protocol | How it works |
|----------|-------------|
| **MASQUE** | Disguises tunnel traffic as normal HTTPS/HTTP2 browsing. Hardest to detect. |
| **Soild** | MASQUE with a choice of HTTP/2 or HTTP/3 transport, plus an optional hunt that walks the gateways until a foreign exit turns up. |
| **WireGuard** | Blazing-fast modern VPN protocol. Best speed when not blocked. |
| **GOOL** | Double-tunnel mode (WARP inside WARP) for maximum anti-DPI. |
| **TUIC** | Modern QUIC (v5) over a server you bring yourself — your own endpoint, no WARP involved. |
| **Tor** | Routes the whole device through the Tor network with official built-in bridges (or your own) and a pinnable exit country. |
| **Config** | Runs share links through Xray-core — two lists of free public configs, a refresh button, one entry you can pin, and a box for a link of your own. Nothing to set up. |
| **Heavy Censorship** | For networks where nothing connects on the first try: a ladder that climbs from Smart Auto through Tor over obfs4, Snowflake and Meek, then starts over instead of giving up. |
| **Smart Auto** | Fingerprints your network's DPI and picks the best protocol automatically, with IPv6-plane racing and a 24h per-network strategy memory. |

### Anti-DPI Obfuscation

Six obfuscation levels (`Noize`) that inject junk packets and fake handshake
signatures so DPI boxes cannot fingerprint your tunnel traffic:

`OFF` → `LIGHT` → `FIREWALL` → `BALANCED` → `GFW` → `AGGRESSIVE`

Plus an **SNI spoofing method** in three levels. `Medium` sends the TLS
handshake out in pieces so DPI never gets to see a whole ClientHello.
`Strong` adds a browser-shaped handshake on top and swaps the real MASQUE
name for a fresh front on every start. **Encrypted Client Hello (ECH)** and
a **custom SNI override** are still there for the rest.

### DNS Filtering

| Feature | Resolver | What it blocks |
|---------|----------|----------------|
| **Ad Blocking** | Cloudflare Family (1.1.1.3) | Ads, trackers, analytics |
| **Malware Protection** | Cloudflare Security (1.1.1.2) | Phishing, malware, exploits |

Works inside the tunnel on all apps. Supports plain DNS, DNS-over-HTTPS (DoH),
and DNS-over-TLS (DoT) with custom endpoints.

### Split Tunneling

Choose which apps go through the VPN and which don't:

- **Include mode** — only selected apps use the tunnel
- **Exclude mode** — everything except selected apps uses the tunnel
- **Per-app blocking** — completely cut internet access for selected apps

### Privacy & Security

| Feature | Description |
|---------|-------------|
| **Kill Switch** | Blocks all traffic if the tunnel drops — nothing leaks direct |
| **Strict Kill Switch** | Stays locked down even after manual disconnect |
| **IPv6 Leak Protection** | Routes IPv6 through tunnel (on by default) |
| **No Logs** | Zero tracking, zero analytics, zero telemetry |

### Protocol Chains

Two hops instead of one, chosen from the Protocol chain box. Off by default,
so an untouched profile behaves exactly as it always has:

| Chain | Path |
|-------|------|
| **Tor over WARP** | The engine comes up first and Tor enters through its local SOCKS5. Tor always enters directly here — a bridge would dial the network itself and skip the tunnel. The TUN then rides Tor. |
| **WARP over Tor** | Tor is the outer hop: the engine reaches its gateway through Tor, so the TUN keeps riding the engine as usual. Only transports that run over TCP qualify, so MASQUE is forced onto HTTP/2. |

Both directions survive a dead hop on their own: if Tor dies while the
engine looks healthy, Tor is bootstrapped again and the tunnel is given a
recovery window before anything else is judged.

### Client Fingerprint

The shape of the first ClientHello (cipher list, key groups, GREASE,
extension order) can be pinned to look like Chrome, Firefox or Safari, or
reshaped at random on every connect. It is applied to the MASQUE/HTTP2,
SOILD and TUIC handshakes. **Off by default** — with it off, not one byte
of the handshake changes.

### Scenes

One tap rewrites the knobs that shape a connection — never the server, the
account or the app lists — so applying one is always reversible by applying
another: **Balanced**, **Stealth**, **Speed**, **Double hop** and
**Tor only**.

### Leak Test Lab

Four checks, run on demand from the drawer, that answer one question: is
anything still reaching the network without the tunnel?

- **Exit IP** — the address a site sees through the tunnel vs. the one it
  would see without it
- **Remote DNS** — the tunnel resolves a name itself
- **Resolver hijack** — a name that does not exist must stay unresolved
- **IPv6** — whether v6 has a physical path around the tunnel right now

Alongside it, the **DPI probe** opens a handful of real TLS handshakes with
different SNI names, outside the tunnel, and reports what this network
lets through (open / reset / no answer) plus whether plain UDP/53 DNS
still works.

### Stealth & Firewall

| Feature | Description |
|---------|-------------|
| **Decoy traffic** | Small pages pulled through an idle tunnel at a jittered rate, capped per session |
| **Cover listener** | A local port that answers every request with a plain static web page instead of staying closed |
| **Firewall per network** | Separate app block lists for Wi-Fi, mobile data and roaming |

Everything in this box is off out of the box.

### Smart Reconnection

The engine monitors the tunnel with a watchdog that probes end-to-end through
the local proxy. A tunnel that silently goes dead is first asked to hop to a
fresh gateway; only a sustained outage restarts the engine, with exponential
backoff. Network changes (WiFi ↔ mobile) trigger instant reconnection. Up to
50 retry cycles before giving up.

### Live Telemetry

The connection card shows real-time:

- Connection status and session timer
- Exit IP address and country flag
- Upload and download speeds
- Active protocol and endpoint
- Live latency badge (color-coded)
- A world map with the route drawn on it, with packet dots moving at the
  measured throughput

### Server Selection

Choose from pre-configured Cloudflare WARP edge nodes or let Smart Auto scan
and pick the fastest gateway. Servers are pinged live with color-coded
latency badges.

### Tor Mode

Pick **Tor** as the protocol and the whole device goes through the Tor
network instead of WARP — no WARP engine involved:

- **Built-in entries, no setup** — obfs4, Snowflake and Meek through
  official Tor bridges that refresh themselves every two days
- **Direct entry** — connects straight to the Tor network where it is reachable
- **Your own bridges** — paste any obfs4 / snowflake / webtunnel / meek lines
- **Exit country picker** — pin where traffic leaves Tor, or leave it on
  Auto. Switching countries while connected rebuilds circuits live
- Same TUN, kill switch, split tunneling and per-app blocking as WARP mode

Tor is slower than WARP by nature (three hops around the world) and the
first connect can take a few minutes. Both IPv4 and IPv6 travel through
the tunnel; IPv6 destinations are reached whenever the exit supports them.
IPv6 can be switched off with the IPv6 Leak Protection toggle.

### Config Mode

No server, no account: pick **Config** and the tunnel is built from free
share links that other people publish. Xray-core runs them on a loopback
SOCKS port and the TUN points at it — the rest of the app behaves exactly as
it does on every other protocol. VLESS, VMess, Trojan and Shadowsocks all
work, and the `masque://` and `wireguard://` links WARP generators hand out
are read too, so a WARP identity or a MASQUE server of your own can sit in
either list alongside them. `hysteria2://` links (and the short `hy2://`)
are read as well — salamander obfuscation and the bandwidth limits they
carry included.

A link you bring yourself has a box of its own at the bottom of either
card: paste it, tap **Use this link**, and connect walks that one instead
of the list until you unpin it.

Two lists sit in the Advanced panel, and opening a card puts that list in
use:

- **Public configs** — community aggregators, kept fresh on a 30-minute
  cache. Refresh List reads past the HTTP cache and starts a little
  further down the list each time, so it never hands you the same entries
  twice in a row.
- **Soild Configs** — one plain file this project publishes at
  [`CyberRageAnonymous/soild-configs`](https://github.com/CyberRageAnonymous/soild-configs).
  Edit it on GitHub and the next refresh shows everyone the change; no app
  release needed.

Nothing gets in unchecked. Every entry is parsed into an outbound,
de-duplicated and dropped unless it accepts a TCP connection — masque,
wireguard and hysteria2 entries skip that step, since they only speak UDP
and a TCP dial at their port would always call them dead — then spread
across sources so one operator cannot fill the whole list. Before a session
starts, an entry has to carry real traffic back through the tunnel — a SOCKS
connect with its reply read in full, then a plain HTTP request that gets an
HTTP answer.

Tap any entry to make it **the only one** the next connect tries, and tap
it again to go back to walking the list. The pick is kept between launches,
so closing the app does not put you back on the whole list. Public entries
die within minutes, so a session that loses its node rotates to the next
one and pulls a fresh batch once the list is burned.

These are free nodes run by strangers, and your traffic exits on their
servers — treat this mode as a last resort, not a private tunnel.

### Heavy Censorship

For the networks where the first attempt never works. Pick **Heavy
Censorship** and the app climbs a four-rung ladder, each rung a full
session with its own retries:

1. **Smart Auto** — your settings, fingerprinted and planned as usual
2. **Tor over obfs4**
3. **Tor over Snowflake**
4. **Tor over Meek**

A rung only ends once its own supervisor has burned through every retry,
so the loop simply moves up. When the last rung is dead it does not give
up: it waits 15 seconds, then 30, a minute and on up to ten, takes a fresh
network fingerprint and starts the ladder again — until something connects
or you disconnect.

Heavy mode runs on its own, so turn the protocol chain off first.

### Appearance

Dark glass by default, with a Light theme, System-follow option and the
separate **Soild Neon** skin (electric blue and red on near-black, grid
backdrop, flat panels with neon casing) in the Theme card in settings.

---

## Architecture

```
┌─────────────────────────────────────────────────┐
│                 SoildTunnel App                  │
│  ┌──────────┐  ┌──────────┐  ┌──────────────┐  │
│  │ Compose  │  │ TUN      │  │ Engine       │  │
│  │ UI       │  │ Service  │  │ Process      │  │
│  │ (Glass)  │  │ (VpnSvc) │  │ (Rust)       │  │
│  └────┬─────┘  └────┬─────┘  └──────┬───────┘  │
│       │              │               │           │
│       │         ┌────┴────┐    ┌─────┴──────┐   │
│       │         │ hev-    │    │ soildtunnel│   │
│       │         │ socks5  │    │ engine     │   │
│       │         │ tunnel  │    │(MASQUE/WG/ │   │
│       │         └─────────┘    │ GOOL/TUIC) │   │
│       │                        └────────────┘   │
│       │                                         │
│  ┌────┴─────────────────────────────────────┐   │
│  │          DataStore (Profile)             │   │
│  │          Keystore (Secrets)              │   │
│  └──────────────────────────────────────────┘   │
└─────────────────────────────────────────────────┘
```

**Components:**

- **Engine** (`native/engine/soildtunnel`) — Rust async runtime handling
  MASQUE/WireGuard/GOOL/TUIC transports, endpoint scanning, identity
  provisioning, and DNS resolution. Compiled with `cargo-ndk` for ARM.
- **hev-socks5-tunnel** — High-performance userspace SOCKS5-to-TUN forwarder
  with per-app UID filtering for split tunneling and app blocking.
- **VPN Service** — Android `VpnService` that builds the TUN interface,
  applies app filters via `addAllowedApplication`/`addDisallowedApplication`,
  and manages the engine lifecycle.
- **Smart Auto** — Network fingerprinter that probes UDP health, SNI DPI
  behavior, and WARP edge reachability before launch. Classifies the network
  into OPEN / SNI_FILTERING / UDP_THROTTLED / HOSTILE and builds an ordered
  strategy ladder.
- **Xray-core** — Runs Config mode. Share links are parsed into Xray
  outbounds and served on a loopback SOCKS port that the TUN points at;
  built in CI from a pinned release and credited in the About panel.

---

## Download

Grab the latest signed APK from the
[**Releases**](../../releases) page — built automatically by GitHub Actions.

| File | Device | Notes |
|------|--------|-------|
| `SoildTunnel-1.1.8-arm64-v8a.apk` | Modern 64-bit phones | **Recommended** |
| `SoildTunnel-1.1.8-armeabi-v7a.apk` | Older 32-bit phones | |
| `SoildTunnel-1.1.8-universal.apk` | Any Android device | Largest file |

**Installation:**
1. Download the APK for your device architecture
2. Open the APK — Android will prompt to allow installation from unknown sources
3. Grant VPN permission on first connect (system-level, nothing leaves your device)

---

## Building from source

### Requirements

- JDK 17
- Android SDK 35
- NDK 26.3.11579264
- Rust stable + `cargo-ndk`
- Gradle 8.9

### Build

```bash
# Clone
git clone https://github.com/CyberRageAnonymous/Soild-Tunnel.git
cd Soild-Tunnel

# Fetch native sources (hev-socks5-tunnel, etc.)
bash scripts/fetch-natives.sh

# Build native cores
bash scripts/build-natives.sh hev
bash scripts/build-natives.sh soildtunnel

# Engine unit tests
cargo test --manifest-path native/engine/soildtunnel/Cargo.toml

# Build release APK
gradle :app:assembleRelease
```

The release build is fully automated via
[`.github/workflows/build.yml`](.github/workflows/build.yml) — push a tag
(`v1.1.8`) and GitHub Actions builds, signs, and publishes the APKs.

---

## Settings Reference

### Transport
| Setting | Default | Description |
|---------|---------|-------------|
| Protocol | Smart Auto | MASQUE, WireGuard, WARP×2, TUIC, Tor, or Auto |
| Tor entry | obfs4 built-in | Direct, built-in obfs4/Snowflake/Meek, or custom bridges |
| Tor exit | Auto | Pinned exit country, or Auto |
| TUIC server | (none) | Your own TUIC v5 server (address, UUID, password, SNI in the Advanced panel) |
| Scan Mode | Balanced | TURBO/BALANCED/THOROUGH/STEALTH/IRONCLAD |
| IP Version | IPv4 | IPv4, IPv6, or Both |
| MASQUE HTTP/2 | Off | Force HTTP/2 for MASQUE (bypasses QUIC blocks) |
| Noize | Off | Anti-DPI obfuscation level |
| SNI spoofing | Off | Off, Medium (split ClientHello), Strong (browser shape + a front name) |

### Config
| Setting | Default | Description |
|---------|---------|-------------|
| Public configs | In use | Community share links, cached for 30 minutes |
| Soild Configs | — | The list this project publishes; opening its card puts it in use |
| Refresh list | — | Re-reads past the HTTP cache and starts further down the list |
| Tap an entry | (none) | Connect only to that config; tap it again to release it |

### DNS
| Setting | Default | Description |
|---------|---------|-------------|
| DNS Mode | Plain | Plain, DoH, or DoT |
| DNS Servers | (engine default) | Custom resolvers inside tunnel |
| Ad Blocking | Off | Filter ads via Cloudflare Family DNS |
| Malware Protection | Off | Block malware via Cloudflare DNS security |

### Routing
| Setting | Default | Description |
|---------|---------|-------------|
| Proxy Mode | Off | Local SOCKS5/HTTP proxy instead of system VPN |
| Split Tunneling | Off | Include/Exclude mode for per-app routing |
| Route Block | (none) | Domains/IPs that must never connect |
| Route Direct | (none) | Domains/IPs that bypass the tunnel |
| Route Sniff | On | SNI-based domain routing for Android |

### Security
| Setting | Default | Description |
|---------|---------|-------------|
| Kill Switch | Off | Block traffic if tunnel drops |
| Strict Kill Switch | Off | Stay locked after manual disconnect |
| IPv6 Leak Protection | On | Route IPv6 through tunnel |
| Auto Reprovision | Off | Re-register identity when refused |

### Protocol Chain
| Setting | Default | Description |
|---------|---------|-------------|
| Chain | Off | Tor over WARP, or WARP over Tor (two hops) |
| ClientHello shape | Off | Chrome / Firefox / Safari / random handshake shape |

### Stealth & Firewall
| Setting | Default | Description |
|---------|---------|-------------|
| Decoy traffic | Off | Bounded background fetches through an idle tunnel |
| Firewall per network | Off | Per-uplink app block lists (Wi-Fi / mobile / roaming) |
| Cover listener port | 0 (off) | Local port that serves a static page to anything that knocks |

### Engine Tuning
| Setting | Default | Description |
|---------|---------|-------------|
| MTU | 1500 | TUN interface Maximum Transmission Unit |
| Keepalive | 0 (engine default) | WireGuard persistent keepalive |
| Fragment Size | (auto) | TLS fragment chunk-size range |
| Fragment Delay | (auto) | Inter-fragment delay range |
| Core Log Level | Warn | Engine verbosity (off/error/warn/info/debug) |

---

## How Smart Auto Works

1. **FINGERPRINT** — Probes the real network before the engine launches:
   - UDP health via DNS queries to 1.1.1.1 / 8.8.8.8
   - SNI DPI detection via a full TLS handshake
   - WARP edge reachability via TCP connect to each IP range
2. **CLASSIFY** — DPI behavior is classified into one of four classes:
   - `OPEN` — no filtering, any protocol works
   - `SNI_FILTERING` — ISP inspects TLS SNI, needs MASQUE with ECH
   - `UDP_THROTTLED` — UDP is throttled, needs HTTP/2 MASQUE
   - `HOSTILE` — heavy DPI, needs maximum obfuscation
3. **PLAN** — Builds an ordered ladder of strategies (most-likely first)
4. **EXECUTE** — Tries each strategy with a time budget; first one that
   passes the self-test wins
5. **REMEMBER** — The winning strategy is pinned per network for 24 hours
   and reused first on reconnects so there is no probing warm-up

Every decision is logged to the in-app diagnostics panel.

---

## Privacy Policy

SoildTunnel collects **zero** data. There are:
- No accounts or registration
- No analytics or telemetry
- No server-side logging
- No third-party SDKs
- No ads

Your connection metadata never leaves your device. The only things the
app fetches by itself are the update check on GitHub, the built-in Tor
bridges, the config lists in Config mode (plain raw files on GitHub), and
— only when you switch them on — Cloudflare DoH/DoT resolvers and an IP
geolocation lookup (ip-api.com) through the tunnel. Everything else is
computed locally.

---

## Credits

SoildTunnel stands on the work of these projects:

**Protocols and services**
- [Aether](https://github.com/CluvexStudio/Aether) — the core engine started from it
- [Xray-core](https://github.com/XTLS/Xray-core) — what Config mode runs public share configs through
- [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) — the tun2socks core
- [Cloudflare WARP](https://www.cloudflare.com/1111/) — MASQUE and WireGuard endpoints
- [Tor](https://www.torproject.org/) — the daemon, shipped through [tor-android](https://github.com/guardianproject/tor-android)
- [IPtProxy](https://github.com/netzarchitekten/IPtProxy) — the obfs4, lyrebird, snowflake and meek transports

**Native core**
- [quiche](https://github.com/cloudflare/quiche) — QUIC and HTTP/3
- [boringtun](https://github.com/cloudflare/boringtun) — WireGuard
- [BoringSSL](https://github.com/google/boringssl) — TLS
- [smoltcp](https://github.com/smoltcp-rs/smoltcp) — the userspace TCP/IP stack
- [octets](https://github.com/cloudflare/octets) — byte buffers

**Rust libraries**
- [tokio](https://github.com/tokio-rs/tokio), [h2](https://github.com/hyperium/h2),
  [reqwest](https://github.com/seanmonstar/reqwest), [ring](https://github.com/briansmith/ring),
  [x25519-dalek](https://github.com/dalek-cryptography/x25519-dalek)

If you created any of these, send us a DM on our
[Telegram channel](https://t.me/cyberrageofficial).

---

## License

This project is licensed under the [GNU Affero General Public License v3.0](LICENSE).
Third-party components remain under their own licenses:
- [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) — MIT
- Cloudflare WARP — [Cloudflare ToS](https://www.cloudflare.com/1111/)
