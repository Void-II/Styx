package com.styx.app.core

import android.content.Context
import com.styx.app.model.ConnPhase
import com.styx.app.model.Method
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket

interface ConnectionEngine {
    suspend fun start(plan: ConnectPlan, tunFd: Int)
    suspend fun stop()
    val running: Boolean
}

/**
 * Process-wide hand-off between the UI/state layer and [com.styx.app.service.StyxVpnService].
 * The plan travels through here instead of intent extras because it is not
 * Parcelable and the service is started in-process.
 */
object EngineHolder {
    /** Plan the service should start with on ACTION_START. */
    @Volatile var pendingPlan: ConnectPlan? = null

    /** Plan of the currently running (or last attempted) connection. */
    @Volatile var plan: ConnectPlan? = null

    @Volatile var engine: CoreEngine? = null

    /** Phase changes from the service/engine. May be called off the main thread. */
    @Volatile var onState: ((ConnPhase, String) -> Unit)? = null

    /** Log sink: (tag, line). May be called off the main thread. */
    @Volatile var log: ((String, String) -> Unit)? = null
}

/**
 * Runs the three cores:
 *  - Xray in-process via the libv2ray AAR; it owns the TUN fd once started.
 *  - Aether (WARP) and Psiphon as child processes from the native library
 *    directory (libaether.so / libpsiphon.so, executed as binaries).
 *
 * Start order per method (each step waits for the core's socks port before
 * the next core that dials it):
 *  - VLESS:         Xray
 *  - PSIPHON_VLESS: Xray (chain-in for Psiphon), then Psiphon
 *  - WARP_*:        Aether, then Xray
 *  - PSIPHON_WARP:  Aether, Psiphon, then Xray
 */
class CoreEngine(
    context: Context,
    private val log: (String, String) -> Unit,
) : ConnectionEngine {

    private val appContext: Context = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pumpJobs = mutableListOf<Job>()

    @Volatile
    override var running: Boolean = false
        private set

    @Volatile
    private var controller: CoreController? = null

    @Volatile
    private var aetherProcess: Process? = null

    @Volatile
    private var psiphonProcess: Process? = null

    @Volatile
    private var currentPlan: ConnectPlan? = null

    override suspend fun start(plan: ConnectPlan, tunFd: Int) {
        withContext(Dispatchers.IO) {
            if (running) stopLocked()
            currentPlan = plan
            // Set before starting cores so the process watcher reports a core
            // that dies mid-start; cleared again by stopLocked on failure.
            running = true
            try {
                when (plan.method) {
                    Method.VLESS -> {
                        startXray(plan, tunFd)
                    }
                    Method.PSIPHON_VLESS -> {
                        startXray(plan, tunFd)
                        startPsiphon(plan)
                        waitForSocksPort(Ports.PSIPHON, PSIPHON_TIMEOUT_MS, psiphonProcess, "psiphon")
                    }
                    Method.WARP_WG, Method.WARP_MASQUE -> {
                        startAether(plan)
                        waitForSocksPort(Ports.AETHER, AETHER_TIMEOUT_MS, aetherProcess, "aether")
                        startXray(plan, tunFd)
                    }
                    Method.PSIPHON_WARP, Method.PSIPHON_MASQUE -> {
                        startAether(plan)
                        waitForSocksPort(Ports.AETHER, AETHER_TIMEOUT_MS, aetherProcess, "aether")
                        startPsiphon(plan)
                        waitForSocksPort(Ports.PSIPHON, PSIPHON_TIMEOUT_MS, psiphonProcess, "psiphon")
                        startXray(plan, tunFd)
                    }
                }
                running = true
                log("engine", "started ${plan.method.title}")
            } catch (e: Exception) {
                log("engine", "start failed: ${e.message}")
                runCatching { stopLocked() }
                throw e
            }
        }
    }

    override suspend fun stop() {
        withContext(Dispatchers.IO) { stopLocked() }
    }

    /** Caller must be on an IO dispatcher; also used for start-failure cleanup. */
    private suspend fun stopLocked() {
        val wasRunning = running
        running = false
        currentPlan = null

        controller?.let { c ->
            runCatching { c.stopLoop() }
                .onFailure { log("xray", "stopLoop failed: ${it.message}") }
        }
        controller = null

        destroyProcess(psiphonProcess, "psiphon")
        psiphonProcess = null
        destroyProcess(aetherProcess, "aether")
        aetherProcess = null

        pumpJobs.forEach { it.cancel() }
        pumpJobs.clear()
        if (wasRunning) log("engine", "stopped")
    }

    private suspend fun destroyProcess(process: Process?, tag: String) {
        if (process == null) return
        runCatching {
            process.destroy()
            val exited = withTimeoutOrNull(2_000) {
                withContext(Dispatchers.IO) { process.waitFor() }
            }
            if (exited == null) {
                log(tag, "did not exit on destroy, forcing")
                process.destroyForcibly()
            }
        }.onFailure { log(tag, "destroy failed: ${it.message}") }
    }

    // ------------------------------------------------------------------ Xray

    private fun startXray(plan: ConnectPlan, tunFd: Int) {
        ensureCoreEnv()
        val handler = object : CoreCallbackHandler {
            override fun onEmitStatus(status: Long, message: String?): Long {
                if (!message.isNullOrBlank()) log("xray", message)
                return 0
            }

            override fun shutdown(): Long {
                log("xray", "core shutdown callback")
                return 0
            }

            override fun startup(): Long {
                log("xray", "core startup callback")
                return 0
            }
        }
        val config = ConfigGen.xrayConfig(plan)
        val c = Libv2ray.newCoreController(handler)
            ?: throw IllegalStateException("Libv2ray.newCoreController returned null")
        controller = c
        log("xray", "starting core (tunFd=$tunFd)")
        c.startLoop(config, tunFd)
    }

    private fun ensureCoreEnv() {
        synchronized(CoreEngine::class.java) {
            if (!coreEnvReady) {
                Libv2ray.initCoreEnv(appContext.filesDir.absolutePath, "")
                coreEnvReady = true
            }
        }
    }

    /**
     * (uplink, downlink) byte totals for the "proxy" outbound, or null when
     * the core is not running / stats are unavailable. libv2ray returns
     * "tag,up,down;tag,up,down;..." entries.
     */
    fun trafficStats(): Pair<Long, Long>? {
        val c = controller ?: return null
        val raw = runCatching { c.queryAllOutboundTrafficStats() }.getOrNull() ?: return null
        var proxy: Pair<Long, Long>? = null
        var totalUp = 0L
        var totalDown = 0L
        for (entry in raw.split(';')) {
            val parts = entry.split(',')
            if (parts.size < 3) continue
            val up = parts[1].trim().toLongOrNull() ?: continue
            val down = parts[2].trim().toLongOrNull() ?: continue
            totalUp += up
            totalDown += down
            if (parts[0].trim() == "proxy") proxy = up to down
        }
        return proxy ?: (totalUp to totalDown)
    }

    // ------------------------------------------------------- Child processes

    private fun nativeBinary(name: String): File {
        val dir = appContext.applicationInfo.nativeLibraryDir
        val file = File(dir, name)
        if (!file.exists()) {
            throw IllegalStateException(
                "$name not found in native library dir ($dir). " +
                    "The core binary was not packaged with the app.",
            )
        }
        return file
    }

    private fun startAether(plan: ConnectPlan) {
        val binary = nativeBinary("libaether.so")
        val configDir = File(appContext.filesDir, "aether").apply { mkdirs() }
        val args = ConfigGen.aetherArgs(
            plan,
            configDir = configDir.absolutePath,
            nativeLibDir = appContext.applicationInfo.nativeLibraryDir,
        )
        log("aether", "starting: ${args.joinToString(" ")}")
        val process = ProcessBuilder(listOf(binary.absolutePath) + args)
            .directory(configDir)
            .redirectErrorStream(true)
            .apply {
                environment()["HOME"] = appContext.filesDir.absolutePath
                environment()["TMPDIR"] = appContext.cacheDir.absolutePath
            }
            .start()
        aetherProcess = process
        pumpOutput(process, "aether")
        watchProcess(process, "aether")
    }

    private fun startPsiphon(plan: ConnectPlan) {
        val binary = nativeBinary("libpsiphon.so")
        val dataDir = File(appContext.filesDir, "psiphon").apply { mkdirs() }
        val configFile = File(dataDir, "psiphon.config")
        configFile.writeText(ConfigGen.psiphonConfig(plan, dataDir.absolutePath))
        log("psiphon", "starting (config ${configFile.absolutePath})")
        val process = ProcessBuilder(
            binary.absolutePath,
            "-config", configFile.absolutePath,
            "-dataRootDirectory", dataDir.absolutePath,
        )
            .directory(dataDir)
            .redirectErrorStream(true)
            .apply {
                environment()["HOME"] = appContext.filesDir.absolutePath
                environment()["TMPDIR"] = appContext.cacheDir.absolutePath
            }
            .start()
        psiphonProcess = process
        pumpOutput(process, "psiphon")
        watchProcess(process, "psiphon")
    }

    private fun pumpOutput(process: Process, tag: String) {
        val job = scope.launch {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    if (line.isNotBlank()) log(tag, line)
                }
            }
        }
        synchronized(pumpJobs) { pumpJobs.add(job) }
    }

    /** Surface an unexpected core exit as a failed connection. */
    private fun watchProcess(process: Process, tag: String) {
        val job = scope.launch {
            val code = runCatching { process.waitFor() }.getOrNull()
            if (running) {
                log(tag, "process exited unexpectedly (code $code)")
                EngineHolder.onState?.invoke(
                    ConnPhase.FAILED,
                    "$tag core exited (code $code)",
                )
            }
        }
        synchronized(pumpJobs) { pumpJobs.add(job) }
    }

    /**
     * Poll until [port] accepts a SOCKS5 no-auth greeting, the process dies,
     * or [timeoutMs] passes. Psiphon only opens its socks port once a tunnel
     * is established, and Aether may scan for an endpoint first, so both
     * timeouts are generous.
     */
    private suspend fun waitForSocksPort(
        port: Int,
        timeoutMs: Long,
        process: Process?,
        tag: String,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (process != null && !process.isAlive) {
                throw IllegalStateException(
                    "$tag exited before opening socks port $port " +
                        "(code ${runCatching { process.exitValue() }.getOrNull()})",
                )
            }
            if (socksGreetingOk(port)) {
                log(tag, "socks port $port ready")
                return
            }
            delay(300)
        }
        throw IllegalStateException(
            "$tag did not open socks port $port within ${timeoutMs / 1000}s",
        )
    }

    private fun socksGreetingOk(port: Int): Boolean = try {
        Socket().use { socket ->
            socket.connect(InetSocketAddress("127.0.0.1", port), 500)
            socket.soTimeout = 500
            socket.getOutputStream().write(byteArrayOf(0x05, 0x01, 0x00))
            socket.getOutputStream().flush()
            val reply = ByteArray(2)
            val read = socket.getInputStream().read(reply)
            read == 2 && reply[0] == 0x05.toByte() && reply[1] == 0x00.toByte()
        }
    } catch (e: Exception) {
        false
    }

    // ------------------------------------------------------------ Health check

    /**
     * End-to-end check through Xray's test-in socks inbound:
     * SOCKS5 CONNECT to www.gstatic.com:80, HTTP GET /generate_204.
     * Returns elapsed ms, or -1 on any failure/timeout.
     */
    suspend fun healthCheck(timeoutMs: Long = 10_000): Long = withContext(Dispatchers.IO) {
        val start = System.nanoTime()
        fun remainingMs(): Int =
            (timeoutMs - (System.nanoTime() - start) / 1_000_000).toInt()
        try {
            Socket().use { socket ->
                socket.connect(
                    InetSocketAddress("127.0.0.1", Ports.TEST_IN),
                    remainingMs().coerceAtLeast(1),
                )
                socket.soTimeout = remainingMs().coerceAtLeast(1)
                val out = socket.getOutputStream()
                val input = socket.getInputStream()

                // SOCKS5 greeting, no-auth.
                out.write(byteArrayOf(0x05, 0x01, 0x00))
                out.flush()
                val greeting = readExactly(input, 2)
                if (greeting[0] != 0x05.toByte() || greeting[1] != 0x00.toByte()) return@withContext -1L

                // CONNECT www.gstatic.com:80 by domain name.
                val host = "www.gstatic.com".toByteArray(Charsets.US_ASCII)
                val request = ByteArray(4 + 1 + host.size + 2)
                request[0] = 0x05 // version
                request[1] = 0x01 // CONNECT
                request[2] = 0x00 // reserved
                request[3] = 0x03 // domain
                request[4] = host.size.toByte()
                host.copyInto(request, 5)
                request[5 + host.size] = 0x00 // port 80, high byte
                request[6 + host.size] = 0x50 // port 80, low byte
                socket.soTimeout = remainingMs().coerceAtLeast(1)
                out.write(request)
                out.flush()

                val head = readExactly(input, 4)
                if (head[0] != 0x05.toByte() || head[1] != 0x00.toByte()) return@withContext -1L
                // Skip bound address + port according to its type.
                when (head[3].toInt()) {
                    0x01 -> readExactly(input, 4 + 2)
                    0x03 -> {
                        val len = readExactly(input, 1)[0].toInt() and 0xFF
                        readExactly(input, len + 2)
                    }
                    0x04 -> readExactly(input, 16 + 2)
                    else -> return@withContext -1L
                }

                socket.soTimeout = remainingMs().coerceAtLeast(1)
                out.write(
                    (
                        "GET /generate_204 HTTP/1.1\r\n" +
                            "Host: www.gstatic.com\r\n" +
                            "Connection: close\r\n\r\n"
                        ).toByteArray(Charsets.US_ASCII),
                )
                out.flush()

                val statusLine = readLine(input)
                val code = statusLine.split(' ').getOrNull(1)?.toIntOrNull()
                if (code == 204 || code == 200) {
                    (System.nanoTime() - start) / 1_000_000
                } else {
                    log("engine", "health check unexpected status: $statusLine")
                    -1L
                }
            }
        } catch (e: Exception) {
            log("engine", "health check failed: ${e.message}")
            -1L
        }
    }

    private fun readExactly(input: java.io.InputStream, count: Int): ByteArray {
        val buffer = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(buffer, read, count - read)
            if (n < 0) throw IllegalStateException("unexpected EOF from socks proxy")
            read += n
        }
        return buffer
    }

    private fun readLine(input: java.io.InputStream): String {
        val sb = StringBuilder()
        while (sb.length < 512) {
            val b = input.read()
            if (b < 0 || b == '\n'.code) break
            if (b != '\r'.code) sb.append(b.toChar())
        }
        return sb.toString()
    }

    companion object {
        private const val AETHER_TIMEOUT_MS = 90_000L
        private const val PSIPHON_TIMEOUT_MS = 120_000L

        @Volatile
        private var coreEnvReady = false
    }
}

/**
 * Which cores are actually packaged: "xray" (libv2ray AAR loads and reports
 * a version), "aether" (libaether.so present), "psiphon" (libpsiphon.so
 * present). Lets the UI disable methods whose core is missing instead of
 * failing at connect time.
 */
fun coreStatus(context: Context): Map<String, Boolean> {
    val nativeDir = context.applicationInfo.nativeLibraryDir
    return mapOf(
        "xray" to runCatching { Libv2ray.checkVersionX() }.isSuccess,
        "aether" to File(nativeDir, "libaether.so").exists(),
        "psiphon" to File(nativeDir, "libpsiphon.so").exists(),
    )
}
