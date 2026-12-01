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
    private const val PROBE_TIMEOUT_MS = 5_000

    private val lock = Any()
    private var process: Process? = null

    @Volatile
    private var running = false

    fun isAlive(): Boolean = running && process?.isAlive == true

    /**
     * Spawns xray for one config and waits until the local SOCKS port
     * answers. A config Xray rejects kills the process during that wait,
     * which is how a broken entry is told apart from a slow one.
     */
    suspend fun start(context: Context, config: FreeConfig): Unit = withContext(Dispatchers.IO) {
        stop()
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

        // Drain stdout so a full pipe never blocks xray; lines land in the
        // in-app diagnostics panel only (release logcat stays clean, same
        // policy as the engine).
        Thread({
            try {
                proc.inputStream.bufferedReader().useLines { lines ->
                    lines.forEach { DiagnosticsLog.d(TAG, it) }
                }
            } catch (_: Exception) {
            } finally {
                DiagnosticsLog.w(TAG, "xray output stream closed.")
            }
        }, "xray-log").apply { isDaemon = true }.start()

        DiagnosticsLog.i(TAG, "Spawned for ${config.type} ${config.host}:${config.port}")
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
    }

    /**
     * Cheap end-to-end liveness check: a SOCKS5 CONNECT through Xray to a
     * stable public host. The reply only arrives once Xray has opened the
     * real upstream connection, so success means the node actually routes
     * traffic — unlike the local port, which answers even for dead nodes.
     */
    fun probe(timeoutMs: Int = PROBE_TIMEOUT_MS): Boolean {
        return try {
            Socket().use { socket ->
                socket.soTimeout = timeoutMs
                socket.connect(InetSocketAddress("127.0.0.1", SOCKS_PORT), timeoutMs)
                val out = socket.getOutputStream()
                val input = socket.getInputStream()
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val greet = readFully(input, 2)
                if (greet[0] != 0x05.toByte() || greet[1] != 0x00.toByte()) return false
                val host = "www.gstatic.com"
                // Exactly 6 + len bytes: an oversized backing array would ship a
                // stray trailing byte the server reads as the next request.
                val request = ByteBuffer.allocate(6 + host.length).apply {
                    put(0x05)
                    put(0x01)
                    put(0x00)
                    put(0x03)
                    put(host.length.toByte())
                    put(host.toByteArray(Charsets.US_ASCII))
                    putShort(443.toShort())
                }.array()
                out.write(request)
                out.flush()
                val reply = readFully(input, 4)
                reply[0] == 0x05.toByte() && reply[1] == 0x00.toByte()
            }
        } catch (_: Exception) {
            false
        }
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

    /** Blocks until xray exits or [timeoutMs] elapses; true when it exited. */
    suspend fun awaitExit(timeoutMs: Long): Boolean =
        runCatching {
            runInterruptible(Dispatchers.IO) {
                synchronized(lock) { process }?.waitFor(timeoutMs, TimeUnit.MILLISECONDS) ?: true
            }
        }.getOrDefault(false)

    /** Stops xray and waits for the OS to reap it, so the port is really free. */
    fun stop() {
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
            }
        }
    }
}
