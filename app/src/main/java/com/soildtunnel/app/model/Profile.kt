package com.soildtunnel.app.model


/**
 * Transport protocol, mapped 1:1 to the desktop app's CLI flags — except
 * the modes the app runs itself: AUTO and HEAVY resolve to a concrete
 * strategy, TOR and CONFIG never reach the engine at all.
 */
enum class Protocol { AUTO, HEAVY, MASQUE, SOILD, WIREGUARD, GOOL, TOR, TUIC, CONFIG }

/**
 * How gool runs (only used when [Protocol] is GOOL).
 *  - ON_MASQUE : the WARP identity is registered from inside the MASQUE
 *    tunnel, so Cloudflare sees a foreign IP and the exit is non-Iranian.
 *  - CLASSIC   : classic WARP-in-WARP (wireguard tunneled in wireguard).
 */
enum class GoolMode { ON_MASQUE, CLASSIC }

/** MASQUE transport used by the Soild method (only used when [Protocol] is SOILD). */
enum class SoildMode { H2, QUIC }

/**
 * How Tor enters the network (only used when [Protocol] is TOR). The
 * built-in entries ship with official bridges, so they need no setup;
 * CUSTOM uses the user's own pasted bridges.
 */
enum class TorTransport { DIRECT, OBFS4, SNOWFLAKE, MEEK, CUSTOM }

/** Endpoint scanning strategy. */
enum class ScanMode { TURBO, BALANCED, THOROUGH, STEALTH, IRONCLAD }

/** IP family preference. */
enum class IpVersion { V4, V6, BOTH }

/**
 * Anti-DPI obfuscation profile ("Amnezia"-style). Maps to the engine's
 * `--noize <profile>` option (see soildtunnelnoize.rs / noize.rs in the engine).
 * The engine injects junk packets + fake handshake signatures so WireGuard /
 * MASQUE traffic no longer looks like a fixed fingerprint to DPI boxes.
 */
enum class Noize { OFF, LIGHT, FIREWALL, BALANCED, GFW, AGGRESSIVE }

/**
 * Where the engine gets its endpoint from:
 *  - AUTO         : engine scans the clean (non-Iranian) WARP edge ranges.
 *  - MANUAL_PEER  : user pins one endpoint `ip:port`; the engine skips scanning.
 *  - MANUAL_RANGE : user types their own IP range(s); the engine scans ONLY those.
 *
 * Whatever is chosen here, the exit is still verified end-to-end before the
 * session is accepted.
 */
enum class EndpointMode { AUTO, MANUAL_PEER, MANUAL_RANGE }

/** Per-app tunneling policy (split tunneling). */
enum class SplitMode { OFF, INCLUDE, EXCLUDE }

/** How names are resolved inside the tunnel; DOH/DOT fall back to plain UDP. */
enum class DnsMode { PLAIN, DOH, DOT }

/**
 * How the device enrols into a Cloudflare Zero Trust ("WARP for teams")
 * organization (see zerotrust.rs).
 *  - OFF            : consumer WARP, no organization (default).
 *  - SERVICE_TOKEN  : headless enrolment with an Access service token id+secret.
 *  - EMAIL          : one-time code sent to a work e-mail address.
 *  - TOKEN          : an enrolment JWT the user already obtained in a browser
 * at https://<team>.cloudflareaccess.com/warp.
 */
enum class TeamAuth { OFF, SERVICE_TOKEN, EMAIL, TOKEN }

/** Engine core log verbosity. Mapped to the engine's SOILDTUNNEL_LOG_LEVEL. */
enum class CoreLogLevel(val raw: String) { OFF("off"), ERROR("error"), WARN("warn"), INFO("info"), DEBUG("debug") }

/**
 * Two-layer protocol chain: one tunnel dialled through another.
 * OFF keeps a single tunnel, same as every build before it.
 */
enum class ChainMode { OFF, TOR_OVER_WARP, WARP_OVER_TOR }

/**
 * ClientHello shape offered to a gateway. OFF leaves it as the engine
 * sends it today; the rest only touch GREASE, extension order and curves.
 */
enum class TlsFp { OFF, CHROME, FIREFOX, SAFARI, RANDOM }

/**
 * How hard the client works to keep its ClientHello from being read or
 * reset. OFF forces nothing and leaves the decision to Smart Auto.
 */
enum class SniSpoof { OFF, MEDIUM, STRONG }

/**
 * Names the strong level wears instead of the real MASQUE one. They all sit
 * on Cloudflare, so an edge that answers with a real certificate still has
 * one that chains for the name we asked for.
 */
private val FRONT_SNIS = listOf(
    "www.cloudflare.com",
    "cloudflare.com",
    "dash.cloudflare.com",
    "developers.cloudflare.com",
    "community.cloudflare.com",
    "one.one.one.one",
)

/**
 * User-tunable connection profile. Knows how to turn itself into the engine's
 * CLI arguments and environment variables.
 */
data class ConnectionProfile(
    val protocol: Protocol = Protocol.AUTO,
    /** Gool running mode; only consulted when [protocol] is [Protocol.GOOL]. */
    val goolMode: GoolMode = GoolMode.ON_MASQUE,
    /** Soild transport; only consulted when [protocol] is [Protocol.SOILD]. */
    val soildMode: SoildMode = SoildMode.H2,
    /** Hunt a foreign exit in Soild mode; off connects fast to the best gateway as-is. */
    val soildHunt: Boolean = true,
    val scanMode: ScanMode = ScanMode.BALANCED,
    val ipVersion: IpVersion = IpVersion.V4,
    val quickReconnect: Boolean = true,
    val masqueHttp2: Boolean = false,
    /**
     * Share the tunnel with other devices on the same Wi-Fi / hotspot via the
     * in-app proxy bridge (see [com.soildtunnel.app.core.ShareBridge]).
     * UI-side option only — it never reaches the engine's CLI args.
     */
    val lanShare: Boolean = false,


    /** Anti-DPI obfuscation ("Amnezia"). */
    val noize: Noize = Noize.OFF,
    /** Endpoint selection strategy. */
    val endpointMode: EndpointMode = EndpointMode.AUTO,
    /** `ip:port` used when [endpointMode] is MANUAL_PEER. */
    val manualPeer: String = "",
    /**
     * Comma-separated IP range(s) used when [endpointMode] is MANUAL_RANGE,
     * e.g. "8.6.112.x" or "188.114.96.0/24, 162.159.192.0/24". The engine
     * scans exactly these ranges (see SOILDTUNNEL_SCAN_CIDRS in prober.rs), minus
     * anything the no-Iran filter rejects.
     */
    val manualRange: String = "",
    /** WireGuard persistent keepalive, seconds. 0 = engine default (5). */
    val keepalive: Int = 0,
    /** Fragment the TLS ClientHello on the HTTP/2 transport (anti-DPI). */
    val fragment: Boolean = false,
    /** Enable Encrypted Client Hello (hides the real SNI). */
    val ech: Boolean = false,

    // ---- App-side only (never reach the engine CLI) ----

    /** TUN interface MTU. 1500 = standard Ethernet frame size; throughput-optimal. */
    val mtu: Int = DEFAULT_MTU,
    /**
     * Proxy mode: run the engine + local SOCKS5/HTTP proxy WITHOUT capturing
     * the whole device through a system VPN/TUN. Lets apps that support SOCKS5
     * natively (e.g. Telegram) use the tunnel selectively.
     */
    val proxyMode: Boolean = false,
    /** Split-tunneling policy. */
    val splitMode: SplitMode = SplitMode.OFF,
    /** Package names the split policy applies to. */
    val splitApps: List<String> = emptyList(),


    /**
     * Resolvers used INSIDE the tunnel (engine `--dns`). Blank = engine default
     * (1.1.1.1, 1.0.0.1). Comma separated; a bare IP implies port 53.
     */
    val dnsServers: String = "",
    /** Name resolution strategy for tunnel traffic (see [DnsMode]). */
    val dnsMode: DnsMode = DnsMode.PLAIN,
    /**
     * Custom encrypted endpoint. For DOH a full https:// URL, for DOT a
     * host or host:port. Blank = engine default (Cloudflare).
     */
    val encryptedDnsEndpoint: String = "",

    /**
     * Zero Trust organization ("team") name, e.g. "acme" for
     * acme.cloudflareaccess.com. Blank = consumer WARP.
     */
    val team: String = "",
    /** Which Zero Trust enrolment method to use. */
    val teamAuth: TeamAuth = TeamAuth.OFF,
    /** Access service-token client id (used when [teamAuth] is SERVICE_TOKEN). */
    val accessClientId: String = "",
    /**
     * Access service-token client secret. SECURITY: never emitted as a CLI
     * argument (argv is world-readable via /proc on rooted devices) — it is
     * handed to the engine through its environment instead.
     */
    val accessClientSecret: String = "",
    /** Work e-mail for the one-time-code flow (used when [teamAuth] is EMAIL). */
    val accessEmail: String = "",
    /** Pre-obtained enrolment JWT (used when [teamAuth] is TOKEN). Env-only. */
    val accessToken: String = "",
    /**
     * Route http/https through the organization's Gateway proxy so its
     * filtering and logging apply. Off by default: it adds a hop inside the
     * tunnel AND makes the organization able to log browsing.
     */
    val gateway: Boolean = false,

    /** Destinations that must never reach the network at all (engine `--route-block`). */
    val routeBlock: String = "",
    /** Destinations sent straight out, bypassing the tunnel (engine `--route-direct`). */
    val routeDirect: String = "",

    // ---- Added later (feature parity) ----

    /** Kill switch: if the tunnel drops, keep a blocking blackhole TUN up so nothing leaks direct. */
    val killSwitch: Boolean = false,
    /** Strict kill switch: stay in lockdown even after a MANUAL disconnect until the user lifts it. */
    val strictKillSwitch: Boolean = false,
    /** Route IPv6 through the tunnel as well (prevents IPv6 leaks). On by default. */
    val ipv6LeakProtection: Boolean = true,
    /** Stop and report an error after [reconnectRetryLimit] failed engine restarts. */
    val smartReconnect: Boolean = true,
    /** Max automatic engine restarts when [smartReconnect] is on. */
    val reconnectRetryLimit: Int = 5,
    /** TLS ClientHello fragment chunk-size range, e.g. "16-32" (engine `--fragment-size`). */
    val fragmentSize: String = "",
    /** Inter-fragment delay range in ms, e.g. "2-10" (engine `--fragment-delay`). */
    val fragmentDelay: String = "",
    /** Skip the engine's end-to-end data check after connect (engine env). */
    val noDataCheck: Boolean = false,
    /** Restrict TLS curve groups, e.g. "X25519:P-256" (engine `--tls-groups`). */
    val tlsGroups: String = "",
    /** Override the ClientHello SNI for DPI bypass (engine `SOILDTUNNEL_SNI`). */
    val customSni: String = "",
    /** Endpoint validation window, seconds; 0 = engine default. */
    val validateSecs: Int = 0,
    /** Delay between engine-level reconnects, seconds; 0 = engine default. */
    val reconnectSecs: Int = 0,
    /** Do not fall back to alternate WireGuard profiles (engine `--no-profile-retry`). */
    val noProfileRetry: Boolean = false,
    /** Engine core log verbosity. */
    val coreLogLevel: CoreLogLevel = CoreLogLevel.WARN,
    /** Apps that get NO internet at all while the VPN is on (UID-filtering bridge). */
    val blockedApps: List<String> = emptyList(),
    /** Block ads via Cloudflare Family DNS (1.1.1.3). */
    val dnsAdBlock: Boolean = false,
    /** Block malware via Cloudflare DNS (1.1.1.2). */
    val dnsMalwareBlock: Boolean = false,
    /**
     * Tor entry transport. OBFS4 (the default) connects through official
     * built-in bridges with no setup.
     */
    val torTransport: TorTransport = TorTransport.OBFS4,
    /**
     * User's own bridges, one bridge per row, used only when [torTransport]
     * is CUSTOM. Accepts full "Bridge ..." lines or bare bridge lines.
     */
    val torBridges: String = "",
    /**
     * Pinned Tor exit country (two letters, e.g. "DE"). Blank means Tor
     * picks the fastest exit itself.
     */
    val torExitCountry: String = "",

    // ---- TUIC (only consulted when [protocol] is TUIC) ----

    /**
     * `host:port` of the user's own TUIC v5 server. Unlike every other
     * protocol this one has no scanner and no gateway hunt: the user brings
     * the server, so the address travels as the non-secret `--tuic` argument.
     */
    val tuicServer: String = "",
    /** TUIC account UUID. Env-only (see [toEnv]); argv is world-readable. */
    val tuicUuid: String = "",
    /** TUIC password. Env-only, and kept in the Keystore-sealed secret store. */
    val tuicPassword: String = "",
    /** Certificate name to present to the server. Blank = the host in [tuicServer]. */
    val tuicSni: String = "",
    /** Congestion control: cubic, reno, bbr, bbr2. Blank = the engine picks. */
    val tuicCc: String = "",
    /** Accept the server certificate without checking it (self-signed setups). */
    val tuicInsecure: Boolean = false,


    /**
     * Chain the engine through a proxy that is ALREADY running on this phone
     * (engine `--upstream` / `SOILDTUNNEL_UPSTREAM`). Accepts
     * `socks5://[user:pass@]host:port`, `http://[user:pass@]host:port` or a bare
     * `host:port` (read as SOCKS5). Blank = dial out directly.
     *
     * The endpoint scan, the registration calls and the ECH lookup all travel
     * through it too; a destination matched by [routeDirect] does not, because
     * that rule exists precisely to bypass the tunnel.
     */
    val upstreamProxy: String = "",
    /**
     * Decide the domain rules in [routeBlock] / [routeDirect] from the name in
     * the first bytes (TLS server name, or the HTTP `Host` header) instead of
     * only from the address (`SOILDTUNNEL_ROUTE_SNIFF`).
     *
     * This matters far more on Android than on a desktop: the app is ALWAYS a
     * tun front end, so by the time a flow reaches the engine it has already
     * lost its name and every domain rule would silently do nothing. On by
     * default, exactly like the engine.
     */
    val routeSniff: Boolean = true,
    /** How long to wait for those first bytes, ms. 0 = engine default (400). */
    val routeSniffMs: Int = 0,
    /**
     * Register a fresh device identity when Cloudflare stops accepting the saved
     * one (`SOILDTUNNEL_REPROVISION`). Off means the tunnel still
     * handshakes but carries no traffic, which is impossible to diagnose from
     * the UI, so this stays on by default.
     */
    val autoReprovision: Boolean = false,

    // ---- Added later (stealth / chain) ----

    val chainMode: ChainMode = ChainMode.OFF,
    val tlsFp: TlsFp = TlsFp.OFF,
    /** Fetch real pages through the tunnel while the device is idle. */
    val decoyTraffic: Boolean = false,
    /** Local cover listener port. 0 = off. */
    val coverPort: Int = 0,
    /** Per-network app firewall; off by default. */
    val netPolicy: Boolean = false,
    val netWifiBlock: List<String> = emptyList(),
    val netMobileBlock: List<String> = emptyList(),
    val netRoamingBlock: List<String> = emptyList(),
    /** Name of the scene last applied, blank when none. */
    val scene: String = "",

) {
    /** True when a Zero Trust organization is configured and usable. */
    val hasTeam: Boolean
        get() = teamAuth != TeamAuth.OFF && team.isNotBlank()

    /** True when the user pinned one specific gateway by hand. */
    val hasManualPeer: Boolean
        get() = endpointMode == EndpointMode.MANUAL_PEER && manualPeer.isNotBlank()

    /** What the anti-DPI knobs below add up to, for the picker in Advanced. */
    val sniSpoof: SniSpoof
        get() = when {
            ech -> SniSpoof.STRONG
            fragment -> SniSpoof.MEDIUM
            else -> SniSpoof.OFF
        }

    /** Moves to [level] and leaves every other knob where the user put it. */
    fun withSniSpoof(level: SniSpoof): ConnectionProfile = when (level) {
        SniSpoof.OFF -> copy(fragment = false, ech = false)
        SniSpoof.MEDIUM -> copy(fragment = true, ech = false)
        // Strong also shapes the hello like a browser unless the user picked
        // one themselves: a fragmented hello with a library's fingerprint is
        // an easy shape for a middlebox to single out.
        SniSpoof.STRONG -> copy(
            fragment = true,
            ech = true,
            tlsFp = if (tlsFp == TlsFp.OFF) TlsFp.CHROME else tlsFp,
        )
    }

    /**
     * Command-line arguments passed to the `soildtunnel` engine binary.
     * Part of the engine core contract (native/engine/CORE_CONTRACT.md).
     */
    fun toArgs(): List<String> {
        val args = mutableListOf<String>()

        when (protocol) {
            // AUTO no longer reaches the engine: Smart Auto (core/SmartAuto.kt)
            // fingerprints the network's DPI and resolves AUTO to a concrete,
            // tuned protocol BEFORE launch. Kept only for exhaustiveness.
            Protocol.AUTO -> { /* resolved by SmartAuto before launch */ }
            // HEAVY never reaches the engine either: heavyLoop walks Smart
            // Auto's ladder first, then tor's bridge transports.
            Protocol.HEAVY -> { /* resolved by heavyLoop before launch */ }
            // TOR never reaches the engine either: Tor mode runs the tor
            // daemon plus the TUN bridge, the WARP engine stays off.
            Protocol.TOR -> { /* handled app-side, see TorManager */ }
            // CONFIG neither: public share configs are fed to Xray-core,
            // which runs as its own daemon behind the TUN bridge.
            Protocol.CONFIG -> { /* handled app-side, see XrayManager */ }
            Protocol.MASQUE -> args += "--masque"
            Protocol.SOILD -> {
                if (soildHunt) {
                    args += "--soild"
                    if (soildMode == SoildMode.QUIC) args += "--soild-quic"
                } else {
                    args += "--soild-fast"
                }
            }
            Protocol.WIREGUARD -> args += "--wg"
            Protocol.GOOL -> {
                args += "--gool"
                if (goolMode == GoolMode.CLASSIC) args += "--gool-classic"
            }
            Protocol.TUIC -> {
                args += "--tuic"
                args += sanitizedTuicServer() ?: ""
                sanitizedTuicSni()?.let { args += "--tuic-sni"; args += it }
                sanitizedTuicCc()?.let { args += "--tuic-cc"; args += it }
                if (tuicInsecure) args += "--tuic-insecure"
            }
        }

        // TUIC dials a server the user names; there is nothing to scan, pin
        // or obfuscate, so every endpoint-selection knob below stays silent
        // instead of handing the engine flags it would only ignore.
        if (protocol == Protocol.TUIC) {
            sanitizedDns().takeIf { it.isNotEmpty() }?.let {
                args += "--dns"
                args += it.joinToString(",")
            }
            sanitizedRules(routeBlock).takeIf { it.isNotEmpty() }?.let {
                args += "--route-block"
                args += it.joinToString(",")
            }
            sanitizedRules(routeDirect).takeIf { it.isNotEmpty() }?.let {
                args += "--route-direct"
                args += it.joinToString(",")
            }
            return args
        }

        // A pinned peer makes scan mode irrelevant, so only emit it otherwise.
        if (!hasManualPeer) {
            when (scanMode) {
                ScanMode.TURBO -> args += "--turbo"
                ScanMode.BALANCED -> args += "--balanced"
                ScanMode.THOROUGH -> args += "--thorough"
                ScanMode.STEALTH -> args += "--stealth"
                ScanMode.IRONCLAD -> args += "--ironclad"
            }
        }

        when (ipVersion) {
            IpVersion.V4 -> args += "-4"
            IpVersion.V6 -> args += "-6"
            IpVersion.BOTH -> args += "--dual"
        }

        val pinnedRange = endpointMode == EndpointMode.MANUAL_RANGE && manualRange.trim().isNotEmpty()
        args += if (quickReconnect && !pinnedRange) "--quick-reconnect" else "--no-quick-reconnect"

        // Anti-DPI obfuscation.
        if (noize != Noize.OFF) {
            args += "--noize"
            args += noize.name.lowercase()
        }

        // Manual endpoint pins one gateway and skips scanning entirely.
        if (hasManualPeer) {
            args += "--peer"
            args += manualPeer.trim()
        }

        if (fragment) args += "--fragment"
        if (ech) { args += "--ech"; args += "auto" }
        if (keepalive > 0) { args += "--keepalive"; args += keepalive.toString() }


        // In-tunnel resolvers. Sanitised so a malformed entry can never inject
        // a second CLI token (the engine itself also re-validates each entry).
        // DNS ad blocking / malware protection overrides user DNS when enabled.
        val effectiveDns = buildList {
            if (dnsAdBlock) add("1.1.1.3")
            else if (dnsMalwareBlock) add("1.1.1.2")
            addAll(sanitizedDns())
        }.distinct().take(MAX_DNS_SERVERS)
        effectiveDns.takeIf { it.isNotEmpty() }?.let {
            args += "--dns"
            args += it.joinToString(",")
        }

        // Zero Trust: only the non-secret team name travels via argv. The id,
        // secret, token and e-mail go through the environment (see toEnv).
        if (hasTeam) {
            args += "--team"
            args += team.trim()
            if (gateway) args += "--gateway"
        }

        // Split routing rules. Block is evaluated before direct by the engine.
        sanitizedRules(routeBlock).takeIf { it.isNotEmpty() }?.let {
            args += "--route-block"
            args += it.joinToString(",")
        }
        sanitizedRules(routeDirect).takeIf { it.isNotEmpty() }?.let {
            args += "--route-direct"
            args += it.joinToString(",")
        }

        // ---- engine tuning ----
        if (fragment) {
            sanitizedRange(fragmentSize)?.let { args += "--fragment-size"; args += it }
            sanitizedRange(fragmentDelay)?.let { args += "--fragment-delay"; args += it }
        }
        sanitizedTlsGroups()?.let { args += "--tls-groups"; args += it }
        if (validateSecs > 0) { args += "--validate-secs"; args += validateSecs.coerceIn(1, 3600).toString() }
        if (reconnectSecs > 0) { args += "--reconnect-secs"; args += reconnectSecs.coerceIn(1, 600).toString() }
        if (noProfileRetry) args += "--no-profile-retry"

        return args
    }

    /** Environment variables for the engine process. */
    fun toEnv(): Map<String, String> = buildMap {
        // ---- TUIC credentials ----
        //
        // Same reason as the Zero Trust token below: argv is readable by any
        // local app through /proc/<pid>/cmdline, the environment block is not.
        // Everything non-secret about TUIC already travels as `--tuic*` flags;
        // only the uuid and the password stay here.
        if (protocol == Protocol.TUIC) {
            tuicUuid.trim().takeIf { it.isNotEmpty() }
                ?.let { put("SOILDTUNNEL_TUIC_UUID", it) }
            tuicPassword.trim().takeIf { it.isNotEmpty() }
                ?.let { put("SOILDTUNNEL_TUIC_PASSWORD", it) }
        }

        // An HTTP CONNECT upstream cannot carry UDP, so MASQUE has to ride
        // HTTP/2 over TCP whenever the user chained the engine behind an
        // http:// proxy. Forcing it here turns "connects but nothing loads"
        // into a working session the user never has to debug.
        val httpUpstream = sanitizedUpstream()?.startsWith("http://") == true
        put("SOILDTUNNEL_MASQUE_HTTP2", if (masqueHttp2 || httpUpstream) "1" else "0")

        // Which addresses the engine's scanner may consider.
        //
        // Only what the user pinned in Settings. With nothing pinned the
        // engine uses its own built-in WARP ranges and picks an endpoint
        // itself, which is the natural behaviour of the core.
        val userRange = manualRange.trim()
        if (endpointMode == EndpointMode.MANUAL_RANGE && userRange.isNotBlank()) {
            // prober.rs reads SOILDTUNNEL_MASQUE_CIDRS then SOILDTUNNEL_SCAN_CIDRS;
            // wg_prober.rs reads SOILDTUNNEL_WG_CIDRS then SOILDTUNNEL_SCAN_CIDRS.
            // Both scanners honour this flag: before it existed, only the
            // WireGuard side carried the app patch, so a pinned range was
            // silently ignored on MASQUE and gool.
            put("SOILDTUNNEL_SCAN_CIDRS", userRange)
            put("SOILDTUNNEL_MASQUE_CIDRS", userRange)
            put("SOILDTUNNEL_WG_CIDRS", userRange)
        }

        // ---- Zero Trust credentials ----
        //
        // SECURITY: these are passed as environment variables, NOT as CLI
        // arguments. On Android every local app can read /proc/<pid>/cmdline
        // of a process it can see, but the environment block is only readable
        // by the process owner. The engine reads exactly these names in
        // zerotrust.rs::TeamSettings::from_env.
        if (hasTeam) {
            when (teamAuth) {
                TeamAuth.SERVICE_TOKEN -> {
                    accessClientId.trim().takeIf { it.isNotEmpty() }
                        ?.let { put("SOILDTUNNEL_ACCESS_CLIENT_ID", it) }
                    accessClientSecret.trim().takeIf { it.isNotEmpty() }
                        ?.let { put("SOILDTUNNEL_ACCESS_CLIENT_SECRET", it) }
                }
                TeamAuth.EMAIL ->
                    accessEmail.trim().takeIf { it.isNotEmpty() }
                        ?.let { put("SOILDTUNNEL_ACCESS_EMAIL", it) }
                TeamAuth.TOKEN ->
                    accessToken.trim().takeIf { it.isNotEmpty() }
                        ?.let { put("SOILDTUNNEL_ACCESS_TOKEN", it) }
                TeamAuth.OFF -> Unit
            }
        }

        // ---- engine tuning ----
        if (noDataCheck) {
            put("SOILDTUNNEL_MASQUE_NO_DATA_CHECK", "1")
            put("SOILDTUNNEL_WG_NO_DATA_CHECK", "1")
        }
        // WARP-in-WARP (Gool) runs two tunnels stacked; the inner one used to
        // be fixed at a small MTU no matter what the user set, so a raised
        // TUN MTU only added framing overhead without any bigger segments.
        // Hand the profile's MTU to the engine now (1280..1500); stock users
        // keep the engine's safe defaults untouched.
        if (protocol == Protocol.GOOL && mtu != DEFAULT_MTU) {
            put("SOILDTUNNEL_TUN_MTU", mtu.coerceIn(1280, 1500).toString())
        }
        // Gool stacks two tunnels on hostile networks where >10s stalls are
        // routine; give both hops a longer death threshold than the default.
        if (protocol == Protocol.GOOL) {
            put("SOILDTUNNEL_WG_STALE_SECS", "30")
        }
        if (validateSecs > 0) {
            put("SOILDTUNNEL_MASQUE_VALIDATE_SECS", validateSecs.coerceIn(1, 3600).toString())
        }
        if (reconnectSecs > 0) {
            put("SOILDTUNNEL_MASQUE_RECONNECT_SECS", reconnectSecs.coerceIn(1, 600).toString())
            put("SOILDTUNNEL_WG_RECONNECT_SECS", reconnectSecs.coerceIn(1, 600).toString())
        }
        if (noProfileRetry) put("SOILDTUNNEL_WG_NO_PROFILE_RETRY", "1")
        sanitizedTlsGroups()?.let { put("SOILDTUNNEL_TLS_GROUPS", it) }
        // A name typed by hand always wins; otherwise the strong level picks a
        // fresh front each start so one blocked name can't follow us around.
        if (customSni.isNotBlank()) {
            put("SOILDTUNNEL_SNI", customSni.trim())
        } else if (sniSpoof == SniSpoof.STRONG) {
            put("SOILDTUNNEL_SNI", FRONT_SNIS.random())
        }
        if (tlsFp != TlsFp.OFF) put("SOILDTUNNEL_TLS_FP", tlsFp.name.lowercase())
        if (coreLogLevel != CoreLogLevel.WARN) put("SOILDTUNNEL_LOG_LEVEL", coreLogLevel.raw)

        //
        // Both of these are ON in the engine by default, so the variable is
        // only sent when the user deviates from that: fewer moving parts, and
        // the engine keeps owning its own defaults.
        if (!routeSniff) put("SOILDTUNNEL_ROUTE_SNIFF", "0")
        if (routeSniff && routeSniffMs > 0) {
            put("SOILDTUNNEL_ROUTE_SNIFF_MS", routeSniffMs.coerceIn(50, 5_000).toString())
        }
        if (!autoReprovision) put("SOILDTUNNEL_REPROVISION", "0")

        // SECURITY: an upstream proxy URL can carry a username and password, so
        // it is handed over through the environment and NEVER as the `--upstream`
        // CLI argument: any local app can read /proc/<pid>/cmdline of a process
        // it can see, but not that process's environment block.
        sanitizedUpstream()?.let { put("SOILDTUNNEL_UPSTREAM", it) }

        // Encrypted DNS (DoH / DoT). Plain UDP stays as the automatic fallback
        // inside the engine, so a blocked endpoint never breaks resolution.
        // DNS ad blocking / malware protection overrides the DoH endpoint when
        // enabled and no custom endpoint is set.
        when (dnsMode) {
            DnsMode.PLAIN -> {}
            DnsMode.DOH -> {
                put("SOILDTUNNEL_DNS_MODE", "doh")
                val customUrl = sanitizedDohUrl()
                if (customUrl != null) {
                    put("SOILDTUNNEL_DOH_URL", customUrl)
                } else if (dnsAdBlock) {
                    put("SOILDTUNNEL_DOH_URL", "https://family.cloudflare-dns.com/dns-query")
                } else if (dnsMalwareBlock) {
                    put("SOILDTUNNEL_DOH_URL", "https://security.cloudflare-dns.com/dns-query")
                }
            }
            DnsMode.DOT -> {
                put("SOILDTUNNEL_DNS_MODE", "dot")
                val customHost = sanitizedDotHost()
                if (customHost != null) {
                    put("SOILDTUNNEL_DOT_HOST", customHost)
                } else if (dnsAdBlock) {
                    put("SOILDTUNNEL_DOT_HOST", "family.cloudflare-dns.com")
                } else if (dnsMalwareBlock) {
                    put("SOILDTUNNEL_DOT_HOST", "security.cloudflare-dns.com")
                }
            }
        }
    }

    /** https:// only, no whitespace, sane length; blank input = engine default. */
    fun sanitizedDohUrl(): String? {
        val v = encryptedDnsEndpoint.trim()
        if (v.isEmpty()) return null
        return if (v.startsWith("https://") && v.length <= 200 && !v.contains(' ')) v else null
    }

    /** host[:port] or ip[:port]; anything with a scheme or whitespace is dropped. */
    fun sanitizedDotHost(): String? {
        val v = encryptedDnsEndpoint.trim().removePrefix("tls://").trim()
        if (v.isEmpty() || v.length > 200 || v.contains(' ') || v.contains('/')) return null
        return v
    }

    /**
     * Validated resolver list for `--dns`. Accepts `1.1.1.1` or `1.1.1.1:53`
     * and drops anything else, so a stray space or shell metacharacter in the
     * settings field can never become a separate engine argument.
     */
    fun sanitizedDns(): List<String> = dnsServers
        .split(',', ' ', ';', '\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() && DNS_ENTRY.matches(it) }
        .distinct()
        .take(MAX_DNS_SERVERS)

    /**
     * Validated routing-rule list. Mirrors the grammar documented by the
     * engine (`example.com`, `full:`, `keyword:`, `regexp:`, CIDR, `port:`,
     * `private`) and rejects entries containing a comma, whitespace or a shell
     * metacharacter, which would otherwise split into extra arguments.
     */
    fun sanitizedRules(raw: String): List<String> = raw
        .split(',', '\n')
        .map { it.trim() }
        .filter { it.isNotEmpty() && RULE_ENTRY.matches(it) }
        .distinct()
        .take(MAX_ROUTE_RULES)

    /**
     * Validated upstream proxy URL for `SOILDTUNNEL_UPSTREAM`. Accepts an explicit
     * `socks5://` or `http://` scheme, optional `user:pass@` credentials, and a
     * host or bracketed IPv6 address with a port; a bare `host:port` is read as
     * SOCKS5 by the engine. Anything else is dropped rather than passed on, so a
     * typo can never turn into a second engine token or a silent direct dial.
     */
    fun sanitizedUpstream(): String? = upstreamProxy.trim()
        .takeIf { it.length in 1..200 && UPSTREAM_ENTRY.matches(it) }

    /**
     * How long to wait for the engine to open the local SOCKS5 port before
     * giving up. This MUST comfortably exceed the engine's own endpoint-scan
     * budget for the chosen mode; otherwise we abort while the engine is still
     * legitimately scanning. A pinned peer connects almost immediately.
     */
    fun connectTimeoutMs(): Long {
        // Tor has to build circuits first, which takes a while on a first
        // connect, not seconds like WARP.
        if (protocol == Protocol.TOR) return 300_000L
        // Config mode walks a list of short-lived public configs; each try
        // is a spawn plus a quick probe, so the budget stays small.
        if (protocol == Protocol.CONFIG) return 60_000L
        // TUIC dials one named server directly — no scan, no hunt — so the
        // budget is just the handshake plus a couple of retries.
        if (protocol == Protocol.TUIC) return 30_000L
        if (hasManualPeer) return 45_000L
        return when (scanMode) {
            ScanMode.TURBO -> 60_000L
            ScanMode.BALANCED -> 150_000L
            ScanMode.STEALTH -> 240_000L
            ScanMode.THOROUGH -> 300_000L
            ScanMode.IRONCLAD -> 360_000L
        }
    }

    /** Accepts `500` or `16-32` style ranges; anything else is dropped. */
    private fun sanitizedRange(raw: String): String? =
        raw.trim().takeIf { it.matches(Regex("^\\d{1,5}(-\\d{1,5})?$")) }

    private fun sanitizedTlsGroups(): String? =
        tlsGroups.trim().takeIf { it.matches(Regex("^[A-Za-z0-9:_-]{1,64}$")) }

    /**
     * Validated `host:port` for `--tuic`. Rejects anything carrying a scheme,
     * whitespace or a slash so a pasted URL can never split into a second
     * engine token; the host itself is checked loosely because it may be a
     * name, an IPv4 address or a bracketed IPv6 literal.
     */
    fun sanitizedTuicServer(): String? {
        val v = tuicServer.trim()
        if (v.length !in 3..260 || !TUIC_SERVER.matches(v)) return null
        val port = v.substringAfterLast(':').toIntOrNull() ?: return null
        return if (port in 1..65535) v else null
    }

    /** host[:port]-ish SNI; no scheme, no path, no whitespace. */
    fun sanitizedTuicSni(): String? = tuicSni.trim()
        .takeIf { it.isNotEmpty() && it.length <= 253 && !it.contains(' ') && !it.contains('/') }

    /** One of the congestion-control names the engine knows about. */
    fun sanitizedTuicCc(): String? = tuicCc.trim().lowercase()
        .takeIf { it in TUIC_CC_NAMES }

    /** True when TUIC is chosen but its server address is missing or malformed. */
    fun tuicConfigMissing(): Boolean =
        protocol == Protocol.TUIC && (sanitizedTuicServer() == null ||
            tuicUuid.isBlank() || tuicPassword.isBlank())

    companion object {
        /**
         * Default TUN MTU = 1500 (standard Ethernet frame size). Larger TUN
         * frames mean fewer read/write round-trips per byte for the tunnel
         * readers, which measurably raises throughput; the underlay TCP
         * connection segments payloads itself, so no path-MTU risk like the
         * old 8500 experiment had.
         */
        const val DEFAULT_MTU = 1500
        /** Presets offered in the UI. */
        val MTU_PRESETS = listOf(1280, 1380, 1420, 1500, 8500)
        /** Keepalive presets offered in the UI (0 = engine default). */
        val KEEPALIVE_PRESETS = listOf(0, 10, 25, 45)

        /** Hard caps so a pasted blob can't build a gigantic argv. */
        const val MAX_DNS_SERVERS = 8
        const val MAX_ROUTE_RULES = 256

        /** `1.1.1.1` or `1.1.1.1:53` (IPv4, or bracketed IPv6 with a port). */
        private val DNS_ENTRY =
            Regex("^(?:\\d{1,3}(?:\\.\\d{1,3}){3}|\\[[0-9A-Fa-f:]+])(?::\\d{1,5})?$")

        /** `socks5://user:pass@host:port`, `http://host:port` or a bare `host:port`. */
        private val UPSTREAM_ENTRY = Regex(
            "^(?:(?:socks5|http)://)?" +
                "(?:[^\\s:@/]{1,64}(?::[^\\s:@/]{0,64})?@)?" +
                "(?:\\[[0-9A-Fa-f:]{2,45}]|[A-Za-z0-9._-]{1,253}):\\d{1,5}$"
        )

        /** One routing-rule token: no comma, no whitespace, no shell metacharacters. */
        private val RULE_ENTRY = Regex("^[A-Za-z0-9_.:/*\\-\\[\\]^\$+?()|{}\\\\]{1,200}$")

        /**
         * A `host:port` TUIC endpoint. The host may be a name, a bare IPv4
         * address or a bracketed IPv6 literal; anything else (a scheme, a
         * path, whitespace) is rejected by the surrounding checks.
         */
        private val TUIC_SERVER = Regex("^(?:\\[[0-9A-Fa-f:.]{2,45}]|[^\\s:/\\[\\]]{1,253}):\\d{1,5}$")

        /** Congestion-control names the quiche backend accepts. */
        private val TUIC_CC_NAMES = setOf("cubic", "reno", "bbr", "bbr2")
    }
}
