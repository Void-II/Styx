package com.styx.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.VpnKey
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.ui.draw.shadow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.styx.app.core.Deploy
import com.styx.app.core.CfAccount
import com.styx.app.model.ConnPhase
import com.styx.app.model.ConnStepState
import com.styx.app.model.ScanMode
import com.styx.app.model.ScanResult
import com.styx.app.core.Scanners
import com.styx.app.model.Deployment
import com.styx.app.model.Method
import com.styx.app.model.ScanKind
import com.styx.app.core.WorkerUsage
import com.styx.app.core.msUntilUtcMidnight
import com.styx.app.model.Upstream
import com.styx.app.model.UpstreamType
import com.styx.app.state.AppController
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ---------------------------------------------------------------------------
// Formatting helpers
// ---------------------------------------------------------------------------

internal fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.1f KB".format(Locale.US, kb)
    val mb = kb / 1024.0
    if (mb < 1024) return "%.1f MB".format(Locale.US, mb)
    return "%.2f GB".format(Locale.US, mb / 1024.0)
}

internal fun formatBps(bps: Long): String {
    if (bps < 1000) return "$bps bps"
    val kb = bps / 1000.0
    if (kb < 1000) return "%.1f Kbps".format(Locale.US, kb)
    val mb = kb / 1000.0
    if (mb < 1000) return "%.2f Mbps".format(Locale.US, mb)
    return "%.2f Gbps".format(Locale.US, mb / 1000.0)
}

/** Speed figure split into value + unit for display typography. */
internal fun splitBps(bps: Long): Pair<String, String> {
    val full = formatBps(bps)
    val idx = full.lastIndexOf(' ')
    return if (idx > 0) full.substring(0, idx) to full.substring(idx + 1) else full to ""
}

internal fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000).coerceAtLeast(0)
    val h = totalSec / 3600
    val m = (totalSec % 3600) / 60
    val s = totalSec % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
}

private fun methodIcon(method: Method): ImageVector = when (method) {
    Method.VLESS -> Icons.Outlined.VpnKey
    Method.PSIPHON_VLESS -> Icons.Outlined.Security
    Method.WARP_WG -> Icons.Outlined.Wifi
    Method.WARP_MASQUE -> Icons.Outlined.Language
    Method.PSIPHON_WARP -> Icons.Outlined.Security
    Method.PSIPHON_MASQUE -> Icons.Outlined.Security
}

private fun methodInfo(method: Method): String = when (method) {
    Method.VLESS ->
        "Traffic goes through your own Cloudflare Worker over WebSocket + TLS. " +
            "A clean Cloudflare IP is scanned and dialled directly while the worker " +
            "hostname stays in the SNI and Host, so the connection looks like ordinary " +
            "HTTPS to Cloudflare. Needs a deployment from Profiles."
    Method.PSIPHON_VLESS ->
        "Psiphon runs on top of the VLESS worker tunnel. The worker carries the " +
            "Psiphon connection, which then provides the exit. Slower to start, but " +
            "the exit is Psiphon's network instead of Cloudflare's."
    Method.WARP_WG ->
        "Cloudflare WARP through the Aether core using WireGuard. Endpoints are " +
            "scanned for the fastest reachable WARP address. No worker needed."
    Method.WARP_MASQUE ->
        "Cloudflare WARP through the Aether core using MASQUE (HTTP/3, or HTTP/2 " +
            "if enabled in Settings). The SNI presented to the endpoint is scanned " +
            "for one that passes. No worker needed."
    Method.PSIPHON_WARP ->
        "Psiphon runs on top of the WARP WireGuard tunnel. WARP carries the " +
            "Psiphon connection, which then provides the exit."
    Method.PSIPHON_MASQUE ->
        "Psiphon runs on top of the WARP MASQUE tunnel, using the scanned " +
            "endpoint IP and SNI pair. MASQUE carries the Psiphon connection, " +
            "which then provides the exit. If HTTP/3 fails, Styx retries over " +
            "HTTP/2 and remembers the winner for this network."
}

private fun scanKindTitle(kind: ScanKind): String = when (kind) {
    ScanKind.CLEAN_IP -> "Clean IP scanner"
    ScanKind.WARP_ENDPOINT -> "WARP endpoint scanner"
    ScanKind.MASQUE_IP -> "MASQUE IP scanner"
    ScanKind.MASQUE_SNI -> "MASQUE SNI scanner"
    ScanKind.MASQUE_PAIR -> "MASQUE IP + SNI scanner"
}

private fun scanKindSubtitle(kind: ScanKind): String = when (kind) {
    ScanKind.CLEAN_IP -> "Cloudflare IPs that answer for your worker"
    ScanKind.WARP_ENDPOINT -> "Reachable WARP WireGuard endpoints"
    ScanKind.MASQUE_IP -> "WARP endpoint IPs answering QUIC/H3 or TLS/H2"
    ScanKind.MASQUE_SNI -> "SNI hostnames that pass to the MASQUE endpoint"
    ScanKind.MASQUE_PAIR -> "Endpoint IP and SNI scanned together, best pair applied"
}

private fun scanKindInfo(kind: ScanKind): String = when (kind) {
    ScanKind.CLEAN_IP ->
        "Staged probe: repeat TCP connects (latency, jitter, loss), TLS with " +
            "your worker hostname in the SNI, then a Cloudflare trace check for " +
            "the colo. Quick samples Cloudflare ranges, Custom takes your " +
            "ranges/ports, Test list probes pasted or imported IPs, and PoP " +
            "discovery reports reachable colos. If ranges are blocked, IPs from " +
            "Cloudflare-fronted domains are tried as a fallback."
    ScanKind.WARP_ENDPOINT ->
        "Probes candidate WARP endpoint addresses and keeps the fastest reachable " +
            "ones. Tap a result to apply it; the next connect uses it directly " +
            "instead of scanning again."
    ScanKind.MASQUE_IP ->
        "Probes WARP range IPs for QUIC/H3 and TLS/H2 answers. Tap a result to " +
            "apply it as the MASQUE endpoint."
    ScanKind.MASQUE_SNI ->
        "Probes candidate SNI hostnames against the MASQUE endpoint with TLS " +
            "ALPN h2 and an HTTP/2 SETTINGS check. Tap a result to apply it."
    ScanKind.MASQUE_PAIR ->
        "Scans MASQUE endpoint IPs first, then SNI hostnames against the best " +
            "IP (TLS ALPN h2 + HTTP/2 SETTINGS), and ranks IP+SNI pairs. Tap a " +
            "pair to apply both; Slow? rescans the pair. Custom SNIs can be " +
            "added in Tools."
}

@Composable
private fun BusyBanner(controller: AppController) {
    val busy by controller.busyMessage.collectAsState()
    val message = busy ?: return
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 14.dp),
        shape = CircleShape,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Row(
            modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            IconButton(onClick = { controller.clearBusyMessage() }) {
                Icon(Icons.Outlined.Close, contentDescription = "Dismiss")
            }
        }
    }
}

@Composable
private fun ScanProgress(controller: AppController, kind: ScanKind) {
    val scanning by controller.scanning.collectAsState()
    val progress by controller.scanProgress.collectAsState()
    if (scanning != kind) return
    Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
        val p = progress
        if (p != null && p.second > 0) {
            LinearProgressIndicator(
                progress = { (p.first.toFloat() / p.second).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "Scanned ${p.first} of ${p.second}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
            )
        } else {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
    }
}

// ---------------------------------------------------------------------------
// Dashboard
// ---------------------------------------------------------------------------

@Composable
fun DashboardScreen(controller: AppController) {
    val conn by controller.conn.collectAsState()
    val method by controller.method.collectAsState()
    val deployments by controller.deployments.collectAsState()
    val upstreams by controller.upstreams.collectAsState()
    val selectedDeploymentId by controller.selectedDeploymentId.collectAsState()
    val selectedUpstreamId by controller.selectedUpstreamId.collectAsState()
    val lastGood by controller.lastGood.collectAsState()
    val scanning by controller.scanning.collectAsState()

    val connected = conn.phase == ConnPhase.CONNECTED
    val working = conn.phase == ConnPhase.CONNECTING ||
        conn.phase == ConnPhase.SCANNING || conn.phase == ConnPhase.STOPPING

    // Recent download speed history for the sparkline.
    val history = remember { mutableStateListOf<Long>() }
    val upHistory = remember { mutableStateListOf<Long>() }
    LaunchedEffect(connected) {
        if (connected) {
            while (true) {
                history.add(controller.conn.value.downBps)
                upHistory.add(controller.conn.value.upBps)
                while (history.size > 40) history.removeAt(0)
                while (upHistory.size > 40) upHistory.removeAt(0)
                delay(1_000)
            }
        } else if (controller.conn.value.phase == ConnPhase.IDLE) {
            history.clear()
            upHistory.clear()
        }
    }

    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(connected) {
        while (connected) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }

    val deployment = deployments.firstOrNull { it.id == selectedDeploymentId }
        ?: deployments.firstOrNull()
    val upstream = upstreams.firstOrNull { it.id == selectedUpstreamId }
    val good = lastGood[method]

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        BusyBanner(controller)

        // Status card: exit/state hero, big speed figure, live chart.
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(10.dp, SquircleShape(24.dp)),
            shape = SquircleShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ) {
            Column(modifier = Modifier.padding(horizontal = 20.dp, vertical = 18.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(
                                when (conn.phase) {
                                    ConnPhase.CONNECTED -> Color(0xFF30D158)
                                    ConnPhase.FAILED -> MaterialTheme.colorScheme.error
                                    ConnPhase.IDLE ->
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                                    else -> Color(0xFFFF9F0A)
                                },
                            ),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = when (conn.phase) {
                            ConnPhase.IDLE -> "NOT CONNECTED"
                            ConnPhase.SCANNING -> "SCANNING"
                            ConnPhase.CONNECTING -> "CONNECTING"
                            ConnPhase.CONNECTED -> "CONNECTED"
                            ConnPhase.STOPPING -> "RESTARTING"
                            ConnPhase.FAILED -> "CONNECTION FAILED"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.weight(1f))
                    if (connected && conn.sinceMs > 0) {
                        Text(
                            text = formatDuration(now - conn.sinceMs),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = method.title,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = when {
                        connected && conn.exitInfo.isNotBlank() -> conn.exitInfo
                        conn.message.isNotBlank() && conn.phase != ConnPhase.CONNECTED ->
                            conn.message
                        else -> method.subtitle
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (conn.phase == ConnPhase.FAILED) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )

                Spacer(Modifier.height(18.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "DOWNLOAD",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val down = if (connected) splitBps(conn.downBps) else "—" to ""
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text(
                                text = down.first,
                                style = MaterialTheme.typography.displayLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                            )
                            if (down.second.isNotBlank()) {
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = down.second,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 7.dp),
                                )
                            }
                        }
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(
                            text = "UPLOAD",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text(
                            text = if (connected) formatBps(conn.upBps) else "—",
                            style = MaterialTheme.typography.titleLarge,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                        )
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = if (connected) {
                                "↓ ${formatBytes(conn.downBytes)}  ↑ ${formatBytes(conn.upBytes)}"
                            } else {
                                "No session traffic"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                SpeedSparkline(history, upHistory)
            }
        }

        Spacer(Modifier.height(14.dp))

        if (connected) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { controller.disconnect() },
                    modifier = Modifier
                        .weight(1.4f)
                        .height(58.dp)
                        .pressScale(),
                    shape = CircleShape,
                ) {
                    Icon(Icons.Outlined.Stop, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = if (conn.sinceMs > 0) {
                            formatDuration(now - conn.sinceMs)
                        } else {
                            "Disconnect"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                FilledTonalButton(
                    onClick = { controller.slow() },
                    modifier = Modifier
                        .weight(1f)
                        .height(58.dp)
                        .pressScale(),
                    shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Slow?", style = MaterialTheme.typography.titleMedium)
                }
            }
        } else if (working) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier
                        .weight(1.4f)
                        .height(58.dp),
                    shape = CircleShape,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = when (conn.phase) {
                            ConnPhase.SCANNING -> "Scanning"
                            ConnPhase.STOPPING -> "Restarting"
                            else -> "Connecting"
                        },
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
                FilledTonalButton(
                    onClick = { controller.disconnect() },
                    modifier = Modifier
                        .weight(1f)
                        .height(58.dp)
                        .pressScale(),
                    shape = CircleShape,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ),
                ) {
                    Text("Cancel", style = MaterialTheme.typography.titleMedium)
                }
            }
            if (scanning != null) {
                Spacer(Modifier.height(10.dp))
                ScanProgress(controller, scanning!!)
            }
        } else {
            Button(
                onClick = { controller.requestConnect() },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(62.dp)
                    .pressScale(),
                shape = CircleShape,
            ) {
                Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                Spacer(Modifier.width(8.dp))
                Text("Connect", style = MaterialTheme.typography.titleMedium)
            }
            Spacer(Modifier.height(4.dp))
            TextButton(
                onClick = { controller.requestConnect(forceScan = true) },
                modifier = Modifier.align(Alignment.CenterHorizontally),
            ) {
                Icon(
                    Icons.Outlined.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text("Rescan and connect")
            }
        }
        if (conn.steps.isNotEmpty()) {
            SectionHeader("Connection steps")
            GroupCard {
                conn.steps.forEachIndexed { index, step ->
                    if (index > 0) InsetDivider(startIndent = 20)
                    Row(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(22.dp)
                                .clip(CircleShape)
                                .background(
                                    when (step.state) {
                                        ConnStepState.DONE -> Color(0xFF30D158)
                                        ConnStepState.FAILED -> MaterialTheme.colorScheme.error
                                        ConnStepState.RUNNING -> Color(0xFFFF9F0A)
                                        ConnStepState.PENDING ->
                                            MaterialTheme.colorScheme.surfaceVariant
                                    },
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (step.state == ConnStepState.DONE) {
                                Icon(
                                    Icons.Outlined.Check,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp),
                                )
                            } else if (step.state == ConnStepState.RUNNING) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(13.dp),
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                )
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(step.label, style = MaterialTheme.typography.bodyLarge)
                            if (step.detail.isNotBlank()) {
                                Text(
                                    step.detail,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (connected) {
            val speedTesting by controller.speedTesting.collectAsState()
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = { controller.speedTest() },
                enabled = !speedTesting,
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = CircleShape,
            ) {
                if (speedTesting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                    Text("Testing download speed…")
                } else {
                    Icon(Icons.Outlined.Speed, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Speed test through this config")
                }
            }
        }
        val usage by controller.usage.collectAsState()
        val usageLoading by controller.usageLoading.collectAsState()
        LaunchedEffect(Unit) { controller.refreshUsage() }
        if (deployment != null && deployment.accountId.isNotBlank() &&
            deployment.scriptName.isNotBlank()
        ) {
            SectionHeader("Worker usage")
            WorkerUsageCard(
                deployment = deployment,
                usage = usage[deployment.scriptName],
                loading = usageLoading,
                onRefresh = { controller.refreshUsage() },
            )
        }

        SectionHeader("Current setup")
        GroupCard {
            RowItem(
                title = "Method",
                subtitle = method.title,
                icon = methodIcon(method),
            )
            InsetDivider()
            if (method.needsWorker) {
                RowItem(
                    title = "Deployment",
                    subtitle = deployment?.host ?: "None — add one in Profiles",
                    icon = Icons.Outlined.Dns,
                )
                InsetDivider()
                ParamRow("Clean IP", good?.cleanIp)
            }
            if (method == Method.WARP_WG || method == Method.PSIPHON_WARP) {
                ParamRow("WARP endpoint", good?.warpEndpoint)
            }
            if (method.isMasque) {
                ParamRow("MASQUE IP", good?.warpEndpoint)
                InsetDivider()
                ParamRow("MASQUE SNI", good?.masqueSni)
            }
            InsetDivider()
            RowItem(
                title = "Upstream",
                subtitle = upstream?.let { "${it.name} (${it.type} ${it.host}:${it.port})" }
                    ?: "None",
                icon = Icons.Outlined.Language,
            )
        }
        Spacer(Modifier.height(104.dp))
    }
}

@Composable
private fun ParamRow(title: String, value: String?) {
    RowItem(title = title, icon = Icons.Outlined.Wifi) {
        Text(
            text = value?.ifBlank { null } ?: "Not scanned yet",
            style = MaterialTheme.typography.bodyMedium,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SpeedSparkline(history: List<Long>, upHistory: List<Long>) {
    val downColor = MaterialTheme.colorScheme.primary
    val upColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
    Canvas(
        modifier = Modifier
            .fillMaxWidth()
            .height(72.dp),
    ) {
        val max = maxOf(
            history.maxOrNull() ?: 1L,
            upHistory.maxOrNull() ?: 1L,
            1L,
        ).toFloat()
        fun series(values: List<Long>, color: Color, fill: Boolean) {
            if (values.size < 2) return
            val stepX = size.width / (values.size - 1).coerceAtLeast(1)
            val points = values.mapIndexed { index, value ->
                Offset(
                    x = index * stepX,
                    y = size.height - (value / max) * (size.height - 8f) - 4f,
                )
            }
            val line = Path().apply {
                moveTo(points.first().x, points.first().y)
                for (i in 1 until points.size) {
                    val prev = points[i - 1]
                    val cur = points[i]
                    val midX = (prev.x + cur.x) / 2f
                    cubicTo(midX, prev.y, midX, cur.y, cur.x, cur.y)
                }
            }
            if (fill) {
                val area = Path().apply {
                    addPath(line)
                    lineTo(points.last().x, size.height)
                    lineTo(points.first().x, size.height)
                    close()
                }
                drawPath(
                    area,
                    Brush.verticalGradient(
                        listOf(color.copy(alpha = 0.16f), color.copy(alpha = 0f)),
                    ),
                )
            }
            drawPath(line, color, style = Stroke(width = 2.5f))
        }
        series(upHistory, upColor, fill = false)
        series(history, downColor, fill = true)
    }
}

// ---------------------------------------------------------------------------
// Methods
// ---------------------------------------------------------------------------

@Composable
fun MethodsScreen(controller: AppController) {
    val method by controller.method.collectAsState()
    val conn by controller.conn.collectAsState()
    val scanResults by controller.scanResults.collectAsState()
    val scanning by controller.scanning.collectAsState()
    val lastGood by controller.lastGood.collectAsState()
    var infoMethod by remember { mutableStateOf<Method?>(null) }

    val connected = conn.phase == ConnPhase.CONNECTED || conn.phase == ConnPhase.CONNECTING
    val kind = controller.scanKindFor(method)
    val results = scanResults[kind].orEmpty()
    val good = lastGood[method]
    val appliedValue = when (kind) {
        ScanKind.CLEAN_IP -> good?.cleanIp
        ScanKind.WARP_ENDPOINT -> good?.warpEndpoint
        ScanKind.MASQUE_IP -> good?.warpEndpoint
        ScanKind.MASQUE_SNI -> good?.masqueSni
        ScanKind.MASQUE_PAIR ->
            if (!good?.warpEndpoint.isNullOrBlank() && !good?.masqueSni.isNullOrBlank()) {
                "${good!!.warpEndpoint}|${good.masqueSni}"
            } else {
                null
            }
    }
    var onlyWorking by remember(kind) { mutableStateOf(false) }
    var sortBySpeed by remember(kind) { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val shownResults = results
        .filter { !onlyWorking || it.ok }
        .let { list ->
            if (sortBySpeed) {
                list.sortedWith(
                    compareByDescending<ScanResult> { it.speedKbps }
                        .thenBy { if (it.ok) it.ms else Long.MAX_VALUE },
                )
            } else {
                list
            }
        }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        BusyBanner(controller)
        SectionHeader("Connection method", modifier = Modifier.padding(top = 0.dp))
        // Method node cards, two-up like FlClash proxy cards.
        Method.entries.chunked(2).forEach { rowMethods ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                rowMethods.forEach { m ->
                    val enabled = !connected || m == method
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(128.dp)
                            .alpha(if (enabled) 1f else 0.45f)
                            .pressScale(enabled)
                            .clickable(
                                enabled = enabled,
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { controller.setMethod(m) },
                        shape = SquircleShape(20.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconWell(methodIcon(m))
                                Spacer(Modifier.weight(1f))
                                IconButton(
                                    onClick = { infoMethod = m },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(
                                        Icons.Outlined.Info,
                                        contentDescription = "About ${m.title}",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp),
                                    )
                                }
                                SelectionBadge(selected = m == method)
                            }
                            Spacer(Modifier.weight(1f))
                            Text(
                                text = m.title,
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = m.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (rowMethods.size == 1) Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(10.dp))
        }
        if (connected) {
            Text(
                text = "Disconnect to change the method or run a scan.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp),
            )
        }

        SectionHeader("Scanner")
        GroupCard(title = scanKindTitle(kind), infoText = scanKindInfo(kind)) {
            RowItem(title = scanKindSubtitle(kind), icon = Icons.Outlined.Search) {}
            if (kind == ScanKind.CLEAN_IP) {
                CleanIpScanControls(controller)
            }
            if (kind == ScanKind.MASQUE_PAIR) {
                val mtu by controller.masqueMtu.collectAsState()
                if (mtu > 0) {
                    RowItem(
                        title = "Path MTU hint",
                        subtitle = "$mtu bytes answered QUIC on the best IP",
                        icon = Icons.Outlined.Speed,
                    )
                }
            }
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { controller.scan(kind) },
                    enabled = scanning == null && !connected,
                    modifier = Modifier.weight(1f),
                    shape = CircleShape,
                ) {
                    if (scanning == kind) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Scanning…")
                    } else {
                        Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Scan")
                    }
                }
                if (scanning == kind) {
                    OutlinedButton(
                        onClick = { controller.cancelScan() },
                        shape = CircleShape,
                    ) {
                        Text("Cancel")
                    }
                }
                OutlinedButton(
                    onClick = { controller.clearScan(kind) },
                    enabled = results.isNotEmpty() && scanning == null,
                    shape = CircleShape,
                ) {
                    Text("Clear")
                }
            }
            ScanProgress(controller, kind)
            if (results.isNotEmpty()) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChipLike("Working only", onlyWorking) { onlyWorking = !onlyWorking }
                    FilterChipLike("By speed", sortBySpeed) { sortBySpeed = !sortBySpeed }
                    Spacer(Modifier.weight(1f))
                    TextButton(
                        onClick = {
                            results.firstOrNull { it.ok }?.let { controller.applyScanResult(it) }
                        },
                        enabled = results.any { it.ok },
                    ) { Text("Apply best") }
                    IconButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(controller.exportScan(kind)))
                            controller.showMessage("Results copied")
                        },
                        modifier = Modifier.size(36.dp),
                    ) {
                        Icon(
                            Icons.Outlined.ContentCopy,
                            contentDescription = "Copy all results",
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
                val colos = Scanners.groupByColo(results)
                if (colos.isNotEmpty()) {
                    Text(
                        text = "Reachable colos: " +
                            colos.joinToString("  ") { "${it.first} ${it.second}ms" },
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    )
                }
            }
            if (shownResults.isEmpty()) {
                if (scanning != kind) {
                    EmptyState(
                        if (results.isEmpty()) "No results yet. Run a scan."
                        else "No working results. Turn off the filter.",
                        Icons.Outlined.Search,
                    )
                }
            } else {
                ScanResultRows(controller, shownResults, appliedValue)
            }
            if (kind == ScanKind.MASQUE_PAIR) {
                val ipResults = scanResults[ScanKind.MASQUE_IP].orEmpty()
                val sniResults = scanResults[ScanKind.MASQUE_SNI].orEmpty()
                if (ipResults.isNotEmpty()) {
                    InsetDivider(startIndent = 20)
                    Text(
                        "Endpoint IPs",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                    ScanResultRows(controller, ipResults.take(10), good?.warpEndpoint)
                }
                if (sniResults.isNotEmpty()) {
                    InsetDivider(startIndent = 20)
                    Text(
                        "SNI hostnames",
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                    ScanResultRows(controller, sniResults.take(10), good?.masqueSni)
                }
            }
        }
        Spacer(Modifier.height(104.dp))
    }

    infoMethod?.let { m ->
        MethodInfoSheet(method = m, onDismiss = { infoMethod = null })
    }
}


@Composable
private fun FilterChipLike(label: String, selected: Boolean, onClick: () -> Unit) {
    Surface(
        modifier = Modifier
            .clip(CircleShape)
            .clickable { onClick() },
        shape = CircleShape,
        color = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        contentColor = if (selected) {
            MaterialTheme.colorScheme.onPrimary
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun ScanResultRows(
    controller: AppController,
    results: List<ScanResult>,
    appliedValue: String?,
) {
    val clipboard = LocalClipboardManager.current
    results.forEachIndexed { index, result ->
        if (index > 0) InsetDivider(startIndent = 20)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = result.ok) { controller.applyScanResult(result) }
                .padding(start = 20.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = result.value.replace("|", " + "),
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = FontFamily.Monospace,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (result.colo.isNotBlank()) {
                        Spacer(Modifier.width(8.dp))
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            Text(
                                result.colo,
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                val metrics = buildList {
                    if (result.jitterMs >= 0) add("jitter ${result.jitterMs}ms")
                    if (result.lossPct >= 0) add("loss ${result.lossPct}%")
                    if (result.speedKbps > 0) {
                        add(
                            if (result.speedKbps >= 1000) {
                                String.format(Locale.US, "%.1f Mbps", result.speedKbps / 1000.0)
                            } else {
                                "${result.speedKbps} kbps"
                            },
                        )
                    }
                }.joinToString(" · ")
                if (metrics.isNotBlank()) {
                    Text(
                        text = metrics,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                if (result.detail.isNotBlank()) {
                    Text(
                        text = result.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (result.value == appliedValue && result.ok) {
                Icon(
                    Icons.Outlined.Check,
                    contentDescription = "Applied",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(4.dp))
            }
            IconButton(
                onClick = {
                    clipboard.setText(AnnotatedString(result.value.replace("|", " ")))
                    controller.showMessage("Copied ${result.value.replace("|", " + ")}")
                },
                modifier = Modifier.size(36.dp),
            ) {
                Icon(
                    Icons.Outlined.ContentCopy,
                    contentDescription = "Copy result",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(17.dp),
                )
            }
            PingTag(result.ms)
            Spacer(Modifier.width(8.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CleanIpScanControls(controller: AppController) {
    val settings by controller.settings.collectAsState()
    val mode = ScanMode.fromId(settings.scanMode)
    val context = LocalContext.current
    var portsDraft by remember(settings.scanPorts) { mutableStateOf(settings.scanPorts) }
    var rangesDraft by remember(settings.scanRanges) { mutableStateOf(settings.scanRanges) }
    var testDraft by remember(settings.testList) { mutableStateOf(settings.testList) }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            try {
                val text = context.contentResolver.openInputStream(uri)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                val ips = Scanners.parseTestList(text)
                if (ips.isEmpty()) {
                    controller.showMessage("No IPs found in that file")
                } else {
                    testDraft = ips.joinToString("\n")
                    controller.updateSettings { it.copy(testList = testDraft) }
                    controller.showMessage("Imported ${ips.size} IPs")
                }
            } catch (e: Exception) {
                controller.showMessage("Import failed: ${e.message ?: "unreadable file"}")
            }
        }
    }
    Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            ScanMode.entries.forEachIndexed { index, m ->
                SegmentedButton(
                    selected = mode == m,
                    onClick = { controller.updateSettings { it.copy(scanMode = m.id) } },
                    shape = SegmentedButtonDefaults.itemShape(index, ScanMode.entries.size),
                    colors = SegmentedButtonDefaults.colors(
                        activeContainerColor = MaterialTheme.colorScheme.primary,
                        activeContentColor = MaterialTheme.colorScheme.onPrimary,
                        inactiveContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                        inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        activeBorderColor = Color.Transparent,
                        inactiveBorderColor = Color.Transparent,
                    ),
                ) {
                    Text(m.title, maxLines = 1, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        when (mode) {
            ScanMode.QUICK -> Text(
                "Random Cloudflare ranges, staged TCP/TLS/trace probe.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            ScanMode.POP -> Text(
                "Wider sample across ranges; reachable colos are listed above the results.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 8.dp),
            )
            ScanMode.CUSTOM -> {
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = portsDraft,
                    onValueChange = { portsDraft = it },
                    label = { Text("Ports") },
                    placeholder = { Text("443, 8443") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = SquircleShape(16.dp),
                    colors = scanFieldColors(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = rangesDraft,
                    onValueChange = { rangesDraft = it },
                    label = { Text("CIDR ranges") },
                    placeholder = { Text("Blank = built-in Cloudflare ranges") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    shape = SquircleShape(16.dp),
                    colors = scanFieldColors(),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(
                        onClick = {
                            controller.updateSettings {
                                it.copy(scanPorts = portsDraft, scanRanges = rangesDraft)
                            }
                            controller.showMessage("Custom scan settings saved")
                        },
                        shape = CircleShape,
                    ) { Text("Save") }
                    TextButton(
                        onClick = { rangesDraft = Scanners.cloudflareRangesText() },
                    ) { Text("Fill Cloudflare ranges") }
                }
            }
            ScanMode.TEST_LIST -> {
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = testDraft,
                    onValueChange = { testDraft = it },
                    label = { Text("IPs to test") },
                    placeholder = { Text("One IP per line") },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.fillMaxWidth(),
                    shape = SquircleShape(16.dp),
                    colors = scanFieldColors(),
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(
                        onClick = {
                            controller.updateSettings { it.copy(testList = testDraft) }
                            controller.showMessage(
                                "${Scanners.parseTestList(testDraft).size} IPs saved",
                            )
                        },
                        shape = CircleShape,
                    ) { Text("Save list") }
                    OutlinedButton(
                        onClick = { importLauncher.launch(arrayOf("text/*", "*/*")) },
                        shape = CircleShape,
                    ) { Text("Import file") }
                }
            }
        }
    }
}

@Composable
private fun scanFieldColors() = TextFieldDefaults.colors(
    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MethodInfoSheet(method: Method, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = SquircleShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        methodIcon(method),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(method.title, style = MaterialTheme.typography.titleLarge)
                    Text(
                        method.subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Spacer(Modifier.height(16.dp))
            Text(methodInfo(method), style = MaterialTheme.typography.bodyLarge)
            Spacer(Modifier.height(104.dp))
            Button(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                Text("Done")
            }
            Spacer(Modifier.height(104.dp))
        }
    }
}

// ---------------------------------------------------------------------------
// Profiles
// ---------------------------------------------------------------------------

@Composable
fun ProfilesScreen(controller: AppController) {
    val deployments by controller.deployments.collectAsState()
    val upstreams by controller.upstreams.collectAsState()
    val selectedDeploymentId by controller.selectedDeploymentId.collectAsState()
    val selectedUpstreamId by controller.selectedUpstreamId.collectAsState()

    var showDeploy by remember { mutableStateOf(false) }
    var showManualDeployment by remember { mutableStateOf(false) }
    var showUpstreamSheet by remember { mutableStateOf(false) }
    var editingUpstream by remember { mutableStateOf<Upstream?>(null) }

    val usage by controller.usage.collectAsState()
    val usageLoading by controller.usageLoading.collectAsState()
    LaunchedEffect(Unit) { controller.refreshUsage() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        BusyBanner(controller)

        SectionHeader("Deployments", modifier = Modifier.padding(top = 0.dp))
        GroupCard(
            infoText = "A deployment is your own Cloudflare Worker that carries the " +
                "VLESS tunnel. Deploy one automatically with a Cloudflare API token, " +
                "or add an existing worker manually. The selected deployment is used " +
                "by the VLESS methods.",
        ) {
            if (deployments.isEmpty()) {
                EmptyState("No deployments yet.", Icons.Outlined.Dns)
            } else {
                deployments.forEachIndexed { index, deployment ->
                    if (index > 0) InsetDivider()
                    RowItem(
                        title = deployment.name.ifBlank { deployment.host },
                        subtitle = deployment.host +
                            if (deployment.path.isNotBlank()) "  ·  ${deployment.path}" else "",
                        icon = Icons.Outlined.Dns,
                        onClick = { controller.selectDeployment(deployment.id) },
                    ) {
                        IconButton(onClick = { controller.removeDeployment(deployment.id) }) {
                            Icon(
                                Icons.Outlined.Delete,
                                contentDescription = "Delete deployment",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        SelectionBadge(selected = deployment.id == selectedDeploymentId)
                    }
                }
            }
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { showDeploy = true },
                    modifier = Modifier.weight(1f),
                    shape = CircleShape,
                ) {
                    Icon(Icons.Outlined.CloudUpload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Deploy worker")
                }
                OutlinedButton(
                    onClick = { showManualDeployment = true },
                    shape = CircleShape,
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Manual")
                }
            }
        }

        val deployedWorkers = deployments.filter {
            it.accountId.isNotBlank() && it.scriptName.isNotBlank()
        }
        if (deployedWorkers.isNotEmpty()) {
            SectionHeader("Worker usage")
            deployedWorkers.forEach { deployment ->
                WorkerUsageCard(
                    deployment = deployment,
                    usage = usage[deployment.scriptName],
                    loading = usageLoading,
                    onRefresh = { controller.refreshUsage() },
                )
                Spacer(Modifier.height(12.dp))
            }
        }

        SectionHeader("Upstream proxies")
        GroupCard(
            infoText = "An optional proxy chained after the tunnel: traffic exits " +
                "through the upstream instead of directly. Upstreams live only in " +
                "the app, never in the worker. Pick None for a direct exit.",
        ) {
            RowItem(
                title = "None",
                subtitle = "Direct exit, no upstream",
                icon = Icons.Outlined.Language,
                onClick = { controller.selectUpstream("") },
            ) {
                SelectionBadge(selected = selectedUpstreamId.isEmpty())
            }
            upstreams.forEach { upstream ->
                InsetDivider()
                RowItem(
                    title = upstream.name.ifBlank { upstream.host },
                    subtitle = "${upstream.type}  ·  ${upstream.host}:${upstream.port}",
                    icon = Icons.Outlined.Security,
                    onClick = { controller.selectUpstream(upstream.id) },
                ) {
                    IconButton(
                        onClick = {
                            editingUpstream = upstream
                            showUpstreamSheet = true
                        },
                    ) {
                        Icon(
                            Icons.Outlined.Edit,
                            contentDescription = "Edit upstream",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    IconButton(onClick = { controller.removeUpstream(upstream.id) }) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = "Delete upstream",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    SelectionBadge(selected = upstream.id == selectedUpstreamId)
                }
            }
            Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                OutlinedButton(
                    onClick = {
                        editingUpstream = null
                        showUpstreamSheet = true
                    },
                    shape = CircleShape,
                ) {
                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Add upstream")
                }
            }
        }
        Spacer(Modifier.height(104.dp))
    }

    if (showDeploy) {
        DeploySheet(controller = controller, onDismiss = { showDeploy = false })
    }
    if (showManualDeployment) {
        ManualDeploymentSheet(
            controller = controller,
            onDismiss = { showManualDeployment = false },
        )
    }
    if (showUpstreamSheet) {
        UpstreamSheet(
            controller = controller,
            existing = editingUpstream,
            onDismiss = { showUpstreamSheet = false },
        )
    }
}

@Composable
private fun SheetTitle(title: String, subtitle: String? = null) {
    Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    if (!subtitle.isNullOrBlank()) {
        Spacer(Modifier.height(4.dp))
        Text(
            subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    Spacer(Modifier.height(18.dp))
}

@Composable
private fun SheetField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
    password: Boolean = false,
    supportingText: String? = null,
) {
    var visible by remember { mutableStateOf(false) }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        shape = SquircleShape(16.dp),
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
        ),
        modifier = modifier.fillMaxWidth(),
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        visualTransformation = if (password && !visible) {
            PasswordVisualTransformation()
        } else {
            VisualTransformation.None
        },
        trailingIcon = if (password) {
            {
                IconButton(onClick = { visible = !visible }) {
                    Icon(
                        if (visible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        contentDescription = if (visible) "Hide" else "Show",
                    )
                }
            }
        } else {
            null
        },
        supportingText = supportingText?.let { { Text(it) } },
    )
    Spacer(Modifier.height(12.dp))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DeploySheet(controller: AppController, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf("") }
    var accounts by remember { mutableStateOf<List<CfAccount>>(emptyList()) }
    var selectedAccount by remember { mutableStateOf<CfAccount?>(null) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        val saved = controller.savedCfToken()
        if (saved.isNotBlank() && token.isBlank()) token = saved
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = SquircleShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp),
        ) {
            SheetTitle(
                "Deploy worker",
                "Creates the Styx worker on your Cloudflare account and selects it.",
            )
            SheetField(
                value = token,
                onValueChange = {
                    token = it
                    accounts = emptyList()
                    selectedAccount = null
                    error = ""
                },
                label = "Cloudflare API token",
                password = true,
                supportingText = "Needs Workers Scripts edit permission. Stored only on this device.",
            )
            if (error.isNotBlank()) {
                Text(
                    error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(12.dp))
            }
            if (accounts.isEmpty()) {
                Button(
                    onClick = {
                        loading = true
                        error = ""
                        scope.launch {
                            controller.fetchAccounts(token)
                                .onSuccess { list ->
                                    accounts = list
                                    selectedAccount = list.firstOrNull()
                                    if (list.isEmpty()) error = "No accounts found for this token."
                                }
                                .onFailure {
                                    error = it.message ?: "Token check failed"
                                }
                            loading = false
                        }
                    },
                    enabled = token.isNotBlank() && !loading,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = CircleShape,
                ) {
                    if (loading) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text("Fetch accounts")
                }
            } else {
                Text(
                    "Account",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.height(6.dp))
                accounts.forEach { account ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(SquircleShape(16.dp))
                            .clickable { selectedAccount = account }
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        SelectionBadge(selected = account == selectedAccount)
                        Spacer(Modifier.width(6.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(account.name, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                account.id,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = {
                        val account = selectedAccount ?: return@Button
                        controller.deploy(token, account)
                        onDismiss()
                    },
                    enabled = selectedAccount != null,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(52.dp),
                    shape = CircleShape,
                ) {
                    Icon(Icons.Outlined.CloudUpload, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("Deploy to this account")
                }
            }
            Spacer(Modifier.height(104.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ManualDeploymentSheet(controller: AppController, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var uuid by remember { mutableStateOf("") }
    var path by remember { mutableStateOf("/") }
    var error by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = SquircleShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp),
        ) {
            SheetTitle("Add deployment", "An existing Styx worker, added by hand.")
            SheetField(name, { name = it }, "Name (optional)")
            SheetField(
                host,
                { host = it },
                "Worker host",
                keyboardType = KeyboardType.Uri,
                supportingText = "For example styx-ab12.myacct.workers.dev",
            )
            SheetField(uuid, { uuid = it }, "UUID")
            SheetField(path, { path = it }, "WebSocket path", keyboardType = KeyboardType.Uri)
            if (error.isNotBlank()) {
                Text(
                    error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(12.dp))
            }
            Button(
                onClick = {
                    val cleanHost = host.trim()
                        .removePrefix("https://")
                        .removePrefix("http://")
                        .substringBefore('/')
                    when {
                        cleanHost.isBlank() -> error = "Worker host is required."
                        uuid.isBlank() -> error = "UUID is required."
                        else -> {
                            val cleanPath = path.trim().ifBlank { "/" }
                            controller.addDeployment(
                                Deployment(
                                    id = "",
                                    name = name.trim().ifBlank { cleanHost },
                                    host = cleanHost,
                                    uuid = uuid.trim(),
                                    path = if (cleanPath.startsWith("/")) cleanPath else "/$cleanPath",
                                    createdAt = System.currentTimeMillis(),
                                ),
                            )
                            onDismiss()
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = CircleShape,
            ) {
                Text("Add and select")
            }
            Spacer(Modifier.height(104.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun UpstreamSheet(
    controller: AppController,
    existing: Upstream?,
    onDismiss: () -> Unit,
) {
    var type by remember { mutableStateOf(existing?.type ?: UpstreamType.SOCKS5) }
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var host by remember { mutableStateOf(existing?.host ?: "") }
    var port by remember { mutableStateOf(existing?.port?.toString() ?: "") }
    var user by remember { mutableStateOf(existing?.user ?: "") }
    var pass by remember { mutableStateOf(existing?.pass ?: "") }
    var uuid by remember { mutableStateOf(existing?.uuid ?: "") }
    var path by remember { mutableStateOf(existing?.path ?: "/") }
    var sni by remember { mutableStateOf(existing?.sni ?: "") }
    var tls by remember { mutableStateOf(existing?.tls ?: true) }
    var link by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    fun fillFrom(upstream: Upstream) {
        type = upstream.type
        name = upstream.name
        host = upstream.host
        port = upstream.port.toString()
        user = upstream.user
        pass = upstream.pass
        uuid = upstream.uuid
        path = upstream.path
        sni = upstream.sni
        tls = upstream.tls
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = SquircleShape(28.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(
            modifier = Modifier
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp),
        ) {
            SheetTitle(
                if (existing == null) "Add upstream" else "Edit upstream",
                "Chained after the tunnel; stored only in the app.",
            )

            SheetField(
                value = link,
                onValueChange = { link = it },
                label = "Import link (vless://, socks5://, http://)",
                keyboardType = KeyboardType.Uri,
            )
            FilledTonalButton(
                onClick = {
                    val parsed = controller.parseUpstreamLink(link)
                    if (parsed == null) {
                        error = "Could not parse that link."
                    } else {
                        error = ""
                        fillFrom(parsed)
                    }
                },
                enabled = link.isNotBlank(),
                shape = CircleShape,
            ) {
                Text("Import from link")
            }
            Spacer(Modifier.height(18.dp))

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                UpstreamType.entries.forEachIndexed { index, t ->
                    SegmentedButton(
                        selected = type == t,
                        onClick = { type = t },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = UpstreamType.entries.size,
                        ),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = MaterialTheme.colorScheme.primary,
                            activeContentColor = MaterialTheme.colorScheme.onPrimary,
                            inactiveContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            activeBorderColor = Color.Transparent,
                            inactiveBorderColor = Color.Transparent,
                        ),
                    ) {
                        Text(t.name)
                    }
                }
            }
            Spacer(Modifier.height(16.dp))

            SheetField(name, { name = it }, "Name (optional)")
            SheetField(host, { host = it }, "Host", keyboardType = KeyboardType.Uri)
            SheetField(port, { port = it.filter { c -> c.isDigit() } }, "Port", keyboardType = KeyboardType.Number)
            if (type == UpstreamType.VLESS) {
                SheetField(uuid, { uuid = it }, "UUID")
                SheetField(path, { path = it }, "WebSocket path", keyboardType = KeyboardType.Uri)
                SheetField(sni, { sni = it }, "SNI (optional)", keyboardType = KeyboardType.Uri)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("TLS", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    IosSwitch(checked = tls, onCheckedChange = { tls = it })
                }
                Spacer(Modifier.height(12.dp))
            } else {
                SheetField(user, { user = it }, "Username (optional)")
                SheetField(pass, { pass = it }, "Password (optional)", password = true)
            }

            if (error.isNotBlank()) {
                Text(
                    error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
                Spacer(Modifier.height(12.dp))
            }
            Button(
                onClick = {
                    val portInt = port.toIntOrNull()
                    when {
                        host.isBlank() -> error = "Host is required."
                        portInt == null || portInt !in 1..65535 -> error = "Port must be 1–65535."
                        type == UpstreamType.VLESS && uuid.isBlank() -> error = "UUID is required for VLESS."
                        else -> {
                            val upstream = Upstream(
                                id = existing?.id ?: "",
                                name = name.trim().ifBlank { host.trim() },
                                type = type,
                                host = host.trim(),
                                port = portInt,
                                user = user.trim(),
                                pass = pass,
                                uuid = uuid.trim(),
                                path = path.trim().ifBlank { "/" },
                                sni = sni.trim(),
                                tls = tls,
                            )
                            if (existing == null) {
                                controller.addUpstream(upstream)
                            } else {
                                controller.updateUpstream(upstream)
                            }
                            onDismiss()
                        }
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(52.dp),
                shape = CircleShape,
            ) {
                Text(if (existing == null) "Add and select" else "Save")
            }
            Spacer(Modifier.height(104.dp))
        }
    }
}

// ---------------------------------------------------------------------------
// Logs
// ---------------------------------------------------------------------------

@Composable
fun LogsScreen(controller: AppController) {
    val logs by controller.logs.collectAsState()
    var query by remember { mutableStateOf("") }
    var copied by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current
    val listState = rememberLazyListState()
    val timeFormat = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    val filtered = remember(logs, query) {
        if (query.isBlank()) {
            logs
        } else {
            logs.filter {
                it.tag.contains(query, ignoreCase = true) ||
                    it.text.contains(query, ignoreCase = true)
            }
        }
    }

    LaunchedEffect(filtered.size, query) {
        if (query.isBlank() && filtered.isNotEmpty()) {
            listState.scrollToItem(filtered.lastIndex)
        }
    }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1_800)
            copied = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 104.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text("Search logs") },
                leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                trailingIcon = if (query.isNotEmpty()) {
                    {
                        IconButton(onClick = { query = "" }) {
                            Icon(Icons.Outlined.Close, contentDescription = "Clear search")
                        }
                    }
                } else {
                    null
                },
                singleLine = true,
                modifier = Modifier.weight(1f),
                shape = CircleShape,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            Spacer(Modifier.width(6.dp))
            IconButton(
                onClick = {
                    val text = logs.joinToString("\n") {
                        "${timeFormat.format(Date(it.at))} [${it.tag}] ${it.text}"
                    }
                    clipboard.setText(AnnotatedString(text))
                    copied = true
                },
                enabled = logs.isNotEmpty(),
            ) {
                Icon(
                    if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                    contentDescription = "Copy all logs",
                )
            }
            IconButton(
                onClick = { controller.clearLogs() },
                enabled = logs.isNotEmpty(),
            ) {
                Icon(Icons.Outlined.Delete, contentDescription = "Clear logs")
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            text = if (copied) {
                "Copied ${logs.size} lines"
            } else {
                "${filtered.size} of ${logs.size} lines"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp),
        )
        Spacer(Modifier.height(10.dp))

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = SquircleShape(24.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
        ) {
            if (filtered.isEmpty()) {
                EmptyState(
                    if (logs.isEmpty()) "No logs yet." else "No lines match the search.",
                    Icons.Outlined.Search,
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    items(filtered) { line ->
                        Row(modifier = Modifier.padding(vertical = 2.dp)) {
                            Text(
                                text = timeFormat.format(Date(line.at)),
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = line.tag,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = line.text,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Settings
// ---------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(controller: AppController) {
    val settings by controller.settings.collectAsState()
    var regionDraft by remember(settings.psiphonRegion) {
        mutableStateOf(settings.psiphonRegion)
    }
    var scanCountDraft by remember(settings.scanCount) {
        mutableFloatStateOf(settings.scanCount.toFloat())
    }
    var concurrencyDraft by remember(settings.scanConcurrency) {
        mutableFloatStateOf(settings.scanConcurrency.toFloat())
    }
    var timeoutDraft by remember(settings.scanTimeoutMs) {
        mutableFloatStateOf(settings.scanTimeoutMs.toFloat())
    }
    var snisDraft by remember(settings.customSnis) {
        mutableStateOf(settings.customSnis)
    }
    var cores by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    LaunchedEffect(Unit) { cores = controller.coresStatus() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        BusyBanner(controller)

        SectionHeader("Appearance", modifier = Modifier.padding(top = 0.dp))
        GroupCard {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text("Theme", style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(10.dp))
                val modes = listOf("system" to "System", "light" to "Light", "dark" to "Dark")
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { index, (value, label) ->
                        SegmentedButton(
                            selected = settings.themeMode == value,
                            onClick = {
                                controller.updateSettings { it.copy(themeMode = value) }
                            },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = modes.size,
                            ),
                            colors = SegmentedButtonDefaults.colors(
                                activeContainerColor = MaterialTheme.colorScheme.primary,
                                activeContentColor = MaterialTheme.colorScheme.onPrimary,
                                inactiveContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                                inactiveContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                activeBorderColor = Color.Transparent,
                                inactiveBorderColor = Color.Transparent,
                            ),
                        ) {
                            Text(label)
                        }
                    }
                }
            }
            InsetDivider(startIndent = 20)
            SwitchRow(
                title = "Dynamic color",
                subtitle = "Colors from the system wallpaper",
                checked = settings.dynamicColor,
                onCheckedChange = { v -> controller.updateSettings { it.copy(dynamicColor = v) } },
            )
            InsetDivider(startIndent = 20)
            SwitchRow(
                title = "AMOLED black",
                subtitle = "Pure black background in dark theme",
                checked = settings.amoled,
                onCheckedChange = { v -> controller.updateSettings { it.copy(amoled = v) } },
            )
        }

        SectionHeader("Connection")
        GroupCard {
            SwitchRow(
                title = "TLS fragment",
                subtitle = "Split the TLS ClientHello for VLESS",
                checked = settings.fragment,
                infoText = "Sends the TLS ClientHello in fragments so the SNI is not " +
                    "visible in a single packet. Applies to the VLESS methods; takes " +
                    "effect on the next connect.",
                onCheckedChange = { v -> controller.updateSettings { it.copy(fragment = v) } },
            )
            InsetDivider(startIndent = 20)
            SwitchRow(
                title = "MASQUE over HTTP/2",
                subtitle = "Use HTTP/2 instead of HTTP/3 for MASQUE",
                checked = settings.masqueHttp2,
                infoText = "MASQUE normally runs over HTTP/3 (QUIC). If UDP is blocked " +
                    "or throttled, HTTP/2 over TCP may pass instead. Styx tries " +
                    "the remembered winner first and falls back to the other " +
                    "tactic automatically on MASQUE methods.",
                onCheckedChange = { v -> controller.updateSettings { it.copy(masqueHttp2 = v) } },
            )
            InsetDivider(startIndent = 20)
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Psiphon region", style = MaterialTheme.typography.bodyLarge)
                        Text(
                            "Exit region code, empty for automatic",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    InfoButton(
                        "Two-letter Psiphon egress region, for example US or DE. " +
                            "Leave empty to let Psiphon pick. Applies to the Psiphon " +
                            "methods on the next connect.",
                        "Psiphon region",
                    )
                }
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = regionDraft,
                        onValueChange = { regionDraft = it.uppercase().take(4) },
                        label = { Text("Region") },
                        placeholder = { Text("Auto") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                        shape = SquircleShape(16.dp),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                    )
                    Spacer(Modifier.width(10.dp))
                    FilledTonalButton(
                        onClick = {
                            controller.updateSettings {
                                it.copy(psiphonRegion = regionDraft.trim())
                            }
                            controller.showMessage("Psiphon region saved")
                        },
                        enabled = regionDraft.trim() != settings.psiphonRegion,
                        shape = CircleShape,
                    ) {
                        Text("Save")
                    }
                }
            }
            InsetDivider(startIndent = 20)
            SwitchRow(
                title = "Auto-connect",
                subtitle = "Connect when the app starts",
                checked = settings.autoConnect,
                onCheckedChange = { v -> controller.updateSettings { it.copy(autoConnect = v) } },
            )
        }

        SectionHeader("Scanner")
        GroupCard(
            infoText = "How many candidates each scan probes and how many probes run " +
                "at once. More candidates find a better result but take longer; " +
                "higher concurrency is faster but heavier on the network.",
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Candidates per scan",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        scanCountDraft.toInt().toString(),
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Slider(
                    value = scanCountDraft,
                    onValueChange = { scanCountDraft = it },
                    onValueChangeFinished = {
                        controller.updateSettings {
                            it.copy(scanCount = scanCountDraft.toInt())
                        }
                    },
                    valueRange = 10f..200f,
                    steps = 18,
                )
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Concurrency",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        concurrencyDraft.toInt().toString(),
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Slider(
                    value = concurrencyDraft,
                    onValueChange = { concurrencyDraft = it },
                    onValueChangeFinished = {
                        controller.updateSettings {
                            it.copy(scanConcurrency = concurrencyDraft.toInt())
                        }
                    },
                    valueRange = 2f..64f,
                    steps = 30,
                )
                Spacer(Modifier.height(8.dp))
                Row(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "Probe timeout",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        "${timeoutDraft.toInt()} ms",
                        style = MaterialTheme.typography.bodyLarge,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Slider(
                    value = timeoutDraft,
                    onValueChange = { timeoutDraft = it },
                    onValueChangeFinished = {
                        controller.updateSettings {
                            it.copy(scanTimeoutMs = timeoutDraft.toInt())
                        }
                    },
                    valueRange = 500f..10000f,
                    steps = 18,
                )
                Spacer(Modifier.height(8.dp))
                Text("Custom MASQUE SNIs", style = MaterialTheme.typography.bodyLarge)
                Text(
                    "Extra SNI candidates for the MASQUE scan, one per line. " +
                        "Built-in candidates are always included.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = snisDraft,
                    onValueChange = { snisDraft = it },
                    label = { Text("SNIs") },
                    placeholder = { Text("example.com") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                    shape = SquircleShape(16.dp),
                    colors = scanFieldColors(),
                )
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(
                        onClick = {
                            controller.updateSettings { it.copy(customSnis = snisDraft) }
                            controller.showMessage("Custom SNIs saved")
                        },
                        enabled = snisDraft != settings.customSnis,
                        shape = CircleShape,
                    ) { Text("Save SNIs") }
                    if (settings.masqueTactic.isNotBlank()) {
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "MASQUE tactic remembered: ${settings.masqueTactic.uppercase()} " +
                                "(${settings.masqueNetworkKey})",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        SectionHeader("Cores")
        GroupCard(
            infoText = "Native engines bundled with the app. Xray carries VLESS, " +
                "Aether carries WARP, and Psiphon chains on top of either. A missing " +
                "core means that method cannot start.",
        ) {
            if (cores.isEmpty()) {
                EmptyState("Core status unavailable.", Icons.Outlined.Security)
            } else {
                cores.entries.toList().forEachIndexed { index, (name, present) ->
                    if (index > 0) InsetDivider()
                    RowItem(title = name, icon = Icons.Outlined.Security) {
                        Text(
                            text = if (present) "Available" else "Missing",
                            style = MaterialTheme.typography.labelLarge,
                            fontFamily = FontFamily.Monospace,
                            color = if (present) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            },
                        )
                    }
                }
            }
            Row(modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                OutlinedButton(
                    onClick = { cores = controller.coresStatus() },
                    shape = CircleShape,
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("Refresh")
                }
            }
        }

        SectionHeader("About")
        GroupCard {
            RowItem(
                title = "Styx",
                subtitle = "Version 0.2.0",
                icon = Icons.Outlined.VpnKey,
            ) {
                InfoButton(
                    "Styx connects through your own Cloudflare Worker (VLESS), " +
                        "Cloudflare WARP (WireGuard or MASQUE via the Aether core), " +
                        "or Psiphon chained over either. Parameters are scanned " +
                        "automatically on first connect, reused while they work, and " +
                        "rescanned when a connection fails or you tap Slow?.",
                    "About Styx",
                )
            }
            InsetDivider()
            RowItem(
                title = "Methods",
                subtitle = Method.entries.joinToString(", ") { it.title },
                icon = Icons.Outlined.Language,
            )
        }
        Spacer(Modifier.height(104.dp))
    }
}

@Composable
fun WorkerUsageCard(
    deployment: Deployment,
    usage: WorkerUsage?,
    loading: Boolean,
    onRefresh: () -> Unit,
) {
    GroupCard(
        infoText = "Requests are counted per UTC day against the Cloudflare free " +
            "limit of 100,000 per day. Reading usage needs the Account Analytics: " +
            "Read permission on the same API token used for deployment.",
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Speed, contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(deployment.name.ifBlank { deployment.host },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold)
                    Text("Worker usage today (UTC)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = onRefresh, enabled = !loading) {
                    if (loading) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Outlined.Refresh, contentDescription = "Refresh usage")
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            when {
                usage == null -> Text(
                    "No usage data yet. Tap refresh.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                usage.permissionMissing -> Text(
                    "Usage is not readable with this token. Add the Account " +
                        "Analytics: Read permission to the token, then refresh.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                usage.error.isNotBlank() -> Text(
                    "Usage unavailable right now. Tap refresh to retry.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                else -> {
                    val barColor = when {
                        usage.percent >= 95 -> MaterialTheme.colorScheme.error
                        usage.percent >= 80 -> Color(0xFFF59E0B)
                        else -> MaterialTheme.colorScheme.primary
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text("%,d".format(usage.requestsToday),
                            style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace)
                        Spacer(Modifier.width(8.dp))
                        Text("/ 100,000 requests  ·  ${usage.percent}%",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 4.dp))
                    }
                    Spacer(Modifier.height(8.dp))
                    LinearProgressIndicator(
                        progress = { usage.fraction },
                        modifier = Modifier.fillMaxWidth().height(8.dp)
                            .clip(SquircleShape(4.dp)),
                        color = barColor,
                    )
                    Spacer(Modifier.height(10.dp))
                    val resetMs = msUntilUtcMidnight()
                    val resetH = resetMs / 3_600_000
                    val resetM = (resetMs % 3_600_000) / 60_000
                    Text(
                        buildString {
                            append("Errors %,d".format(usage.errorsToday))
                            if (usage.cpuP50Ms >= 0) {
                                append("  ·  CPU p50 %.1f ms".format(usage.cpuP50Ms))
                            }
                            append("  ·  resets in ${resetH}h ${resetM}m")
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (usage.last7Days.size == 7) {
                        Spacer(Modifier.height(14.dp))
                        val maxDay = (usage.last7Days.maxOrNull() ?: 1L).coerceAtLeast(1L)
                        Row(
                            modifier = Modifier.fillMaxWidth().height(56.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.Bottom,
                        ) {
                            usage.last7Days.forEachIndexed { i, v ->
                                Column(
                                    modifier = Modifier.weight(1f),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Box(
                                        modifier = Modifier.fillMaxWidth()
                                            .height((6 + 38 * v / maxDay).toInt().dp)
                                            .clip(SquircleShape(4.dp))
                                            .background(
                                                if (i == 6) barColor
                                                else MaterialTheme.colorScheme.surfaceVariant,
                                            ),
                                    )
                                    Spacer(Modifier.height(4.dp))
                                    Text(if (i == 6) "today" else "-${6 - i}d",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

