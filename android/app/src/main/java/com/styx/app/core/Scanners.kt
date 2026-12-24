package com.styx.app.core

import android.os.Build
import com.styx.app.model.ScanKind
import com.styx.app.model.ScanResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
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

/**
 * Network scanners. All probes are real socket operations with hard timeouts,
 * bounded by a semaphore, and cancellable between probes (a blocking socket
 * call itself only ends at its timeout, which is kept short).
 *
 * [onProgress] is invoked from IO threads; callers must post to the UI thread
 * themselves if they touch UI state.
 *
 * Results are sorted successful-first by latency, failures last.
 */
object Scanners {

    // ------------------------------------------------------------ Clean IPs

    // Cloudflare anycast ranges as (network address, prefix length).
    private val CLOUDFLARE_RANGES = listOf(
        "104.16.0.0" to 13,
        "104.24.0.0" to 14,
        "172.64.0.0" to 13,
        "162.159.0.0" to 16,
        "188.114.96.0" to 20,
        "190.93.244.0" to 22,
        "198.41.128.0" to 17,
        "103.21.244.0" to 22,
        "103.22.200.0" to 22,
        "103.31.4.0" to 22,
        "141.101.64.0" to 18,
        "108.162.192.0" to 18,
        "173.245.48.0" to 20,
    )

    /**
     * Probe [count] sampled Cloudflare IPs for a TLS handshake with
     * SNI=[host]. A success means that edge IP answered a full handshake for
     * our host name; it does not prove the worker path works end to end
     * (that is what the post-connect health check is for).
     */
    suspend fun scanCleanIps(
        host: String,
        count: Int,
        concurrency: Int,
        onProgress: (done: Int, total: Int) -> Unit,
        timeoutMs: Int = 4_000,
    ): List<ScanResult> {
        val candidates = sampleCloudflareIps(count)
        return runScan(candidates, concurrency, onProgress) { ip ->
            val probe = tlsProbe(ip, 443, host, timeoutMs)
            ScanResult(
                kind = ScanKind.CLEAN_IP,
                value = ip,
                ms = probe.ms,
                detail = probe.detail,
                at = System.currentTimeMillis(),
            )
        }
    }

    /** Round-robin across ranges so small scans still cover all of them. */
    private fun sampleCloudflareIps(count: Int): List<String> {
        if (count <= 0) return emptyList()
        val random = Random.Default
        val ranges = CLOUDFLARE_RANGES.shuffled(random)
        val out = LinkedHashSet<String>()
        var i = 0
        var guard = 0
        while (out.size < count && guard++ < count * 20) {
            val (base, prefix) = ranges[i++ % ranges.size]
            out.add(randomIpInRange(base, prefix, random))
        }
        return out.toList()
    }

    private fun randomIpInRange(base: String, prefix: Int, random: Random): String {
        val baseLong = base.split('.').fold(0L) { acc, part -> (acc shl 8) or part.toLong() }
        val hostBits = 32 - prefix
        var host = if (hostBits >= 31) random.nextLong() and 0xFFFF_FFFFL
        else random.nextLong(1L shl hostBits)
        // Avoid .0 / .255 last octets; they are valid in these large ranges
        // but some edges treat them oddly.
        val last = (host and 0xFF).toInt()
        if (last == 0 || last == 255) host = (host and 0xFFFF_FF00L) or (1 + random.nextInt(254)).toLong()
        val ip = baseLong or host
        return listOf(24, 16, 8, 0).joinToString(".") { ((ip shr it) and 0xFF).toString() }
    }

    // -------------------------------------------------------- WARP endpoints

    private val WARP_RANGES = listOf(
        "162.159.192.0" to 24,
        "162.159.193.0" to 24,
        "188.114.96.0" to 24,
        "188.114.97.0" to 24,
        "188.114.98.0" to 24,
        "188.114.99.0" to 24,
    )
    private val WARP_PORTS = listOf(2408, 500, 1701, 4500)

    /**
     * Probe sampled WARP endpoints (ip:port).
     *
     * Honest limits: a WireGuard server silently drops handshake initiations
     * whose mac1 does not verify against its public key, and we do not send a
     * valid one here, so the WG probe almost never gets a reply even from a
     * perfectly good endpoint. The real liveness signal is the QUIC
     * version-negotiation reply from the same IP on UDP/443 (Cloudflare's
     * edge answers it), which proves the IP is reachable over UDP and gives
     * an RTT. The WG packet is still sent so a reply, if one ever comes
     * (e.g. a cookie reply under load), is recorded in the detail.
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
                kind = ScanKind.WARP_ENDPOINT,
                value = endpoint,
                ms = when {
                    quicMs >= 0 -> quicMs
                    wgMs >= 0 -> wgMs
                    else -> -1
                },
                detail = detail,
                at = System.currentTimeMillis(),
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

    /**
     * Send a QUIC long-header packet with a reserved (GREASE) version; a
     * QUIC server must answer with a Version Negotiation packet (version 0).
     * Returns RTT ms, or -1 on timeout/error.
     */
    private fun quicVersionNegotiationProbe(ip: String, timeoutMs: Int): Long {
        val dcid = Random.Default.nextBytes(8)
        val packet = ByteArray(1200) // QUIC Initial datagrams are padded to 1200
        var p = 0
        packet[p++] = 0xC0.toByte() // long header, Initial type bits
        // Reserved version 0x0a0a0a0a forces version negotiation.
        packet[p++] = 0x0A; packet[p++] = 0x0A; packet[p++] = 0x0A; packet[p++] = 0x0A
        packet[p++] = dcid.size.toByte()
        dcid.copyInto(packet, p); p += dcid.size
        packet[p++] = 0 // SCID length
        // Rest stays zero padding.
        return udpProbe(ip, 443, packet, timeoutMs) { data, len ->
            len >= 5 && (data[0].toInt() and 0x80) != 0 &&
                data[1].toInt() == 0 && data[2].toInt() == 0 &&
                data[3].toInt() == 0 && data[4].toInt() == 0
        }
    }

    /**
     * Send a WireGuard handshake-initiation-shaped packet (type 1, 148
     * bytes). The keys/MACs are random, so a real server will drop it; this
     * only ever succeeds against something that answers invalid initiations.
     * Returns RTT ms, or -1.
     */
    private fun wireGuardProbe(ip: String, port: Int, timeoutMs: Int): Long {
        val packet = Random.Default.nextBytes(148)
        packet[0] = 1; packet[1] = 0; packet[2] = 0; packet[3] = 0 // message type 1, LE
        return udpProbe(ip, port, packet, timeoutMs) { data, len ->
            len >= 4 && (data[0].toInt() == 2 || data[0].toInt() == 3) // response / cookie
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
                    socket.receive(reply) // throws on timeout
                    if (accept(reply.data, reply.length)) {
                        return (System.nanoTime() - start) / 1_000_000
                    }
                    // Unexpected packet: keep waiting until the socket timeout.
                }
                @Suppress("UNREACHABLE_CODE") -1L
            }
        } catch (e: Exception) {
            -1L
        }
    }

    // ------------------------------------------------------------ MASQUE SNI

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

    /**
     * TLS-handshake [ip]:443 with each candidate SNI (defaults plus [extra]).
     * A success means the edge accepted that SNI and presented a trusted
     * certificate; it does not by itself prove MASQUE CONNECT-UDP will be
     * accepted for that name.
     */
    suspend fun scanMasqueSni(
        ip: String,
        extra: List<String>,
        concurrency: Int,
        onProgress: (done: Int, total: Int) -> Unit,
        timeoutMs: Int = 4_000,
    ): List<ScanResult> {
        val candidates = (MASQUE_SNI_CANDIDATES + extra.map { it.trim() })
            .filter { it.isNotEmpty() }
            .distinct()
        return runScan(candidates, concurrency, onProgress) { sni ->
            val probe = tlsProbe(ip, 443, sni, timeoutMs)
            ScanResult(
                kind = ScanKind.MASQUE_SNI,
                value = sni,
                ms = probe.ms,
                detail = probe.detail,
                at = System.currentTimeMillis(),
            )
        }
    }

    // ---------------------------------------------------------------- Common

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
        results.sortedWith(
            compareByDescending<ScanResult> { it.ok }
                .thenBy { if (it.ok) it.ms else Long.MAX_VALUE }
                .thenBy { it.value },
        )
    }

    private class TlsProbeResult(val ms: Long, val detail: String)

    /**
     * TCP connect + TLS handshake to [ip]:[port] with SNI=[sni], timed.
     *
     * Hostname verification is off (a plain SSLSocket does not check that the
     * certificate matches the SNI; the chain must still be trusted), and the
     * presented certificate's CN/SANs are recorded in the detail so a wrong
     * or intercepted certificate is visible instead of silently accepted.
     */
    private fun tlsProbe(ip: String, port: Int, sni: String, timeoutMs: Int): TlsProbeResult {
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
                        // SSLParameters.setApplicationProtocols is API 29+.
                        params.applicationProtocols = arrayOf("http/1.1")
                    }
                    it.sslParameters = params
                    it.enabledProtocols = it.supportedProtocols
                        .filter { p -> p == "TLSv1.3" || p == "TLSv1.2" }
                        .toTypedArray()
                        .ifEmpty { it.enabledProtocols }
                    it.startHandshake()
                    val ms = (System.nanoTime() - start) / 1_000_000
                    TlsProbeResult(ms, certDetail(it))
                }
            }
        } catch (e: Exception) {
            TlsProbeResult(-1, e.message?.take(120) ?: e.javaClass.simpleName)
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
                ?.filter { it.size >= 2 && it[0] == 2 } // dNSName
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
