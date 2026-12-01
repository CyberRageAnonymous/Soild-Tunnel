package com.soildtunnel.app.core

import android.content.Context
import android.content.SharedPreferences
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds and caches the ranked config list behind Protocol.CONFIG.
 *
 * Public aggregators are pulled in source order, parsed into Xray outbounds,
 * de-duplicated, and then cut down to entries whose host at least accepts a
 * TCP connection — that prefilter is what makes "the 20 best" mean reachable
 * rather than merely listed. The survivors are interleaved across sources so
 * one giant list cannot fill every slot, and the top [MAX_CONFIGS] are kept.
 *
 * The result is cached on disk with a TTL, so a reconnect inside the window
 * costs no network round-trip; a refresh that fails entirely keeps the
 * previous list instead of dropping the user to nothing.
 */
object ConfigStore {

    private const val TAG = "config-store"

    /** Aggregator lists, best first — source order decides the rank. */
    private val SOURCES = listOf(
        // Iran-focused mixed list: vless/vmess/trojan/ss, updated constantly.
        "https://raw.githubusercontent.com/mrvcoder/V2rayCollector/main/mixed_iran.txt",
        // Base64 subscription of vless + reality entries.
        "https://raw.githubusercontent.com/6b3478/telegram-configs-collector2/main/protocols/vless",
        // Long-running mixed pool (ss/trojan/vmess).
        "https://raw.githubusercontent.com/mahdibland/V2RayAggregator/master/sub/sub_merge.txt",
    )

    const val MAX_CONFIGS = 20
    private const val TTL_MS = 30 * 60_000L
    private const val MAX_SOURCE_CHARS = 768 * 1024
    private const val MERGE_CAP = 400
    private const val PREFILTER_POOL = 80
    private const val MAX_PER_BLOCK = 2
    private const val PREFS_NAME = "config_store"
    private const val KEY_SELECTED = "selected_uri"
    private const val PREFILTER_PARALLEL = 16
    private const val CONNECT_TIMEOUT_MS = 900
    private const val CACHE_FILE = "config_cache.json"

    /** Live list for the settings UI; the session rotates over the same entries. */
    val configs = MutableStateFlow<List<FreeConfig>>(emptyList())

    /** When the current list was fetched (epoch ms), for the UI's freshness line. */
    val updatedAt = MutableStateFlow(0L)

    private val mutex = Mutex()

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** The config the user tapped in the list, if they pinned one. */
    fun selectedUri(context: Context): String? =
        prefs(context).getString(KEY_SELECTED, null)?.takeIf { it.isNotBlank() }

    /** Pins an entry to be tried first on the next connect; null clears it. */
    fun select(context: Context, uri: String?) {
        prefs(context).edit().putString(KEY_SELECTED, uri).apply()
    }

    /** Returns a list no older than [TTL_MS], fetching one when needed. */
    suspend fun ensureFresh(context: Context): List<FreeConfig> = withContext(Dispatchers.IO) {
        val cached = loadCache(context)
        if (cached != null && System.currentTimeMillis() - cached.second < TTL_MS) {
            publish(cached.first, cached.second)
            cached.first
        } else {
            update(context, cached?.first ?: configs.value)
        }
    }

    /** Forces a new fetch (settings button, or when a session burns the list). */
    suspend fun refresh(context: Context): List<FreeConfig> = withContext(Dispatchers.IO) {
        update(context, configs.value)
    }

    private suspend fun update(context: Context, fallback: List<FreeConfig>): List<FreeConfig> =
        mutex.withLock {
            // Sources are pulled in parallel: they are independent raw files
            // and a slow one must not serialize behind a fast one.
            val groups = coroutineScope {
                SOURCES.map { source ->
                    async {
                        val text = fetchText(source) ?: return@async emptyList()
                        parseList(text)
                    }
                }.awaitAll().filter { it.isNotEmpty() }
            }

            val merged = interleave(groups).take(MERGE_CAP)
            if (merged.isEmpty()) {
                if (fallback.isNotEmpty()) {
                    DiagnosticsLog.w(TAG, "No configs parsed — keeping ${fallback.size} cached entries.")
                    publish(fallback, updatedAt.value)
                }
                return@withLock configs.value
            }

            // Bound the probe cost: one pool of 80 at 16-wide is a few seconds
            // worst case, while probing all four thousand would take minutes.
            val pool = merged.take(PREFILTER_POOL)
            val alive = prefilter(pool).ifEmpty { pool }
            val best = diverse(alive).take(MAX_CONFIGS)
            val now = System.currentTimeMillis()
            publish(best, now)
            saveCache(context, best, now)
            DiagnosticsLog.i(TAG, "Config list ready: ${best.size} entries (${alive.size}/${pool.size} reachable).")
            best
        }

    // ------------------------------------------------------------- fetching

    private fun fetchText(url: String): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", "SoildTunnel")
        try {
            if (conn.responseCode != 200) {
                DiagnosticsLog.w(TAG, "Fetch $url -> HTTP ${conn.responseCode}")
                null
            } else {
                conn.inputStream.bufferedReader().use { reader ->
                    val buf = CharArray(8192)
                    val sb = StringBuilder()
                    while (sb.length < MAX_SOURCE_CHARS) {
                        val n = reader.read(buf, 0, minOf(buf.size, MAX_SOURCE_CHARS - sb.length))
                        if (n <= 0) break
                        sb.append(buf, 0, n)
                    }
                    sb.toString()
                }
            }
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        DiagnosticsLog.w(TAG, "Fetch $url failed: ${e.message}")
        null
    }

    // ------------------------------------------------------------- parsing

    private fun parseList(text: String): List<FreeConfig> {
        // Subscriptions come both as plain line lists and as one base64 blob;
        // base64's alphabet has no colon, so "://" marks the plain form.
        val source = if (!text.contains("://")) decodeBase64Blob(text) ?: text else text
        val out = ArrayList<FreeConfig>()
        for (raw in source.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue
            if (line.contains("://")) XrayConfig.parse(line)?.let { out.add(it) }
        }
        return out
    }

    private fun decodeBase64Blob(text: String): String? {
        return try {
            var t = text.replace("\n", "").replace("\r", "").replace(" ", "")
                .replace('-', '+').replace('_', '/')
            // A truncated subscription (the read cap above) ends mid-quantum;
            // trimming back to a whole quantum keeps the decode valid and only
            // corrupts the final line, which parse then drops.
            t = t.substring(0, t.length - (t.length % 4))
            if (t.isEmpty()) {
                null
            } else {
                String(android.util.Base64.decode(t, android.util.Base64.DEFAULT), Charsets.UTF_8)
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * One operator sells a /24 full of entries, so a raw list can hand the
     * whole top 20 to a single host — dead, and the entire batch is dead
     * with it. Entries are kept in rank order but at most [MAX_PER_BLOCK]
     * per block, with the spillover appended behind them so a thin list
     * still fills up.
     */
    private fun diverse(list: List<FreeConfig>): List<FreeConfig> {
        val counts = HashMap<String, Int>(list.size)
        val primary = ArrayList<FreeConfig>(list.size)
        val overflow = ArrayList<FreeConfig>()
        for (cfg in list) {
            val key = blockKey(cfg.host)
            val seen = counts[key] ?: 0
            if (seen >= MAX_PER_BLOCK) {
                overflow.add(cfg)
            } else {
                counts[key] = seen + 1
                primary.add(cfg)
            }
        }
        return primary + overflow
    }

    /** The /24 of an IPv4 literal, otherwise the name itself. */
    private fun blockKey(host: String): String {
        val octets = host.split('.')
        return if (octets.size == 4 && octets.all { it.toIntOrNull() != null }) {
            octets.take(3).joinToString(".")
        } else {
            host
        }
    }

    /**
     * Round-robin across sources so the rank is a fair mix: source one wins
     * the first slot of every wave, but a single 4k-entry list can no longer
     * crowd the others out of the top 20.
     */
    private fun interleave(groups: List<List<FreeConfig>>): List<FreeConfig> {
        val out = ArrayList<FreeConfig>(MERGE_CAP)
        val cursors = IntArray(groups.size)
        while (out.size < MERGE_CAP) {
            var progressed = false
            for (i in groups.indices) {
                if (out.size >= MERGE_CAP) break
                val cursor = cursors[i]
                if (cursor < groups[i].size) {
                    out.add(groups[i][cursor])
                    cursors[i] = cursor + 1
                    progressed = true
                }
            }
            if (!progressed) break
        }
        // Same endpoint sold under several names is still the same endpoint.
        val seen = HashSet<String>(out.size)
        return out.filter { seen.add("${it.type}|${it.host}|${it.port}") }
    }

    // ------------------------------------------------------------- prefilter

    private suspend fun prefilter(list: List<FreeConfig>): List<FreeConfig> = coroutineScope {
        list.chunked(PREFILTER_PARALLEL).flatMap { chunk ->
            chunk.map { cfg -> async { cfg.takeIf { tcpOpen(it.host, it.port) } } }.awaitAll().filterNotNull()
        }
    }

    private fun tcpOpen(host: String, port: Int): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            true
        }
    } catch (_: Exception) {
        false
    }

    // ------------------------------------------------------------- cache

    private fun publish(list: List<FreeConfig>, at: Long) {
        configs.value = list
        updatedAt.value = at
    }

    private fun saveCache(context: Context, list: List<FreeConfig>, at: Long) {
        runCatching {
            val json = JSONObject().apply {
                put("at", at)
                put("uris", JSONArray(list.map { it.uri }))
            }
            File(context.filesDir, CACHE_FILE).writeText(json.toString())
        }
    }

    private fun loadCache(context: Context): Pair<List<FreeConfig>, Long>? {
        return try {
            val file = File(context.filesDir, CACHE_FILE)
            if (!file.exists()) return null
            val json = JSONObject(file.readText())
            val at = json.optLong("at", 0L)
            val uris = json.optJSONArray("uris") ?: return null
            val list = (0 until uris.length()).mapNotNull { XrayConfig.parse(uris.getString(it)) }
            if (at == 0L || list.isEmpty()) null else list to at
        } catch (_: Exception) {
            null
        }
    }
}
