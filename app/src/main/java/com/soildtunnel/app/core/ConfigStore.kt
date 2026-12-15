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
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Builds and caches the ranked config list behind Protocol.CONFIG.
 *
 * Two lists back the mode and the user picks one in settings: [ListId.PUBLIC]
 * pulls the public aggregators in source order, [ListId.SOILD] pulls a single
 * file this app publishes. Either way the entries are parsed into Xray
 * outbounds, de-duplicated, and cut down to hosts that at least accept a TCP
 * connection — that prefilter is what makes "the 20 best" mean reachable
 * rather than merely listed. The survivors are interleaved across sources so
 * one giant list cannot fill every slot, and the top [MAX_CONFIGS] are kept.
 *
 * Each list is cached on disk with its own TTL, so a reconnect inside the
 * window costs no network round-trip; a refresh that fails entirely keeps
 * the previous list instead of dropping the user to nothing.
 */
object ConfigStore {

    private const val TAG = "config-store"

    /** The lists a user can choose between in the settings panel. */
    enum class ListId { PUBLIC, SOILD }

    /**
     * The public list: a daily-tested set of healthy entries. Nothing else is
     * read while it answers, so a ranking change there shows up on refresh.
     */
    private val SOURCES = listOf(
        "https://raw.githubusercontent.com/patterniha/Free-Configs/main/configs.txt",
    )

    /**
     * Only read when [SOURCES] answers with nothing — a source that is down
     * for a day must not leave the mode with an empty list.
     */
    private val FALLBACK_SOURCES = listOf(
        "https://raw.githubusercontent.com/mrvcoder/V2rayCollector/main/mixed_iran.txt",
        "https://raw.githubusercontent.com/mahdibland/V2RayAggregator/master/sub/sub_merge.txt",
    )

    /**
     * The list published by this project: one plain-text file, one share link
     * per line. Edited on GitHub, so publishing needs no app release.
     */
    private val SOILD_SOURCES = listOf(
        "https://raw.githubusercontent.com/CyberRageAnonymous/soild-configs/main/configs.txt",
    )

    const val MAX_CONFIGS = 20
    private const val TTL_MS = 30 * 60_000L
    private const val MAX_SOURCE_CHARS = 768 * 1024
    private const val MERGE_CAP = 400
    private const val PREFILTER_POOL = 80
    private const val MAX_PER_BLOCK = 2
    private const val PREFS_NAME = "config_store"
    private const val KEY_SELECTED = "selected_uri"
    private const val KEY_LIST = "list_id"
    private const val PREFILTER_PARALLEL = 16
    private const val CONNECT_TIMEOUT_MS = 900
    private const val CACHE_FILE = "config_cache.json"
    private const val CACHE_SOILD_FILE = "config_cache_soild.json"

    /** Live list for the settings UI; the session rotates over the same entries. */
    val configs = MutableStateFlow<List<FreeConfig>>(emptyList())

    /** When the current list was fetched (epoch ms), for the UI's freshness line. */
    val updatedAt = MutableStateFlow(0L)

    /** Which of the two lists is in use; persisted so it survives a restart. */
    val listId = MutableStateFlow(ListId.PUBLIC)

    private var listLoaded = false

    /** Read window into the ranked list; steps forward on every refresh. */
    private var window = 0

    private val mutex = Mutex()

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /** Reads the stored choice once, then hands the live value to the UI. */
    fun listFlow(context: Context): StateFlow<ListId> {
        loadListId(context)
        return listId
    }

    private fun loadListId(context: Context) {
        if (listLoaded) return
        listLoaded = true
        // A pin decides which list opens. It's what the next connect uses, so
        // show the list it came from instead of whatever card was left open.
        val stored = pinList(context)?.name ?: prefs(context).getString(KEY_LIST, null)
        val id = runCatching { ListId.valueOf(stored ?: "") }.getOrNull() ?: ListId.PUBLIC
        listId.value = id
    }

    /**
     * Switches the mode over to [id] and loads that list's own cache, so the
     * settings panel shows the chosen list right away instead of the one it
     * replaced.
     */
    suspend fun selectList(context: Context, id: ListId): List<FreeConfig> =
        withContext(Dispatchers.IO) {
            loadListId(context)
            prefs(context).edit().putString(KEY_LIST, id.name).apply()
            listId.value = id
            window = 0
            val cached = loadCache(context, id)
            val list = cached?.first ?: emptyList()
            publish(list, cached?.second ?: 0L)
            list
        }

    /**
     * The config the user tapped in the list, if they pinned one. Read it
     * whichever list is active — the pin belongs to the user, not to the card
     * they made it in, so opening the other card must not hide it and drop
     * the next connect back onto the whole list. The prefix only says which
     * list to open with it.
     */
    fun selectedUri(context: Context): String? {
        loadListId(context)
        val raw = prefs(context).getString(KEY_SELECTED, null) ?: return null
        return pinUri(raw).takeIf { it.isNotBlank() }
    }

    /** The list a pin came from, or null for one saved before lists existed. */
    private fun pinList(context: Context): ListId? {
        val raw = prefs(context).getString(KEY_SELECTED, null) ?: return null
        val sep = raw.indexOf('|')
        if (sep <= 0) return null
        return runCatching { ListId.valueOf(raw.substring(0, sep)) }.getOrNull()
    }

    /** The share link itself, with the list prefix taken off if there is one. */
    private fun pinUri(raw: String): String {
        val sep = raw.indexOf('|')
        return if (sep < 0) raw else raw.substring(sep + 1)
    }

    /**
     * Pins an entry as the only one the next connect uses; null clears it.
     * The list it was picked from rides along, so the next launch opens that
     * list with the entry in view.
     */
    fun select(context: Context, uri: String?, list: ListId = listId.value) {
        val stored = uri?.let { "${list.name}|$it" }
        prefs(context).edit().putString(KEY_SELECTED, stored).apply()
    }

    /** Returns a list no older than [TTL_MS], fetching one when needed. */
    suspend fun ensureFresh(context: Context): List<FreeConfig> = withContext(Dispatchers.IO) {
        loadListId(context)
        val cached = loadCache(context, listId.value)
        if (cached != null && System.currentTimeMillis() - cached.second < TTL_MS) {
            publish(cached.first, cached.second)
            cached.first
        } else {
            // The fallback is this list's own cache, never the other list's
            // entries — a failed refresh must not relabel what it kept.
            update(context, cached?.first ?: emptyList(), cached?.second ?: 0L)
        }
    }

    /** Forces a new fetch (settings button, or when a session burns the list). */
    suspend fun refresh(context: Context): List<FreeConfig> = withContext(Dispatchers.IO) {
        loadListId(context)
        val cached = loadCache(context, listId.value)
        update(context, cached?.first ?: emptyList(), cached?.second ?: 0L, rotate = true)
    }

    private suspend fun update(
        context: Context,
        fallback: List<FreeConfig>,
        fallbackAt: Long,
        rotate: Boolean = false,
    ): List<FreeConfig> =
        mutex.withLock {
            val id = listId.value
            val sources = if (id == ListId.PUBLIC) SOURCES else SOILD_SOURCES
            val groups = fetchGroups(sources).ifEmpty {
                if (id == ListId.PUBLIC) fetchGroups(FALLBACK_SOURCES) else emptyList()
            }

            val merged = interleave(groups).take(MERGE_CAP)
            if (merged.isEmpty()) {
                if (fallback.isNotEmpty()) {
                    DiagnosticsLog.w(TAG, "No configs parsed — keeping ${fallback.size} cached entries.")
                    keepOrDrop(id, fallback, fallbackAt)
                } else {
                    keepOrDrop(id, emptyList(), 0L)
                }
                return@withLock configs.value
            }

            // Bound the probe cost: one pool of 80 at 16-wide is a few seconds
            // worst case, while probing all four thousand would take minutes.
            // A manual refresh walks on through that pool instead of handing
            // back the same top 80 it showed a moment ago — a Refresh button
            // that repeats itself reads as broken. The walk wraps, so the
            // last stretch of a list still fills a whole pool rather than
            // tapering off to whatever happens to be left.
            val start = if (rotate) advanceWindow(merged.size) else 0
            val ordered = if (start == 0) merged else merged.drop(start) + merged.take(start)
            val pool = ordered.take(PREFILTER_POOL)
            val alive = prefilter(pool).ifEmpty { pool }
            val best = diverse(alive).take(MAX_CONFIGS)
            val now = System.currentTimeMillis()
            // The fetch runs under the lock but the user can switch lists
            // while it is in flight; a result for the list that was chosen
            // then must not be shown as the one chosen now.
            keepOrDrop(id, best, now)
            saveCache(context, id, best, now)
            DiagnosticsLog.i(
                TAG,
                "${id.name} list ready: ${best.size} entries " +
                    "(${alive.size}/${pool.size} reachable, offset $start).",
            )
            best
        }

    /** Publishes only while [id] is still the list in use; it is cached either way. */
    private fun keepOrDrop(id: ListId, list: List<FreeConfig>, at: Long) {
        if (listId.value == id) publish(list, at)
    }

    /** Sources are pulled in parallel: they are independent raw files. */
    private suspend fun fetchGroups(sources: List<String>): List<List<FreeConfig>> = coroutineScope {
        sources.map { source ->
            async {
                val text = fetchText(source) ?: return@async emptyList()
                parseList(text)
            }
        }.awaitAll().filter { it.isNotEmpty() }
    }

    /**
     * Steps the read window one pool further along the ranked list, wrapping
     * back to the top — the window is where a refresh starts reading, and it
     * must always land inside the list.
     */
    private fun advanceWindow(size: Int): Int {
        if (size <= PREFILTER_POOL) {
            window = 0
            return 0
        }
        window = (window + PREFILTER_POOL) % size
        return window
    }

    // ------------------------------------------------------------- fetching

    private fun fetchText(url: String): String? = try {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 10_000
        conn.readTimeout = 20_000
        // A refresh that re-reads the previous response from the socket cache
        // looks exactly like a button that does nothing.
        conn.useCaches = false
        conn.setRequestProperty("User-Agent", "SoildTunnel")
        conn.setRequestProperty("Cache-Control", "no-cache")
        try {
            if (conn.responseCode != 200) {
                DiagnosticsLog.w(TAG, "Fetch $url -> HTTP ${conn.responseCode}")
                null
            } else {
                val text = conn.inputStream.bufferedReader().use { reader ->
                    val buf = CharArray(8192)
                    val sb = StringBuilder()
                    while (sb.length < MAX_SOURCE_CHARS) {
                        val n = reader.read(buf, 0, minOf(buf.size, MAX_SOURCE_CHARS - sb.length))
                        if (n <= 0) break
                        sb.append(buf, 0, n)
                    }
                    sb.toString()
                }
                DiagnosticsLog.i(TAG, "Fetched $url (${text.length} chars)")
                text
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
        // Whole configs are published pretty-printed across many lines, so a
        // line that opens a brace is read through to its match first.
        var block: StringBuilder? = null
        for (raw in source.lineSequence()) {
            val line = raw.trim()
            if (block != null) {
                block.append('\n').append(line)
            } else {
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue
                if (line.startsWith("{")) {
                    block = StringBuilder(line)
                } else if (line.contains("://")) {
                    XrayConfig.parse(line)?.let { out.add(it) }
                    continue
                } else {
                    continue
                }
            }
            // Zero depth means the block is whole (or the whole config was
            // on one line to begin with).
            if (block != null && depth(block) == 0) {
                XrayConfig.parse(block.toString())?.let { out.add(it) }
                block = null
            }
        }
        block?.let { XrayConfig.parse(it.toString())?.let { out.add(it) } }
        return out
    }

    /**
     * Brace balance of a JSON text, counting only braces outside strings so
     * a "{" inside one does not end the block early.
     */
    private fun depth(text: CharSequence): Int {
        var d = 0
        var str = false
        var esc = false
        for (c in text) {
            when {
                esc -> esc = false
                str && c == '\\' -> esc = true
                c == '"' -> str = !str
                !str && c == '{' -> d++
                !str && c == '}' -> d--
            }
        }
        return d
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
        // The same link listed under two names is one config, while links that
        // only differ in credentials are not — so the share link minus its
        // trailing name is the key. Keying on host:port instead would collapse
        // a whole Cloudflare-based list to its few anycast addresses.
        val seen = HashSet<String>(out.size)
        return out.filter { seen.add(it.uri.substringBefore('#')) }
    }

    // ------------------------------------------------------------- prefilter

    private suspend fun prefilter(list: List<FreeConfig>): List<FreeConfig> = coroutineScope {
        list.chunked(PREFILTER_PARALLEL).flatMap { chunk ->
            chunk.map { cfg ->
                async {
                    cfg.takeIf { udpOnly(it) || tcpOpen(it.host, it.port) }
                }
            }.awaitAll().filterNotNull()
        }
    }

    /**
     * Outbounds that talk UDP and never answer a TCP dial: masque and
     * hysteria2 run on QUIC and wireguard on its own port, so probing them
     * over TCP would rank every one of them as a dead node.
     */
    private fun udpOnly(cfg: FreeConfig): Boolean =
        cfg.type == "masque" || cfg.type == "wireguard" || cfg.type == "hysteria2"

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

    private fun cacheFile(context: Context, id: ListId): File =
        File(context.filesDir, if (id == ListId.PUBLIC) CACHE_FILE else CACHE_SOILD_FILE)

    private fun saveCache(context: Context, id: ListId, list: List<FreeConfig>, at: Long) {
        runCatching {
            val json = JSONObject().apply {
                put("at", at)
                put("uris", JSONArray(list.map { it.uri }))
            }
            cacheFile(context, id).writeText(json.toString())
        }
    }

    private fun loadCache(context: Context, id: ListId): Pair<List<FreeConfig>, Long>? {
        return try {
            val file = cacheFile(context, id)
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
