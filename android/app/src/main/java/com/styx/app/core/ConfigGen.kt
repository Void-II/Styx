package com.styx.app.core

import com.styx.app.model.Deployment
import com.styx.app.model.Method
import com.styx.app.model.Upstream
import com.styx.app.model.UpstreamType
import java.util.Base64

/**
 * Pure config generation: no Android imports, unit-testable on a plain JVM.
 *
 * Port layout (all loopback):
 *  - [Ports.TEST_IN]      Xray socks inbound used for health checks; always routed to "proxy".
 *  - [Ports.XRAY_SOCKS_IN] Xray socks inbound ("chain-in") that other cores dial into when
 *                          they need Xray to carry them (Psiphon over VLESS, or Aether dialing
 *                          an upstream proxy). Only present when actually needed.
 *  - [Ports.AETHER]       Aether's socks5 listener (WARP exit).
 *  - [Ports.PSIPHON]      Psiphon's socks5 listener (Psiphon exit).
 */
object Ports {
    const val XRAY_SOCKS_IN = 10808
    const val TEST_IN = 10809
    const val AETHER = 1819
    const val PSIPHON = 1821
}

/**
 * Everything needed to bring one connection up. Produced by the state layer
 * after scanning / last-good lookup; consumed by [ConfigGen] and the engine.
 */
data class ConnectPlan(
    val method: Method,
    val deployment: Deployment? = null,
    val cleanIp: String = "",
    val warpEndpoint: String = "", // ip:port, empty = let Aether scan
    val masqueSni: String = "",
    val upstream: Upstream? = null,
    val fragment: Boolean = false,
    val masqueHttp2: Boolean = false,
    val psiphonRegion: String = "",
)

object ConfigGen {

    // ------------------------------------------------------------------ Xray

    /**
     * Xray JSON for [plan].
     *
     * Outbound layout:
     *  - "proxy" is always first, so TUN traffic (which matches no inbound-tag
     *    rule) exits through it. It is the final exit for the method:
     *    VLESS -> the worker, Psiphon methods -> Psiphon's socks port,
     *    WARP methods -> Aether's socks port.
     *  - "vless-out" exists only for PSIPHON_VLESS: Psiphon dials chain-in,
     *    which routing sends to the worker.
     *  - "upstream" exists only when an upstream proxy is set. For VLESS
     *    methods the VLESS outbound dials through it via sockopt.dialerProxy.
     *    For WARP methods Aether dials chain-in (its --upstream flag) and
     *    routing sends chain-in to "upstream".
     */
    fun xrayConfig(plan: ConnectPlan): String {
        val method = plan.method
        if (method.needsWorker) {
            require(plan.deployment != null) { "${method.title} needs a deployment" }
        }

        val needsChainIn = method == Method.PSIPHON_VLESS ||
            (method.needsWarp && plan.upstream != null)

        val inbounds = mutableListOf<JVal>(
            socksInbound("test-in", Ports.TEST_IN),
        )
        if (needsChainIn) inbounds.add(socksInbound("chain-in", Ports.XRAY_SOCKS_IN))

        val outbounds = mutableListOf<JVal>()
        when (method) {
            Method.VLESS -> outbounds.add(
                vlessOutbound("proxy", plan.deployment!!, plan.cleanIp, plan.fragment, plan.upstream),
            )
            Method.PSIPHON_VLESS -> {
                outbounds.add(socksOutbound("proxy", Ports.PSIPHON))
                outbounds.add(
                    vlessOutbound("vless-out", plan.deployment!!, plan.cleanIp, plan.fragment, plan.upstream),
                )
            }
            Method.WARP_WG, Method.WARP_MASQUE -> outbounds.add(socksOutbound("proxy", Ports.AETHER))
            Method.PSIPHON_WARP, Method.PSIPHON_MASQUE -> outbounds.add(socksOutbound("proxy", Ports.PSIPHON))
        }
        if (plan.upstream != null) outbounds.add(upstreamOutbound(plan.upstream))

        val rules = mutableListOf<JVal>(
            jobj(
                "type" to "field",
                "inboundTag" to jarr("test-in"),
                "outboundTag" to "proxy",
            ),
        )
        if (needsChainIn) {
            val chainTarget = if (method == Method.PSIPHON_VLESS) "vless-out" else "upstream"
            rules.add(
                jobj(
                    "type" to "field",
                    "inboundTag" to jarr("chain-in"),
                    "outboundTag" to chainTarget,
                ),
            )
        }

        val root = jobj(
            "log" to jobj("loglevel" to "warning"),
            "dns" to jobj(
                "servers" to jarr("1.1.1.1", "1.0.0.1"),
                "queryStrategy" to "UseIPv4",
            ),
            "inbounds" to JArr(inbounds),
            "outbounds" to JArr(outbounds),
            "routing" to jobj(
                "domainStrategy" to "AsIs",
                "rules" to JArr(rules),
            ),
            // Outbound traffic counters, read back via queryAllOutboundTrafficStats().
            "stats" to jobj(),
            "policy" to jobj(
                "system" to jobj(
                    "statsOutboundUplink" to true,
                    "statsOutboundDownlink" to true,
                ),
            ),
        )
        return root.render(indent = 2)
    }

    private fun socksInbound(tag: String, port: Int): JObj = jobj(
        "tag" to tag,
        "listen" to "127.0.0.1",
        "port" to port,
        "protocol" to "socks",
        "settings" to jobj(
            "auth" to "noauth",
            "udp" to true,
        ),
    )

    private fun socksOutbound(tag: String, port: Int): JObj = jobj(
        "tag" to tag,
        "protocol" to "socks",
        "settings" to jobj(
            "servers" to jarr(
                jobj("address" to "127.0.0.1", "port" to port),
            ),
        ),
    )

    /**
     * VLESS-over-WS+TLS outbound to a worker deployment. When [cleanIp] is set
     * the TCP connection goes to that Cloudflare IP while TLS SNI and the WS
     * Host header still carry the deployment host.
     */
    private fun vlessOutbound(
        tag: String,
        deployment: Deployment,
        cleanIp: String,
        fragment: Boolean,
        upstream: Upstream?,
    ): JObj {
        val address = cleanIp.ifBlank { deployment.host }
        val stream = jobj(
            "network" to "ws",
            "security" to "tls",
            "tlsSettings" to jobj(
                "serverName" to deployment.host,
                "fingerprint" to "chrome",
                "alpn" to jarr("http/1.1"),
            ),
            "wsSettings" to jobj(
                "path" to deployment.path.ifBlank { "/" },
                "headers" to jobj("Host" to deployment.host),
            ),
        )
        if (fragment) {
            // Xray finalmask TCP fragmentation of the TLS ClientHello.
            stream["finalmask"] = jobj(
                "tcp" to jarr(
                    jobj(
                        "type" to "fragment",
                        "settings" to jobj(
                            "packets" to "tlshello",
                            "length" to "100-200",
                            "delay" to "10-20",
                        ),
                    ),
                ),
            )
        }
        if (upstream != null) {
            stream["sockopt"] = jobj("dialerProxy" to "upstream")
        }
        return jobj(
            "tag" to tag,
            "protocol" to "vless",
            "settings" to jobj(
                "vnext" to jarr(
                    jobj(
                        "address" to address,
                        "port" to 443,
                        "users" to jarr(
                            jobj(
                                "id" to deployment.uuid,
                                "encryption" to "none",
                            ),
                        ),
                    ),
                ),
            ),
            "streamSettings" to stream,
        )
    }

    /** The user-managed upstream proxy as an Xray outbound tagged "upstream". */
    private fun upstreamOutbound(upstream: Upstream): JObj = when (upstream.type) {
        UpstreamType.SOCKS5, UpstreamType.HTTP -> {
            val server = jobj(
                "address" to upstream.host,
                "port" to upstream.port,
            )
            if (upstream.user.isNotEmpty()) {
                server["users"] = jarr(
                    jobj("user" to upstream.user, "pass" to upstream.pass),
                )
            }
            jobj(
                "tag" to "upstream",
                "protocol" to if (upstream.type == UpstreamType.SOCKS5) "socks" else "http",
                "settings" to jobj("servers" to jarr(server)),
            )
        }
        UpstreamType.VLESS -> {
            val serverName = upstream.sni.ifBlank { upstream.host }
            val stream = jobj(
                "network" to "ws",
                "security" to if (upstream.tls) "tls" else "none",
                "wsSettings" to jobj(
                    "path" to upstream.path.ifBlank { "/" },
                    "headers" to jobj("Host" to serverName),
                ),
            )
            if (upstream.tls) {
                stream["tlsSettings"] = jobj(
                    "serverName" to serverName,
                    "fingerprint" to "chrome",
                    "alpn" to jarr("http/1.1"),
                )
            }
            jobj(
                "tag" to "upstream",
                "protocol" to "vless",
                "settings" to jobj(
                    "vnext" to jarr(
                        jobj(
                            "address" to upstream.host,
                            "port" to upstream.port,
                            "users" to jarr(
                                jobj(
                                    "id" to upstream.uuid,
                                    "encryption" to "none",
                                ),
                            ),
                        ),
                    ),
                ),
                "streamSettings" to stream,
            )
        }
    }

    // ---------------------------------------------------------------- Aether

    /**
     * Whether Aether should run its MASQUE transport for [plan].
     * WARP_MASQUE always does. PSIPHON_WARP has no transport of its own in
     * [Method], so it uses WireGuard unless the plan carries MASQUE settings
     * (a scanned SNI or HTTP/2), which the state layer only sets when the
     * user picked MASQUE underneath Psiphon.
     */
    fun usesMasque(plan: ConnectPlan): Boolean = when (plan.method) {
        Method.WARP_MASQUE, Method.PSIPHON_MASQUE -> true
        Method.PSIPHON_WARP -> plan.masqueSni.isNotBlank() || plan.masqueHttp2
        else -> false
    }

    /**
     * Aether command-line arguments (executable not included; the engine
     * prepends the binary path). Flags verified against Aether v2.5.0 --help.
     *
     * Psiphon-over-WARP deliberately does not use Aether's built-in --psiphon
     * mode: we run the Psiphon core ourselves so both Psiphon methods behave
     * (and log) the same way.
     */
    fun aetherArgs(plan: ConnectPlan, configDir: String, nativeLibDir: String): List<String> {
        val masque = usesMasque(plan)
        val args = mutableListOf(
            "--bind", "127.0.0.1:${Ports.AETHER}",
            if (masque) "--masque" else "--wg",
        )
        if (masque && plan.masqueHttp2) args.add("--h2")
        if (plan.warpEndpoint.isNotBlank()) {
            // Known-good endpoint: skip Aether's own endpoint scan.
            args += listOf("--peer", plan.warpEndpoint)
        }
        if (masque && plan.masqueSni.isNotBlank()) {
            args += listOf("--masque-sni", plan.masqueSni)
        }
        args += listOf(
            "--config", "$configDir/aether.toml",
            if (masque) "--masque-config" else "--wg-config",
            if (masque) "$configDir/aether-masque.toml" else "$configDir/aether-wg.toml",
            "--native-lib-dir", nativeLibDir,
            "--quick-reconnect",
            "--scan", "balanced",
            "-4",
        )
        if (plan.method.needsWarp && plan.upstream != null) {
            // Aether dials Xray's chain-in, which routing sends to the upstream.
            args += listOf("--upstream", "socks5://127.0.0.1:${Ports.XRAY_SOCKS_IN}")
        }
        return args
    }

    // --------------------------------------------------------------- Psiphon

    /**
     * Psiphon tunnel-core client config JSON. [dataDir] is both the data
     * store directory in the config and the -dataRootDirectory the engine
     * passes on the command line.
     *
     * Both Psiphon methods are chained: Psiphon reaches its servers through
     * an upstream socks proxy (Xray chain-in -> worker, or Aether -> WARP),
     * so tunnel protocols are limited to TCP-capable ones. QUIC-based
     * protocols are excluded because they cannot ride a TCP socks upstream
     * and would either fail or bypass the chain.
     */
    fun psiphonConfig(plan: ConnectPlan, dataDir: String): String {
        val root = jobj(
            "PropagationChannelId" to "FFFFFFFFFFFFFFFF",
            "SponsorId" to "FFFFFFFFFFFFFFFF",
            "ClientPlatform" to "Android",
            "ClientVersion" to "1",
            "RemoteServerListURLs" to jarr(
                jobj("URL" to base64(PSIPHON_SERVER_LIST_URL)),
            ),
            "RemoteServerListSignaturePublicKey" to PSIPHON_SERVER_LIST_PUBLIC_KEY,
            "LocalSocksProxyPort" to Ports.PSIPHON,
            "LocalHttpProxyPort" to 0,
            "DataStoreDirectory" to dataDir,
            "DisableTactics" to true,
        )
        when (plan.method) {
            Method.PSIPHON_VLESS ->
                root["UpstreamProxyURL"] = JStr("socks5://127.0.0.1:${Ports.XRAY_SOCKS_IN}")
            Method.PSIPHON_WARP, Method.PSIPHON_MASQUE ->
                root["UpstreamProxyURL"] = JStr("socks5://127.0.0.1:${Ports.AETHER}")
            else -> Unit // not a Psiphon method; no upstream chain
        }
        if (plan.method.needsPsiphon) {
            root["LimitTunnelProtocols"] = jarr(
                "SSH",
                "OSSH",
                "TLS-OSSH",
                "FRONTED-MEEK-CDN-OSSH",
                "FRONTED-MEEK-HTTP-OSSH",
            )
        }
        if (plan.psiphonRegion.isNotBlank()) {
            root["EgressRegion"] = JStr(plan.psiphonRegion)
        }
        return root.render(indent = 2)
    }

    private const val PSIPHON_SERVER_LIST_URL =
        "https://s3.amazonaws.com//psiphon/web/mjr4-p23r-puwl/server_list_compressed"

    // Public key from Aether's embedded Psiphon configuration.
    private const val PSIPHON_SERVER_LIST_PUBLIC_KEY =
        "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42KcotLFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7GstZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1OgeF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xalKxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="

    private fun base64(s: String): String =
        Base64.getEncoder().encodeToString(s.toByteArray(Charsets.UTF_8))

    // ------------------------------------------------------------ Link parse

    /**
     * Parse a vless:// share link into an [Upstream]. Only WS transport is
     * supported (that is what the upstream outbound generates); REALITY and
     * other transports return null instead of a config that cannot work.
     */
    fun parseVlessLink(link: String): Upstream? {
        val parts = splitLink(link.trim()) ?: return null
        if (parts.scheme != "vless") return null
        val uuid = parts.userInfo?.let { percentDecode(it) }?.takeIf { it.isNotBlank() } ?: return null
        val host = parts.host.takeIf { it.isNotBlank() } ?: return null
        val query = parts.query
        val type = query["type"]?.lowercase() ?: "ws"
        if (type != "ws") return null
        val security = query["security"]?.lowercase() ?: "tls"
        if (security != "tls" && security != "none") return null
        val path = query["path"]?.takeIf { it.isNotBlank() } ?: "/"
        // The model has one name field for both TLS SNI and WS Host; share
        // links carry them as sni= and host= and they are almost always equal.
        val sni = query["sni"]?.takeIf { it.isNotBlank() }
            ?: query["host"]?.takeIf { it.isNotBlank() }
            ?: ""
        val port = parts.port ?: 443
        return Upstream(
            id = "vless-$host-$port-${uuid.take(8)}-${path.hashCode().toString(16)}",
            name = parts.name.ifBlank { host },
            type = UpstreamType.VLESS,
            host = host,
            port = port,
            uuid = uuid,
            path = path,
            sni = sni,
            tls = security == "tls",
        )
    }

    /**
     * Parse a proxy share link: socks5://, socks://, http:// or vless://,
     * with optional user:pass@ and #name. Returns null for anything else
     * (including https:// proxies, which the upstream outbound cannot dial).
     */
    fun parseProxyLink(link: String): Upstream? {
        val trimmed = link.trim()
        val scheme = trimmed.substringBefore("://", "").lowercase()
        if (scheme == "vless") return parseVlessLink(trimmed)
        val type = when (scheme) {
            "socks5", "socks" -> UpstreamType.SOCKS5
            "http" -> UpstreamType.HTTP
            else -> return null
        }
        val parts = splitLink(trimmed) ?: return null
        val host = parts.host.takeIf { it.isNotBlank() } ?: return null
        val port = parts.port ?: if (type == UpstreamType.SOCKS5) 1080 else 8080
        var user = ""
        var pass = ""
        if (!parts.userInfo.isNullOrEmpty()) {
            val decoded = percentDecode(parts.userInfo)
            user = decoded.substringBefore(':')
            pass = decoded.substringAfter(':', "")
        }
        return Upstream(
            id = "${scheme}-$host-$port-${user.hashCode().toString(16)}",
            name = parts.name.ifBlank { "$host:$port" },
            type = type,
            host = host,
            port = port,
            user = user,
            pass = pass,
        )
    }

    private class LinkParts(
        val scheme: String,
        val userInfo: String?,
        val host: String,
        val port: Int?,
        val query: Map<String, String>,
        val name: String,
    )

    /** Minimal URI splitter; avoids java.net.URI quirks with share links. */
    private fun splitLink(link: String): LinkParts? {
        val schemeEnd = link.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = link.substring(0, schemeEnd).lowercase()
        var rest = link.substring(schemeEnd + 3)

        var name = ""
        val hash = rest.indexOf('#')
        if (hash >= 0) {
            name = percentDecode(rest.substring(hash + 1))
            rest = rest.substring(0, hash)
        }
        var query: Map<String, String> = emptyMap()
        val q = rest.indexOf('?')
        if (q >= 0) {
            query = rest.substring(q + 1).split('&').filter { it.isNotEmpty() }.associate {
                percentDecode(it.substringBefore('=')) to percentDecode(it.substringAfter('=', ""))
            }
            rest = rest.substring(0, q)
        }
        // Drop any path after the authority (share links put path in ?path=).
        val slash = rest.indexOf('/')
        if (slash >= 0) rest = rest.substring(0, slash)

        var userInfo: String? = null
        val at = rest.lastIndexOf('@')
        if (at >= 0) {
            userInfo = rest.substring(0, at)
            rest = rest.substring(at + 1)
        }
        val host: String
        val port: Int?
        if (rest.startsWith("[")) { // IPv6 literal
            val close = rest.indexOf(']')
            if (close < 0) return null
            host = rest.substring(1, close)
            val tail = rest.substring(close + 1)
            port = if (tail.startsWith(":")) tail.substring(1).toIntOrNull() ?: return null else null
        } else {
            val colon = rest.lastIndexOf(':')
            if (colon >= 0) {
                host = rest.substring(0, colon)
                port = rest.substring(colon + 1).toIntOrNull() ?: return null
            } else {
                host = rest
                port = null
            }
        }
        if (port != null && port !in 1..65535) return null
        return LinkParts(scheme, userInfo, host, port, query, name)
    }

    /** Percent-decoding that leaves '+' alone (correct outside form data). */
    private fun percentDecode(s: String): String {
        if (!s.contains('%')) return s
        val bytes = mutableListOf<Byte>()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '%' && i + 2 < s.length) {
                val hex = s.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    bytes.add(hex.toByte())
                    i += 3
                    continue
                }
            }
            c.toString().toByteArray(Charsets.UTF_8).forEach { bytes.add(it) }
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }
}
