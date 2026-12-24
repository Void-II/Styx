package com.styx.app.state

import android.content.Context
import android.content.Intent
import android.net.TrafficStats
import android.net.VpnService
import android.os.Process
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.styx.app.core.ConfigGen
import com.styx.app.core.Deploy
import com.styx.app.core.CfAccount
import com.styx.app.core.ConnectPlan
import com.styx.app.core.EngineHolder
import com.styx.app.core.MasqueTactics
import com.styx.app.core.Ports
import com.styx.app.core.ScanOptions
import com.styx.app.core.Scanners
import com.styx.app.core.Usage
import com.styx.app.core.WorkerUsage
import com.styx.app.core.coreStatus
import com.styx.app.data.Store
import com.styx.app.model.AppSettings
import com.styx.app.model.ConnPhase
import com.styx.app.model.ConnStep
import com.styx.app.model.ConnStepState
import com.styx.app.model.ConnState
import com.styx.app.model.Deployment
import com.styx.app.model.LastGood
import com.styx.app.model.LogLine
import com.styx.app.model.Method
import com.styx.app.model.ScanKind
import com.styx.app.model.ScanMode
import com.styx.app.model.ScanResult
import com.styx.app.model.Upstream
import com.styx.app.service.StyxVpnService
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Owns all app state and the connect / scan orchestration.
 *
 * Connect flow: reuse last-good parameters when available; otherwise scan
 * first. A failed direct attempt triggers one scan + retry. Engine health
 * arrives through [EngineHolder.onState]; an attempt that does not
 * report "up" within [ENGINE_TIMEOUT_MS] counts as failed.
 */
class AppController(context: Context) : ViewModel() {

    private val appContext: Context = context.applicationContext
    private val store = Store(appContext)
    private val createdAt = System.currentTimeMillis()

    // --- exposed state -----------------------------------------------------

    private val _conn = MutableStateFlow(ConnState())
    val conn: StateFlow<ConnState> = _conn.asStateFlow()

    private val _settings = MutableStateFlow(AppSettings())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private val _method = MutableStateFlow(Method.VLESS)
    val method: StateFlow<Method> = _method.asStateFlow()

    private val _deployments = MutableStateFlow<List<Deployment>>(emptyList())
    val deployments: StateFlow<List<Deployment>> = _deployments.asStateFlow()

    private val _upstreams = MutableStateFlow<List<Upstream>>(emptyList())
    val upstreams: StateFlow<List<Upstream>> = _upstreams.asStateFlow()

    private val _selectedDeploymentId = MutableStateFlow("")
    val selectedDeploymentId: StateFlow<String> = _selectedDeploymentId.asStateFlow()

    private val _selectedUpstreamId = MutableStateFlow("")
    val selectedUpstreamId: StateFlow<String> = _selectedUpstreamId.asStateFlow()

    private val _scanResults = MutableStateFlow<Map<ScanKind, List<ScanResult>>>(emptyMap())
    val scanResults: StateFlow<Map<ScanKind, List<ScanResult>>> = _scanResults.asStateFlow()

    private val _lastGood = MutableStateFlow<Map<Method, LastGood>>(emptyMap())
    val lastGood: StateFlow<Map<Method, LastGood>> = _lastGood.asStateFlow()

    private val _logs = MutableStateFlow<List<LogLine>>(emptyList())
    val logs: StateFlow<List<LogLine>> = _logs.asStateFlow()

    private val _scanning = MutableStateFlow<ScanKind?>(null)
    val scanning: StateFlow<ScanKind?> = _scanning.asStateFlow()

    private val _scanProgress = MutableStateFlow<Pair<Int, Int>?>(null)
    val scanProgress: StateFlow<Pair<Int, Int>?> = _scanProgress.asStateFlow()

    private val _busyMessage = MutableStateFlow<String?>(null)
    val busyMessage: StateFlow<String?> = _busyMessage.asStateFlow()

    private val _speedTesting = MutableStateFlow(false)
    val speedTesting: StateFlow<Boolean> = _speedTesting.asStateFlow()

    private val _masqueMtu = MutableStateFlow(-1)
    val masqueMtu: StateFlow<Int> = _masqueMtu.asStateFlow()

    private val _usage = MutableStateFlow<Map<String, WorkerUsage>>(emptyMap())
    val usage: StateFlow<Map<String, WorkerUsage>> = _usage.asStateFlow()

    private val _usageLoading = MutableStateFlow(false)
    val usageLoading: StateFlow<Boolean> = _usageLoading.asStateFlow()

    /** True when a connect is waiting for the system VPN consent dialog. */
    private val _vpnPermissionNeeded = MutableStateFlow(false)
    val vpnPermissionNeeded: StateFlow<Boolean> = _vpnPermissionNeeded.asStateFlow()

    // --- internals ---------------------------------------------------------

    private var connectJob: Job? = null
    private var scanJob: Job? = null
    private var speedJob: Job? = null
    private var busyJob: Job? = null

    private var pendingForceScan = false
    private var autoConnectDone = false
    private var engineStarted = false
    private var currentPlan: ConnectPlan? = null
    private var lastEngineMessage = ""

    @Volatile private var upWaiter: CompletableDeferred<Boolean>? = null
    @Volatile private var downWaiter: CompletableDeferred<Boolean>? = null

    private val engineLogCallback: (String, String) -> Unit = { tag, text -> log(tag, text) }
    private val engineStateCallback: (ConnPhase, String) -> Unit = { phase, message ->
        when (phase) {
            ConnPhase.CONNECTED -> onEngineState(true, message)
            ConnPhase.FAILED, ConnPhase.IDLE -> onEngineState(false, message)
            else -> if (message.isNotBlank()) lastEngineMessage = message
        }
    }

    init {
        EngineHolder.log = engineLogCallback
        EngineHolder.onState = engineStateCallback

        viewModelScope.launch {
            store.settings.collect { s ->
                _settings.value = s
                maybeAutoConnect(s)
            }
        }
        viewModelScope.launch {
            store.method.collect { m ->
                _method.value = m
                if (_conn.value.phase == ConnPhase.IDLE || _conn.value.phase == ConnPhase.FAILED) {
                    _conn.update { it.copy(method = m) }
                }
            }
        }
        viewModelScope.launch { store.deployments.collect { _deployments.value = it } }
        viewModelScope.launch { store.upstreams.collect { _upstreams.value = it } }
        viewModelScope.launch {
            store.selectedDeploymentId.collect { _selectedDeploymentId.value = it }
        }
        viewModelScope.launch {
            store.selectedUpstreamId.collect { _selectedUpstreamId.value = it }
        }
        viewModelScope.launch { store.scanResults.collect { _scanResults.value = it } }
        viewModelScope.launch { store.lastGood.collect { _lastGood.value = it } }
        viewModelScope.launch { store.usageCache.collect { if (_usage.value.isEmpty()) _usage.value = it } }

        log("app", "Styx ready")
    }

    override fun onCleared() {
        if (EngineHolder.log === engineLogCallback) EngineHolder.log = null
        if (EngineHolder.onState === engineStateCallback) EngineHolder.onState = null
        super.onCleared()
    }

    // --- logging / messages ------------------------------------------------

    fun log(tag: String, text: String) {
        val line = LogLine(System.currentTimeMillis(), tag, text)
        _logs.update { (it + line).takeLast(MAX_LOG_LINES) }
    }

    fun clearLogs() {
        _logs.value = emptyList()
    }

    /** Transient banner message; auto-clears after a few seconds. */
    fun showMessage(message: String) {
        busyJob?.cancel()
        _busyMessage.value = message
        busyJob = viewModelScope.launch {
            delay(4_500)
            if (_busyMessage.value == message) _busyMessage.value = null
        }
    }

    fun clearBusyMessage() {
        busyJob?.cancel()
        _busyMessage.value = null
    }

    private fun setBusy(message: String) {
        busyJob?.cancel()
        _busyMessage.value = message
    }

    // --- selection helpers -------------------------------------------------

    fun selectedDeployment(): Deployment? =
        _deployments.value.firstOrNull { it.id == _selectedDeploymentId.value }
            ?: _deployments.value.firstOrNull()

    fun selectedUpstream(): Upstream? =
        _upstreams.value.firstOrNull { it.id == _selectedUpstreamId.value }

    fun coresStatus(): Map<String, Boolean> = coreStatus(appContext)

    fun setMethod(method: Method) {
        if (_conn.value.phase == ConnPhase.CONNECTED ||
            _conn.value.phase == ConnPhase.CONNECTING ||
            _conn.value.phase == ConnPhase.SCANNING
        ) {
            showMessage("Disconnect before changing the method")
            return
        }
        _method.value = method
        _conn.update { it.copy(method = method, phase = ConnPhase.IDLE, message = "") }
        viewModelScope.launch { store.saveMethod(method) }
        log("app", "Method: ${method.title}")
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings) {
        val next = transform(_settings.value)
        _settings.value = next
        viewModelScope.launch { store.saveSettings(next) }
    }

    // --- VPN permission ----------------------------------------------------

    /** True when the system VPN consent dialog still has to be shown. */
    fun needsVpnPermission(): Boolean = VpnService.prepare(appContext) != null

    /**
     * Entry point for the Connect button. If consent is missing, flags
     * [vpnPermissionNeeded] for the Activity to launch the system dialog;
     * otherwise connects immediately.
     */
    fun requestConnect(forceScan: Boolean = false) {
        if (needsVpnPermission()) {
            pendingForceScan = forceScan
            _vpnPermissionNeeded.value = true
        } else {
            connect(forceScan)
        }
    }

    /** Called by the Activity with the consent dialog result. */
    fun onVpnPermissionResult(granted: Boolean) {
        _vpnPermissionNeeded.value = false
        if (granted || !needsVpnPermission()) {
            connect(pendingForceScan)
        } else {
            showMessage("VPN permission was not granted")
            log("app", "VPN permission denied")
        }
        pendingForceScan = false
    }

    private fun maybeAutoConnect(s: AppSettings) {
        if (autoConnectDone || !s.autoConnect) return
        // Only honour auto-connect from the persisted value at startup, not
        // when the user flips the switch later in Settings.
        if (System.currentTimeMillis() - createdAt > AUTO_CONNECT_WINDOW_MS) {
            autoConnectDone = true
            return
        }
        autoConnectDone = true
        log("app", "Auto-connect on startup")
        requestConnect()
    }

    // --- connect / disconnect ----------------------------------------------

    fun connect(forceScan: Boolean = false) {
        val phase = _conn.value.phase
        if (phase == ConnPhase.CONNECTED || phase == ConnPhase.CONNECTING ||
            phase == ConnPhase.SCANNING
        ) {
            return
        }
        if (needsVpnPermission()) {
            requestConnect(forceScan)
            return
        }
        connectJob?.cancel()
        connectJob = viewModelScope.launch { doConnect(forceScan) }
    }

    fun disconnect() {
        val phase = _conn.value.phase
        if (phase == ConnPhase.IDLE) return
        connectJob?.cancel()
        connectJob = null
        scanJob?.cancel()
        scanJob = null
        speedJob?.cancel()
        speedJob = null
        stopEngine()
        _conn.update {
            it.copy(
                phase = ConnPhase.IDLE,
                message = "",
                sinceMs = 0L,
                upBytes = 0L,
                downBytes = 0L,
                upBps = 0L,
                downBps = 0L,
                exitInfo = "",
                steps = emptyList(),
            )
        }
        log("app", "Disconnected")
    }

    /** Connected but slow: tear down, rescan, reconnect with fresh parameters. */
    fun slow() {
        if (_conn.value.phase != ConnPhase.CONNECTED) return
        log("app", "Slow connection reported; rescanning")
        connectJob?.cancel()
        connectJob = viewModelScope.launch {
            stopEngineAndWait()
            doConnect(forceScan = true)
        }
    }

    private suspend fun doConnect(forceScan: Boolean) {
        val method = _method.value
        val deployment = selectedDeployment()
        beginSteps(method)
        if (method.needsWorker && deployment == null) {
            setStep("scan", ConnStepState.FAILED, "No deployment")
            fail("No deployment selected. Deploy a worker or add one in Profiles.")
            return
        }

        val params = Params.from(_lastGood.value[method])
        // MASQUE pair may live under either MASQUE method's last-good.
        if (method.isMasque && params.masqueSni.isBlank()) {
            val other = if (method == Method.WARP_MASQUE) Method.PSIPHON_MASQUE else Method.WARP_MASQUE
            _lastGood.value[other]?.let {
                if (params.warpEndpoint.isBlank()) params.warpEndpoint = it.warpEndpoint
                params.masqueSni = it.masqueSni
            }
        }
        val kind = scanKindFor(method)
        var scanned = false

        try {
            if (forceScan || !params.usableFor(method)) {
                scanned = true
                if (!scanAndApply(kind, method, params)) return
            } else {
                setStep("scan", ConnStepState.DONE, "Reusing last good parameters")
            }

            if (attemptWithTactics(method, deployment, params)) return

            if (!scanned) {
                log("app", "Direct connect failed; scanning for fresh parameters")
                scanned = true
                if (!scanAndApply(kind, method, params)) return
                if (attemptWithTactics(method, deployment, params)) return
            }

            setStep("core", ConnStepState.FAILED, plainFailure(lastEngineMessage))
            fail(
                plainFailure(lastEngineMessage).ifBlank {
                    "Could not connect with ${method.title}. Check Logs for details."
                },
            )
        } catch (e: CancellationException) {
            _conn.update { it.copy(phase = ConnPhase.IDLE, message = "", steps = emptyList()) }
            throw e
        }
    }

    /**
     * MASQUE methods walk the tactic ladder (remembered winner first:
     * H3 then H2, or reverse); other methods attempt once. The winning
     * tactic is remembered for this network.
     */
    private suspend fun attemptWithTactics(
        method: Method,
        deployment: Deployment?,
        params: Params,
    ): Boolean {
        if (!method.isMasque) return attempt(method, deployment, params, null)
        val remembered = if (_settings.value.masqueNetworkKey == networkKey()) {
            _settings.value.masqueTactic
        } else {
            ""
        }
        for (http2 in MasqueTactics.ladder(remembered)) {
            setStep("core", ConnStepState.RUNNING, "MASQUE ${MasqueTactics.name(http2).uppercase()}")
            if (attempt(method, deployment, params, http2)) {
                updateSettings {
                    it.copy(
                        masqueHttp2 = http2,
                        masqueTactic = MasqueTactics.name(http2),
                        masqueNetworkKey = networkKey(),
                    )
                }
                log("app", "MASQUE tactic ${MasqueTactics.name(http2)} remembered for this network")
                return true
            }
            log("app", "MASQUE ${MasqueTactics.name(http2)} failed; trying next tactic")
        }
        return false
    }

    /** Coarse network identity for tactic memory (no SSID permission needed). */
    private fun networkKey(): String {
        return try {
            val cm = appContext.getSystemService(android.net.ConnectivityManager::class.java)
            val network = cm?.activeNetwork
            val caps = network?.let { cm.getNetworkCapabilities(it) }
            when {
                caps == null -> "unknown"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                caps.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> "other"
            }
        } catch (e: Exception) {
            "unknown"
        }
    }

    private fun plainFailure(raw: String): String {
        val m = raw.lowercase()
        return when {
            raw.isBlank() -> ""
            "did not come up" in m || "timeout" in m ->
                "The core did not come up in time. The network may be blocking this method; try Slow? to rescan or pick another method."
            "permission" in m -> "VPN permission was not granted."
            "no deployment" in m -> raw
            else -> raw
        }
    }

    // --- connection steps ---------------------------------------------------

    private fun beginSteps(method: Method) {
        val scanLabel = when (scanKindFor(method)) {
            ScanKind.CLEAN_IP -> "Scan clean IPs"
            ScanKind.WARP_ENDPOINT -> "Scan WARP endpoints"
            else -> "Scan MASQUE IP + SNI"
        }
        _conn.update {
            it.copy(
                steps = listOf(
                    ConnStep("scan", scanLabel),
                    ConnStep("core", "Start core"),
                    ConnStep("handshake", "Handshake"),
                    ConnStep("verify", "Verify exit"),
                    ConnStep("done", "Connected"),
                ),
            )
        }
    }

    private fun setStep(id: String, state: ConnStepState, detail: String = "") {
        _conn.update { conn ->
            conn.copy(
                steps = conn.steps.map { step ->
                    if (step.id == id) step.copy(state = state, detail = detail) else step
                },
            )
        }
    }

    /** Scans [kind], applies the best result to [params]. False = give up. */
    private suspend fun scanAndApply(kind: ScanKind, method: Method, params: Params): Boolean {
        _conn.update {
            it.copy(phase = ConnPhase.SCANNING, method = method, message = scanLabel(kind))
        }
        setStep("scan", ConnStepState.RUNNING, scanLabel(kind))
        val best = scanInternal(kind)
        if (best == null) {
            setStep("scan", ConnStepState.FAILED, "Nothing reachable")
            fail("Scan found no working ${scanNoun(kind)}. Try again or check the network.")
            return false
        }
        setStep("scan", ConnStepState.DONE, "${best.value} · ${best.ms} ms")
        params.apply(best)
        log("scan", "Best ${scanNoun(kind)}: ${best.value} (${best.ms} ms)")
        return true
    }

    /** Starts the service with a plan and waits for the engine to report up. */
    private suspend fun attempt(
        method: Method,
        deployment: Deployment?,
        params: Params,
        masqueHttp2Override: Boolean?,
    ): Boolean {
        val s = _settings.value
        val plan = ConnectPlan(
            method = method,
            deployment = if (method.needsWorker) deployment else null,
            cleanIp = params.cleanIp,
            warpEndpoint = params.warpEndpoint,
            masqueSni = params.masqueSni,
            upstream = selectedUpstream(),
            fragment = s.fragment,
            masqueHttp2 = masqueHttp2Override ?: s.masqueHttp2,
            psiphonRegion = s.psiphonRegion.trim(),
        )
        currentPlan = plan
        lastEngineMessage = ""
        val waiter = CompletableDeferred<Boolean>()
        upWaiter = waiter
        _conn.update {
            it.copy(
                phase = ConnPhase.CONNECTING,
                method = method,
                message = "Connecting via ${method.title}",
                sinceMs = 0L,
                upBytes = 0L,
                downBytes = 0L,
                upBps = 0L,
                downBps = 0L,
            )
        }
        log("app", "Connecting via ${method.title}")
        setStep("core", ConnStepState.RUNNING, method.title)
        setStep("handshake", ConnStepState.RUNNING, "Waiting for the core")
        EngineHolder.pendingPlan = plan
        engineStarted = true
        try {
            appContext.startForegroundService(
                Intent(appContext, StyxVpnService::class.java)
                    .setAction(StyxVpnService.ACTION_START),
            )
        } catch (e: Exception) {
            engineStarted = false
            lastEngineMessage = "Could not start VPN service: ${e.message ?: e.javaClass.simpleName}"
            log("app", lastEngineMessage)
            return false
        }

        val up = withTimeoutOrNull(ENGINE_TIMEOUT_MS) { waiter.await() }
        if (up == true) {
            markConnected(plan)
            return true
        }
        if (up == null) {
            lastEngineMessage = "Engine did not come up within ${ENGINE_TIMEOUT_MS / 1000}s"
            log("app", lastEngineMessage)
        }
        stopEngine()
        // Give the service a moment to release the TUN / ports before a retry.
        delay(600)
        return false
    }

    private fun markConnected(plan: ConnectPlan) {
        // Only from CONNECTING: guards against a stale "up" after a drop.
        if (_conn.value.phase != ConnPhase.CONNECTING) return
        val now = System.currentTimeMillis()
        _conn.update {
            it.copy(
                phase = ConnPhase.CONNECTED,
                method = plan.method,
                message = lastEngineMessage.ifBlank { "Connected" },
                sinceMs = now,
                exitInfo = "",
            )
        }
        setStep("core", ConnStepState.DONE)
        setStep("handshake", ConnStepState.DONE)
        setStep("verify", ConnStepState.RUNNING, "Checking exit IP")
        setStep("done", ConnStepState.DONE)
        log("app", "Connected via ${plan.method.title}")
        viewModelScope.launch {
            val exit = Scanners.exitInfoViaSocks(Ports.TEST_IN)
            if (_conn.value.phase == ConnPhase.CONNECTED) {
                if (exit.isNotBlank()) {
                    _conn.update { it.copy(exitInfo = exit) }
                    setStep("verify", ConnStepState.DONE, exit)
                    log("app", "Exit: $exit")
                } else {
                    setStep("verify", ConnStepState.DONE, "Exit check silent")
                }
            }
        }
        val good = LastGood(
            method = plan.method,
            cleanIp = plan.cleanIp,
            warpEndpoint = plan.warpEndpoint,
            masqueSni = plan.masqueSni,
            deploymentId = plan.deployment?.id ?: "",
            upstreamId = plan.upstream?.id ?: "",
            at = now,
        )
        _lastGood.update { it + (plan.method to good) }
        viewModelScope.launch { store.saveLastGood(good) }
        startSpeedPolling()
    }

    private fun fail(message: String) {
        speedJob?.cancel()
        speedJob = null
        _conn.update {
            it.copy(
                phase = ConnPhase.FAILED,
                message = message,
                sinceMs = 0L,
                upBps = 0L,
                downBps = 0L,
            )
        }
        log("app", "Failed: $message")
        showMessage(message)
    }

    private fun stopEngine() {
        EngineHolder.pendingPlan = null
        if (!engineStarted) return
        engineStarted = false
        try {
            appContext.startService(
                Intent(appContext, StyxVpnService::class.java)
                    .setAction(StyxVpnService.ACTION_STOP),
            )
        } catch (e: Exception) {
            log("app", "Stop service failed: ${e.message ?: e.javaClass.simpleName}")
            try {
                appContext.stopService(Intent(appContext, StyxVpnService::class.java))
            } catch (_: Exception) {
                // Nothing else we can do; the service will die with the process.
            }
        }
    }

    private suspend fun stopEngineAndWait() {
        speedJob?.cancel()
        speedJob = null
        _conn.update { it.copy(phase = ConnPhase.STOPPING, message = "Restarting") }
        val waiter = CompletableDeferred<Boolean>()
        downWaiter = waiter
        stopEngine()
        withTimeoutOrNull(3_000) { waiter.await() }
        delay(400)
    }

    private fun onEngineState(up: Boolean, message: String) {
        if (message.isNotBlank()) lastEngineMessage = message
        if (up) {
            upWaiter?.complete(true)
            val plan = currentPlan
            if (_conn.value.phase == ConnPhase.CONNECTING && plan != null) {
                markConnected(plan)
            }
        } else {
            engineStarted = false
            upWaiter?.complete(false)
            downWaiter?.complete(true)
            when (_conn.value.phase) {
                ConnPhase.CONNECTED -> {
                    speedJob?.cancel()
                    speedJob = null
                    _conn.update {
                        it.copy(
                            phase = ConnPhase.FAILED,
                            message = message.ifBlank { "Connection dropped" },
                            sinceMs = 0L,
                            upBps = 0L,
                            downBps = 0L,
                        )
                    }
                    log("app", "Connection dropped: ${message.ifBlank { "engine stopped" }}")
                }
                ConnPhase.STOPPING -> {
                    _conn.update { it.copy(phase = ConnPhase.IDLE, message = "") }
                }
                else -> Unit
            }
        }
    }

    // --- speed / session ----------------------------------------------------

    private fun startSpeedPolling() {
        speedJob?.cancel()
        val uid = Process.myUid()
        speedJob = viewModelScope.launch {
            var baseRx = TrafficStats.getUidRxBytes(uid).coerceAtLeast(0L)
            var baseTx = TrafficStats.getUidTxBytes(uid).coerceAtLeast(0L)
            var prevRx = baseRx
            var prevTx = baseTx
            var prevAt = System.currentTimeMillis()
            while (_conn.value.phase == ConnPhase.CONNECTED) {
                delay(1_000)
                if (_conn.value.phase != ConnPhase.CONNECTED) break
                val rx = TrafficStats.getUidRxBytes(uid)
                val tx = TrafficStats.getUidTxBytes(uid)
                if (rx < 0L || tx < 0L) continue // TrafficStats.UNSUPPORTED
                if (rx < baseRx) { baseRx = rx; prevRx = rx }
                if (tx < baseTx) { baseTx = tx; prevTx = tx }
                val now = System.currentTimeMillis()
                val dtSec = ((now - prevAt).coerceAtLeast(1L)) / 1000.0
                val downBps = (((rx - prevRx).coerceAtLeast(0L)) * 8 / dtSec).toLong()
                val upBps = (((tx - prevTx).coerceAtLeast(0L)) * 8 / dtSec).toLong()
                prevRx = rx
                prevTx = tx
                prevAt = now
                _conn.update {
                    if (it.phase != ConnPhase.CONNECTED) {
                        it
                    } else {
                        it.copy(
                            downBytes = (rx - baseRx).coerceAtLeast(0L),
                            upBytes = (tx - baseTx).coerceAtLeast(0L),
                            downBps = downBps,
                            upBps = upBps,
                        )
                    }
                }
            }
        }
    }

    // --- scanning -----------------------------------------------------------

    fun scanKindFor(method: Method): ScanKind = when (method) {
        Method.VLESS, Method.PSIPHON_VLESS -> ScanKind.CLEAN_IP
        Method.WARP_WG, Method.PSIPHON_WARP -> ScanKind.WARP_ENDPOINT
        Method.WARP_MASQUE, Method.PSIPHON_MASQUE -> ScanKind.MASQUE_PAIR
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
        _scanning.value = null
        _scanProgress.value = null
        log("scan", "Scan cancelled by user")
    }

    /** Real download speed test through the running core's SOCKS inbound. */
    fun speedTest() {
        if (_conn.value.phase != ConnPhase.CONNECTED) {
            showMessage("Connect first; the speed test runs through the live config")
            return
        }
        if (_speedTesting.value) return
        _speedTesting.value = true
        viewModelScope.launch {
            try {
                val kbps = Scanners.speedTestKbps(Ports.TEST_IN)
                if (kbps <= 0) {
                    showMessage("Speed test failed through the current config")
                    log("speed", "Speed test failed")
                } else {
                    val label = if (kbps >= 1000) {
                        String.format(java.util.Locale.US, "%.1f Mbps", kbps / 1000.0)
                    } else {
                        "$kbps kbps"
                    }
                    showMessage("Download speed: $label")
                    log("speed", "Download speed $label")
                    attachSpeedToBest(kbps)
                }
            } finally {
                _speedTesting.value = false
            }
        }
    }

    private fun attachSpeedToBest(kbps: Long) {
        val plan = currentPlan ?: return
        val (kind, value) = when {
            plan.cleanIp.isNotBlank() -> ScanKind.CLEAN_IP to plan.cleanIp
            plan.masqueSni.isNotBlank() && plan.warpEndpoint.isNotBlank() ->
                ScanKind.MASQUE_PAIR to "${plan.warpEndpoint.substringBefore(':')}|${plan.masqueSni}"
            plan.warpEndpoint.isNotBlank() -> ScanKind.WARP_ENDPOINT to plan.warpEndpoint
            else -> return
        }
        val list = _scanResults.value[kind] ?: return
        val updated = list.map { r ->
            if (r.value == value || r.value.substringBefore(':') == value) {
                r.copy(speedKbps = kbps)
            } else {
                r
            }
        }
        if (updated != list) {
            _scanResults.update { it + (kind to updated) }
            viewModelScope.launch { store.saveScanResults(kind, updated) }
        }
    }

    /** Export text for a scan kind (share/copy from the UI). */
    fun exportScan(kind: ScanKind): String {
        val rows = _scanResults.value[kind].orEmpty()
        return rows.joinToString("\n") { r ->
            buildString {
                append(r.value)
                if (r.ok) append(" ").append(r.ms).append("ms") else append(" failed")
                if (r.colo.isNotBlank()) append(" colo=").append(r.colo)
                if (r.jitterMs >= 0) append(" jitter=").append(r.jitterMs).append("ms")
                if (r.lossPct >= 0) append(" loss=").append(r.lossPct).append('%')
                if (r.speedKbps > 0) append(" speed=").append(r.speedKbps).append("kbps")
                if (r.detail.isNotBlank()) append(" ").append(r.detail)
            }
        }
    }

    fun scan(kind: ScanKind) {
        val phase = _conn.value.phase
        if (phase == ConnPhase.CONNECTED || phase == ConnPhase.CONNECTING) {
            log("scan", "Scan refused while connected")
            showMessage("Disconnect before scanning")
            return
        }
        if (_scanning.value != null) {
            showMessage("A scan is already running")
            return
        }
        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            val best = scanInternal(kind)
            if (best != null) {
                showMessage("Best ${scanNoun(kind)}: ${best.value} (${best.ms} ms). Tap to apply.")
            }
            // Null case already messaged inside scanInternal.
        }
    }

    fun clearScan(kind: ScanKind) {
        if (_scanning.value == kind) {
            showMessage("Wait for the scan to finish")
            return
        }
        _scanResults.update { it - kind }
        viewModelScope.launch { store.clearScanResults(kind) }
    }

    /** Persists a tapped scan result as the parameter to use next connect. */
    fun applyScanResult(result: ScanResult) {
        if (!result.ok) {
            showMessage("That result failed; pick a working one")
            return
        }
        val method = _method.value
        val existing = _lastGood.value[method] ?: LastGood(method = method)
        val updated = when (result.kind) {
            ScanKind.CLEAN_IP -> existing.copy(cleanIp = result.value.substringBefore(':'))
            ScanKind.WARP_ENDPOINT -> existing.copy(warpEndpoint = result.value)
            ScanKind.MASQUE_IP -> existing.copy(warpEndpoint = result.value)
            ScanKind.MASQUE_SNI -> existing.copy(masqueSni = result.value)
            ScanKind.MASQUE_PAIR -> existing.copy(
                warpEndpoint = result.value.substringBefore('|'),
                masqueSni = result.value.substringAfter('|', ""),
            )
        }.copy(
            deploymentId = selectedDeployment()?.id ?: existing.deploymentId,
            upstreamId = _selectedUpstreamId.value,
            at = System.currentTimeMillis(),
        )
        _lastGood.update { it + (method to updated) }
        viewModelScope.launch { store.saveLastGood(updated) }
        log("scan", "Applied ${scanNoun(result.kind)} ${result.value} for ${method.title}")
        showMessage("Applied ${result.value}")
    }

    private suspend fun scanInternal(kind: ScanKind): ScanResult? {
        val s = _settings.value
        val mode = ScanMode.fromId(s.scanMode)
        val count = when {
            kind == ScanKind.CLEAN_IP && mode == ScanMode.POP ->
                maxOf(s.scanCount.coerceIn(1, 500), 104)
            kind == ScanKind.CLEAN_IP && mode == ScanMode.TEST_LIST ->
                Scanners.parseTestList(s.testList).size.coerceAtLeast(1)
            else -> s.scanCount.coerceIn(1, 500)
        }
        val concurrency = s.scanConcurrency.coerceIn(1, 128)
        _scanning.value = kind
        _scanProgress.value = 0 to count
        log("scan", "Scanning ${scanNoun(kind)}s (count=$count, concurrency=$concurrency)")
        val onProgress: (Int, Int) -> Unit = { done, total ->
            _scanProgress.value = done to total
        }
        return try {
            val results = when (kind) {
                ScanKind.CLEAN_IP -> {
                    val host = selectedDeployment()?.host
                    if (host.isNullOrBlank()) {
                        showMessage("Add or select a deployment before scanning clean IPs")
                        log("scan", "Clean IP scan needs a deployment host")
                        return null
                    }
                    if (mode == ScanMode.TEST_LIST && Scanners.parseTestList(s.testList).isEmpty()) {
                        showMessage("Paste or import IPs first (Test list mode)")
                        return null
                    }
                    Scanners.scanCleanIps(
                        host,
                        ScanOptions(
                            mode = mode,
                            count = count,
                            concurrency = concurrency,
                            timeoutMs = s.scanTimeoutMs,
                            ports = Scanners.parsePorts(s.scanPorts),
                            ranges = Scanners.parseCidrs(s.scanRanges),
                            testIps = Scanners.parseTestList(s.testList),
                        ),
                        onProgress,
                    )
                }
                ScanKind.WARP_ENDPOINT ->
                    Scanners.scanWarpEndpoints(count, concurrency, onProgress,
                        timeoutMs = minOf(s.scanTimeoutMs, 2_500))
                ScanKind.MASQUE_IP ->
                    Scanners.scanMasqueIps(count, concurrency, onProgress, s.scanTimeoutMs)
                ScanKind.MASQUE_SNI ->
                    Scanners.scanMasqueSni(
                        masqueScanIp(), Scanners.parseSnis(s.customSnis),
                        concurrency, onProgress, s.scanTimeoutMs,
                    )
                ScanKind.MASQUE_PAIR -> {
                    val pair = Scanners.scanMasquePair(
                        count, concurrency, Scanners.parseSnis(s.customSnis),
                        onProgress, s.scanTimeoutMs,
                    )
                    if (pair.ips.isNotEmpty()) {
                        _scanResults.update { it + (ScanKind.MASQUE_IP to pair.ips) }
                        viewModelScope.launch { store.saveScanResults(ScanKind.MASQUE_IP, pair.ips) }
                    }
                    if (pair.snis.isNotEmpty()) {
                        _scanResults.update { it + (ScanKind.MASQUE_SNI to pair.snis) }
                        viewModelScope.launch { store.saveScanResults(ScanKind.MASQUE_SNI, pair.snis) }
                    }
                    if (pair.mtu > 0) {
                        _masqueMtu.value = pair.mtu
                        log("scan", "MASQUE path MTU hint: ${pair.mtu} bytes")
                    }
                    pair.pairs
                }
            }
            val sorted = Scanners.sortResults(results)
            _scanResults.update { it + (kind to sorted) }
            viewModelScope.launch { store.saveScanResults(kind, sorted) }
            val best = sorted.firstOrNull { it.ok }
            if (best == null) {
                showMessage("Scan found no working ${scanNoun(kind)}")
            } else {
                // Persist as last-best for the current method right away.
                applyScanResultSilent(best)
            }
            log(
                "scan",
                "Scan done: ${sorted.count { it.ok }}/${sorted.size} working" +
                    (best?.let { ", best ${it.value} (${it.ms} ms)" } ?: ""),
            )
            best
        } catch (e: CancellationException) {
            log("scan", "Scan cancelled")
            throw e
        } catch (e: Exception) {
            log("scan", "Scan failed: ${e.message ?: e.javaClass.simpleName}")
            showMessage("Scan failed: ${e.message ?: e.javaClass.simpleName}")
            null
        } finally {
            _scanning.value = null
            _scanProgress.value = null
        }
    }

    private fun applyScanResultSilent(result: ScanResult) {
        val method = _method.value
        val relevant = when (result.kind) {
            ScanKind.CLEAN_IP -> method.needsWorker
            ScanKind.WARP_ENDPOINT -> method == Method.WARP_WG || method == Method.PSIPHON_WARP
            ScanKind.MASQUE_IP, ScanKind.MASQUE_SNI, ScanKind.MASQUE_PAIR -> method.isMasque
        }
        if (!relevant) return
        val existing = _lastGood.value[method] ?: LastGood(method = method)
        val updated = when (result.kind) {
            ScanKind.CLEAN_IP -> existing.copy(cleanIp = result.value.substringBefore(':'))
            ScanKind.WARP_ENDPOINT, ScanKind.MASQUE_IP -> existing.copy(warpEndpoint = result.value)
            ScanKind.MASQUE_SNI -> existing.copy(masqueSni = result.value)
            ScanKind.MASQUE_PAIR -> existing.copy(
                warpEndpoint = result.value.substringBefore('|'),
                masqueSni = result.value.substringAfter('|', ""),
            )
        }.copy(at = System.currentTimeMillis())
        _lastGood.update { it + (method to updated) }
        viewModelScope.launch { store.saveLastGood(updated) }
    }

    /** IP the MASQUE SNI probe dials: last endpoint if known, else a WARP anycast IP. */
    private fun masqueScanIp(): String {
        val endpoint = _lastGood.value[Method.WARP_MASQUE]?.warpEndpoint
            ?: _lastGood.value[Method.PSIPHON_MASQUE]?.warpEndpoint
            ?: _scanResults.value[ScanKind.MASQUE_IP]?.firstOrNull { it.ok }?.value
            ?: _lastGood.value[Method.WARP_WG]?.warpEndpoint
            ?: ""
        val ip = endpoint.substringBefore(':').trim()
        if (ip.isNotBlank()) return ip
        val cleanIp = _lastGood.value[Method.VLESS]?.cleanIp ?: ""
        return cleanIp.ifBlank { DEFAULT_WARP_IP }
    }

    private fun scanLabel(kind: ScanKind): String = when (kind) {
        ScanKind.CLEAN_IP -> "Scanning clean IPs"
        ScanKind.WARP_ENDPOINT -> "Scanning WARP endpoints"
        ScanKind.MASQUE_IP -> "Scanning MASQUE IPs"
        ScanKind.MASQUE_SNI -> "Scanning MASQUE SNIs"
        ScanKind.MASQUE_PAIR -> "Scanning MASQUE IP + SNI"
    }

    private fun scanNoun(kind: ScanKind): String = when (kind) {
        ScanKind.CLEAN_IP -> "clean IP"
        ScanKind.WARP_ENDPOINT -> "WARP endpoint"
        ScanKind.MASQUE_IP -> "MASQUE IP"
        ScanKind.MASQUE_SNI -> "MASQUE SNI"
        ScanKind.MASQUE_PAIR -> "MASQUE pair"
    }

    // --- deployments --------------------------------------------------------

    fun addDeployment(deployment: Deployment) {
        val withId = if (deployment.id.isBlank()) {
            deployment.copy(id = UUID.randomUUID().toString())
        } else {
            deployment
        }
        val next = _deployments.value.filterNot { it.id == withId.id } + withId
        _deployments.value = next
        viewModelScope.launch {
            store.saveDeployments(next)
            store.saveSelectedDeploymentId(withId.id)
        }
        _selectedDeploymentId.value = withId.id
        log("app", "Deployment added: ${withId.name} (${withId.host})")
        showMessage("Deployment ${withId.host} selected")
    }

    fun removeDeployment(id: String) {
        val removed = _deployments.value.firstOrNull { it.id == id }
        val next = _deployments.value.filterNot { it.id == id }
        _deployments.value = next
        viewModelScope.launch { store.saveDeployments(next) }
        if (_selectedDeploymentId.value == id) {
            selectDeployment(next.firstOrNull()?.id ?: "")
        }
        if (removed != null) log("app", "Deployment removed: ${removed.host}")
    }

    fun selectDeployment(id: String) {
        _selectedDeploymentId.value = id
        viewModelScope.launch { store.saveSelectedDeploymentId(id) }
    }

    suspend fun savedCfToken(): String = store.cfToken()

    /** Step 1 of deploy: verify the token by listing its accounts. */
    suspend fun fetchAccounts(token: String): Result<List<CfAccount>> {
        val trimmed = token.trim()
        if (trimmed.isBlank()) {
            return Result.failure(IllegalArgumentException("Paste a Cloudflare API token first"))
        }
        val result = Deploy.listAccounts(trimmed)
        result.onSuccess {
            viewModelScope.launch { store.saveCfToken(trimmed) }
            log("deploy", "Token OK, ${it.size} account(s)")
        }.onFailure {
            log("deploy", "Token check failed: ${it.message ?: it.javaClass.simpleName}")
        }
        return result
    }

    /** Step 2 of deploy: create the worker on [account] and select it. */
    fun deploy(token: String, account: CfAccount) {
        setBusy("Deploying worker to ${account.name}")
        log("deploy", "Deploying worker to account ${account.name}")
        viewModelScope.launch {
            Deploy.deployWorker(token.trim(), account)
                .onSuccess { deployment ->
                    addDeployment(deployment)
                    log("deploy", "Deployed ${deployment.host}")
                    showMessage("Deployed ${deployment.host}")
                }
                .onFailure {
                    val msg = "Deploy failed: ${it.message ?: it.javaClass.simpleName}"
                    log("deploy", msg)
                    showMessage(msg)
                }
        }
    }

    // --- upstreams ----------------------------------------------------------

    fun parseUpstreamLink(link: String): Upstream? = ConfigGen.parseProxyLink(link.trim())

    fun addUpstream(upstream: Upstream) {
        val withId = if (upstream.id.isBlank()) {
            upstream.copy(id = UUID.randomUUID().toString())
        } else {
            upstream
        }
        val next = _upstreams.value.filterNot { it.id == withId.id } + withId
        _upstreams.value = next
        viewModelScope.launch { store.saveUpstreams(next) }
        selectUpstream(withId.id)
        log("app", "Upstream added: ${withId.name} (${withId.type} ${withId.host}:${withId.port})")
    }

    fun updateUpstream(upstream: Upstream) {
        val next = _upstreams.value.map { if (it.id == upstream.id) upstream else it }
        _upstreams.value = next
        viewModelScope.launch { store.saveUpstreams(next) }
        log("app", "Upstream updated: ${upstream.name}")
    }

    fun removeUpstream(id: String) {
        val removed = _upstreams.value.firstOrNull { it.id == id }
        val next = _upstreams.value.filterNot { it.id == id }
        _upstreams.value = next
        viewModelScope.launch { store.saveUpstreams(next) }
        if (_selectedUpstreamId.value == id) selectUpstream("")
        if (removed != null) log("app", "Upstream removed: ${removed.name}")
    }

    /** Empty [id] means no upstream (direct egress from the method). */
    fun selectUpstream(id: String) {
        _selectedUpstreamId.value = id
        viewModelScope.launch { store.saveSelectedUpstreamId(id) }
    }

    // --- plan parameters ----------------------------------------------------

    private class Params(
        var cleanIp: String = "",
        var warpEndpoint: String = "",
        var masqueSni: String = "",
    ) {
        fun usableFor(method: Method): Boolean = when (method) {
            Method.VLESS, Method.PSIPHON_VLESS -> cleanIp.isNotBlank()
            Method.WARP_WG, Method.PSIPHON_WARP -> warpEndpoint.isNotBlank()
            Method.WARP_MASQUE, Method.PSIPHON_MASQUE ->
                warpEndpoint.isNotBlank() && masqueSni.isNotBlank()
        }

        fun apply(result: ScanResult) {
            when (result.kind) {
                ScanKind.CLEAN_IP -> cleanIp = result.value.substringBefore(':')
                ScanKind.WARP_ENDPOINT, ScanKind.MASQUE_IP -> warpEndpoint = result.value
                ScanKind.MASQUE_SNI -> masqueSni = result.value
                ScanKind.MASQUE_PAIR -> {
                    warpEndpoint = result.value.substringBefore('|')
                    masqueSni = result.value.substringAfter('|', masqueSni)
                }
            }
        }

        companion object {
            fun from(good: LastGood?): Params = Params(
                cleanIp = good?.cleanIp ?: "",
                warpEndpoint = good?.warpEndpoint ?: "",
                masqueSni = good?.masqueSni ?: "",
            )
        }
    }

    private companion object {
        const val MAX_LOG_LINES = 500
        const val ENGINE_TIMEOUT_MS = 20_000L
        const val AUTO_CONNECT_WINDOW_MS = 15_000L
        const val DEFAULT_WARP_IP = "162.159.192.1"
    }
    /** Refresh Cloudflare worker usage for all deployed workers (cached in Store). */
    fun refreshUsage() {
        if (_usageLoading.value) return
        val targets = _deployments.value.filter { it.accountId.isNotBlank() && it.scriptName.isNotBlank() }
        if (targets.isEmpty()) return
        _usageLoading.value = true
        viewModelScope.launch {
            try {
                val token = store.cfToken()
                if (token.isBlank()) {
                    _usage.value = targets.associate {
                        it.scriptName to WorkerUsage(it.scriptName, permissionMissing = true,
                            fetchedAt = System.currentTimeMillis())
                    }
                    return@launch
                }
                val next = _usage.value.toMutableMap()
                for (d in targets) {
                    next[d.scriptName] = Usage.fetch(token, d.accountId, d.scriptName)
                }
                _usage.value = next
                store.saveUsageCache(next)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("usage", "refresh failed: ${e.message}")
            } finally {
                _usageLoading.value = false
            }
        }
    }

}
