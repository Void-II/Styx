package com.styx.app.core

import android.os.Build
import com.styx.app.model.ScanKind
import com.styx.app.model.ScanMode
import com.styx.app.model.ScanResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SNIHostName
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.coroutineContext
import kotlin.random.Random

/** Scanner inputs, persisted by the state layer. */
data class ScanOptions(
    val mode: ScanMode = ScanMode.QUICK,
    val count: Int = 60,
    val concurrency: Int = 16,
    val timeoutMs: Int = 4_000,
    val ports: List<Int> = listOf(443),
    val ranges: List<Pair<String, Int>> = emptyList(),
    val testIps: List<String> = emptyList(),
    val customSnis: List<String> = emptyList(),
)

/** MASQUE transport tactic ladder: remembered winner first, then the other. */
object MasqueTactics {
    /** Ordered `masqueHttp2` flags to try: H3 (false) then H2 (true), or reverse if H2 won last time. */
    fun ladder(remembered: String): List<Boolean> =
        if (remembered == "h2") listOf(true, false) else listOf(false, true)

    fun name(http2: Boolean): String = if (http2) "h2" else "h3"
}

data class MasquePairScan(
    val ips: List<ScanResult>,
    val snis: List<ScanResult>,
    val pairs: List<ScanResult>,
    val mtu: Int = -1,
)

/**
 * Network scanners. All probes are real socket operations with hard timeouts,
 * bounded by a semaphore, and cancellable between probes (a blocking socket
 * call itself only ends at its timeout, which is kept short).
 *
 * Clean-IP probe is staged: repeat TCP connects (latency/jitter/loss), then a
 * TLS handshake with SNI = worker host, then an HTTP `/cdn-cgi/trace` request
 * over that TLS session to confirm Cloudflare and learn the colo. A TLS
 * success without a trace answer still counts, with the gap in the detail.
 *
 * MASQUE SNI probe: TLS with ALPN h2, then the HTTP/2 client preface and an
 * empty SETTINGS frame; a server SETTINGS frame back proves the edge speaks
 * HTTP/2 for that SNI (the shape MASQUE-over-H2 needs), not just bare TCP.
 *
 * [onProgress] is invoked from IO threads. Results sort working-first.
 */
object Scanners {

    // ------------------------------------------------------------ parsing

    private val IPV4 = Regex("""\b(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?::(\d{1,5}))?\b""")

    fun isIpv4(s: String): Boolean {
        val parts = s.trim().split('.')
        return parts.size == 4 && parts.all { p ->
            p.isNotEmpty() && p.length <= 3 && p.all { it.isDigit() } && p.toInt() in 0..255
        }
    }

    /** "443, 8443 2053" -> [443, 8443, 2053]; invalid entries dropped. */
    fun parsePorts(text: String): List<Int> =
        text.split(',', ' ', ';', '\n', '\t')
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..65535 }
            .distinct()
            .ifEmpty { listOf(443) }

    /** CIDR list, one per line/comma: "104.16.0.0/13". Bare IPs become /32. */
    fun parseCidrs(text: String): List<Pair<String, Int>> =
        text.split(',', '\n', ';', ' ', '\t').mapNotNull { raw ->
            val token = raw.trim()
            if (token.isEmpty()) return@mapNotNull null
            val ip = token.substringBefore('/')
            val prefix = token.substringAfter('/', "32").toIntOrNull() ?: return@mapNotNull null
            if (!isIpv4(ip) || prefix !in 0..32) null else ip to prefix
        }.distinct()

    /** Extract IPs (with optional :port) from pasted text / an imported file. */
    fun parseTestList(text: String): List<String> =
        IPV4.findAll(text).mapNotNull { m ->
            val ip = m.groupValues.drop(1).take(4).joinToString(".")
            if (!isIpv4(ip)) return@mapNotNull null
            val port = m.groupValues[5].toIntOrNull()
            if (port != null && port in 1..65535 && port != 443) "$ip:$port" else ip
        }.distinct().toList()

    fun parseSnis(text: String): List<String> =
        text.split(',', '\n', ';', ' ', '\t')
            .map { it.trim().lowercase() }
            .filter { it.contains('.') && it.all { c -> c.isLetterOrDigit() || c == '.' || c == '-' } }
            .distinct()

    /** Parse a /cdn-cgi/trace body into key=value pairs. */
    fun parseTrace(text: String): Map<String, String> =
        text.lineSequence().mapNotNull { line ->
            val i = line.indexOf('=')
            if (i <= 0) null else line.substring(0, i).trim() to line.substring(i + 1).trim()
        }.toMap()

    /** Reachable colos with their best latency, fastest first (PoP discovery). */
    fun groupByColo(results: List<ScanResult>): List<Pair<String, Long>> =
        results.filter { it.ok && it.colo.isNotBlank() }
            .groupBy { it.colo }
            .map { (colo, rs) -> colo to rs.minOf { it.ms } }
            .sortedBy { it.second }

    // ------------------------------------------------------------ Clean IPs

    private val CLOUDFLARE_RANGES = listOf(
        "104.16.0.0" to 13, "104.24.0.0" to 14, "172.64.0.0" to 13,
        "162.159.0.0" to 16, "188.114.96.0" to 20, "190.93.244.0" to 22,
        "198.41.128.0" to 17, "103.21.244.0" to 22, "103.22.200.0" to 22,
        "103.31.4.0" to 22, "141.101.64.0" to 18, "108.162.192.0" to 18,
        "173.245.48.0" to 20,
    )

    fun cloudflareRangesText(): String =
        CLOUDFLARE_RANGES.joinToString("\n") { "${it.first}/${it.second}" }

    // Known Cloudflare-fronted names; resolving them yields candidate edge IPs
    // when the published ranges are blocked outright (smart fallback).
    private val FALLBACK_DOMAINS = listOf(
        "www.cloudflare.com", "cloudflare.com", "speed.cloudflare.com",
        "one.one.one.one", "dns.cloudflare.com", "engage.cloudflareclient.com",
        "api.cloudflareclient.com", "www.cloudflarewarp.com",
    )

    suspend fun scanCleanIps(
        host: String,
        options: ScanOptions,
        onProgress: (done: Int, total: Int) -> Unit,
    ): List<ScanResult> {
        val candidates = cleanCandidates(options)
        var results = probeCleanCandidates(host, candidates, options, onProgress, "")
        if (results.none { it.ok } && options.mode != ScanMode.TEST_LIST) {
            // Smart fallback: ranges may be blocked; try IPs that public
            // Cloudflare-fronted domains currently resolve to.
            val fallback = withContext(Dispatchers.IO) { resolveFallbackIps(options.count) }
            if (fallback.isNotEmpty()) {
                val extra = probeCleanCandidates(host, fallback, options, onProgress, "fallback ")
                results = (results + extra).distinctBy { it.value }
            }
        }
        return sortResults(results)
    }

    private fun cleanCandidates(options: ScanOptions): List<String> = when (options.mode) {
        ScanMode.TEST_LIST -> options.testIps.take(2_000)
        ScanMode.CUSTOM -> {
            val ranges = options.ranges.ifEmpty { CLOUDFLARE_RANGES }
            val ips = sampleIps(ranges, options.count)
            ips.flatMap { ip -> options.ports.map { p -> if (p == 443) ip else "$ip:$p" } }
        }
        ScanMode.QUICK, ScanMode.POP -> sampleIps(CLOUDFLARE_RANGES, options.count)
    }

    private suspend fun probeCleanCandidates(
        host: String,
        candidates: List<String>,
        options: ScanOptions,
        onProgress: (done: Int, total: Int) -> Unit,
        detailPrefix: String,
    ): List<ScanResult> = runScan(candidates, options.concurrency, onProgress) { candidate ->
        val ip = candidate.substringBefore(':')
        val port = candidate.substringAfter(':', "443").toIntOrNull() ?: 443
        // Stage 1: repeat TCP connects for latency / jitter / loss.
        val tcpTimes = mutableListOf<Long>()
        var attempts = 0
        repeat(2) {
            attempts++
            val t = tcpProbe(ip, port, minOf(options.timeoutMs, 2_500))
            if (t >= 0) tcpTimes.add(t)
        }
        if (tcpTimes.isEmpty()) {
            return@runScan ScanResult(
                ScanKind.CLEAN_IP, candidate, -1,
                detailPrefix + "TCP unreachable", System.currentTimeMillis(),
                lossPct = 100,
            )
        }
        // Stage 2+3: TLS (SNI = worker host), then trace for colo.
        attempts++
        val tls = tlsProbe(ip, port, host, options.timeoutMs, alpn = listOf("http/1.1"),
            traceHost = host)
        val jitter = if (tcpTimes.size > 1) tcpTimes.max() - tcpTimes.min() else 0L
        val loss = ((attempts - (tcpTimes.size + if (tls.ms >= 0) 1 else 0)) * 100) / attempts
        if (tls.ms < 0) {
            ScanResult(
                ScanKind.CLEAN_IP, candidate, -1,
                detailPrefix + "TCP ok, TLS failed: ${tls.detail}",
                System.currentTimeMillis(), jitterMs = jitter, lossPct = loss,
            )
        } else {
            ScanResult(
                ScanKind.CLEAN_IP, candidate, tls.ms,
                detailPrefix + tls.detail, System.currentTimeMillis(),
                colo = tls.colo, jitterMs = jitter, lossPct = loss,
            )
        }
    }

    private fun resolveFallbackIps(count: Int): List<String> {
        val out = LinkedHashSet<String>()
        for (domain in FALLBACK_DOMAINS) {
            try {
                InetAddress.getAllByName(domain)
                    .map { it.hostAddress ?: "" }
                    .filter { isIpv4(it) }
                    .forEach { out.add(it) }
            } catch (e: Exception) {
                // Domain blocked/unresolvable; try the next one.
            }
            if (out.size >= count) break
        }
        return out.take(count.coerceAtLeast(1))
    }

    /** Round-robin across ranges so small scans still cover all of them. */
    private fun sampleIps(ranges: List<Pair<String, Int>>, count: Int): List<String> {
        if (count <= 0 || ranges.isEmpty()) return emptyList()
        val random = Random.Default
        val shuffled = ranges.shuffled(random)
        val out = LinkedHashSet<String>()
        var i = 0
        var guard = 0
        while (out.size < count && guard++ < count * 20) {
            val (base, prefix) = shuffled[i++ % shuffled.size]
            out.add(randomIpInRange(base, prefix, random))
        }
        return out.toList()
    }

    private fun randomIpInRange(base: String, prefix: Int, random: Random): String {
        val baseLong = base.split('.').fold(0L) { acc, part -> (acc shl 8) or part.toLong() }
        val hostBits = 32 - prefix
        var host = if (hostBits >= 31) random.nextLong() and 0xFFFF_FFFFL
        else if (hostBits == 0) 0L
        else random.nextLong(1L shl hostBits)
        val last = (host and 0xFF).toInt()
        if (hostBits > 0 && (last == 0 || last == 255)) {
            host = (host and 0xFFFF_FF00L) or (1 + random.nextInt(254)).toLong()
        }
        val ip = baseLong or host
        return listOf(24, 16, 8, 0).joinToString(".") { ((ip shr it) and 0xFF).toString() }
    }

    private fun tcpProbe(ip: String, port: Int, timeoutMs: Int): Long {
        val start = System.nanoTime()
        return try {
            Socket().use { it.connect(InetSocketAddress(ip, port), timeoutMs) }
            (System.nanoTime() - start) / 1_000_000
        } catch (e: Exception) {
            -1L
        }
    }

    // -------------------------------------------------------- WARP endpoints

    private val WARP_RANGES = listOf(
        "162.159.192.0" to 24, "162.159.193.0" to 24,
        "188.114.96.0" to 24, "188.114.97.0" to 24,
        "188.114.98.0" to 24, "188.114.99.0" to 24,
    )
    private val WARP_PORTS = listOf(2408, 500, 1701, 4500)

    /**
     * Probe sampled WARP endpoints (ip:port). A WireGuard server silently
     * drops invalid handshake initiations, so the real liveness signal is the
     * QUIC version-negotiation reply from the same IP on UDP/443; the WG
     * packet is still sent so a reply, if one ever comes, is recorded.
     */
    suspend fun scanWarpEndpoints(
        count: Int,
        concurrency: Int,
        onProgress: (done: Int, total: Int) -> Unit,
        timeoutMs: Int = 1_500,
    ): List<ScanResult> {
        val candidates = sampleWarpEndpoints(count)
        return runScan(candidates, concurrency, onProgress) { endpoint ->
            val ip = endpoint.substringBefore(':')
            val port = endpoint.substringAfter(':').toInt()
            val quicMs = quicVersionNegotiationProbe(ip, timeoutMs)
            coroutineContext.ensureActive()
            val wgMs = wireGuardProbe(ip, port, minOf(timeoutMs, 800))
            val detail = when {
                quicMs >= 0 && wgMs >= 0 -> "QUIC VN ${quicMs}ms, WG replied ${wgMs}ms"
                quicMs >= 0 -> "QUIC VN ${quicMs}ms, WG silent (expected)"
                wgMs >= 0 -> "WG replied ${wgMs}ms, QUIC VN silent"
                else -> "no UDP reply"
            }
            ScanResult(
                ScanKind.WARP_ENDPOINT, endpoint,
                when {
                    quicMs >= 0 -> quicMs
                    wgMs >= 0 -> wgMs
                    else -> -1
                },
                detail, System.currentTimeMillis(),
                lossPct = when {
                    quicMs >= 0 && wgMs >= 0 -> 0
                    quicMs >= 0 || wgMs >= 0 -> 50
                    else -> 100
                },
            )
        }
    }

    private fun sampleWarpEndpoints(count: Int): List<String> {
        if (count <= 0) return emptyList()
        val random = Random.Default
        val ranges = WARP_RANGES.shuffled(random)
        val ports = WARP_PORTS.shuffled(random)
        val out = LinkedHashSet<String>()
        var i = 0
        var guard = 0
        while (out.size < count && guard++ < count * 20) {
            val (base, prefix) = ranges[i % ranges.size]
            val port = ports[i % ports.size]
            i++
            out.add("${randomIpInRange(base, prefix, random)}:$port")
        }
        return out.toList()
    }

    private fun quicVersionNegotiationProbe(ip: String, timeoutMs: Int, size: Int = 1200): Long {
        val dcid = Random.Default.nextBytes(8)
        val packet = ByteArray(size.coerceAtLeast(64))
        var p = 0
        packet[p++] = 0xC0.toByte()
        packet[p++] = 0x0A; packet[p++] = 0x0A; packet[p++] = 0x0A; packet[p++] = 0x0A
        packet[p++] = dcid.size.toByte()
        dcid.copyInto(packet, p); p += dcid.size
        packet[p++] = 0
        return udpProbe(ip, 443, packet, timeoutMs) { data, len ->
            len >= 5 && (data[0].toInt() and 0x80) != 0 &&
                data[1].toInt() == 0 && data[2].toInt() == 0 &&
                data[3].toInt() == 0 && data[4].toInt() == 0
        }
    }

    private fun wireGuardProbe(ip: String, port: Int, timeoutMs: Int): Long {
        val packet = Random.Default.nextBytes(148)
        packet[0] = 1; packet[1] = 0; packet[2] = 0; packet[3] = 0
        return udpProbe(ip, port, packet, timeoutMs) { data, len ->
            len >= 4 && (data[0].toInt() == 2 || data[0].toInt() == 3)
        }
    }

    private fun udpProbe(
        ip: String,
        port: Int,
        payload: ByteArray,
        timeoutMs: Int,
        accept: (ByteArray, Int) -> Boolean,
    ): Long {
        return try {
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMs
                val address = InetAddress.getByName(ip)
                socket.connect(address, port)
                val start = System.nanoTime()
                socket.send(DatagramPacket(payload, payload.size, address, port))
                val buffer = ByteArray(2048)
                while (true) {
                    val reply = DatagramPacket(buffer, buffer.size)
                    socket.receive(reply)
                    if (accept(reply.data, reply.length)) {
                        return (System.nanoTime() - start) / 1_000_000
                    }
                }
                @Suppress("UNREACHABLE_CODE") -1L
            }
        } catch (e: Exception) {
            -1L
        }
    }

    /**
     * Largest UDP payload (bytes) that still gets a QUIC version-negotiation
     * reply from [ip] — a path-MTU hint for MASQUE. -1 when even 1200 fails.
     */
    suspend fun probeMasqueMtu(ip: String, timeoutMs: Int = 1_500): Int =
        withContext(Dispatchers.IO) {
            var best = -1
            for (size in listOf(1200, 1280, 1400, 1472)) {
                if (quicVersionNegotiationProbe(ip, timeoutMs, size) >= 0) best = size else break
            }
            best
        }

    // ------------------------------------------------------------ MASQUE

    private val MASQUE_SNI_CANDIDATES = listOf(
        "consumer-masque.cloudflareclient.com",
        "www.cloudflare.com",
        "cloudflare.com",
        "speed.cloudflare.com",
        "one.one.one.one",
        "warp.plus",
        "cloudflarewarp.com",
        "www.cloudflarewarp.com",
        "engage.cloudflareclient.com",
        "api.cloudflareclient.com",
        "dns.cloudflare.com",
    )

    fun builtinSnis(): List<String> = MASQUE_SNI_CANDIDATES

    /**
     * MASQUE endpoint IPs over the WARP ranges: QUIC version-negotiation
     * (H3 liveness) plus a TLS/H2 probe to :443. Either answering counts;
     * both answering is best and sorts first via loss.
     */
    suspend fun scanMasqueIps(
        count: Int,
        concurrency: Int,
        onProgress: (done: Int, total: Int) -> Unit,
        timeoutMs: Int = 2_500,
    ): List<ScanResult> {
        val candidates = sampleIps(WARP_RANGES, count)
        return runScan(candidates, concurrency, onProgress) { ip ->
            val quicMs = quicVersionNegotiationProbe(ip, minOf(timeoutMs, 1_500))
            coroutineContext.ensureActive()
            val tls = tlsProbe(ip, 443, MASQUE_SNI_CANDIDATES[0], timeoutMs,
                alpn = listOf("h2"), h2Verify = true)
            val parts = mutableListOf<String>()
            if (quicMs >= 0) parts.add("QUIC/H3 ${quicMs}ms")
            if (tls.ms >= 0) parts.add("TLS/H2 ${tls.ms}ms")
            if (parts.isEmpty()) parts.add("no QUIC or TLS reply")
            ScanResult(
                ScanKind.MASQUE_IP, ip,
                listOf(quicMs, tls.ms).filter { it >= 0 }.minOrNull() ?: -1,
                parts.joinToString(", "), System.currentTimeMillis(),
                colo = tls.colo,
                lossPct = when {
                    quicMs >= 0 && tls.ms >= 0 -> 0
                    quicMs >= 0 || tls.ms >= 0 -> 50
                    else -> 100
                },
            )
        }
    }

    /**
     * SNI candidates against [ip]:443 — TLS ALPN h2 + HTTP/2 preface/SETTINGS
     * verification. (H3 is checked separately by the QUIC probe in the IP
     * scan; ALPN h3 does not exist over TCP.)
     */
    suspend fun scanMasqueSni(
        ip: String,
        extra: List<String>,
        concurrency: Int,
        onProgress: (done: Int, total: Int) -> Unit,
        timeoutMs: Int = 4_000,
    ): List<ScanResult> {
        val candidates = (MASQUE_SNI_CANDIDATES + extra.map { it.trim().lowercase() })
            .filter { it.isNotEmpty() }
            .distinct()
        return runScan(candidates, concurrency, onProgress) { sni ->
            val probe = tlsProbe(ip, 443, sni, timeoutMs, alpn = listOf("h2"), h2Verify = true)
            ScanResult(
                ScanKind.MASQUE_SNI, sni, probe.ms,
                "via $ip · ${probe.detail}", System.currentTimeMillis(),
                colo = probe.colo,
            )
        }
    }

    /**
     * Paired MASQUE scan: endpoint IPs first, then SNIs against the best IP,
     * then ranked IP+SNI pairs (value "ip|sni"). Progress covers both stages.
     */
    suspend fun scanMasquePair(
        count: Int,
        concurrency: Int,
        customSnis: List<String>,
        onProgress: (done: Int, total: Int) -> Unit,
        timeoutMs: Int = 3_000,
    ): MasquePairScan {
        val sniTotal = (MASQUE_SNI_CANDIDATES + customSnis).distinct().size
        val ips = scanMasqueIps(count, concurrency,
            { done, _ -> onProgress(done, count + sniTotal) }, timeoutMs)
        val bestIp = ips.firstOrNull { it.ok }?.value
            ?: return MasquePairScan(ips, emptyList(), emptyList())
        val snis = scanMasqueSni(bestIp, customSnis, concurrency,
            { done, _ -> onProgress(count + done, count + sniTotal) }, timeoutMs)
        val okIps = ips.filter { it.ok }.take(5)
        val okSnis = snis.filter { it.ok }.take(5)
        val pairs = okIps.flatMap { ipR ->
            okSnis.map { sniR ->
                ScanResult(
                    ScanKind.MASQUE_PAIR, "${ipR.value}|${sniR.value}",
                    (ipR.ms + sniR.ms) / 2,
                    "IP ${ipR.ms}ms · SNI ${sniR.ms}ms · ${ipR.detail}",
                    System.currentTimeMillis(),
                    colo = sniR.colo.ifBlank { ipR.colo },
                    lossPct = ipR.lossPct,
                )
            }
        }.let { sortResults(it) }
        val mtu = probeMasqueMtu(bestIp)
        return MasquePairScan(ips, snis, pairs, mtu)
    }

    // ------------------------------------------------- speed / exit via SOCKS

    /**
     * Real download throughput through a local SOCKS5 inbound (the running
     * core): fetches [bytes] from speed.cloudflare.com and returns kbit/s,
     * or -1 on failure.
     */
    suspend fun speedTestKbps(socksPort: Int, bytes: Int = 2_000_000, timeoutMs: Int = 20_000): Long =
        withContext(Dispatchers.IO) {
            try {
                socksConnect(socksPort, "speed.cloudflare.com", 80, timeoutMs).use { socket ->
                    val out = socket.getOutputStream()
                    val input = socket.getInputStream()
                    out.write(
                        ("GET /__down?bytes=$bytes HTTP/1.1\r\nHost: speed.cloudflare.com\r\n" +
                            "User-Agent: Styx\r\nConnection: close\r\n\r\n").toByteArray(),
                    )
                    out.flush()
                    val start = System.nanoTime()
                    var total = 0L
                    var headerDone = false
                    val buffer = ByteArray(32_768)
                    val deadline = System.currentTimeMillis() + timeoutMs
                    while (System.currentTimeMillis() < deadline) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        if (!headerDone) {
                            val text = String(buffer, 0, n, Charsets.ISO_8859_1)
                            val idx = text.indexOf("\r\n\r\n")
                            if (idx >= 0) {
                                headerDone = true
                                total += (n - idx - 4).coerceAtLeast(0)
                                continue
                            }
                        } else {
                            total += n
                        }
                        if (total >= bytes) break
                    }
                    val seconds = (System.nanoTime() - start) / 1e9
                    if (total < 10_000 || seconds <= 0) -1L
                    else (total * 8 / seconds / 1000).toLong()
                }
            } catch (e: Exception) {
                -1L
            }
        }

    /** Exit IP / colo through a local SOCKS5 inbound, via /cdn-cgi/trace. */
    suspend fun exitInfoViaSocks(socksPort: Int, timeoutMs: Int = 10_000): String =
        withContext(Dispatchers.IO) {
            try {
                socksConnect(socksPort, "www.cloudflare.com", 80, timeoutMs).use { socket ->
                    val out = socket.getOutputStream()
                    out.write(
                        ("GET /cdn-cgi/trace HTTP/1.1\r\nHost: www.cloudflare.com\r\n" +
                            "User-Agent: Styx\r\nConnection: close\r\n\r\n").toByteArray(),
                    )
                    out.flush()
                    val body = readUpTo(socket.getInputStream(), 16_384)
                    val trace = parseTrace(body.substringAfter("\r\n\r\n", body))
                    val ip = trace["ip"].orEmpty()
                    val colo = trace["colo"].orEmpty()
                    val loc = trace["loc"].orEmpty()
                    listOf(ip, colo, loc).filter { it.isNotBlank() }.joinToString(" · ")
                }
            } catch (e: Exception) {
                ""
            }
        }

    private fun socksConnect(socksPort: Int, host: String, port: Int, timeoutMs: Int): Socket {
        val socket = Socket()
        socket.connect(InetSocketAddress("127.0.0.1", socksPort), timeoutMs)
        socket.soTimeout = timeoutMs
        val out: OutputStream = socket.getOutputStream()
        val input: InputStream = socket.getInputStream()
        out.write(byteArrayOf(0x05, 0x01, 0x00)) // SOCKS5, no auth
        out.flush()
        val greeting = readExact(input, 2)
        require(greeting[0].toInt() == 0x05 && greeting[1].toInt() == 0x00) { "SOCKS greeting refused" }
        val hostBytes = host.toByteArray(Charsets.UTF_8)
        out.write(byteArrayOf(0x05, 0x01, 0x00, 0x03, hostBytes.size.toByte()) + hostBytes +
            byteArrayOf((port shr 8).toByte(), port.toByte()))
        out.flush()
        val head = readExact(input, 4)
        require(head[0].toInt() == 0x05 && head[1].toInt() == 0x00) { "SOCKS connect refused" }
        val addrLen = when (head[3].toInt()) {
            0x01 -> 4
            0x04 -> 16
            0x03 -> readExact(input, 1)[0].toInt() and 0xFF
            else -> 0
        }
        if (addrLen > 0) readExact(input, addrLen)
        readExact(input, 2) // bound port
        return socket
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val buf = ByteArray(count)
        var read = 0
        while (read < count) {
            val n = input.read(buf, read, count - read)
            require(n > 0) { "SOCKS stream closed" }
            read += n
        }
        return buf
    }

    private fun readUpTo(input: InputStream, max: Int): String {
        val sb = StringBuilder()
        val buffer = ByteArray(4096)
        while (sb.length < max) {
            val n = try { input.read(buffer) } catch (e: Exception) { -1 }
            if (n < 0) break
            sb.append(String(buffer, 0, n, Charsets.ISO_8859_1))
        }
        return sb.toString()
    }

    // ---------------------------------------------------------------- Common

    fun sortResults(results: List<ScanResult>): List<ScanResult> = results.sortedWith(
        compareByDescending<ScanResult> { it.ok }
            .thenBy { if (it.lossPct >= 0) it.lossPct else 50 }
            .thenBy { if (it.ok) it.ms else Long.MAX_VALUE }
            .thenBy { it.value },
    )

    private suspend fun runScan(
        candidates: List<String>,
        concurrency: Int,
        onProgress: (done: Int, total: Int) -> Unit,
        probe: suspend (String) -> ScanResult,
    ): List<ScanResult> = withContext(Dispatchers.IO) {
        val total = candidates.size
        if (total == 0) {
            onProgress(0, 0)
            return@withContext emptyList()
        }
        val semaphore = Semaphore(concurrency.coerceAtLeast(1))
        val done = AtomicInteger(0)
        val results = coroutineScope {
            candidates.map { candidate ->
                async {
                    semaphore.withPermit {
                        coroutineContext.ensureActive()
                        try {
                            probe(candidate)
                        } finally {
                            onProgress(done.incrementAndGet(), total)
                        }
                    }
                }
            }.awaitAll()
        }
        sortResults(results)
    }

    private class TlsProbeResult(val ms: Long, val detail: String, val colo: String = "")

    /**
     * TCP + TLS to [ip]:[port] with SNI=[sni], timed. Optionally verifies
     * HTTP/2 (client preface + SETTINGS, expect server SETTINGS) and/or runs
     * a /cdn-cgi/trace request to learn the colo. Hostname verification is
     * off (chain must still be trusted); cert CN/SAN go into the detail.
     */
    private fun tlsProbe(
        ip: String,
        port: Int,
        sni: String,
        timeoutMs: Int,
        alpn: List<String>,
        h2Verify: Boolean = false,
        traceHost: String? = null,
    ): TlsProbeResult {
        val start = System.nanoTime()
        return try {
            Socket().use { plain ->
                plain.connect(InetSocketAddress(ip, port), timeoutMs)
                plain.soTimeout = timeoutMs
                val factory = SSLSocketFactory.getDefault() as SSLSocketFactory
                val ssl = factory.createSocket(plain, sni, port, true) as SSLSocket
                ssl.use {
                    val params = it.sslParameters
                    params.serverNames = listOf(SNIHostName(sni))
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        params.applicationProtocols = alpn.toTypedArray()
                    }
                    it.sslParameters = params
                    it.enabledProtocols = it.supportedProtocols
                        .filter { p -> p == "TLSv1.3" || p == "TLSv1.2" }
                        .toTypedArray()
                        .ifEmpty { it.enabledProtocols }
                    it.startHandshake()
                    val ms = (System.nanoTime() - start) / 1_000_000
                    val negotiated = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        it.applicationProtocol ?: ""
                    } else {
                        ""
                    }
                    var detail = certDetail(it)
                    if (negotiated.isNotBlank()) detail += " ALPN=$negotiated"
                    var colo = ""
                    if (h2Verify) {
                        detail += if (h2SettingsCheck(it, minOf(timeoutMs, 2_500))) {
                            " H2 SETTINGS ok"
                        } else {
                            " H2 unverified"
                        }
                    }
                    if (traceHost != null) {
                        val trace = traceCheck(it, traceHost, minOf(timeoutMs, 2_500))
                        colo = trace["colo"].orEmpty()
                        detail += when {
                            colo.isNotBlank() -> " colo=$colo" +
                                (trace["loc"]?.let { loc -> " ($loc)" } ?: "")
                            trace.isNotEmpty() -> " trace ok"
                            else -> " trace silent"
                        }
                    }
                    TlsProbeResult(ms, detail, colo)
                }
            }
        } catch (e: Exception) {
            TlsProbeResult(-1, e.message?.take(120) ?: e.javaClass.simpleName)
        }
    }

    /** Send HTTP/2 client preface + empty SETTINGS; true if server SETTINGS returns. */
    private fun h2SettingsCheck(ssl: SSLSocket, timeoutMs: Int): Boolean {
        return try {
            ssl.soTimeout = timeoutMs
            val out = ssl.outputStream
            out.write("PRI * HTTP/2.0\r\n\r\nSM\r\n\r\n".toByteArray(Charsets.US_ASCII))
            out.write(byteArrayOf(0, 0, 0, 0x04, 0, 0, 0, 0, 0)) // SETTINGS, len 0, stream 0
            out.flush()
            val input = ssl.inputStream
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                val header = readExact(input, 9)
                val length = ((header[0].toInt() and 0xFF) shl 16) or
                    ((header[1].toInt() and 0xFF) shl 8) or (header[2].toInt() and 0xFF)
                val type = header[3].toInt() and 0xFF
                if (length > 65_536) return false
                if (length > 0) readExact(input, length)
                if (type == 0x04) return true // SETTINGS
                if (type == 0x07) return false // GOAWAY
            }
            false
        } catch (e: Exception) {
            false
        }
    }

    private fun traceCheck(ssl: SSLSocket, host: String, timeoutMs: Int): Map<String, String> {
        return try {
            ssl.soTimeout = timeoutMs
            val out = ssl.outputStream
            out.write(
                ("GET /cdn-cgi/trace HTTP/1.1\r\nHost: $host\r\nUser-Agent: Styx\r\n" +
                    "Connection: close\r\n\r\n").toByteArray(),
            )
            out.flush()
            val body = readUpTo(ssl.inputStream, 16_384)
            parseTrace(body.substringAfter("\r\n\r\n", body))
        } catch (e: Exception) {
            emptyMap()
        }
    }

    private fun certDetail(ssl: SSLSocket): String {
        return try {
            val cert = ssl.session.peerCertificates.firstOrNull() as? X509Certificate
                ?: return ssl.session.protocol
            val cn = cert.subjectX500Principal.name
                .split(',')
                .firstOrNull { it.trim().startsWith("CN=") }
                ?.trim()?.removePrefix("CN=")
            val sans = cert.subjectAlternativeNames
                ?.filter { it.size >= 2 && it[0] == 2 }
                ?.mapNotNull { it[1]?.toString() }
                ?.take(3)
                .orEmpty()
            buildString {
                append(ssl.session.protocol)
                if (cn != null) append(" CN=").append(cn)
                if (sans.isNotEmpty()) append(" SAN=").append(sans.joinToString(","))
            }
        } catch (e: Exception) {
            ssl.session.protocol ?: ""
        }
    }
}
