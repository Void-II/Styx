package com.styx.app.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.VpnService
import android.os.IBinder
import android.os.ParcelFileDescriptor
import com.styx.app.core.ConnectPlan
import com.styx.app.core.CoreEngine
import com.styx.app.core.EngineHolder
import com.styx.app.model.ConnPhase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Foreground VpnService. The connect plan arrives via [EngineHolder.pendingPlan]
 * (set by the state layer before starting the service), not intent extras.
 *
 * The TUN fd is detached and handed to the Xray core, which owns and closes
 * it on stopLoop. If engine start fails before the core takes it, we close
 * it ourselves.
 */
class StyxVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val stopping = AtomicBoolean(false)

    @Volatile
    private var engine: CoreEngine? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                log("service", "stop requested")
                stopVpn()
            }
            ACTION_START -> {
                val plan = EngineHolder.pendingPlan
                if (plan == null) {
                    if (engine?.running == true) {
                        log("service", "start requested with no pending plan; already running")
                    } else {
                        log("service", "start requested with no pending plan; stopping")
                        stopSelf()
                    }
                } else {
                    EngineHolder.pendingPlan = null
                    startVpn(plan)
                }
            }
            else -> {
                // Restarted by the system with no intent: nothing to resume
                // without a plan, so do not linger as a foreground service.
                if (engine?.running != true) stopSelf()
            }
        }
        return Service.START_STICKY
    }

    override fun onRevoke() {
        log("service", "VPN permission revoked")
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        val e = engine
        if (e != null && e.running) {
            // Last chance to stop cores cleanly; bounded so we cannot hang.
            runCatching {
                runBlocking { withTimeoutOrNull(3_000) { e.stop() } }
            }
            engine = null
            if (EngineHolder.engine === e) EngineHolder.engine = null
        }
        scope.cancel()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ Start

    private fun startVpn(plan: ConnectPlan) {
        stopping.set(false)
        scope.launch {
            var tunFd = -1
            var coreTookFd = false
            try {
                EngineHolder.onState?.invoke(ConnPhase.CONNECTING, plan.method.title)
                startForeground(NOTIFICATION_ID, buildNotification("Connecting: ${plan.method.title}"))

                val builder = Builder()
                    .setSession("Styx")
                    .setMtu(1400)
                    .addAddress("172.19.0.1", 30)
                    .addRoute("0.0.0.0", 0)
                    .addDnsServer("1.1.1.1")
                    .addDnsServer("1.0.0.1")
                    .setBlocking(false)
                try {
                    // Our own traffic (cores, scanners, API calls) must not
                    // loop back into the TUN.
                    builder.addDisallowedApplication(packageName)
                } catch (e: PackageManager.NameNotFoundException) {
                    log("service", "addDisallowedApplication failed: ${e.message}")
                }

                val pfd: ParcelFileDescriptor = builder.establish()
                    ?: throw IllegalStateException("VpnService.Builder.establish() returned null")
                tunFd = pfd.detachFd()
                log("service", "TUN established (fd=$tunFd)")

                val core = CoreEngine(this@StyxVpnService) { tag, line ->
                    EngineHolder.log?.invoke(tag, line)
                }
                engine = core
                EngineHolder.engine = core
                EngineHolder.plan = plan

                core.start(plan, tunFd)
                coreTookFd = true // Xray owns the fd from here, closes on stopLoop.

                val healthMs = core.healthCheck()
                if (healthMs >= 0) {
                    log("service", "health check ok (${healthMs}ms)")
                } else {
                    log("service", "health check failed; leaving connection up for inspection")
                }

                updateNotification("Connected: ${plan.method.title}")
                EngineHolder.onState?.invoke(ConnPhase.CONNECTED, plan.method.title)
            } catch (e: Exception) {
                log("service", "start failed: ${e.message}")
                if (!coreTookFd && tunFd >= 0) {
                    runCatching { ParcelFileDescriptor.adoptFd(tunFd).close() }
                }
                runCatching { engine?.stop() }
                engine = null
                if (EngineHolder.engine != null) EngineHolder.engine = null
                EngineHolder.plan = null
                EngineHolder.onState?.invoke(ConnPhase.FAILED, e.message ?: "start failed")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    // ------------------------------------------------------------------- Stop

    private fun stopVpn() {
        if (!stopping.compareAndSet(false, true)) return
        scope.launch {
            try {
                EngineHolder.onState?.invoke(ConnPhase.STOPPING, "")
                runCatching { engine?.stop() }
                    .onFailure { log("service", "engine stop failed: ${it.message}") }
            } finally {
                engine = null
                EngineHolder.engine = null
                EngineHolder.plan = null
                EngineHolder.pendingPlan = null
                EngineHolder.onState?.invoke(ConnPhase.IDLE, "")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    // ------------------------------------------------------------ Notification

    private fun buildNotification(text: String): Notification {
        ensureChannel()
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        val contentIntent = launchIntent?.let {
            PendingIntent.getActivity(
                this, 0, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val stopIntent = Intent(this, StyxVpnService::class.java).setAction(ACTION_STOP)
        val stopPendingIntent = PendingIntent.getService(
            this, 1, stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("Styx")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_SERVICE)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(
                        this,
                        android.R.drawable.ic_menu_close_clear_cancel,
                    ),
                    "Disconnect",
                    stopPendingIntent,
                ).build(),
            )
        if (contentIntent != null) builder.setContentIntent(contentIntent)
        return builder.build()
    }

    private fun updateNotification(text: String) {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.notify(NOTIFICATION_ID, buildNotification(text)) }
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "VPN connection",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Shows while Styx is connected"
                    setShowBadge(false)
                },
            )
        }
    }

    private fun log(tag: String, line: String) {
        EngineHolder.log?.invoke(tag, line)
    }

    companion object {
        const val ACTION_START = "com.styx.app.action.START"
        const val ACTION_STOP = "com.styx.app.action.STOP"
        private const val CHANNEL_ID = "vpn"
        private const val NOTIFICATION_ID = 1001

        /** Caller sets [EngineHolder.pendingPlan] first, then calls this. */
        fun start(context: Context) {
            val intent = Intent(context, StyxVpnService::class.java).setAction(ACTION_START)
            context.startForegroundService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, StyxVpnService::class.java).setAction(ACTION_STOP)
            // startService (not foreground) is fine: the service is already
            // foreground while connected, and stopping must not promote it.
            runCatching { context.startService(intent) }
        }
    }
}
