package com.soildtunnel.app.core

import android.net.Uri
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject

/** One public share config, already reduced to what Xray and the UI need. */
data class FreeConfig(
    /** Human-readable name from the share link (falls back to the host). */
    val name: String,
    /** Protocol family: vless / vmess / trojan / ss. */
    val type: String,
    val host: String,
    val port: Int,
    /** The Xray outbound half of the config, as JSON. */
    val outbound: String,
    /** Original share URI, kept for the on-disk cache and the UI list. */
    val uri: String,
)

/**
 * Turns a public share URI (vless://, vmess://, trojan://, ss://) into the
 * outbound half of an Xray JSON config and wraps it with the local SOCKS
 * inbound the TUN bridge dials. Anything that cannot be expressed is dropped
 * at parse time, so a malformed aggregator line never costs a connection
 * attempt later.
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

    fun parse(uri: String): FreeConfig? {
        val u = uri.trim()
        return try {
            when {
                u.startsWith("vless://") -> vless(u)
                u.startsWith("vmess://") -> vmess(u)
                u.startsWith("trojan://") -> trojan(u)
                u.startsWith("ss://") -> shadowsocks(u)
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
