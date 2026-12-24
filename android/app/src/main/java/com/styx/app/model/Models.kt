package com.styx.app.model

/** Connection methods. Psiphon variants chain Psiphon over the method under it. */
enum class Method(val id: String, val title: String, val subtitle: String) {
    VLESS("vless", "VLESS", "Worker over WebSocket + TLS"),
    PSIPHON_VLESS("psiphon-vless", "Psiphon over VLESS", "Psiphon chained through the worker"),
    WARP_WG("warp-wg", "WARP WireGuard", "Aether core, WireGuard transport"),
    WARP_MASQUE("warp-masque", "WARP MASQUE", "Aether core, MASQUE transport"),
    PSIPHON_WARP("psiphon-warp", "Psiphon over WARP WG", "Psiphon chained through WARP WireGuard"),
    PSIPHON_MASQUE("psiphon-masque", "Psiphon over MASQUE", "Psiphon chained through WARP MASQUE");

    val needsWorker get() = this == VLESS || this == PSIPHON_VLESS
    val needsWarp get() = this == WARP_WG || this == WARP_MASQUE || this == PSIPHON_WARP || this == PSIPHON_MASQUE
    val needsPsiphon get() = this == PSIPHON_VLESS || this == PSIPHON_WARP || this == PSIPHON_MASQUE
    val isMasque get() = this == WARP_MASQUE || this == PSIPHON_MASQUE

    companion object {
        fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: VLESS
    }
}

enum class UpstreamType { SOCKS5, HTTP, VLESS }

/** Upstream proxy managed in the app (never in the worker). */
data class Upstream(
    val id: String,
    val name: String,
    val type: UpstreamType,
    val host: String,
    val port: Int,
    val user: String = "",
    val pass: String = "",
    // VLESS-only fields
    val uuid: String = "",
    val path: String = "/",
    val sni: String = "",
    val tls: Boolean = true,
)

data class Deployment(
    val id: String,
    val name: String,
    val host: String,          // e.g. styx-ab12cd.myacct.workers.dev
    val uuid: String,
    val path: String,          // e.g. /ws/ab12cd34
    val accountId: String = "", // empty for manually added
    val scriptName: String = "",
    val createdAt: Long = 0L,
)

enum class ScanKind { CLEAN_IP, WARP_ENDPOINT, MASQUE_IP, MASQUE_SNI, MASQUE_PAIR }

/** How the clean-IP scanner picks its candidates. */
enum class ScanMode(val id: String, val title: String) {
    QUICK("quick", "Quick"),
    CUSTOM("custom", "Custom"),
    TEST_LIST("test-list", "Test list"),
    POP("pop", "PoP discovery");

    companion object { fun fromId(id: String?) = entries.firstOrNull { it.id == id } ?: QUICK }
}

data class ScanResult(
    val kind: ScanKind,
    val value: String,        // ip, ip:port, or sni hostname
    val ms: Long,             // -1 = failed
    val detail: String = "",
    val at: Long = 0L,
    val colo: String = "",        // Cloudflare colo from /cdn-cgi/trace, when known
    val jitterMs: Long = -1,      // spread across repeat probes, -1 = unknown
    val lossPct: Int = -1,        // failed probe share 0..100, -1 = unknown
    val speedKbps: Long = -1,     // measured download through the config, -1 = untested
) {
    val ok get() = ms >= 0
}

/** Last known-good parameters per method, reused before rescanning. */
data class LastGood(
    val method: Method,
    val cleanIp: String = "",
    val warpEndpoint: String = "", // ip:port
    val masqueSni: String = "",
    val deploymentId: String = "",
    val upstreamId: String = "",
    val at: Long = 0L,
)

data class AppSettings(
    val themeMode: String = "system", // system | light | dark
    val dynamicColor: Boolean = true,
    val amoled: Boolean = false,
    val fragment: Boolean = false,
    val masqueHttp2: Boolean = false,
    val psiphonRegion: String = "",
    val scanCount: Int = 60,
    val scanConcurrency: Int = 16,
    val autoConnect: Boolean = false,
    val scanMode: String = "quick",       // ScanMode id
    val scanTimeoutMs: Int = 4_000,
    val scanPorts: String = "443",        // comma list, custom mode
    val scanRanges: String = "",          // CIDR list, custom mode (blank = Cloudflare)
    val testList: String = "",            // pasted IPs for test-list mode
    val customSnis: String = "",          // extra MASQUE SNI candidates, one per line/comma
    val masqueTactic: String = "",        // remembered MASQUE winner: "h3" | "h2" | ""
    val masqueNetworkKey: String = "",    // network the tactic memory belongs to
)

enum class ConnPhase { IDLE, SCANNING, CONNECTING, CONNECTED, STOPPING, FAILED }

data class ConnState(
    val phase: ConnPhase = ConnPhase.IDLE,
    val method: Method = Method.VLESS,
    val message: String = "",
    val sinceMs: Long = 0L,
    val upBytes: Long = 0L,
    val downBytes: Long = 0L,
    val upBps: Long = 0L,
    val downBps: Long = 0L,
    val exitInfo: String = "",
    val steps: List<ConnStep> = emptyList(),
)

enum class ConnStepState { PENDING, RUNNING, DONE, FAILED }

data class ConnStep(
    val id: String,
    val label: String,
    val state: ConnStepState = ConnStepState.PENDING,
    val detail: String = "",
)

data class LogLine(val at: Long, val tag: String, val text: String)
