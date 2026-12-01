package com.soildtunnel.app.core

import android.content.Context
import com.soildtunnel.app.R
import java.io.File
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/**
 * Owns the Xray child process behind Protocol.CONFIG. Same shape as the
 * engine and tor daemons: the binary ships in jniLibs as libxray.so, gets
 * extracted to nativeLibraryDir with the exec bit, and is spawned with the
 * generated JSON config. The local SOCKS port is fixed (never the engine's
 * 1819), so the TUN bridge can stay pointed at it across config rotations.
 */
object XrayManager {

    /** Local SOCKS5 Xray listens on; the TUN bridge forwards here. */
    const val SOCKS_PORT = 1820

    private const val TAG = "xray"
    private const val START_TIMEOUT_MS = 10_000L
    private const val GRACEFUL_EXIT_MS = 500L
    private const val REAP_MS = 250L
    private const val PORT_RELEASE_TIMEOUT_MS = 1_500L
    // Two targets, so a dead node must not burn more than ~8 s of the
    // candidate budget before the list moves on.
    private const val PROBE_TIMEOUT_MS = 4_000

    /**
     * Plain HTTP targets. Port 80 on the second, because a node that only
     * carries web traffic still answers there while some exits refuse 443
     * to anything but a TLS handshake.
     */
    private val PROBE_TARGETS = listOf("1.1.1.1" to 443, "www.gstatic.com" to 80)

    private val lock = Any()
    private var process: Process? = null

    @Volatile
    private var running = false

    /** Set only by [stop], so an exit we did not ask for can be reported. */
    @Volatile
    private var stopRequested = false

    fun isAlive(): Boolean = running && process?.isAlive == true

    /**
     * Spawns xray for one config and waits until the local SOCKS port
     * answers. A config Xray rejects kills the process during that wait,
     * which is how a broken entry is told apart from a slow one.
     */
    suspend fun start(context: Context, config: FreeConfig): Unit = withContext(Dispatchers.IO) {
        stop()
        awaitPortFree()
        val bin = File(context.applicationInfo.nativeLibraryDir, "libxray.so")
        if (!bin.exists()) {
            throw IllegalStateException("Xray binary missing: ${bin.absolutePath}")
        }
        runCatching { bin.setExecutable(true) }

        val dir = File(context.filesDir, "xray").apply { mkdirs() }
        val conf = File(dir, "config.json")
        conf.writeText(XrayConfig.fullConfig(config.outbound, SOCKS_PORT))

        val proc = ProcessBuilder(bin.absolutePath, "run", "-c", conf.absolutePath)
            .directory(dir)
            .redirectErrorStream(true)
            .apply {
                environment()["HOME"] = dir.absolutePath
                environment()["TMPDIR"] = context.filesDir.absolutePath
            }
            .start()
        synchronized(lock) { process = proc }
        running = true
        stopRequested = false

        // Drain stdout so a full pipe never blocks xray; lines land in the
        // in-app diagnostics panel only (release logcat stays clean, same
        // policy as the engine). Xray reports a rejected config as an
        // [Error] line, and that is the one line a reader must not miss
        // among the deprecation warnings, so it is raised to error level.
        Thread({
            try {
                proc.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { line ->
                        if (line.contains("[Error]")) {
                            DiagnosticsLog.e(TAG, line)
                        } else {
                            DiagnosticsLog.d(TAG, line)
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                // Distinguishes "xray died under us" from "we stopped it":
                // a spontaneous exit is a bug or a crash, not a dead node.
                val code = runCatching { proc.waitFor() }.getOrDefault(-1)
                if (stopRequested) {
                    DiagnosticsLog.d(TAG, "xray stopped (exit $code)")
                } else {
                    DiagnosticsLog.e(TAG, "xray EXITED ON ITS OWN (exit $code)")
                }
            }
        }, "xray-log").apply { isDaemon = true }.start()

        DiagnosticsLog.i(TAG, "Spawned for ${config.type} ${config.host}:${config.port}")
        val waitStart = System.currentTimeMillis()
        val up = PortProbe.awaitOpen(
            "127.0.0.1",
            SOCKS_PORT,
            START_TIMEOUT_MS,
            isEngineAlive = { isAlive() },
        )
        if (!up) {
            stop()
            throw IllegalStateException(context.getString(R.string.err_config_start))
        }
        // The port can answer while the previous instance is still letting go
        // of it; only our own child being alive proves this spawn is the one
        // listening.
        if (!isAlive()) {
            stop()
            throw IllegalStateException(context.getString(R.string.err_config_start))
        }
        DiagnosticsLog.d(
            TAG,
            "port ${SOCKS_PORT} open after ${System.currentTimeMillis() - waitStart}ms, " +
                "alive=${isAlive()}",
        )
    }

    /**
     * Cheap end-to-end liveness check: a SOCKS5 CONNECT through Xray to a
     * stable public host, then a plain HTTP request over that tunnel.
     *
     * The request is the point. Xray answers CONNECT the moment it accepts
     * the request, before the outbound has even been dialled, so the reply
     * byte reads "open" for a node that is long dead — only bytes coming
     * back prove the node still carries traffic. Two targets, so a single
     * filtered host does not fail a working node.
     */
    fun probe(timeoutMs: Int = PROBE_TIMEOUT_MS): Boolean =
        PROBE_TARGETS.any { (host, port) -> probeOnce(host, port, timeoutMs) }

    private fun probeOnce(host: String, port: Int, timeoutMs: Int): Boolean {
        val t0 = System.currentTimeMillis()
        fun since() = "${System.currentTimeMillis() - t0}ms"
        return try {
            Socket().use { socket ->
                socket.soTimeout = timeoutMs
                try {
                    socket.connect(InetSocketAddress("127.0.0.1", SOCKS_PORT), timeoutMs)
                } catch (e: Exception) {
                    DiagnosticsLog.w(TAG, "probe[$host]: connect to :$SOCKS_PORT failed after ${since()} (${e.message})")
                    return false
                }
                val out = socket.getOutputStream()
                val input = socket.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val greet = readFully(input, 2)
                if (greet[0] != 0x05.toByte() || greet[1] != 0x00.toByte()) {
                    DiagnosticsLog.w(TAG, "probe[$host]: bad greeting ${hex(greet)} after ${since()}")
                    return false
                }
                // VER, CMD, RSV, ATYP, addr length, address, port — 5 + addr + 2.
                // Sized exactly, since a backing array any larger ships a stray
                // trailing byte the server reads as the next request.
                val hostBytes = host.toByteArray(Charsets.US_ASCII)
                val request = ByteBuffer.allocate(7 + hostBytes.size).apply {
                    put(0x05)
                    put(0x01)
                    put(0x00)
                    put(0x03)
                    put(hostBytes.size.toByte())
                    put(hostBytes)
                    putShort(port.toShort())
                }.array()
                out.write(request)
                out.flush()
                val reply = readSocksReply(input)
                if (reply.size < 4 || reply[0] != 0x05.toByte() || reply[1] != 0x00.toByte()) {
                    // 1 = general failure, 2 = not allowed, 3 = network,
                    // 4 = host unreachable, 5 = refused.
                    DiagnosticsLog.w(TAG, "probe[$host]: CONNECT refused (${hex(reply)}) after ${since()}")
                    return false
                }

                // From here the tunnel itself is the only thing being tested.
                out.write(
                    "GET / HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n\r\n"
                        .toByteArray(Charsets.US_ASCII),
                )
                out.flush()
                val head = readHead(input, 5)
                val ok = head.size == 5 && String(head, Charsets.US_ASCII) == "HTTP/"
                if (ok) {
                    DiagnosticsLog.d(TAG, "probe[$host]: traffic returned after ${since()}")
                } else {
                    DiagnosticsLog.w(
                        TAG,
                        "probe[$host]: no data came back through the tunnel after ${since()}",
                    )
                }
                ok
            }
        } catch (e: Exception) {
            DiagnosticsLog.w(TAG, "probe[$host]: ${e.javaClass.simpleName} after ${since()} (${e.message})")
            false
        }
    }

    private fun hex(bytes: ByteArray): String =
        bytes.joinToString("") { "%02x".format(it) }

    /** Reads up to [count] bytes, stopping at EOF instead of throwing. */
    private fun readHead(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = try {
                input.read(buf, offset, count - offset)
            } catch (_: Exception) {
                -1
            }
            if (n <= 0) break
            offset += n
        }
        return buf.copyOf(offset)
    }

    private fun readFully(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(buf, offset, count - offset)
            if (n < 0) throw java.io.EOFException("short read")
            offset += n
        }
        return buf
    }

    /**
     * A SOCKS5 reply is 4 bytes plus an address of its own length, and every
     * byte of it has to be consumed — the bytes left behind are read as the
     * first record of whatever protocol follows and break its handshake.
     */
    private fun readSocksReply(input: InputStream): ByteArray {
        val head = readFully(input, 4)
        val extra = when (head[3].toInt() and 0xff) {
            0x01 -> 4 + 2
            0x04 -> 16 + 2
            0x03 -> (readFully(input, 1)[0].toInt() and 0xff) + 2
            else -> 0
        }
        return if (extra > 0) head + readFully(input, extra) else head
    }

    /** Blocks until xray exits or [timeoutMs] elapses; true when it exited. */
    suspend fun awaitExit(timeoutMs: Long): Boolean =
        runCatching {
            runInterruptible(Dispatchers.IO) {
                synchronized(lock) { process }?.waitFor(timeoutMs, TimeUnit.MILLISECONDS) ?: true
            }
        }.getOrDefault(false)

    /** Stops xray and waits for the OS to reap it, so the port is really free. */
    fun stop() {
        stopRequested = true
        running = false
        val proc = synchronized(lock) {
            val p = process
            process = null
            p
        } ?: return
        runCatching {
            proc.destroy()
            if (!proc.waitFor(GRACEFUL_EXIT_MS, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly()
                proc.waitFor(REAP_MS, TimeUnit.MILLISECONDS)
            }
        }
    }

    /**
     * Waits until nothing answers on [SOCKS_PORT] any more. destroyForcibly
     * returns before the kernel drops the listener, and a fresh spawn that
     * loses that race binds nothing while the dying socket still answers —
     * the next probe then fails in milliseconds against a process that is
     * already gone. Paid once per spawn, on the IO dispatcher, instead of
     * once per probe.
     */
    private fun awaitPortFree() {
        val deadline = System.currentTimeMillis() + PORT_RELEASE_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            if (!PortProbe.isOpen("127.0.0.1", SOCKS_PORT, timeoutMs = 200)) return
            Thread.sleep(50)
        }
        DiagnosticsLog.w(TAG, "port ${SOCKS_PORT} still held after stop.")
    }
}
