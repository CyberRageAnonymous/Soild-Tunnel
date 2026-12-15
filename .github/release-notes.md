# SoildTunnel v1.1.8

The main protocol gets the anti-DPI switch it was missing: one picker that
decides how hard the client works to keep its ClientHello from being read.
Config mode picks up Hysteria2 along the way.

**SNI spoofing**
- Three levels in the Advanced panel — Off, Medium and Strong — in place of
  the separate fragmentation and ECH switches.
- Medium sends the TLS handshake out in pieces, so a DPI box reading only the
  first packet never gets a whole ClientHello. It works on the Soild protocol
  now too; the fronted dial used to skip it.
- Strong adds a browser-shaped handshake and swaps the real MASQUE name for a
  front name picked fresh on every start from a small set of Cloudflare
  domains. A name typed into the SNI field yourself always wins.
- A spoofed name no longer decides how the edge is checked. The dial tries the
  pinned MASQUE certificate first and falls back to a normal chain with a
  hostname check, because edges disagree about what to return for a name they
  were not asked for. The default MASQUE name is untouched and still pin-only.

**Hysteria2**
- `hysteria2://` links — and the short `hy2://` — are read in Config mode now,
  so a Hysteria2 entry in either list runs through Xray-core next to
  everything else.
- The salamander obfuscation those links carry is applied to the QUIC packets
  it wraps, and an `up`/`down` pair switches on the brutal rate it asks for.
  A `pinSHA256` in the link is honored; without one the certificate is
  verified normally, because Xray dropped the skip-verification switch.
- No public list carries these links yet, so either Config card ends with a
  box for a link of your own: paste it, tap **Use this link**, and connect
  walks that one instead of the list until you unpin it. It reads every other
  share link too, not just Hysteria2.

**Credits**
- The About panel and the README now list every project this app builds on —
  Aether, Xray-core, hev-socks5-tunnel, Cloudflare WARP, Tor, IPtProxy,
  quiche, boringtun, BoringSSL and the rest — with a line inviting their
  creators to DM our Telegram channel.

Everything from 1.1.7 — masque and wireguard share links, whole JSON configs
— is included.

Version: SoildTunnel 1.1.8 (version code 19).
