package com.soildtunnel.app.vpn

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import com.soildtunnel.app.SoildTunnelApp
import com.soildtunnel.app.MainActivity
import com.soildtunnel.app.R
import com.soildtunnel.app.core.SoildTunnelController
import com.soildtunnel.app.core.SoildTunnelProcess
import com.soildtunnel.app.core.CoverServer
import com.soildtunnel.app.core.DecoyTraffic
import com.soildtunnel.app.core.Diagnostics
import com.soildtunnel.app.core.DiagnosticsLog
import com.soildtunnel.app.core.EngineMeta
import com.soildtunnel.app.core.AutoCandidate
import com.soildtunnel.app.core.NetworkPolicy
import com.soildtunnel.app.core.PingMonitor
import com.soildtunnel.app.core.PortProbe
import com.soildtunnel.app.core.ProfileCodec
import com.soildtunnel.app.core.StickyServer
import com.soildtunnel.app.core.UsageStore
import com.soildtunnel.app.core.HevTunnel
import com.soildtunnel.app.core.RoutingEngine
import com.soildtunnel.app.core.ShareBridge
import com.soildtunnel.app.core.SmartAuto
import com.soildtunnel.app.core.StrategyMemo
import com.soildtunnel.app.core.SocksTunBridge
import com.soildtunnel.app.core.ConfigStore
import com.soildtunnel.app.core.FreeConfig
import com.soildtunnel.app.core.TorManager
import com.soildtunnel.app.core.TunnelConfig
import com.soildtunnel.app.core.XrayConfig
import com.soildtunnel.app.core.XrayManager
import com.soildtunnel.app.model.ChainMode
import com.soildtunnel.app.model.ConnectionProfile
import com.soildtunnel.app.model.ConnectionState
import com.soildtunnel.app.model.EndpointMode
import com.soildtunnel.app.model.GoolMode
import com.soildtunnel.app.model.Noize
import com.soildtunnel.app.model.Protocol
import com.soildtunnel.app.model.SoildMode
import com.soildtunnel.app.model.SplitMode
import com.soildtunnel.app.model.TorTransport
import com.soildtunnel.app.widget.SoildTunnelWidgetProvider
import java.io.File

/**
 * The heart of the app. On connect it:
 * 1. launches the bundled `soildtunnel` engine (opens SOCKS5 on 127.0.0.1:1819),
 * 2. waits until that port is actually reachable (ground-truth check),
 * 3. builds the VPN TUN interface,
 * 4. starts the embedded hev-socks5-tunnel core (libhev-socks5-tunnel.so) to forward all
 * traffic through the proxy — a complete standalone solution,
 * 5. supervises both processes and auto-reconnects on failure.
 */
class SoildTunnelVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tun: ParcelFileDescriptor? = null
    private var engine: SoildTunnelProcess? = null

    /**
     * Serialises every write to [engine]: the two places a process can be
     * created and the two places one can be killed. Without it a teardown on
     * another thread can slip in between ProcessBuilder.start() and the field
     * write and lose the fresh process for good — see [spawnEngine].
     */
    private val engineLock = Any()

    private var tunnelStarted: Boolean = false
    private var runJob: Job? = null

    /**
     * The teardown coroutine of the PREVIOUS session, if one is still
     * finishing. A new connect waits for it instead of racing it (
     * protocol-switch fix).
     */
    private var stopJob: Job? = null

    /** Active userspace filter bridge (only when per-app blocking is on). */
    private var tunBridge: SocksTunBridge? = null

    /** Local SOCKS port the bridge above was built with; tor can move. */
    private var tunBridgePort: Int = SOCKS_PORT

    /** Last profile the service ran with (kill-switch decisions). */
    private var lastProfile: ConnectionProfile? = null

    /** True while the kill-switch blackhole TUN is up. */
    @Volatile
    private var lockdownTunActive = false

    /** Consecutive failed watchdog probes ( stability watchdog). */
    private var probeFailures = 0

    /** Where the next config attempt resumes after a rotation. */
    private var configCursor = 0

    /** Consecutive config-list passes that found nothing healthy. */
    private var configRotations = 0

    /** Network switch watcher (Wi-Fi <-> mobile) for fast reconnect. */
    private var netCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var networkChangedAt = 0L

    // ---- Protocol chain (opt-in, see ChainMode) ----

    /** Set while a chain owns a tor instance, so ordinary teardowns leave it alone. */
    @Volatile
    private var chainTorUp = false

    /** URL the engine dials for WARP-over-tor; refreshed when tor moves ports. */
    @Volatile
    private var chainUpstream = ""

    /** Port the TUN is actually pointed at — the watchdog probes this one. */
    @Volatile
    private var tunSocksPort: Int = SOCKS_PORT

    private var extrasJob: Job? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // CRASH FIX : startForeground must be called before the 5-second
        // FGS deadline on EVERY start path — including ACTION_DISCONNECT.
        // The previous code only promoted in the else (connect) branch,
        // so a disconnect that arrived before the service was promoted
        // triggered ForegroundServiceDidNotStartInTimeException.
        startForeground(NOTIF_ID, buildNotification(getString(R.string.state_launching)))
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                // STRICT KILL SWITCH : a manual disconnect must not
                // open a leak window. With strict mode on, the first
                // disconnect engages lockdown instead; disconnecting FROM
                // lockdown lifts it.
                val last = lastProfile
                when {
                    lockdownTunActive -> stopEverything()
                    last != null && last.strictKillSwitch -> enterLockdown(last)
                    else -> stopEverything()
                }
                return START_NOT_STICKY
            }
            else -> {
                val profile = ProfileCodec.decode(intent?.getStringExtra(EXTRA_PROFILE))
                startTunnel(profile)
            }
        }
        return START_STICKY
    }

    private fun startTunnel(profile: ConnectionProfile) {
        lastProfile = profile
        // Any chain left over from the previous session dies with it: the
        // cleanup below only spares tor while a live chain still owns it.
        teardownChain()
        // PROTOCOL-SWITCH FIX: this used to bail out silently whenever a
        // previous run coroutine was still winding down ("if active, return"),
        // so a connect tapped right after a disconnect — or right after
        // switching protocol — was simply DROPPED. The user then waited,
        // tapped again, and the app looked like it took forever to start.
        // Now the new session takes ownership: it waits for the old one to
        // finish, tears its natives down, and only then launches the engine.
        val previousRun = runJob
        val previousStop = stopJob
        runJob = scope.launch {
            if (previousRun != null) {
                // Same ordering rule as the disconnect path: cancel, kill the
                // natives (which unblocks the old session immediately), and
                // only then wait for it to finish. Joining first would stall
                // the new connect for as long as the old session's engine wait
                // still had to run.
                previousRun.cancel()
                cleanupNativeOnly()
                previousRun.join()
            }
            previousStop?.join()
            try {
                connectFlow(profile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                teardownChain()
                SoildTunnelController.setState(
                    ConnectionState.Error(e.message ?: getString(R.string.state_error)),
                )
                updateNotification(getString(R.string.state_error))
                cleanupNativeOnly()
            }
        }
    }

    private suspend fun connectFlow(requested: ConnectionProfile) {
        DiagnosticsLog.clear()
        // The chain bootstraps tor before anything else in here gets a chance
        // to run, so the busy state has to be published first — otherwise the
        // button looks idle for the whole bootstrap and a second tap starts a
        // second session on top of the first.
        SoildTunnelController.setState(ConnectionState.Launching)
        val profile = prepareChain(requested)
        // STALE-CIRCLES ROOT-CAUSE FIX: the four self-test circles were only
        // reset inside Diagnostics.run, which starts AFTER the engine has
        // launched AND finished its endpoint scan — so on a reconnect the
        // previous session's green circles sat on screen for the entire scan
        // and appeared to "reset late". Reset them the INSTANT a new connect
        // starts, so the panel always reflects the current attempt on time.
        Diagnostics.resetChecks()
        EngineMeta.reset()
        // Pinned country fix: when the user pinned a WARP×2 edge (e.g. Germany),
        // the engine's quick-reconnect cache was reusing the last working peer
        // (often the Iranian POP) and skipping the scan of the pinned range.
        // Clear every sticky/lastconn cache so the pinned range is actually scanned.
        val pinnedRange = profile.endpointMode == EndpointMode.MANUAL_RANGE && profile.manualRange.trim().isNotEmpty()
        if (pinnedRange) {
            StickyServer.clear(this)
            filesDir.listFiles()?.forEach { f ->
                if (f.name.contains("lastconn", ignoreCase = true)) {
                    runCatching { f.delete() }
                }
            }
        }
        DiagnosticsLog.i(TAG, "Connect requested — protocol=${profile.protocol} scan=${profile.scanMode} ip=${profile.ipVersion}")

        // HEAVY never comes back on its own: it re-enters [runSession] with
        // the next rung until something connects or the user disconnects.
        if (profile.protocol == Protocol.HEAVY) {
            heavyLoop(profile)
            return
        }
        runSession(profile)
    }

    /**
     * One full session start to finish: pick the strategy, wire the TUN
     * behind it, then supervise it until it dies (an exception) or the
     * kill-switch lockdown takes over (a plain return).
     */
    private suspend fun runSession(profile: ConnectionProfile) {
        // Tor mode runs its own flow start to finish (no WARP engine, no
        // ladder): it only returns via exception or cancellation.
        if (profile.protocol == Protocol.TOR) {
            connectTor(profile)
            return
        }

        // Config mode is its own daemon path too: Xray-core behind the TUN
        // bridge, rotating through the fetched share configs.
        if (profile.protocol == Protocol.CONFIG) {
            connectConfig(profile)
            return
        }

        // TUIC connects to one server the user named; there is nothing to
        // scan and no other protocol to fall back to, so a missing credential
        // is reported here instead of surfacing later as a generic engine
        // failure with no hint about which field was empty.
        if (profile.tuicConfigMissing()) {
            throw IllegalStateException(getString(R.string.err_tuic_incomplete))
        }

        val resolved: ConnectionProfile =
            when {
                profile.protocol == Protocol.AUTO || profile.protocol == Protocol.HEAVY ->
                    connectSmartAuto(profile)
                // An explicitly chosen protocol keeps that protocol; the
                // engine still selects its own endpoint (see [directPlan]).
                profile.protocol == Protocol.TUIC -> {
                    SoildTunnelController.setState(ConnectionState.Launching)
                    // One pass only: the hardened re-run below exists to fight
                    // DPI on the WARP scan path, and TUIC's own QUIC handshake
                    // carries none of the knobs that pass would flip.
                    runLadder(
                        listOf(
                            AutoCandidate(
                                profile,
                                profile.connectTimeoutMs(),
                                "${profile.protocol.name} · as configured",
                            ),
                        ),
                        getString(R.string.err_protocol_failed),
                    )
                }
                else -> {
                    SoildTunnelController.setState(ConnectionState.Launching)
                    runLadder(directPlan(profile), getString(R.string.err_protocol_failed))
                }
            }

        // Desktop-parity info row : publish the protocol that actually
        // won (Smart Auto resolves AUTO to a concrete protocol). The endpoint
        // arrives through EngineMeta's engine-log parser; for a pinned peer we
        // already know it here (no selection line is logged).
        EngineMeta.setProtocol(resolved.protocol.name)
        if (resolved.manualPeer.isNotBlank()) EngineMeta.setEndpoint(resolved.manualPeer)

        SoildTunnelController.setState(ConnectionState.Connected("$SOCKS_HOST:$SOCKS_PORT"))
        updateNotification(getString(R.string.state_connected))
        DiagnosticsLog.i(TAG, "All checks passed — tunnel is ready.")
        UsageStore.startSession()
        registerNetworkWatch()
        startExtras(resolved)

        superviseEngine(resolved)
    }

    /**
     * HEAVY: the never-give-up path for heavily filtered networks. Every
     * rung is a full session — Smart Auto's ladder first, then tor through
     * obfs4, snowflake and meek. A rung only ends once its own supervisor
     * has burned through every retry, so the loop just moves to the next
     * one; after the last rung it waits with a capped backoff and starts
     * over with a fresh network fingerprint — cycling until something
     * connects or the user disconnects.
     */
    private suspend fun heavyLoop(requested: ConnectionProfile) {
        val waits = longArrayOf(15_000L, 30_000L, 60_000L, 120_000L, 300_000L, 600_000L)
        var rung = 0
        var waitIdx = 0
        while (true) {
            if (rung == 0) {
                Diagnostics.resetChecks()
                EngineMeta.reset()
                SoildTunnelController.setState(ConnectionState.Launching)
                updateNotification(getString(R.string.state_analyzing))
            } else {
                SoildTunnelController.setState(ConnectionState.Reconnecting(rung + 1, 4))
                updateNotification(getString(R.string.heavy_escalating))
                // A beat so the escalation is visible before tor takes the
                // notification over with its own bootstrap line.
                delay(1_200L)
            }
            val rungProfile = when (rung) {
                0 -> requested
                1 -> requested.copy(protocol = Protocol.TOR, torTransport = TorTransport.OBFS4)
                2 -> requested.copy(protocol = Protocol.TOR, torTransport = TorTransport.SNOWFLAKE)
                else -> requested.copy(protocol = Protocol.TOR, torTransport = TorTransport.MEEK)
            }
            DiagnosticsLog.i(
                TAG,
                "Heavy: rung ${rung + 1} of 4 — " +
                    (if (rung == 0) "smart ladder" else "tor/${rungProfile.torTransport}"),
            )
            try {
                runSession(rungProfile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagnosticsLog.w(TAG, "Heavy: rung ${rung + 1} died — ${e.message ?: e.javaClass.simpleName}")
            }
            // A disconnect or the kill-switch lockdown already owns the
            // session now — leave without touching the UI.
            if (!currentScopeActive()) return
            cleanupNativeOnly()
            rung++
            if (rung > 3) {
                rung = 0
                val wait = waits[waitIdx.coerceAtMost(waits.lastIndex)]
                waitIdx++
                val seconds = wait / 1000
                SoildTunnelController.setState(ConnectionState.Connecting)
                updateNotification(getString(R.string.heavy_waiting, seconds))
                DiagnosticsLog.i(TAG, "Heavy: every method blocked — retrying the ladder in ${seconds}s.")
                delay(wait)
            }
        }
    }

    /**
     * Tor mode: no WARP engine at all. TorManager boots the tor daemon
     * (direct entry), then the TUN bridge forwards
     * everything straight into tor's loopback SOCKS port. Same TUN, same
     * self-test gate and same kill-switch behavior as the engine path —
     * only the thing behind the SOCKS port is different.
     */
    private suspend fun connectTor(profile: ConnectionProfile) {
        SoildTunnelController.setState(ConnectionState.Launching)
        updateNotification(getString(R.string.tor_starting))
        lockdownTunActive = false
        cleanupNativeOnly()
        TorManager.start(this, profile, onProgress = { percent, summary ->
            updateNotification(getString(R.string.tor_bootstrap, percent))
            DiagnosticsLog.i(TAG, "Tor bootstrap $percent% — $summary")
        })

        SoildTunnelController.setState(ConnectionState.Connecting)
        updateNotification(getString(R.string.state_connecting))
        DiagnosticsLog.i(TAG, "Tor SOCKS5 is up.")

        establishTun(profile)
        startTun2Socks(profile)

        SoildTunnelController.setState(ConnectionState.Verifying)
        updateNotification(getString(R.string.state_verifying))
        DiagnosticsLog.i(TAG, "TUN + tor bridge started. Verifying end-to-end connectivity…")
        val healthy = runCatching { Diagnostics.run(port = TorManager.socksPort) }.getOrDefault(false)
        if (!healthy) {
            DiagnosticsLog.e(TAG, "Self-test failed — refusing to report Connected.")
            throw IllegalStateException(getString(R.string.err_selftest))
        }

        EngineMeta.setProtocol(Protocol.TOR.name)
        val exit = SoildTunnelController.ipInfo.value?.takeIf { it.viaTunnel }
        if (exit != null) {
            DiagnosticsLog.i(TAG, "Tor exit verified: ${exit.ip} (${exit.countryCode ?: "??"})")
        }

        SoildTunnelController.setState(ConnectionState.Connected("$SOCKS_HOST:${TorManager.socksPort}"))
        updateNotification(getString(R.string.state_connected))
        DiagnosticsLog.i(TAG, "All checks passed — tunnel is ready.")
        UsageStore.startSession()
        registerNetworkWatch()
        startExtras(profile)

        superviseTor(profile)
    }

    /**
     * Tor supervisor: same shape as the engine one, minus the engine. Tor
     * survives network handovers on its own, so there is no fast-restart on
     * switch — only a tor restart after a genuinely dead tunnel, then
     * lockdown or an error exactly like the normal path. The TUN and the
     * bridge stay up across a tor restart; fresh flows just dial the new
     * listener.
     */
    private suspend fun superviseTor(profile: ConnectionProfile) {
        var attempt = 0
        while (currentScopeActive()) {
            if (TorManager.isAlive()) {
                attempt = 0
                TorManager.awaitExit(WATCHDOG_INTERVAL_MS)
                if (TorManager.isAlive()) {
                    if (probeTunnelCycle(TorManager.socksPort)) {
                        probeFailures = 0
                    } else if (++probeFailures >= WATCHDOG_FAIL_CYCLES) {
                        DiagnosticsLog.w(
                            TAG,
                            "Watchdog: tor tunnel dead across $WATCHDOG_FAIL_CYCLES consecutive checks — restarting tor.",
                        )
                        probeFailures = 0
                        TorManager.stop()
                    }
                }
                continue
            }

            if (attempt >= maxRetries(profile)) {
                if (profile.killSwitch || profile.strictKillSwitch) {
                    enterLockdown(profile)
                    return
                }
                throw IllegalStateException(getString(R.string.err_tor_died))
            }
            val backoff = BACKOFF[attempt.coerceAtMost(BACKOFF.size - 1)]
            attempt++
            SoildTunnelController.setState(ConnectionState.Reconnecting(attempt, maxRetries(profile)))
            updateNotification(getString(R.string.state_reconnecting))
            delay(backoff)

            val restarted = runCatching {
                TorManager.start(this, profile, onProgress = { percent, summary ->
                    DiagnosticsLog.i(TAG, "Tor bootstrap $percent% — $summary")
                }, keepExit = true)
            }.isSuccess
            if (restarted) repointTunBridge(profile)
            if (restarted &&
                PortProbe.awaitOpen(SOCKS_HOST, TorManager.socksPort, 30_000L) { TorManager.isAlive() }
            ) {
                SoildTunnelController.setState(ConnectionState.Verifying)
                updateNotification(getString(R.string.state_verifying))
                if (runCatching { Diagnostics.run(port = TorManager.socksPort) }.getOrDefault(false)) {
                    attempt = 0
                    SoildTunnelController.setState(ConnectionState.Connected("$SOCKS_HOST:${TorManager.socksPort}"))
                    updateNotification(getString(R.string.state_connected))
                } else {
                    DiagnosticsLog.w(TAG, "Self-test failed after tor restart — retrying.")
                    TorManager.stop()
                }
            }
        }
    }

    /**
     * Config mode: no WARP engine at all. The fetched share configs are fed
     * to Xray-core (spawned exactly like the tor daemon), and the TUN bridge
     * points at Xray's loopback SOCKS port. Public entries die within
     * minutes, so the first session walks the ranked list until one passes
     * the full self-test; after that the supervisor keeps rotating on
     * failure instead of restarting a node that is already gone.
     */
    private suspend fun connectConfig(profile: ConnectionProfile) {
        SoildTunnelController.setState(ConnectionState.Launching)
        updateNotification(getString(R.string.config_starting))
        lockdownTunActive = false
        cleanupNativeOnly()

        val configs = loadConfigs()
        if (configs.isEmpty()) {
            throw IllegalStateException(getString(R.string.err_config_none))
        }
        DiagnosticsLog.i(TAG, "Config: ${configs.size} to try from ${ConfigStore.listId.value.name.lowercase()}.")
        if (!tryConfigs(configs)) {
            if (profile.killSwitch || profile.strictKillSwitch) {
                enterLockdown(profile)
                return
            }
            throw IllegalStateException(getString(R.string.err_config_failed))
        }
        configRotations = 0
        if (!currentScopeActive()) return

        establishTun(profile)
        startTun2Socks(profile)

        EngineMeta.setProtocol(Protocol.CONFIG.name)
        SoildTunnelController.setState(ConnectionState.Connected("$SOCKS_HOST:${XrayManager.SOCKS_PORT}"))
        updateNotification(getString(R.string.state_connected))
        DiagnosticsLog.i(TAG, "All checks passed — tunnel is ready.")
        UsageStore.startSession()
        registerNetworkWatch()
        startExtras(profile)

        superviseConfig(profile)
    }

    /**
     * The list the session walks. A pinned entry is the whole list: the user
     * chose it, so the session connects to that config or reports a failure —
     * it never drifts onto the ones they passed over. It is rebuilt from the
     * share link itself, so a refresh that drops the entry cannot change what
     * was picked. An empty result is not a dead end: an unpublished Soild
     * list hands the session the public aggregators instead of failing
     * outright.
     */
    private suspend fun loadConfigs(force: Boolean = false): List<FreeConfig> {
        val uri = ConfigStore.selectedUri(this)
        if (uri != null) {
            val pinned = XrayConfig.parse(uri)
            if (pinned == null) {
                DiagnosticsLog.w(TAG, "Pinned config no longer parses — nothing left to try.")
            }
            return listOfNotNull(pinned)
        }
        var list = if (force) ConfigStore.refresh(this) else ConfigStore.ensureFresh(this)
        if (list.isEmpty()) list = ConfigStore.refresh(this)
        if (list.isEmpty() && ConfigStore.listId.value == ConfigStore.ListId.SOILD) {
            DiagnosticsLog.w(TAG, "Soild list is empty — using public configs instead.")
            ConfigStore.selectList(this, ConfigStore.ListId.PUBLIC)
            list = ConfigStore.refresh(this)
        }
        return list
    }

    /**
     * Walks the ranked list from the cursor until one both starts (Xray
     * rejects a bad config by exiting, which fails the local port wait) and
     * passes the fast end-to-end probe plus the full self-test. Burning the
     * whole list pulls a fresh batch once — these configs are gone in
     * minutes, so the list the session started with is rarely the list that
     * still works.
     *
     * A pinned session holds exactly one entry, so there is nothing to walk:
     * it gets a couple of goes at that config and then reports the failure,
     * instead of spending the whole budget re-trying the same address.
     */
    private suspend fun tryConfigs(list: List<FreeConfig>): Boolean {
        var current = list
        var attempts = 0
        val pinned = ConfigStore.selectedUri(this) != null
        val limit = if (pinned) 2 else (current.size * 2).coerceAtLeast(20)
        while (attempts < limit && current.isNotEmpty()) {
            if (!currentScopeActive()) return false
            if (configCursor >= current.size) {
                configCursor = 0
                val fresh = loadConfigs(force = true)
                if (fresh.isEmpty()) return false
                current = fresh
            }
            val cfg = current[configCursor]
            configCursor++
            attempts++
            updateNotification(
                getString(R.string.config_trying, minOf(configCursor, current.size), current.size),
            )
            DiagnosticsLog.i(
                TAG,
                "Config ${configCursor}/${current.size}: ${cfg.type} ${cfg.host}:${cfg.port}",
            )
            try {
                XrayManager.start(this, cfg)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DiagnosticsLog.w(TAG, "Config did not start — ${e.message}")
                continue
            }
            // The probe only passes when real traffic comes back through the
            // tunnel, so a failure here is the node being gone — whether the
            // local process is still up says nothing about that.
            if (!XrayManager.probe()) {
                val alive = XrayManager.isAlive()
                XrayManager.stop()
                DiagnosticsLog.w(TAG, "Config probe failed (xray alive=$alive) — moving on.")
                continue
            }
            val healthy = runCatching {
                Diagnostics.run(port = XrayManager.SOCKS_PORT, graceMs = CONFIG_DIAGNOSTIC_GRACE_MS)
            }.getOrDefault(false)
            if (healthy) return true
            XrayManager.stop()
            DiagnosticsLog.w(TAG, "Config self-test failed — moving on.")
        }
        return false
    }

    /**
     * Config supervisor: same watchdog shape as the tor one, except a dead
     * tunnel rotates to the next config instead of restarting the same one —
     * public nodes die constantly while the daemon itself is fine. Several
     * list passes in a row with nothing healthy end the session (or engage
     * the kill switch), exactly like the other paths.
     */
    private suspend fun superviseConfig(profile: ConnectionProfile) {
        var attempt = 0
        while (currentScopeActive()) {
            if (XrayManager.isAlive()) {
                attempt = 0
                XrayManager.awaitExit(WATCHDOG_INTERVAL_MS)
                if (!currentScopeActive()) return
                if (XrayManager.isAlive()) {
                    if (probeTunnelCycle(XrayManager.SOCKS_PORT)) {
                        probeFailures = 0
                    } else if (++probeFailures >= WATCHDOG_FAIL_CYCLES) {
                        DiagnosticsLog.w(
                            TAG,
                            "Watchdog: config tunnel dead across $WATCHDOG_FAIL_CYCLES consecutive checks — rotating.",
                        )
                        probeFailures = 0
                        if (rotateConfig()) {
                            configRotations = 0
                        } else if (++configRotations >= CONFIG_ROTATION_GIVE_UP) {
                            if (profile.killSwitch || profile.strictKillSwitch) {
                                enterLockdown(profile)
                                return
                            }
                            throw IllegalStateException(getString(R.string.err_config_died))
                        }
                    }
                }
                continue
            }

            if (attempt >= maxRetries(profile)) {
                if (profile.killSwitch || profile.strictKillSwitch) {
                    enterLockdown(profile)
                    return
                }
                throw IllegalStateException(getString(R.string.err_config_died))
            }
            val backoff = BACKOFF[attempt.coerceAtMost(BACKOFF.size - 1)]
            attempt++
            SoildTunnelController.setState(ConnectionState.Reconnecting(attempt, maxRetries(profile)))
            updateNotification(getString(R.string.state_reconnecting))
            delay(backoff)
            if (rotateConfig()) {
                attempt = 0
                configRotations = 0
            } else if (++configRotations >= CONFIG_ROTATION_GIVE_UP) {
                if (profile.killSwitch || profile.strictKillSwitch) {
                    enterLockdown(profile)
                    return
                }
                throw IllegalStateException(getString(R.string.err_config_died))
            }
        }
    }

    /** Starts the next healthy config and reports whether one was found. */
    private suspend fun rotateConfig(): Boolean {
        XrayManager.stop()
        val list = loadConfigs()
        if (list.isEmpty() || !tryConfigs(list)) return false
        SoildTunnelController.setState(ConnectionState.Connected("$SOCKS_HOST:${XrayManager.SOCKS_PORT}"))
        updateNotification(getString(R.string.state_connected))
        DiagnosticsLog.i(TAG, "Rotated onto a fresh config.")
        return true
    }

    /**
     * Tor may come back on a different loopback port than the one the TUN
     * bridge was built with (the preferred port can get contested while tor
     * is down). The bridge pins its port at construction, so swap it for a
     * live one — otherwise the session reports Connected while every flow
     * dials a dead port.
     */
    private fun repointTunBridge(profile: ConnectionProfile) {
        if (tunBridge == null || tunBridgePort == TorManager.socksPort) return
        DiagnosticsLog.i(TAG, "Tor moved to port ${TorManager.socksPort} — re-pointing the TUN bridge.")
        runCatching { tunBridge?.stop() }
        tunBridge = null
        startTun2Socks(profile)
    }

    /**
     * SMART AUTO (root-cause rework of the broken Auto protocol):
     * fingerprint the network's DPI first (see [SmartAuto]), then walk an
     * ordered ladder of concrete strategies — protocol + obfuscation + the IP
     * ranges that actually answered on THIS network — until one passes the
     * full 4-step self-test. A 24 hour strategy memory (see [StrategyMemo])
     * pins winning rungs per network fingerprint. Returns the strategy that
     * won so the supervisor restarts the engine with the SAME working
     * configuration.
     */
    private suspend fun connectSmartAuto(
        userProfile: ConnectionProfile,
    ): ConnectionProfile {
        SoildTunnelController.setState(ConnectionState.Launching)
        updateNotification(getString(R.string.state_analyzing))
        // 24h sticky pin: reuse the range that won last time so the exit
        // country stays put instead of re-selecting on every connect.
        val sticky = StickyServer.usable(this)
        val fingerprint = SmartAuto.fingerprint(this)
        val memo = StrategyMemo.recall(this, fingerprint)
        if (memo != null) {
            DiagnosticsLog.i(TAG, "Strategy memory hit: ${memo.protocol.name} wins before — trying it first.")
        }
        val plan = SmartAuto.buildPlan(
            userProfile,
            fingerprint,
            sticky?.range,
            memo,
        )
        val won = try {
            runLadder(plan, getString(R.string.err_auto_failed))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            StrategyMemo.forget(this, fingerprint)
            throw e
        }
        StrategyMemo.record(this, fingerprint, StrategyMemo.recipeOf(won))
        val userOwnsEndpoint = userProfile.endpointMode != EndpointMode.AUTO
        if (!userOwnsEndpoint && won.manualRange.isNotBlank()) {
            if (sticky != null) {
                // The pinned range stopped working (ladder fell back to the
                // full built-in ranges), so drop the pin and let the next
                // connect pick a fresh edge instead of retrying a dead one.
                if (!won.manualRange.contains(sticky.range)) StickyServer.clear(this)
            } else {
                StickyServer.save(this, won.manualRange.trim())
            }
        }
        return won
    }

    /**
     * Two-pass plan for a protocol the user picked by hand (MASQUE, WireGuard
     * or Gool).
     *
     * "MASQUE hangs forever" FIX: a hand-picked protocol used to get ONE
     * attempt with the full scan budget of the selected scan mode — up to 150 s
     * on Balanced and 300 s on Thorough — with no second chance. On a network
     * where QUIC/UDP is throttled that means the user stares at "Connecting"
     * for minutes and then just fails, while Smart mode (which walks a ladder
     * of shorter, hardened attempts) connects in seconds. So the chosen
     * protocol now gets:
     * 1. a first pass exactly as configured, on a capped budget, and
     * 2. if that fails, the SAME protocol again with anti-DPI hardening
     * (obfuscation on, plus HTTP/2 + TLS fragmentation + ECH for MASQUE)
     * on the full budget.
     * The protocol the user chose is never swapped for another one.
     */
    private fun directPlan(profile: ConnectionProfile): List<AutoCandidate> {
        // Carried modes always scan automatically: a stale pinned endpoint
        // would kill the outer scan, so it is dropped back to Auto here.
        // Classic keeps pins untouched.
        val effective = if ((profile.protocol == Protocol.GOOL &&
                profile.goolMode == GoolMode.ON_MASQUE || profile.protocol == Protocol.SOILD &&
                profile.soildHunt) &&
            profile.endpointMode != EndpointMode.AUTO
        ) {
            DiagnosticsLog.i(TAG, "Carried mode ignores the pinned endpoint and scans automatically")
            profile.copy(endpointMode = EndpointMode.AUTO, manualRange = "", manualPeer = "")
        } else {
            profile
        }
        val fullBudget = effective.connectTimeoutMs()
        val hardenedNoize = if (effective.noize == Noize.OFF) Noize.FIREWALL else effective.noize
        val masque = effective.protocol == Protocol.MASQUE
        val hardened = effective.copy(
            noize = hardenedNoize,
            masqueHttp2 = effective.masqueHttp2 || masque,
            fragment = effective.fragment || masque,
            ech = effective.ech || masque,
        )
        if (hardened == effective) {
            return listOf(
                AutoCandidate(effective, fullBudget, "${effective.protocol.name} · as configured"),
            )
        }
        // Gool needs one extra hop after the outer tunnel is up (carried:
        // register + dial the inner identity; classic: a second WireGuard
        // tunnel), plus cold scans on hostile networks, so its first pass
        // gets a wider cap than a single-hop protocol.
        val firstPassMax = if (effective.protocol == Protocol.GOOL ||
            effective.protocol == Protocol.SOILD && effective.soildHunt
        ) {
            FIRST_PASS_MAX_MS + GOOL_CARRIED_EXTRA_MS
        } else {
            FIRST_PASS_MAX_MS
        }
        return listOf(
            AutoCandidate(
                effective,
                fullBudget.coerceAtMost(firstPassMax),
                "${effective.protocol.name} · as configured",
            ),
            AutoCandidate(
                hardened,
                fullBudget,
                "${effective.protocol.name} · noize=${hardenedNoize.name.lowercase()}" +
                    (if (masque) " · h2 · fragment · ech" else "") + " (anti-DPI pass)",
            ),
        )
    }

    /**
     * Walks a ladder of strategies until one comes up and passes the full
     * self-test. Each failed rung is torn down before the next is tried.
     */
    private suspend fun runLadder(
        plan: List<AutoCandidate>,
        failureMessage: String,
    ): ConnectionProfile {
        var lastError: Exception? = null

        plan.forEachIndexed { index, candidate ->
            DiagnosticsLog.i(TAG, "Attempt ${index + 1}/${plan.size} → ${candidate.label}")
            try {
                connectAttempt(candidate.profile, candidate.timeoutMs)
                DiagnosticsLog.i(TAG, "Connected using ${candidate.label}")
                return candidate.profile
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e
                DiagnosticsLog.w(
                    TAG,
                    "${candidate.label} failed (${e.message}) — moving to the next strategy.",
                )
                cleanupNativeOnly()
                Diagnostics.resetChecks()
            }
        }

        throw IllegalStateException(failureMessage, lastError)
    }

    /**
     * One full connect attempt with a CONCRETE protocol: launch engine, wait
     * for SOCKS5, bring up TUN/proxy, and gate on the 4-step self-test.
     * Throws on any failure; the caller decides whether to retry differently.
     */
    private suspend fun connectAttempt(
        profile: ConnectionProfile,
        timeoutMs: Long,
    ) {
        SoildTunnelController.setState(ConnectionState.Launching)
        updateNotification(getString(R.string.state_launching))
        // PROTOCOL-SWITCH FIX: never start an engine on top of a dying
        // one. Tear the previous natives down and wait for the local SOCKS5
        // port to be released first, otherwise the probe below can "see" the
        // old listener and the whole attempt is verified against a socket that
        // is about to disappear.
        // Leaving lockdown (if any): the blackhole TUN is torn down here.
        lockdownTunActive = false
        cleanupNativeOnly()
        spawnEngine(profile)

        SoildTunnelController.setState(ConnectionState.Connecting)
        updateNotification(getString(R.string.state_connecting))
        // Timeout comes from the caller: the profile's scan-mode budget for a
        // direct connect, or the per-candidate budget in the Smart Auto ladder.
        DiagnosticsLog.i(
            TAG,
            "Waiting for SOCKS5 on $SOCKS_HOST:$SOCKS_PORT… (scan=${profile.scanMode}, timeout=${timeoutMs / 1000}s)",
        )
        val opened = PortProbe.awaitOpen(SOCKS_HOST, SOCKS_PORT, timeoutMs) { engine?.isAlive() == true }
        if (!opened) {
            val engineDied = engine?.isAlive() != true
            if (engineDied) {
                DiagnosticsLog.e(TAG, "Engine exited before it opened the SOCKS5 port.")
                throw IllegalStateException(getString(R.string.err_engine_died))
            }
            DiagnosticsLog.e(TAG, "Engine still scanning after ${timeoutMs / 1000}s — SOCKS5 port never opened.")
            throw IllegalStateException(getString(R.string.err_engine_timeout))
        }
        DiagnosticsLog.i(TAG, "SOCKS5 port is up.")

        if (profile.proxyMode) {
            // Proxy mode: DON'T capture the whole device through a system TUN.
            // Instead expose the engine's SOCKS5 + an HTTP proxy so individual
            // apps (or the Wi-Fi proxy setting) can opt in. This is ideal when
            // only one app (e.g. Telegram) needs the tunnel. LAN exposure only
            // happens when the user explicitly turned sharing on.
            //
            // startSync is ground truth: in proxy mode these listeners ARE the
            // product, so a bind failure must fail the connection loudly
            // instead of claiming "Local proxy ready" over dead ports (the old
            // fire-and-forget start swallowed EADDRINUSE and still reported
            // 1080/8118 as ready — external apps then couldn't connect).
            val shareReady = ShareBridge.startSync(localOnly = !profile.lanShare)
            if (!shareReady) {
                DiagnosticsLog.e(TAG, "Proxy mode: the fixed local proxy ports could not be opened (see errors above).")
                throw IllegalStateException(getString(R.string.err_proxy_ports))
            }
            // Ports are FIXED (well-known standard values) — the same values are
            // shown as copyable rows under the Proxy-mode toggle in the UI.
            DiagnosticsLog.i(
                TAG,
                "Proxy mode: system TUN skipped. Local proxy ready — " +
                    "SOCKS5 127.0.0.1:${ShareBridge.SOCKS_SHARE_PORT}, HTTP 127.0.0.1:${ShareBridge.HTTP_SHARE_PORT}",
            )
        } else {
            if (profile.chainMode == ChainMode.TOR_OVER_WARP) {
                // Tor dials its neighbours through the engine's SOCKS5, so it
                // has to come up after the engine and before the TUN points
                // at it.
                TorManager.start(this, profile, onProgress = { percent, summary ->
                    updateNotification(getString(R.string.tor_bootstrap, percent))
                    DiagnosticsLog.i(TAG, "Chain tor bootstrap $percent% — $summary")
                })
                chainTorUp = true
            }
            establishTun(profile)
            startTun2Socks(profile)
            // LAN sharing: if the user enabled it, expose the tunnel to other
            // devices on the same Wi-Fi/hotspot (HTTP + SOCKS5 bridge).
            if (profile.lanShare) ShareBridge.start(localOnly = false)
        }

        // GATING FIX: the app used to report Connected the moment the TUN /
        // proxy was up while the 4-step self-test still ran in the background —
        // users saw "Connected" long before the tunnel could actually carry
        // traffic (and before the IP + flag appeared). The state is now held at
        // Verifying, and Connected is reported ONLY after all four checks pass,
        // so Connected == genuinely ready to browse.
        SoildTunnelController.setState(ConnectionState.Verifying)
        updateNotification(getString(R.string.state_verifying))
        DiagnosticsLog.i(
            TAG,
            if (profile.proxyMode) "Proxy started. Verifying end-to-end connectivity…"
            else "TUN + hev tunnel started. Verifying end-to-end connectivity…",
        )

        // In proxy mode, test THROUGH the shared SOCKS5 listener — the exact
        // endpoint external apps connect to — so a dead bridge can no longer
        // hide behind a passing engine-port (1819) self-test.
        val diagPort = when {
            profile.proxyMode -> ShareBridge.socksPort.value ?: SOCKS_PORT
            // The chain's self-test has to cross both hops, so it runs
            // against whatever the TUN is actually dialling.
            profile.chainMode == ChainMode.TOR_OVER_WARP -> TorManager.socksPort
            else -> SOCKS_PORT
        }
        val healthy = runCatching { Diagnostics.run(port = diagPort) }.getOrDefault(false)
        if (!healthy) {
            DiagnosticsLog.e(TAG, "Self-test failed — refusing to report Connected.")
            throw IllegalStateException(getString(R.string.err_selftest))
        }

        // Informational only: report where the tunnel actually came out.
        // WARP edges are anycast, so the exit location is decided by the
        // engine's endpoint selection and the operator's routing, not by the
        // app. Nothing here can reject or override that choice.
        val exit = SoildTunnelController.ipInfo.value?.takeIf { it.viaTunnel }
        if (exit != null) {
            DiagnosticsLog.i(
                TAG,
                "Exit verified through the tunnel: ${exit.ip} (${exit.countryCode ?: "??"})",
            )
        }
    }

    /**
     * The ONLY place a new engine process is created.
     *
     * ORPHAN ROOT CAUSE (WARP×2 connected late, or with no uplink/downlink):
     * the spawn used to be a bare `engine = Process(...).also { start() }`
     * with no lock, while a disconnect, protocol switch or onDestroy could run
     * cleanupNativeOnly() on another thread at the same instant. When the
     * cleanup slipped in between ProcessBuilder.start() and the field write,
     * the fresh engine was never stopped: it survived as an orphan, kept the
     * local SOCKS5 port (1819) for itself, and every later connect either
     * failed to bind ("Address already in use") or — because the old code
     * started anyway after a 3 s wait — spawned a SECOND engine on top of it.
     * The two then scanned, bound and killed each other's port in a loop
     * forever, which is exactly the flapping the WARP×2 log showed.
     *
     * Two rules close the race: spawn and cleanup share [engineLock], so a
     * teardown can never pass between the start and the field write (it
     * either kills the process or waits for it to be registered), and a
     * session that is already cancelled checks for cancellation before the
     * process exists, so a dying session can never leak one. On top of that
     * every leftover engine process — a crash orphan, or a spawn from a build
     * older than this fix — is reaped before we start, so the local port is
     * genuinely ours.
     */
    private suspend fun spawnEngine(profile: ConnectionProfile): SoildTunnelProcess {
        reapOrphanEngines()
        if (!PortProbe.awaitClosed(SOCKS_HOST, SOCKS_PORT, PORT_RELEASE_WAIT_MS)) {
            DiagnosticsLog.e(
                TAG,
                "Local port $SOCKS_PORT stayed busy after reaping orphaned engines — refusing to start a second one.",
            )
            throw IllegalStateException(getString(R.string.err_port_busy))
        }
        val session = currentCoroutineContext()
        synchronized(engineLock) {
            // The session may have been cancelled while we waited for the
            // slot; a cancelled session must not create a process. Read the
            // context outside the block: a suspension point may not sit
            // inside a critical section.
            session.ensureActive()
            runCatching { engine?.stop() }
            engine = null
            DiagnosticsLog.i(TAG, "Launching engine (libsoildtunnel-core.so)…")
            val fresh = SoildTunnelProcess(applicationInfo.nativeLibraryDir, filesDir)
            // A chain keeps tor's current port out of the profile and injects
            // it here, so a tor restart is picked up by the next spawn.
            val launchable =
                if (chainUpstream.isEmpty()) profile else profile.copy(upstreamProxy = chainUpstream)
            fresh.start(launchable)
            // Register the process before returning it: every reader (the
            // port probe's alive-check, the watchdog, cleanup) consults this
            // field, and a process nobody tracks is an orphan the next
            // connect has to reap.
            engine = fresh
            return fresh
        }
    }

    /**
     * Kills every engine process this app left behind — a crash leftover, or a
     * spawn from a build older than this fix. Identification is the command
     * line: only our own binary is matched (tor and hev-socks5 are different
     * binaries), our own pid is skipped, and other apps' processes are not
     * even readable on a hidepid device. SIGTERM gets a short grace before
     * SIGKILL so a mid-scan orphan cannot outlive the port wait below.
     */
    private suspend fun reapOrphanEngines() {
        val me = android.os.Process.myPid()
        val orphans = File("/proc").listFiles().orEmpty().mapNotNull { dir ->
            val pid = dir.name.toIntOrNull() ?: return@mapNotNull null
            if (pid == me) return@mapNotNull null
            val cmdline = runCatching { File(dir, "cmdline").readText() }.getOrNull()
                ?: return@mapNotNull null
            if (!cmdline.contains("libsoildtunnel-core.so")) return@mapNotNull null
            pid
        }
        if (orphans.isEmpty()) return
        orphans.forEach { pid ->
            DiagnosticsLog.w(TAG, "Reaping orphaned engine (pid=$pid)")
            runCatching { Os.kill(pid, OsConstants.SIGTERM) }
        }
        delay(ORPHAN_STOP_GRACE_MS)
        orphans.forEach { pid ->
            if (runCatching { Os.kill(pid, 0) }.isSuccess) {
                runCatching { Os.kill(pid, OsConstants.SIGKILL) }
            }
        }
    }

    /** Keeps the engine alive; retries with backoff if it dies. */
    private suspend fun superviseEngine(profile: ConnectionProfile) {
        var attempt = 0
        // Switches observed before supervision starts (initial onAvailable
        // storm right after registration) must not count as a network change.
        var lastHandledSwitch = System.currentTimeMillis()
        // Set once SOCKS opens under the current engine process; while it
        // never opened, the engine is still recovering and the connect
        // timeout (not the watchdog) owns the deadline.
        var socksOpened = false
        // Non-zero while the engine is rescanning after a migrate request:
        // if the tunnel has not come back by the deadline, the engine is
        // restarted instead of asking for yet another rescan.
        var recoveryDeadline = 0L
        // Gateway hops spent in the current dead episode; two hops that did
        // not buy a full healthy minute escalate to a cold engine restart.
        var migrateStreak = 0
        var healthyChecks = 0
        while (currentScopeActive()) {
            if (engine?.isAlive() == true) {
                attempt = 0
                // CPU FIX: the supervisor used to wake up every 2 s for
                // the ENTIRE lifetime of the tunnel just to ask "is the engine
                // still alive?" — 1,800 wake-ups per hour of a healthy,
                // otherwise idle connection, each one preventing the CPU from
                // settling into a deep idle state and quietly draining the
                // battery. Instead we now BLOCK on the process itself: the OS
                // wakes us the instant the engine exits and never before, so a
                // healthy tunnel costs exactly zero polling.
                engine?.awaitExit(WATCHDOG_INTERVAL_MS)
                val switched = networkChangedAt > lastHandledSwitch
                if (switched) lastHandledSwitch = networkChangedAt
                // STABILITY WATCHDOG (hardened): the engine process can
                // stay alive while its session silently dies -- the classic
                // "connected, but after a minute or two no site opens"
                // symptom. Probe end-to-end THROUGH the local SOCKS5 port and
                // restart the engine only on SUSTAINED failure; see
                // probeTunnelCycle for why the bar is deliberately high.
                if (engine?.isAlive() == true) {
                    if (probeTunnelCycle(tunSocksPort)) {
                        probeFailures = 0
                        socksOpened = true
                        recoveryDeadline = 0L
                        healthyChecks++
                        if (healthyChecks >= WATCHDOG_HEALTHY_CHECKS) migrateStreak = 0
                    } else if (chainTorUp && !TorManager.isAlive() && restoreChainTor(profile)) {
                        // The chain lost its tor hop while the engine still
                        // looked fine. Put tor back and give the tunnel a
                        // recovery window before judging it again.
                        probeFailures = 0
                        socksOpened = false
                        recoveryDeadline = System.currentTimeMillis() + profile.connectTimeoutMs()
                    } else if (switched) {
                        // Wi-Fi <-> mobile handover kills most QUIC/WG
                        // sessions outright, so a single failed probe after a
                        // switch means the tunnel is dead: skip the usual
                        // three-cycle wait and restart immediately.
                        DiagnosticsLog.w(TAG, "Network changed and the tunnel did not survive it -- fast restart.")
                        probeFailures = 0
                        recoveryDeadline = 0L
                        engine?.stop()
                    } else if (!socksOpened) {
                        // Still recovering: SOCKS never opened since the engine
                        // started or since the last migrate asked for a rescan,
                        // so there is nothing to declare dead -- until the
                        // recovery window runs out.
                        if (recoveryDeadline != 0L && System.currentTimeMillis() > recoveryDeadline) {
                            DiagnosticsLog.w(
                                TAG,
                                "Watchdog: no tunnel within the recovery window -- restarting the engine.",
                            )
                            recoveryDeadline = 0L
                            probeFailures = 0
                            migrateStreak = 0
                            engine?.stop()
                        }
                    } else {
                        if (PingMonitor.failStreak.value >= 5) {
                            PingMonitor.resetFailStreak()
                        }
                        healthyChecks = 0
                        probeFailures++
                        if (probeFailures >= WATCHDOG_FAIL_CYCLES ||
                            migrateStreak >= MAX_MIGRATES_PER_EPISODE
                        ) {
                            DiagnosticsLog.w(
                                TAG,
                                "Watchdog: no recovery after $migrateStreak gateway hop(s) and " +
                                    "$probeFailures failed check(s) -- restarting the engine.",
                            )
                            probeFailures = 0
                            migrateStreak = 0
                            engine?.stop()
                        } else {
                            // A failed check is already 27 s of dead tunnel across
                            // three resolvers: hop gateways ONCE, then wait out the
                            // recovery window for the rescan to bring the tunnel
                            // back. Asking again on every failed check used to
                            // stack teardown on teardown while the engine was
                            // already rescanning; a hop that buys no healthy
                            // minute escalates to the cold restart above.
                            requestEngineMigrate()
                            migrateStreak++
                            socksOpened = false
                            recoveryDeadline = System.currentTimeMillis() + profile.connectTimeoutMs()
                        }
                    }
                }
                continue
            }

            if (attempt >= maxRetries(profile)) {
                // KILL SWITCH : instead of tearing the VPN down and
                // leaking direct, engage the blackhole lockdown.
                if (profile.killSwitch || profile.strictKillSwitch) {
                    enterLockdown(profile)
                    return
                }
                throw IllegalStateException(getString(R.string.err_engine_died))
            }
            val backoff = BACKOFF[attempt.coerceAtMost(BACKOFF.size - 1)]
            attempt++
            SoildTunnelController.setState(ConnectionState.Reconnecting(attempt, maxRetries(profile)))
            updateNotification(getString(R.string.state_reconnecting))
            delay(backoff)

            spawnEngine(profile)
            socksOpened = false
            recoveryDeadline = 0L
            migrateStreak = 0
            healthyChecks = 0
            if (PortProbe.awaitOpen(SOCKS_HOST, SOCKS_PORT, profile.connectTimeoutMs()) { engine?.isAlive() == true }) {
                // Same gate as the initial connect: never claim Connected after
                // a silent engine restart until traffic really flows again.
                SoildTunnelController.setState(ConnectionState.Verifying)
                updateNotification(getString(R.string.state_verifying))
                if (runCatching { Diagnostics.run(port = tunSocksPort) }.getOrDefault(false)) {
                    attempt = 0
                    SoildTunnelController.setState(ConnectionState.Connected("$SOCKS_HOST:$SOCKS_PORT"))
                    updateNotification(getString(R.string.state_connected))
                } else {
                    DiagnosticsLog.w(TAG, "Self-test failed after engine restart — retrying.")
                    engine?.stop()
                }
            }
        }
    }

    private fun currentScopeActive(): Boolean = runJob?.isActive ?: false

    /** Watches for Wi-Fi <-> mobile handovers so the supervisor can react fast. */
    private fun registerNetworkWatch() {
        if (netCallback != null) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                networkChangedAt = System.currentTimeMillis()
            }

            override fun onLost(network: Network) {
                networkChangedAt = System.currentTimeMillis()
            }
        }
        runCatching { cm.registerNetworkCallback(NetworkRequest.Builder().build(), cb) }
            .onSuccess { netCallback = cb }
    }

    private fun unregisterNetworkWatch() {
        val cb = netCallback ?: return
        netCallback = null
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    /**
     * Checks a requested protocol chain and returns the profile the engine
     * and tor should actually run with. With the chain off the profile comes
     * back byte for byte identical, so an ordinary connect never enters a
     * different path.
     */
    private suspend fun prepareChain(requested: ConnectionProfile): ConnectionProfile {
        val chain = requested.chainMode
        if (chain == ChainMode.OFF) return requested
        if (requested.proxyMode) throw IllegalStateException(getString(R.string.err_chain_proxy))
        // Heavy mode picks its own path per rung — an engine rung under a
        // chain tor would fight the tor rungs it escalates into.
        if (requested.protocol == Protocol.HEAVY) {
            throw IllegalStateException(getString(R.string.err_chain_heavy))
        }
        if (requested.protocol == Protocol.TOR) {
            throw IllegalStateException(getString(R.string.err_chain_tor_over_tor))
        }
        // Config mode dials public nodes straight from its own daemon; a
        // chain would fight it the same way it fights tor-over-tor.
        if (requested.protocol == Protocol.CONFIG) {
            throw IllegalStateException(getString(R.string.err_chain_config))
        }

        if (chain == ChainMode.TOR_OVER_WARP) {
            // A bridge would dial the network itself and quietly skip the
            // engine, so tor enters straight through it instead.
            if (requested.torTransport != TorTransport.DIRECT) {
                DiagnosticsLog.i(TAG, "Chain: tor uses direct entry — bridges would bypass the tunnel.")
            }
            DiagnosticsLog.i(TAG, "Chain: tor riding the engine's SOCKS5 on $SOCKS_HOST:$SOCKS_PORT.")
            return requested.copy(torTransport = TorTransport.DIRECT)
        }

        // WARP over tor: tor is the outer hop, so the engine has to reach its
        // gateway through tor, and only transports that run over TCP can do it.
        val base = when {
            requested.protocol == Protocol.WIREGUARD ||
                requested.protocol == Protocol.TUIC ||
                (requested.protocol == Protocol.GOOL && requested.goolMode == GoolMode.CLASSIC) ->
                throw IllegalStateException(getString(R.string.err_chain_udp))
            requested.protocol == Protocol.AUTO -> requested.copy(protocol = Protocol.MASQUE)
            else -> requested
        }
        val normalised = base.copy(masqueHttp2 = true, soildMode = SoildMode.H2)
        startChainTor(normalised)
        return normalised
    }

    private suspend fun startChainTor(profile: ConnectionProfile) {
        TorManager.start(this, profile, onProgress = { percent, summary ->
            updateNotification(getString(R.string.tor_bootstrap, percent))
            DiagnosticsLog.i(TAG, "Chain tor bootstrap $percent% — $summary")
        })
        chainTorUp = true
        chainUpstream = "socks5://127.0.0.1:${TorManager.socksPort}"
        DiagnosticsLog.i(TAG, "Chain: engine will dial its gateway through $chainUpstream")
    }

    /**
     * Brings a chain's tor back after it died under a healthy-looking engine.
     * Tor-over-WARP only has to rebind its own port (the TUN follows it);
     * WARP-over-tor bakes tor's port into the engine's environment, so the
     * engine is dropped and the supervisor respawns it against the new one.
     */
    private suspend fun restoreChainTor(profile: ConnectionProfile): Boolean = runCatching {
        DiagnosticsLog.w(TAG, "Chain: tor died — restarting it.")
        TorManager.start(
            this,
            profile,
            onProgress = { percent, summary ->
                DiagnosticsLog.i(TAG, "Chain tor bootstrap $percent% — $summary")
            },
            keepExit = true,
        )
        if (profile.chainMode == ChainMode.TOR_OVER_WARP) {
            repointTunBridge(profile)
        } else {
            chainUpstream = "socks5://127.0.0.1:${TorManager.socksPort}"
            engine?.stop()
        }
        true
    }.getOrElse {
        DiagnosticsLog.e(TAG, "Chain: tor could not be restarted — ${it.message}")
        false
    }

    /** Drops chain ownership so the next teardown really kills tor. */
    private fun teardownChain() {
        chainTorUp = false
        chainUpstream = ""
    }

    /** Background extras the user switched on: idle noise and the cover listener. */
    private fun startExtras(profile: ConnectionProfile) {
        stopExtras()
        if (profile.decoyTraffic) {
            // Tor and Config modes have no engine on 1819, so their noise
            // has to ride the port their own daemon actually listens on.
            val socks = when (profile.protocol) {
                Protocol.TOR -> TorManager.socksPort
                Protocol.CONFIG -> XrayManager.SOCKS_PORT
                else -> SOCKS_PORT
            }
            extrasJob = scope.launch(Dispatchers.IO) { runCatching { DecoyTraffic.run(socks) } }
            DiagnosticsLog.i(TAG, "Decoy traffic on.")
        }
        if (profile.coverPort > 0 && CoverServer.start(profile.coverPort)) {
            DiagnosticsLog.i(TAG, "Cover listener on :${profile.coverPort}")
        }
    }

    private fun stopExtras() {
        extrasJob?.cancel()
        extrasJob = null
        runCatching { CoverServer.stop() }
    }

    private fun establishTun(profile: ConnectionProfile) {
        // User-tunable MTU (defaults to 1280 — safe for Iranian mobile/DPI).
        // Clamped to a sane range so a bad saved value can't break establish.
        val mtu = profile.mtu.coerceIn(576, 9000)
        val isV4 = profile.ipVersion == com.soildtunnel.app.model.IpVersion.V4 || profile.ipVersion == com.soildtunnel.app.model.IpVersion.BOTH
        val isV6 = profile.ipVersion == com.soildtunnel.app.model.IpVersion.V6 || profile.ipVersion == com.soildtunnel.app.model.IpVersion.BOTH
        val builder = Builder()
            .setSession("SoildTunnel")
            .setMtu(mtu)
            // The TUN addresses MUST match hev's tunnel.ipv4/ipv6 (see writeHevConfig).
            // Now tied to the IP version setting: V4 only gets v4, V6 only v6, BOTH gets both.
            .apply {
                if (isV4) addAddress(TunnelConfig.TUN_IPV4, TunnelConfig.TUN_IPV4_PREFIX)
                if (isV6) addAddress(TunnelConfig.TUN_IPV6, TunnelConfig.TUN_IPV6_PREFIX)
            }
            .apply { if (isV4) addRoute("0.0.0.0", 0) }

        // IPv6 route: only when the tunnel actually has an IPv6 address and leak
        // protection is on. This keeps V4-only truly v4-only, and V6/BOTH behave
        // as the user expects. Tor shares this path — with the flag on, v6 rides
        // through tor's SOCKS (tor picks an IPv6-capable exit); off stays v4-only.
        if (isV6 && profile.ipv6LeakProtection) {
            builder.addRoute("::", 0)
        }

        // KILL SWITCH : a blocking interface never falls back to
        // direct traffic while the tunnel is not forwarding.
        if (profile.killSwitch || profile.strictKillSwitch) {
            builder.setBlocking(true)
        }

        val dnsServers = when {
            isV4 && !isV6 -> TunnelConfig.DNS_SERVERS
            !isV4 && isV6 -> listOf("2606:4700:4700::1111", "2001:4860:4860::8888")
            else -> TunnelConfig.DNS_SERVERS + listOf("2606:4700:4700::1111", "2001:4860:4860::8888")
        }
        dnsServers.forEach { builder.addDnsServer(it) }

        // Split tunneling + loop prevention (keeps the engine's own traffic off
        // the TUN (in-process protect).
        applyAppFilter(builder, profile)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
        }

        tun = builder.establish()
            ?: throw IllegalStateException("Failed to establish the VPN interface")
        val tunLog = buildString {
            if (isV4) append("ipv4=${TunnelConfig.TUN_IPV4}/${TunnelConfig.TUN_IPV4_PREFIX} ")
            if (isV6) append("ipv6=${TunnelConfig.TUN_IPV6}/${TunnelConfig.TUN_IPV6_PREFIX} ")
            append("mtu=$mtu split=${profile.splitMode} apps=${profile.splitApps.size} dns=$dnsServers")
        }
        DiagnosticsLog.i(TAG, "TUN established: $tunLog")
    }

    /**
     * Applies the split-tunnel policy and always keeps the app's own engine
     * traffic off the TUN (loop prevention).
     *
     * - OFF     : everything routes through the VPN except our own package.
     * - INCLUDE : ONLY the chosen apps route through the VPN. Our own package is
     * implicitly excluded because it is never added to the allow-list.
     * - EXCLUDE : everything routes through the VPN except the chosen apps + us.
     */
    private fun applyAppFilter(builder: Builder, profile: ConnectionProfile) {
        val apps = profile.splitApps.filter { it.isNotBlank() && it != packageName }
        // Apps the per-network firewall is about have to sit INSIDE the TUN
        // for the filter bridge to be able to drop them; split mode would
        // otherwise hand them the direct path with working internet.
        val netBlocked = if (profile.netPolicy) NetworkPolicy.blockedHere(this, profile) else emptySet()
        when (profile.splitMode) {
            SplitMode.INCLUDE -> {
                if (apps.isEmpty() && netBlocked.isEmpty()) {
                    // Nothing selected -> fall back to OFF so we don't build a
                    // tunnel that carries no traffic at all.
                    safeDisallow(builder, packageName)
                    return
                }
                apps.forEach { safeAllow(builder, it) }
                netBlocked.forEach { safeAllow(builder, it) }
            }
            SplitMode.EXCLUDE -> {
                safeDisallow(builder, packageName)
                // Blocked apps must stay INSIDE the TUN so the filter bridge
                // can drop their traffic; excluding them would give them
                // direct internet instead of none.
                apps.filter { it !in profile.blockedApps && it !in netBlocked }
                    .forEach { safeDisallow(builder, it) }
            }
            SplitMode.OFF -> safeDisallow(builder, packageName)
        }
    }

    private fun safeAllow(builder: Builder, pkg: String) {
        try {
            builder.addAllowedApplication(pkg)
        } catch (_: Exception) {
            DiagnosticsLog.w(TAG, "addAllowedApplication failed for $pkg (not installed?)")
        }
    }

    private fun safeDisallow(builder: Builder, pkg: String) {
        try {
            builder.addDisallowedApplication(pkg)
        } catch (_: Exception) {
            if (pkg != packageName) DiagnosticsLog.w(TAG, "addDisallowedApplication failed for $pkg")
        }
    }

    private fun startTun2Socks(profile: ConnectionProfile, socksPort: Int = SOCKS_PORT) {
        // Tor mode always rides the userspace bridge, even with no blocked
        // apps: hev forwards UDP through SOCKS5 UDP ASSOCIATE, which tor
        // does not implement, so DNS would silently die on the hev path.
        // The bridge answers DNS through tor's own resolver instead.
        // Tor-over-WARP puts tor behind the TUN, so it needs the same bridge.
        val torMode = profile.protocol == Protocol.TOR || profile.chainMode == ChainMode.TOR_OVER_WARP
        // Config mode sits on Xray's own fixed loopback port, not the
        // engine's 1819 — the port stays put across config rotations, so
        // the bridge never needs re-pointing.
        val configMode = profile.protocol == Protocol.CONFIG
        val targetPort = if (configMode) XrayManager.SOCKS_PORT else socksPort
        if (torMode || profile.blockedApps.isNotEmpty() || profile.netPolicy) {
            // PER-APP BLOCKING : hev-socks5-tunnel cannot filter per
            // UID, so a userspace filter bridge (merged into SoildTunnel's
            // SocksTunBridge) reads the TUN itself, resolves each flow's
            // owning app and drops blocked apps' packets. It is activated
            // ONLY when blocking is configured; the battle-tested hev path
            // below stays the default for everyone else.
            val pfd = tun ?: throw IllegalStateException("TUN descriptor is null")
            val bridgePort = if (torMode) TorManager.socksPort else targetPort
            val bridge = SocksTunBridge(
                vpnService = this,
                tunDescriptor = pfd,
                socksHost = SOCKS_HOST,
                socksPort = bridgePort,
                mtu = profile.mtu.coerceIn(576, 9000),
                blockedPackagesProvider = {
                    profile.blockedApps.toSet() +
                        NetworkPolicy.blockedHere(this@SoildTunnelVpnService, profile)
                },
                routingEngine = RoutingEngine(emptyList()),
                torMode = torMode,
                torDnsPort = TorManager.dnsPort,
            )
            DiagnosticsLog.i(
                TAG,
                "Starting userspace filter bridge " +
                    "(blocked apps=${profile.blockedApps.size}, " +
                    "network firewall=${if (profile.netPolicy) NetworkPolicy.blockedHere(this, profile).size else 0})",
            )
            bridge.start()
            tunBridge = bridge
            tunBridgePort = bridgePort
            tunSocksPort = bridgePort
            return
        }
        val config = writeHevConfig(profile.mtu.coerceIn(576, 9000), targetPort)
        // Use the LIVE fd of the ParcelFileDescriptor (do NOT detach): hev uses it
        // while running and we close the pfd ourselves on teardown. The fd is only
        // valid inside THIS process, which is exactly why hev must run in-process.
        val fd = tun?.fd ?: throw IllegalStateException("TUN descriptor is null")
        DiagnosticsLog.i(TAG, "Starting hev-socks5-tunnel in-process (fd=$fd)")
        HevTunnel.start(config.absolutePath, fd)
        tunnelStarted = true
        tunSocksPort = targetPort
    }

    /**
     * Writes the hev-socks5-tunnel config in the proven production shape.
     *
     * The critical difference from the previous (broken) version is the
     * `tunnel.ipv4` / `tunnel.ipv6` fields. hev configures its internal lwIP
     * netif from these; without them packets are pulled off the TUN fd but have
     * nowhere to be routed, so the tunnel "connects" but no site ever loads.
     * These MUST equal the VpnService addAddress values.
     */
    private fun writeHevConfig(mtu: Int, socksPort: Int = SOCKS_PORT): File {
        // Must mirror establishTun: only the address families the TUN actually has.
        val isV4 = lastProfile?.ipVersion == com.soildtunnel.app.model.IpVersion.V4 || lastProfile?.ipVersion == com.soildtunnel.app.model.IpVersion.BOTH
        val isV6 = lastProfile?.ipVersion == com.soildtunnel.app.model.IpVersion.V6 || lastProfile?.ipVersion == com.soildtunnel.app.model.IpVersion.BOTH
        val file = File(filesDir, "hev.yaml")
        val yaml = buildString {
            appendLine("tunnel:")
            appendLine("  mtu: $mtu")
            if (isV4) appendLine("  ipv4: ${TunnelConfig.TUN_IPV4}")
            if (isV6) appendLine("  ipv6: '${TunnelConfig.TUN_IPV6}'")
            if (!isV4 && !isV6) appendLine("  ipv4: ${TunnelConfig.TUN_IPV4}")
            appendLine("socks5:")
            appendLine("  address: $SOCKS_HOST")
            appendLine("  port: $socksPort")
            appendLine("  udp: 'udp'")
            appendLine("misc:")
            appendLine("  task-stack-size: 86016")
            appendLine("  connect-timeout: 5000")
            appendLine("  #  stability: the old 60s idle timeout killed long-lived")
            appendLine("  # sessions (\"works 1-2 minutes, then no site opens\").")
            appendLine("  tcp-read-write-timeout: 300000")
            appendLine("  udp-read-write-timeout: 120000")
            appendLine("  log-level: warn")
        }
        file.writeText(yaml)
        DiagnosticsLog.i(TAG, "hev.yaml written:\n$yaml")
        return file
    }

    private fun stopEverything() {
        SoildTunnelController.setState(ConnectionState.Disconnecting)
        updateNotification(getString(R.string.state_disconnecting))
        UsageStore.endSession()
        unregisterNetworkWatch()
        teardownChain()
        stopExtras()
        val job = runJob
        runJob = null
        // DISCONNECT MUST BE INSTANT. Order matters:
        // 1. cancel the session coroutine (does not wait for it),
        // 2. kill the natives right away — this is what actually makes the
        // tunnel stop, and it also unblocks any wait the session
        // coroutine is parked in,
        // 3. flip the UI to Idle and drop the foreground notification,
        // 4. only THEN join the finished coroutine, off the critical path.
        // The previous order (join → cleanup) made the button sit on
        // "Disconnecting…" for as long as the supervisor's engine wait had
        // left to run — up to a full minute.
        job?.cancel()
        stopJob = scope.launch(Dispatchers.IO) {
            cleanupNativeOnly()
            // STALE-CIRCLES FIX (part 2): clear the finished session's results
            // right at disconnect, so the panel never carries green circles
            // from a dead session into the next connect.
            Diagnostics.resetChecks()
            EngineMeta.reset()
            SoildTunnelController.setState(ConnectionState.Idle)
            SoildTunnelTileService.requestUpdate(this@SoildTunnelVpnService)
            stopForegroundCompat()
            stopSelf()
            job?.join()
        }
    }

    /** Max automatic engine restarts (Smart Reconnect, ). */
    private fun maxRetries(profile: ConnectionProfile): Int =
        if (profile.smartReconnect) profile.reconnectRetryLimit.coerceIn(1, 50) else 50

    /**
     * WATCHDOG PROBE, hardened (periodic-outage root-cause fix).
     *
     * The old probe was a single TCP connect to .1:53 with a 5 s
     * timeout. On high-RTT, lossy links (the tunnel's own baseline RTT is
     * 350-550 ms and DPI throttling causes multi-second UDP stalls that heal
     * by themselves) that lone probe fails SPURIOUSLY -- two unlucky probes
     * 30 s apart were enough to kill a perfectly healthy engine and force a
     * full endpoint rescan, which is itself a 30-90 s total outage. The cure
     * had become the disease: the periodic "no site opens, then it works
     * again" the user saw every few minutes was the watchdog restarting a
     * tunnel that was only briefly stalled.
     *
     * A check now only counts as failed when THREE attempts in a row --
     * spread over three different anycast resolvers, 8 s timeout each, 1.5 s
     * apart -- all fail. The first failed check requests a gateway migrate
     * (every engine protocol reads the hint, gool included) and opens a
     * recovery window sized by the connect timeout; only if the rescan does
     * not bring the tunnel back inside that window is the engine restarted.
     * One migrate per dead episode: asking on every failed check stacked
     * teardown on teardown while the engine was still rescanning, which is
     * exactly the flapping the user saw.
     */
    private fun requestEngineMigrate() {
        val wrote = runCatching {
            File(filesDir, "soildtunnel-migrate.hint").writeText("1")
        }.isSuccess
        if (wrote) DiagnosticsLog.w(TAG, "Tunnel degrading — asked the engine to migrate.")
    }

    private suspend fun probeTunnelCycle(port: Int = SOCKS_PORT): Boolean {
        repeat(PROBE_ATTEMPTS) { attempt ->
            if (probeTunnelOnce(PROBE_TARGETS[attempt % PROBE_TARGETS.size], port)) return true
            if (attempt < PROBE_ATTEMPTS - 1) delay(PROBE_RETRY_GAP_MS)
        }
        return false
    }

    /** Single TCP connect to [target] ("host:port") THROUGH the local SOCKS5 listener. */
    private fun probeTunnelOnce(target: String, port: Int = SOCKS_PORT): Boolean = runCatching {
        val proxy = java.net.Proxy(
            java.net.Proxy.Type.SOCKS,
            java.net.InetSocketAddress(SOCKS_HOST, port),
        )
        java.net.Socket(proxy).use {
            it.connect(
                java.net.InetSocketAddress(target.substringBefore(':'), target.substringAfter(':').toInt()),
                PROBE_TIMEOUT_MS,
            )
        }
        true
    }.getOrDefault(false)

    /**
     * KILL SWITCH lockdown: stop the engine and the forwarder but
     * KEEP a blocking full-tunnel TUN up, so every packet is blackholed
     * instead of leaking direct. The service stays foreground; connecting
     * again or disconnecting lifts the lockdown.
     */
    private fun enterLockdown(profile: ConnectionProfile) {
        val job = runJob
        runJob = null
        job?.cancel()
        stopJob = scope.launch(Dispatchers.IO) {
            teardownChain()
            stopExtras()
            cleanupForwardingOnly()
            ensureLockdownTun(profile)
            lockdownTunActive = true
            Diagnostics.resetChecks()
            EngineMeta.reset()
            SoildTunnelController.setState(ConnectionState.Error(getString(R.string.state_killswitch)))
            updateNotification(getString(R.string.state_killswitch))
            SoildTunnelTileService.requestUpdate(this@SoildTunnelVpnService)
            job?.join()
        }
    }

    /** Stops sharing, the forwarder, tor and the engine but deliberately KEEPS [tun]. */
    private fun cleanupForwardingOnly() {
        try {
            ShareBridge.stop()
        } catch (_: Throwable) {
        }
        runCatching { TorManager.stop() }
        runCatching { XrayManager.stop() }
        tunBridge?.let { runCatching { it.stop() } }
        tunBridge = null
        if (tunnelStarted) {
            try {
                HevTunnel.stop()
            } catch (_: Throwable) {
            }
            tunnelStarted = false
        }
        synchronized(engineLock) {
            try {
                engine?.stop()
            } catch (_: Throwable) {
            }
            engine = null
        }
    }

    /** (Re)builds the TUN as a full-tunnel blackhole: routes everything, reads nothing. */
    private fun ensureLockdownTun(profile: ConnectionProfile) {
        runCatching { tun?.close() }
        tun = null
        val builder = Builder()
            .setSession("SoildTunnel KillSwitch")
            .setMtu(profile.mtu.coerceIn(576, 9000))
            .addAddress(TunnelConfig.TUN_IPV4, TunnelConfig.TUN_IPV4_PREFIX)
            .addRoute("0.0.0.0", 0)
            .setBlocking(true)
        if (profile.ipv6LeakProtection) {
            builder.addAddress(TunnelConfig.TUN_IPV6, TunnelConfig.TUN_IPV6_PREFIX)
            builder.addRoute("::", 0)
        }
        tun = runCatching { builder.establish() }.getOrNull()
    }

    private fun cleanupNativeOnly() {
        // Stop sharing first: without the tunnel the bridge would leak direct.
        try {
            ShareBridge.stop()
        } catch (_: Throwable) {
        }
        stopExtras()
        // A chain's tor outlives a single engine attempt on purpose: the next
        // attempt reuses it instead of paying for another bootstrap.
        if (!chainTorUp) runCatching { TorManager.stop() }
        runCatching { XrayManager.stop() }
        tunBridge?.let { runCatching { it.stop() } }
        tunBridge = null
        if (tunnelStarted) {
            try {
                HevTunnel.stop()
            } catch (_: Throwable) {
            }
            tunnelStarted = false
        }
        synchronized(engineLock) {
            try {
                engine?.stop()
            } catch (_: Throwable) {
            }
            engine = null
        }
        try {
            tun?.close()
        } catch (_: Throwable) {
        }
        tun = null
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    override fun onRevoke() {
        stopEverything()
        super.onRevoke()
    }

    override fun onDestroy() {
        runJob?.cancel()
        UsageStore.endSession()
        unregisterNetworkWatch()
        teardownChain()
        stopExtras()
        cleanupNativeOnly()
        scope.coroutineContext[Job]?.cancel()
        super.onDestroy()
    }

    private fun buildNotification(text: String): android.app.Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val disconnectIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, SoildTunnelVpnService::class.java).apply { action = ACTION_DISCONNECT },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, SoildTunnelApp.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.state_disconnecting), disconnectIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(android.app.NotificationManager::class.java)
        manager.notify(NOTIF_ID, buildNotification(text))
        // Keep the Quick Settings tile in sync with every state transition.
        SoildTunnelTileService.requestUpdate(this)
        // Keep the home-screen widget (feature merge) in sync too.
        // Cheap: returns immediately when no widget is placed.
        SoildTunnelWidgetProvider.updateAllWidgets(this)
    }

    companion object {
        const val ACTION_CONNECT = "com.soildtunnel.app.CONNECT"
        const val ACTION_DISCONNECT = "com.soildtunnel.app.DISCONNECT"
        const val EXTRA_PROFILE = "profile"

        private const val NOTIF_ID = 0x4145
        private const val TAG = "vpn"
        private const val SOCKS_HOST = TunnelConfig.SOCKS_HOST
        private const val SOCKS_PORT = TunnelConfig.SOCKS_PORT
        private const val MTU = TunnelConfig.MTU
        private const val MAX_RETRIES = 3
        private val BACKOFF = longArrayOf(2000L, 5000L, 10000L)

        /**
         * Upper bound for one blocking wait on the engine process.
         * The supervisor no longer polls; it parks on the process itself and
         * only wakes up this often to re-check its own cancellation state.
         */
        private const val SUPERVISOR_WAIT_MS = 60_000L

        /** Watchdog probe cadence while the tunnel is up (halved from 30 s so a dead tunnel is caught in ~45 s). */
        private const val WATCHDOG_INTERVAL_MS = 15_000L

        /**
         * Consecutive failed checks before the engine is restarted (hardening):
         * three failed checks = 80 s+ of proven dead tunnel, so only a
         * genuinely dead session is restarted.
         */
        private const val WATCHDOG_FAIL_CYCLES = 3

        /** Config-list passes with no healthy entry before the session gives up. */
        private const val CONFIG_ROTATION_GIVE_UP = 3

        /**
         * Budget Config mode gives the full self-test per candidate: the fast
         * SOCKS probe already filtered the obviously dead nodes, so a second
         * that fails here is dead too and must not hold the list for the
         * engine's 90-second cold-start window.
         */
        private const val CONFIG_DIAGNOSTIC_GRACE_MS = 10_000L

        /** Passing checks (~1 min) that must hold before the migrate ladder resets. */
        private const val WATCHDOG_HEALTHY_CHECKS = 3

        /**
         * Gateway hops allowed per dead episode before the engine is instead
         * cold-restarted: if two hops in a row did not keep the tunnel alive
         * for a full healthy minute, the session/identity is the suspect, not
         * the edges.
         */
        private const val MAX_MIGRATES_PER_EPISODE = 2

        /**
         * Attempts per watchdog check, rotating over anycast resolvers so one
         * blocked or slow target can never fake a dead tunnel (fix).
         */
        private const val PROBE_ATTEMPTS = 3
        private val PROBE_TARGETS = arrayOf("1.1.1.1:53", "1.0.0.1:53", "9.9.9.9:53")
        private const val PROBE_TIMEOUT_MS = 8_000
        private const val PROBE_RETRY_GAP_MS = 1_500L

        /**
         * How long to wait for the previous engine to release the local SOCKS5
         * port before starting a new one (protocol-switch fix).
         */
        private const val PORT_RELEASE_WAIT_MS = 3_000L

        /** Grace an orphaned engine gets to honor SIGTERM before SIGKILL. */
        private const val ORPHAN_STOP_GRACE_MS = 500L

        /**
         * Cap for the FIRST attempt of a hand-picked protocol, so a throttled
         * network cannot hold the user on "Connecting" for the whole scan
         * budget before the hardened second pass is even tried.
         */
        private const val FIRST_PASS_MAX_MS = 75_000L
        private const val GOOL_CARRIED_EXTRA_MS = 60_000L
    }
}
