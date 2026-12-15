package com.soildtunnel.app.core

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** One public share config, already reduced to what Xray and the UI need. */
data class FreeConfig(
    /** Human-readable name from the share link (falls back to the host). */
    val name: String,
    /** Protocol family: vless / vmess / trojan / ss / masque / wireguard / hysteria2. */
    val type: String,
    val host: String,
    val port: Int,
    /** The Xray outbound half of the config, as JSON. */
    val outbound: String,
    /** Original share URI, kept for the on-disk cache and the UI list. */
    val uri: String,
)

/**
 * Turns a public share URI (vless://, vmess://, trojan://, ss://, masque://,
 * wireguard://, hysteria2://) into the outbound half of an Xray JSON config
 * and wraps it with the local SOCKS inbound the TUN bridge dials. Anything
 * that cannot be expressed is dropped at parse time, so a malformed
 * aggregator line never costs a connection attempt later.
 */
object XrayConfig {

    /** Fingerprint presets shipped with Xray; anything else fails the build. */
    private val PRESET_FINGERPRINTS = setOf(
        "chrome", "firefox", "safari", "ios", "android", "edge", "360", "qq",
        "random", "randomized", "randomizednoalpn", "unsafe", "hellogolang",
    )

    private val SS_METHODS = setOf(
        "aes-128-gcm", "aes-256-gcm", "chacha20-poly1305", "chacha20-ietf-poly1305",
        "xchacha20-poly1305", "xchacha20-ietf-poly1305", "aead_aes_128_gcm",
        "aead_aes_256_gcm", "aead_chacha20_poly1305", "aead_xchacha20_poly1305",
    )

    private val XHTTP_MODES = setOf("auto", "packet-up", "stream-up", "stream-one")

    /** The protocols a whole pasted config can be carrying for this mode. */
    private val JSON_PROTOCOLS = setOf(
        "vless", "vmess", "trojan", "shadowsocks", "masque", "wireguard", "hysteria",
    )

    /** The tunnel address Cloudflare hands every WARP device. */
    private const val WARP_ADDRESS = "172.16.0.2/32"

    /** WireGuard's own port, for the links that leave it out. */
    private const val WG_PORT = 51820

    fun parse(uri: String): FreeConfig? {
        val u = uri.trim()
        return try {
            when {
                u.startsWith("vless://") -> vless(u)
                u.startsWith("vmess://") -> vmess(u)
                u.startsWith("trojan://") -> trojan(u)
                u.startsWith("ss://") -> shadowsocks(u)
                u.startsWith("masque://") -> masque(u)
                u.startsWith("wireguard://") -> wireguard(u)
                u.startsWith("wg://") -> wireguard(u)
                u.startsWith("hysteria2://") -> hysteria2(u)
                u.startsWith("hy2://") -> hysteria2(u)
                u.startsWith("{") -> json(u)
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    /** The complete config file Xray runs with: local SOCKS in, one outbound out. */
    fun fullConfig(outbound: String, socksPort: Int): String {
        val inbound = JSONObject().apply {
            put("listen", "127.0.0.1")
            put("port", socksPort)
            put("protocol", "socks")
            put("settings", JSONObject().put("auth", "noauth").put("udp", true))
        }
        return JSONObject().apply {
            put("log", JSONObject().put("loglevel", "warning"))
            put("inbounds", JSONArray().put(inbound))
            put("outbounds", JSONArray().put(JSONObject(outbound)))
        }.toString()
    }

    // ---------------------------------------------------------------- vless

    private fun vless(u: String): FreeConfig? {
        val body = u.removePrefix("vless://")
        val main = body.substringBefore('#')
        val name = displayName(body.substringAfter('#', ""))
        // The query can hold its own "@" (serviceName=@Something), so the
        // credential separator has to be sought before the "?" — otherwise
        // the split lands inside the query and the link parses as garbage.
        val head = main.substringBefore('?')
        val p = queryParams(main.substringAfter('?', ""))
        val at = head.lastIndexOf('@')
        if (at <= 0) return null
        val id = head.substring(0, at)
        val hostPort = head.substring(at + 1)
        val host = hostOf(hostPort) ?: return null
        val port = portOf(hostPort) ?: return null
        if (id.isBlank()) return null

        val security = when (val s = p["security"].orEmpty()) {
            "", "none" -> "none"
            "xtls" -> "tls"
            "tls", "reality" -> s
            else -> return null
        }
        val network = networkOf(p["type"]) ?: return null
        if (security == "reality" && !realityUsable(p, network)) return null
        val flow = vlessFlow(p["flow"])
        val encryption = vlessEncryption(p["encryption"])

        // Xray refuses a VLESS hop with no transport security unless the
        // address is local, so those links fail while the file is read —
        // they are dropped here instead of costing an attempt later.
        if (security == "none" && encryption == "none" && !isPrivateHost(host)) return null

        val outbound = JSONObject().apply {
            put("protocol", "vless")
            put(
                "settings",
                JSONObject().put(
                    "vnext",
                    JSONArray().put(
                        JSONObject().apply {
                            put("address", host)
                            put("port", port)
                            put(
                                "users",
                                JSONArray().put(
                                    JSONObject().apply {
                                        put("id", id)
                                        put("encryption", encryption)
                                        flow?.let { put("flow", it) }
                                        put("level", 0)
                                    },
                                ),
                            )
                        },
                    ),
                ),
            )
            put("streamSettings", streamSettings(network, security, p))
        }.toString()
        return FreeConfig(name, "vless", host, port, outbound, u)
    }

    // ---------------------------------------------------------------- vmess

    private fun vmess(u: String): FreeConfig? {
        val raw = u.removePrefix("vmess://").substringBefore('#')
        val json = JSONObject(b64(raw))
        val host = json.optString("add", "").trim()
        val port = json.optString("port", "").trim().toIntOrNull() ?: return null
        val id = json.optString("id", "").trim()
        if (host.isBlank() || id.isBlank() || port !in 1..65535) return null

        val tls = json.optString("tls", "")
        val security = when (tls) {
            "tls", "xtls" -> "tls"
            "reality" -> "reality"
            else -> "none"
        }
        val p = mutableMapOf<String, String>()
        json.optString("sni").takeIf { it.isNotBlank() }?.let { p["sni"] = it }
        if (p["sni"] == null) json.optString("host").takeIf { it.isNotBlank() }?.let { p["sni"] = it }
        json.optString("fp").takeIf { it.isNotBlank() }?.let { p["fp"] = it }
        json.optString("alpn").takeIf { it.isNotBlank() }?.let { p["alpn"] = it }
        json.optString("path").takeIf { it.isNotBlank() }?.let { p["path"] = it }
        json.optString("host").takeIf { it.isNotBlank() }?.let { p["host"] = it }
        json.optString("type").takeIf { it.isNotBlank() }?.let { p["headerType"] = it }
        json.optString("mode").takeIf { it.isNotBlank() }?.let { p["mode"] = it }
        json.optString("pbk").takeIf { it.isNotBlank() }?.let { p["pbk"] = it }
        json.optString("sid").takeIf { it.isNotBlank() }?.let { p["sid"] = it }

        val network = networkOf(json.optString("net", "tcp")) ?: return null
        if (security == "reality" && !realityUsable(p, network)) return null
        val cipher = json.optString("scy").ifBlank { json.optString("security") }
            .ifBlank { "auto" }

        val outbound = JSONObject().apply {
            put("protocol", "vmess")
            put(
                "settings",
                JSONObject().put(
                    "vnext",
                    JSONArray().put(
                        JSONObject().apply {
                            put("address", host)
                            put("port", port)
                            put(
                                "users",
                                JSONArray().put(
                                    JSONObject().apply {
                                        put("id", id)
                                        put("security", cipher)
                                        put("level", 0)
                                    },
                                ),
                            )
                        },
                    ),
                ),
            )
            put("streamSettings", streamSettings(network, security, p))
        }.toString()
        return FreeConfig(
            json.optString("ps").ifBlank { host },
            "vmess",
            host,
            port,
            outbound,
            u,
        )
    }

    // ---------------------------------------------------------------- trojan

    private fun trojan(u: String): FreeConfig? {
        val body = u.removePrefix("trojan://")
        val main = body.substringBefore('#')
        val name = displayName(body.substringAfter('#', ""))
        // Same rule as vless: the query is searched for its own "@" first.
        val head = main.substringBefore('?')
        val p = queryParams(main.substringAfter('?', ""))
        val at = head.lastIndexOf('@')
        if (at <= 0) return null
        val password = decode(head.substring(0, at))
        val hostPort = head.substring(at + 1)
        val host = hostOf(hostPort) ?: return null
        val port = portOf(hostPort) ?: return null
        if (password.isBlank()) return null

        // Trojan is TLS by default; only an explicit "none" opts out.
        val security = when (val s = p["security"].orEmpty()) {
            "" -> "tls"
            "none" -> "none"
            "tls" -> "tls"
            else -> return null
        }
        // Trojan has the same rule as VLESS: without TLS only local hops load.
        if (security == "none" && !isPrivateHost(host)) return null
        val network = networkOf(p["type"]) ?: return null

        val outbound = JSONObject().apply {
            put("protocol", "trojan")
            put(
                "settings",
                JSONObject().put(
                    "servers",
                    JSONArray().put(
                        JSONObject().apply {
                            put("address", host)
                            put("port", port)
                            put("password", password)
                            put("level", 0)
                        },
                    ),
                ),
            )
            put("streamSettings", streamSettings(network, security, p))
        }.toString()
        return FreeConfig(name, "trojan", host, port, outbound, u)
    }

    // ---------------------------------------------------------------- shadowsocks

    private fun shadowsocks(u: String): FreeConfig? {
        var body = u.removePrefix("ss://")
        val name = displayName(body.substringAfter('#', ""))
        body = body.substringBefore('#')
        // SIP002 plugin obfuscation has no Xray equivalent — the connection
        // would fail no matter what, so the entry is not worth keeping.
        if (body.contains("plugin=")) return null

        val method: String
        val password: String
        val hostPort: String
        if ('@' in body) {
            val at = body.lastIndexOf('@')
            val userinfo = body.substring(0, at)
            val rest = body.substring(at + 1)
            hostPort = rest.substringBefore('?')
            // The userinfo is either plain "method:password" or its base64;
            // the plain form is recognisable by its colon, which the base64
            // alphabet never contains.
            val mp = when {
                ':' in userinfo -> userinfo
                else -> runCatching { b64(userinfo) }.getOrNull()?.takeIf { ':' in it } ?: return null
            }
            method = mp.substringBefore(':')
            password = mp.substringAfter(':')
        } else {
            val decoded = runCatching { b64(body) }.getOrNull() ?: return null
            val at = decoded.lastIndexOf('@')
            if (at <= 0) return null
            val mp = decoded.substring(0, at)
            hostPort = decoded.substring(at + 1).substringBefore('?')
            method = mp.substringBefore(':')
            password = mp.substringAfter(':')
        }
        val host = hostOf(hostPort) ?: return null
        val port = portOf(hostPort) ?: return null
        if (method.isBlank() || password.isBlank()) return null
        // Xray only implements the AEAD (and 2022) ciphers; every other one
        // fails while the config is being read, not while connecting.
        if (!ssMethodOk(method)) return null

        val outbound = JSONObject().apply {
            put("protocol", "shadowsocks")
            put(
                "settings",
                JSONObject().put(
                    "servers",
                    JSONArray().put(
                        JSONObject().apply {
                            put("address", host)
                            put("port", port)
                            put("method", method)
                            put("password", password)
                            put("level", 0)
                        },
                    ),
                ),
            )
        }.toString()
        return FreeConfig(name, "ss", host, port, outbound, u)
    }

    // ---------------------------------------------------------------- masque

    /**
     * masque:// as v2rayNG writes it: either a WARP identity — the userinfo
     * is the private key and "publickey" its peer — or a plain MASQUE server
     * authenticating with "user"/"pass" or a "headers" object.
     */
    private fun masque(u: String): FreeConfig? {
        val body = u.removePrefix("masque://")
        val main = body.substringBefore('#')
        val name = displayName(body.substringAfter('#', ""))
        val head = main.substringBefore('?')
        val p = queryParams(main.substringAfter('?', ""))
        val at = head.lastIndexOf('@')
        val secret = if (at >= 0) decode(head.substring(0, at)) else ""
        val hostPort = if (at >= 0) head.substring(at + 1) else head
        val host = hostOf(hostPort) ?: return null
        val port = portOf(hostPort) ?: 443

        val publicKey = (p["publickey"] ?: p["public_key"]).orEmpty()
        // Half a key pair never handshakes, so drop the link now instead of
        // keeping a config that always dies.
        if (secret.isEmpty() != publicKey.isEmpty()) return null

        val user = p["user"].orEmpty()
        val pass = p["pass"].orEmpty()
        if (secret.isNotEmpty() && (user.isNotEmpty() || pass.isNotEmpty())) return null

        val transport = JSONObject()
        if (publicKey.isNotEmpty()) {
            transport.put(
                "warp",
                JSONObject().apply {
                    put("privateKey", secret)
                    put("publicKey", publicKey)
                    put("address", JSONArray(p["address"].addrList(WARP_ADDRESS)))
                },
            )
        } else {
            user.takeIf { it.isNotEmpty() }?.let { transport.put("user", it) }
            pass.takeIf { it.isNotEmpty() }?.let { transport.put("pass", it) }
        }
        p["host"]?.takeIf { it.isNotBlank() && !it.contains('/') && !it.contains('?') }
            ?.let { transport.put("host", it) }
        p["path"]?.takeIf { it.isNotBlank() && masquePathOk(it) }
            ?.let { transport.put("path", it) }
        // "headers" is a JSON object of strings — how a custom server usually
        // authenticates; a link whose value is not one is not worth a try.
        p["headers"]?.takeIf { it.isNotBlank() }?.let { raw ->
            val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
            val headers = JSONObject()
            for (key in json.keys()) {
                val value = json.opt(key) as? String ?: return null
                when (key.lowercase()) {
                    // Xray refuses these two inside "headers"; the host still
                    // has a field of its own above.
                    "host" -> if (value.isNotBlank() && !value.contains('/')) transport.put("host", value)
                    "capsule-protocol" -> Unit
                    "authorization" ->
                        if (user.isNotEmpty() || pass.isNotEmpty()) return null
                        else headers.put(key, value)
                    else -> headers.put(key, value)
                }
            }
            if (headers.length() > 0) transport.put("headers", headers)
        }

        // MASQUE is QUIC and always runs under TLS.
        val tls = JSONObject()
        p["sni"]?.takeIf { it.isNotBlank() }?.let { tls.put("serverName", it) }
        p["alpn"]?.let { alpn ->
            JSONArray(alpn.split(',').map { it.trim() }.filter { it.isNotBlank() })
                .takeIf { it.length() > 0 }?.let { tls.put("alpn", it) }
        }
        val dns = ipsOf(p["dns"])

        val outbound = JSONObject().apply {
            put("protocol", "masque")
            put(
                "settings",
                JSONObject().apply {
                    put("address", host)
                    put("port", port)
                    // Xray only takes literal addresses here, so a name the
                    // link added is left out instead of failing the config.
                    if (dns.isNotEmpty()) put("remoteDNS", JSONArray(dns))
                },
            )
            put(
                "streamSettings",
                JSONObject().apply {
                    put("network", "masque")
                    put("security", "tls")
                    put("masqueSettings", transport)
                    if (tls.length() > 0) put("tlsSettings", tls)
                },
            )
        }.toString()
        return FreeConfig(name, "masque", host, port, outbound, u)
    }

    // ------------------------------------------------------------- wireguard

    /**
     * wireguard:// (and the short wg://) as WARP and Amnezia generators write
     * it: userinfo is the client secret key, the query the peer's public key,
     * endpoint and tunnel addresses.
     */
    private fun wireguard(u: String): FreeConfig? {
        val body = if (u.startsWith("wg://")) u.removePrefix("wg://") else u.removePrefix("wireguard://")
        val main = body.substringBefore('#')
        val name = displayName(body.substringAfter('#', ""))
        val head = main.substringBefore('?')
        val p = queryParams(main.substringAfter('?', ""))
        val at = head.lastIndexOf('@')
        if (at <= 0) return null
        val secret = decode(head.substring(0, at))
        val hostPort = head.substring(at + 1)
        val host = hostOf(hostPort) ?: return null
        val port = portOf(hostPort) ?: WG_PORT
        if (!wgKeyOk(secret)) return null

        val publicKey = (p["publickey"] ?: p["public_key"] ?: p["peerPublicKey"]).orEmpty()
        if (!wgKeyOk(publicKey)) return null

        val psk = (p["presharedkey"] ?: p["pre-shared-key"] ?: p["psk"]).orEmpty()
        if (psk.isNotEmpty() && !wgKeyOk(psk)) return null

        val peer = JSONObject().apply {
            put("publicKey", publicKey)
            put("endpoint", "$host:$port")
            p["keepalive"]?.toIntOrNull()?.takeIf { it in 0..65535 }?.let { put("keepAlive", it) }
            p["allowedips"].addrList().takeIf { it.isNotEmpty() }?.let {
                put("allowedIPs", JSONArray(it))
            }
            psk.takeIf { it.isNotEmpty() }?.let { put("preSharedKey", it) }
        }

        val reserved = p["reserved"]?.takeIf { it.isNotBlank() }?.let { raw ->
            val parts = raw.split(',').map { it.trim() }
            when {
                parts.size == 3 && parts.all { (it.toIntOrNull() ?: -1) in 0..255 } ->
                    JSONArray(parts.map { it.toInt() })
                // Or the three bytes already encoded; either spelling works
                // for Xray as long as it ends up 3 bytes.
                else -> {
                    val bytes = runCatching {
                        Base64.decode(raw.replace('-', '+').replace('_', '/'), Base64.DEFAULT)
                    }.getOrNull() ?: return null
                    if (bytes.size != 3) return null
                    JSONArray(bytes.map { it.toInt() and 0xFF })
                }
            }
        }

        val settings = JSONObject().apply {
            put("isClient", true)
            // The app owns the VPN interface, so the outbound must stay off
            // the kernel tun it would otherwise ask to create.
            put("noKernelTun", true)
            put("secretKey", secret)
            put("address", JSONArray(p["address"].addrList(WARP_ADDRESS)))
            put("peers", JSONArray().put(peer))
            reserved?.let { put("reserved", it) }
            p["mtu"]?.toIntOrNull()?.takeIf { it in 576..9000 }?.let { put("mtu", it) }
            ipsOf(p["dns"]).takeIf { it.isNotEmpty() }?.let { put("remoteDNS", JSONArray(it)) }
        }.toString()

        val outbound = JSONObject().apply {
            put("protocol", "wireguard")
            put("settings", JSONObject(settings))
        }.toString()
        return FreeConfig(name, "wireguard", host, port, outbound, u)
    }

    // ------------------------------------------------------------ hysteria2

    /**
     * hysteria2:// (and the short hy2://) the way panels write it: the
     * password in the userinfo, and the server name, salamander obfuscation
     * and bandwidth limits in the query. Xray runs it as its "hysteria"
     * outbound over QUIC.
     */
    private fun hysteria2(u: String): FreeConfig? {
        val body = if (u.startsWith("hy2://")) u.removePrefix("hy2://") else u.removePrefix("hysteria2://")
        val main = body.substringBefore('#')
        val name = displayName(body.substringAfter('#', ""))
        val head = main.substringBefore('?')
        val p = queryParams(main.substringAfter('?', ""))
        val at = head.lastIndexOf('@')
        if (at <= 0) return null
        val auth = decode(head.substring(0, at))
        if (auth.isBlank()) return null
        val hostPort = head.substring(at + 1).trimEnd('/')
        val host = hostOf(hostPort) ?: return null
        val port = portOf(hostPort) ?: 443

        // Salamander is the only obfuscation Xray implements; a link asking
        // for another one would be read as unobfuscated and never answered.
        val obfs = p["obfs"].orEmpty().lowercase()
        if (obfs.isNotEmpty() && obfs != "salamander") return null
        val password = (p["obfs-password"] ?: p["obfsPassword"] ?: p["obfs_password"]).orEmpty()
        // With no key the packets get wrapped with nothing while the server
        // unwraps with its own, so the link cannot work either way.
        if (obfs == "salamander" && password.isEmpty()) return null

        // An unreadable pin is dropped rather than ignored: for a server on
        // a self-signed certificate that would mean trusting whoever answers.
        val pinRaw = p["pinSHA256"] ?: p["pin"] ?: p["pinnedPeerCertSha256"]
        val pin = if (pinRaw.isNullOrBlank()) null else certPin(pinRaw) ?: return null

        val tls = JSONObject().apply {
            // Hysteria2 checks the certificate against "sni" when the link
            // carries one and against the address otherwise — the name the
            // official client sends either way.
            put("serverName", p["sni"]?.takeIf { it.isNotBlank() } ?: host)
            pin?.let { put("pinnedPeerCertSha256", it) }
        }

        val outbound = JSONObject().apply {
            put("protocol", "hysteria")
            put(
                "settings",
                JSONObject().apply {
                    put("version", 2)
                    put("address", host)
                    put("port", port)
                },
            )
            put(
                "streamSettings",
                JSONObject().apply {
                    put("network", "hysteria")
                    put("security", "tls")
                    put("tlsSettings", tls)
                    put("hysteriaSettings", JSONObject().put("version", 2).put("auth", auth))
                    val mask = JSONObject()
                    if (obfs == "salamander") {
                        mask.put(
                            "udp",
                            JSONArray().put(
                                JSONObject()
                                    .put("type", "salamander")
                                    .put("settings", JSONObject().put("password", password)),
                            ),
                        )
                    }
                    bandwidths(p)?.let { mask.put("quicParams", it) }
                    if (mask.length() > 0) put("finalmask", mask)
                },
            )
        }.toString()
        return FreeConfig(name, "hysteria2", host, port, outbound, u)
    }

    // ------------------------------------------------------------ raw json

    /**
     * A whole Xray config pasted as one line — what the share site publishes.
     * This mode needs an address and a port out of every entry to split and
     * rank them, so the one proxy outbound is pulled out and the rest of the
     * file (inbounds, dns, routing) is dropped.
     */
    private fun json(u: String): FreeConfig? {
        val root = runCatching { JSONObject(u) }.getOrNull() ?: return null
        val all = root.optJSONArray("outbounds") ?: return null
        // The first outbound that speaks a protocol this mode runs; a
        // freedom/dns one sitting in front of it is not a config.
        val ob = (0 until all.length()).asSequence()
            .mapNotNull { all.optJSONObject(it) }
            .firstOrNull { it.optString("protocol") in JSON_PROTOCOLS }
            ?: return null
        val settings = ob.optJSONObject("settings") ?: return null

        // Where the target lives depends on the protocol: flat for masque and
        // hysteria, behind "vnext"/"servers" for the others, "endpoint" for
        // wireguard.
        var host = ""
        var port = 0
        when (ob.optString("protocol")) {
            "masque", "hysteria" -> {
                host = settings.optString("address")
                port = settings.optInt("port", 0)
            }
            "wireguard" -> {
                val endpoint = settings.optJSONArray("peers")?.optJSONObject(0)?.optString("endpoint").orEmpty()
                host = hostOf(endpoint).orEmpty()
                port = portOf(endpoint) ?: 0
            }
            else -> {
                val vnext = settings.optJSONArray("vnext")
                val servers = settings.optJSONArray("servers")
                val first = vnext?.optJSONObject(0) ?: servers?.optJSONObject(0)
                host = first?.optString("address").orEmpty()
                port = first?.optInt("port", 0) ?: 0
            }
        }
        host = host.trim()
        if (host.isEmpty() || host.any { it.isWhitespace() || it == '/' }) return null
        if (port !in 1..65535) return null

        val remarks = root.optString("remarks").takeIf { it.isNotBlank() }
            ?: ob.optString("tag").takeIf { it.isNotBlank() }
        return FreeConfig(displayName(remarks ?: host), typeLabel(ob.optString("protocol")), host, port, ob.toString(), u)
    }

    // ------------------------------------------------------------- internals

    /** Shared transport block: network + TLS/REALITY + per-transport settings. */
    private fun streamSettings(network: String, security: String, p: Map<String, String>): JSONObject {
        val ss = JSONObject().apply {
            put("network", network)
            put("security", security)
        }
        when (security) {
            "tls" -> ss.put(
                "tlsSettings",
                JSONObject().apply {
                    p["sni"]?.takeIf { it.isNotBlank() }?.let { put("serverName", it) }
                    // allowInsecure is gone: setting it aborts the whole
                    // config now, so certificates are verified as-is.
                    fingerprint(p["fp"], reality = false)?.let { put("fingerprint", it) }
                    p["alpn"]?.let { put("alpn", JSONArray(it.split(',').filter { a -> a.isNotBlank() })) }
                },
            )
            "reality" -> ss.put(
                "realitySettings",
                JSONObject().apply {
                    put("serverName", p["sni"].orEmpty())
                    fingerprint(p["fp"], reality = true)?.let { put("fingerprint", it) }
                    put("publicKey", p["pbk"].orEmpty())
                    p["sid"]?.takeIf { it.isNotEmpty() }?.let { put("shortId", it) }
                    val spx = p["spx"]
                    put("spiderX", if (spx != null && spx.startsWith("/")) spx else "/")
                },
            )
        }
        when (network) {
            "ws" -> ss.put(
                "wsSettings",
                JSONObject().apply {
                    p["path"]?.takeIf { it.isNotBlank() }?.let { put("path", if (it.startsWith("/")) it else "/$it") }
                    // The dialer overwrites Host from this field, so a value
                    // parked in "headers" never reaches the server.
                    p["host"]?.takeIf { it.isNotBlank() }?.let { put("host", it) }
                },
            )
            "grpc" -> ss.put(
                "grpcSettings",
                JSONObject().apply {
                    (p["serviceName"] ?: p["path"])?.takeIf { it.isNotBlank() }?.let { put("serviceName", it) }
                    if (p["mode"] == "multi") put("multiMode", true)
                },
            )
            "httpupgrade" -> ss.put(
                "httpupgradeSettings",
                JSONObject().apply {
                    p["path"]?.takeIf { it.isNotBlank() }?.let { put("path", if (it.startsWith("/")) it else "/$it") }
                    p["host"]?.takeIf { it.isNotBlank() }?.let { put("host", it) }
                },
            )
            "kcp" -> ss.put(
                "kcpSettings",
                JSONObject().apply {
                    p["headerType"]?.takeIf { it.isNotBlank() && it != "none" }?.let {
                        put("header", JSONObject().put("type", it))
                    }
                },
            )
            "tcp" -> {
                val headerType = p["headerType"]?.takeIf { it.isNotBlank() && it != "none" } ?: return ss
                if (headerType == "http") {
                    val req = JSONObject().apply {
                        put("version", "1.1")
                        put("method", "GET")
                        val paths = p["path"]?.takeIf { it.isNotBlank() } ?: "/"
                        put("path", JSONArray(paths.split(',').filter { s -> s.isNotBlank() }))
                        p["host"]?.let { put("headers", JSONObject().put("Host", JSONArray(listOf(it)))) }
                    }
                    ss.put(
                        "tcpSettings",
                        JSONObject().put("header", JSONObject().put("type", "http").put("request", req)),
                    )
                } else {
                    ss.put(
                        "tcpSettings",
                        JSONObject().put("header", JSONObject().put("type", headerType)),
                    )
                }
            }
            "xhttp" -> ss.put(
                "xhttpSettings",
                JSONObject().apply {
                    p["path"]?.takeIf { it.isNotBlank() }?.let { put("path", it) }
                    p["host"]?.takeIf { it.isNotBlank() }?.let { put("host", it) }
                    // Anything outside this set is refused while reading the
                    // file, so an odd value simply falls back to the default.
                    p["mode"]?.takeIf { it in XHTTP_MODES }?.let { put("mode", it) }
                },
            )
        }
        return ss
    }

    /**
     * Transports this Xray still implements. "http"/"h2"/"quic" were removed
     * upstream, so a link using one is dropped here instead of killing the
     * config while it is being read.
     */
    private fun networkOf(raw: String?): String? = when (raw.orEmpty().ifBlank { "tcp" }) {
        "tcp" -> "tcp"
        "ws", "websocket" -> "ws"
        "grpc" -> "grpc"
        "httpupgrade" -> "httpupgrade"
        "kcp", "mkcp" -> "kcp"
        "xhttp", "splithttp" -> "xhttp"
        else -> null
    }

    /** Fingerprint names Xray knows; an unknown one is omitted, not passed on. */
    private fun fingerprint(raw: String?, reality: Boolean): String? {
        // Shares append notes to the value ("chrome#Sni-Spoofing …") that are
        // not part of the name Xray expects.
        val fp = raw?.substringBefore('#')?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        if (fp !in PRESET_FINGERPRINTS && !fp.startsWith("hello")) return null
        if (reality && (fp == "unsafe" || fp == "hellogolang")) return null
        return fp
    }

    /** A REALITY entry only loads over tcp, xhttp or grpc, with a usable key. */
    private fun realityUsable(p: Map<String, String>, network: String): Boolean {
        if (network != "tcp" && network != "xhttp" && network != "grpc") return false
        if (p["sni"].isNullOrBlank()) return false
        if (!p["pbk"].orEmpty().matches(Regex("[A-Za-z0-9_-]{43}"))) return false
        val sid = p["sid"].orEmpty()
        if (sid.isNotEmpty() && (sid.length > 16 || sid.length % 2 != 0 || !sid.matches(Regex("[0-9a-fA-F]+")))) {
            return false
        }
        return true
    }

    /** Flows Xray still accepts; anything else would reject the whole config. */
    private fun vlessFlow(raw: String?): String? {
        val flow = raw?.trim().orEmpty()
        if (flow.isEmpty() || flow == "none") return null
        return flow.takeIf { it.startsWith("xtls-rprx-vision") }
    }

    /** Xray only accepts "none" and the post-quantum scheme in this field. */
    private fun vlessEncryption(raw: String?): String {
        val enc = raw?.trim().orEmpty()
        if (enc == "none") return enc
        if (enc.startsWith("mlkem768x25519plus.") && enc.split('.').size >= 4) return enc
        return "none"
    }

    /** Ciphers Xray implements; the rest are refused when the file is read. */
    private fun ssMethodOk(method: String): Boolean {
        val m = method.lowercase()
        return m in SS_METHODS || m.startsWith("2022-blake3-")
    }

    /**
     * A comma list from a link, narrowed to entries that look like an
     * address; [fallback] stands in when nothing survives.
     */
    private fun String?.addrList(fallback: String? = null): List<String> {
        val out = this.orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { isAddrish(it) }
        return out.ifEmpty { listOfNotNull(fallback) }
    }

    /** Addresses a link offers for DNS; Xray only reads literal ones. */
    private fun ipsOf(raw: String?): List<String> = raw.addrList().filter { '/' !in it }

    /** "1.1.1.1", "::1" and the same with a prefix length. */
    private fun isAddrish(value: String): Boolean {
        if (value.isEmpty()) return false
        val addr = value.substringBefore('/')
        val prefix = value.substringAfter('/', "").toIntOrNull()
        if ('/' in value && prefix == null) return false
        if (prefix != null && prefix !in 0..128) return false
        if (addr.contains(':')) return true
        val octets = addr.split('.')
        return octets.size == 4 && octets.all { (it.toIntOrNull() ?: -1) in 0..255 }
    }

    /**
     * The one check Xray makes on a MASQUE path: rooted, and only the URI
     * templates it expands itself may leave braces behind.
     */
    private fun masquePathOk(path: String): Boolean {
        if (!path.startsWith("/")) return false
        val left = path
            .replace("{target}", "")
            .replace("{ipproto}", "")
            .replace("{?target,ipproto}", "")
            .replace("{?ipproto,target}", "")
            .replace("{&target,ipproto}", "")
            .replace("{&ipproto,target}", "")
        return !left.contains('{') && !left.contains('}')
    }

    /** The list shows "hysteria2"; an Xray config calls the same thing "hysteria". */
    private fun typeLabel(protocol: String): String =
        if (protocol == "hysteria") "hysteria2" else protocol

    /**
     * The up/down a hysteria2 link asks for, as the bytes per second Xray's
     * bandwidth field counts. Left out when the link carries no number Xray
     * accepts — the dial then settles for plain BBR.
     */
    private fun bandwidths(p: Map<String, String>): JSONObject? {
        val up = bitRate(p["up"] ?: p["upmbps"]) ?: return null
        val down = bitRate(p["down"] ?: p["downmbps"]) ?: return null
        // Xray refuses anything under 64 KB/s, which would fail the config
        // instead of just the limit.
        if (up < 65_536 || down < 65_536) return null
        return JSONObject().apply {
            put("brutalUp", up.toString())
            put("brutalDown", down.toString())
        }
    }

    /**
     * Megabits per second from a link value, as bytes per second. Panels
     * write a plain number or "50 mbps"; anything carrying another unit is
     * left out rather than read at the wrong size.
     */
    private fun bitRate(raw: String?): Long? {
        val s = raw?.trim()?.lowercase() ?: return null
        val num = s.takeWhile { it.isDigit() || it == '.' }.toFloatOrNull() ?: return null
        if (num <= 0f || num > 100_000f) return null
        val unit = s.dropWhile { it.isDigit() || it == '.' || it == ' ' }
        if (unit.isNotEmpty() && unit != "m" && !unit.startsWith("mb")) return null
        // One megabit per second is 128 KB per second.
        return (num * 131_072.0).toLong()
    }

    /** A certificate pin from a link, as the 64 hex digits Xray reads. */
    private fun certPin(raw: String): String? {
        val v = raw.trim()
        if (v.length == 64 && v.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return v.lowercase()
        }
        val b64 = v.replace(":", "").replace("-", "+").replace('_', '/')
        val padded = if (b64.length % 4 == 0) b64 else b64 + "=".repeat(4 - b64.length % 4)
        val bytes = runCatching { Base64.decode(padded, Base64.DEFAULT) }.getOrNull() ?: return null
        if (bytes.size != 32) return null
        val hex = "0123456789abcdef"
        return bytes.joinToString("") { b ->
            val v8 = b.toInt() and 0xFF
            "${hex[v8 shr 4]}${hex[v8 and 0xF]}"
        }
    }

    /** A Curve25519 secret or public key, in hex or in base64. */
    private fun wgKeyOk(key: String): Boolean {
        val v = key.trim().trimEnd('=')
        if (v.length < 40) return false
        return v.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '/' || it == '-' || it == '_' }
    }

    /**
     * Whether an address is local in the sense Xray's "no transport
     * security" rule uses: literal private ranges and the usual local
     * name suffixes. Everything else (every public list entry) needs TLS.
     */
    private fun isPrivateHost(raw: String): Boolean {
        val h = raw.trim().lowercase().removeSuffix(".")
        if (h.isEmpty()) return false
        if (h.contains(':')) {
            return h == "::" || h == "::1" || h.startsWith("::ffff:") ||
                h.startsWith("fc") || h.startsWith("fd") ||
                h.startsWith("fe8") || h.startsWith("fe9") ||
                h.startsWith("fea") || h.startsWith("feb")
        }
        val octets = h.split('.')
        if (octets.size == 4) {
            val nums = octets.map { it.toIntOrNull() }
            if (nums.all { it != null }) {
                val a = nums[0] ?: return false
                val b = nums[1] ?: return false
                return nums.all { (it ?: -1) in 0..255 } &&
                    (a == 0 || a == 10 || a == 127 ||
                        (a == 172 && b in 16..31) ||
                        (a == 192 && b == 168) ||
                        (a == 169 && b == 254) ||
                        (a == 100 && b in 64..127))
            }
        }
        return h == "localhost" || h.endsWith(".local") || h.endsWith(".lan") ||
            h.endsWith(".internal") || h.endsWith(".home") || h.endsWith(".localdomain")
    }

    private fun hostOf(hostPort: String): String? {
        val raw = when {
            hostPort.startsWith("[") -> hostPort.substringBeforeLast(']').removePrefix("[")
            else -> hostPort.substringBeforeLast(':')
        }
        return raw.trim().takeIf { it.isNotBlank() }
    }

    private fun portOf(hostPort: String): Int? =
        hostPort.substringAfterLast(':').toIntOrNull()?.takeIf { it in 1..65535 }

    private fun queryParams(query: String): Map<String, String> {
        if (query.isBlank()) return emptyMap()
        val out = query.split('&').mapNotNull { kv ->
            if (kv.isEmpty()) return@mapNotNull null
            decode(kv.substringBefore('=')) to decode(kv.substringAfter('=', ""))
        }.toMap().toMutableMap()
        // "peer" is the older spelling of the TLS server name in share links.
        if (out["sni"].isNullOrBlank()) out["peer"]?.takeIf { it.isNotBlank() }?.let { out["sni"] = it }
        return out
    }

    private fun displayName(raw: String): String =
        decode(raw).trim().takeIf { it.isNotEmpty() } ?: "config"

    private fun decode(raw: String): String =
        runCatching { Uri.decode(raw) }.getOrDefault(raw)

    private fun b64(raw: String): String {
        var t = raw.trim().replace("\n", "").replace("\r", "").replace(" ", "")
            .replace('-', '+').replace('_', '/')
        while (t.length % 4 != 0) t += "="
        return String(Base64.decode(t, Base64.DEFAULT), Charsets.UTF_8)
    }
}
