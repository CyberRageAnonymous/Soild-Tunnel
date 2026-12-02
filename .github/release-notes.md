# SoildTunnel v1.1.6

Two modes for the days the usual tunnel will not come up: Config mode,
which rides free share configs through Xray-core, and Heavy Censorship,
which keeps climbing until something gets through.

**Config mode**
- A new protocol that feeds free public share links to Xray-core instead
  of dialing a server of your own. Links are parsed into outbounds,
  de-duplicated and cut down to the ones that actually accept a TCP
  connection, then spread across sources so one operator cannot fill the
  whole list.
- Two lists to pick from: Public configs, pulled from community
  aggregators, and Soild Configs, a plain file this project publishes.
  Edit that file on GitHub and Refresh List hands every user the new
  entries — no app update needed.
- Refresh List used to hand back the same entries. It now reads past the
  HTTP cache and starts a little further down the list each time.
- Tap a config and it becomes the only one the next connect tries. The
  pick is kept between launches, so closing the app does not drop you
  back onto the whole list.
- Nothing reaches the list unchecked: a config has to carry real traffic
  back through the tunnel — a SOCKS connect with its reply read in full,
  then a plain HTTP request that gets an HTTP answer.
- A node that fails the cheap probe no longer gets thrown away while
  Xray is still up; the full self-test has the last word.

**Heavy Censorship**
- For networks where the first attempt never works: a four-rung ladder
  that climbs from your chosen method through Tor over obfs4, Snowflake
  and Meek. When every rung is dead it waits — 15 seconds, then 30, a
  minute and on up to ten — and starts the ladder again instead of
  giving up.

**Fixes**
- The tunnel probe sent its SOCKS connect request one byte short, so
  every config failed its check even when the config itself was fine.

Everything from 1.1.5 — protocol chains, the client fingerprint, the
stealth lab, scenes and the live route map — is included.

Version: SoildTunnel 1.1.6 (version code 17).
