# SoildTunnel v1.1.7

Config mode picks up the two protocols the last release left out, so a
WARP entry can sit in either list next to everything else.

**Config mode**
- `masque://` links are read now — both shapes they ship in: a WARP
  identity, with the private key in the userinfo and its peer in
  `publickey`, or a MASQUE server of your own that asks for a user/pass
  or a set of headers.
- `wireguard://` links, and the short `wg://`, as the WARP generators
  write them: the client secret key, the peer's key, its endpoint, the
  reserved bytes and the tunnel addresses it hands out.
- A whole Xray config pasted into a list is read as well. It arrives
  pretty-printed across many lines, so the list now reads it through to
  its closing brace and keeps only the proxy outbound inside — inbounds,
  dns and routing that came with it are dropped.
- MASQUE and wireguard entries no longer fail the reachability check
  before a session. Both talk UDP only, so a TCP dial at their port
  could only ever call them dead.

Everything from 1.1.6 — Config mode, Heavy Censorship and the probe fix
— is included.

Version: SoildTunnel 1.1.7 (version code 18).
