package dev.maqam.mizanbridge.notify

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import dev.maqam.mizanbridge.MainActivity
import dev.maqam.mizanbridge.auth.TokenStore
import dev.maqam.mizanbridge.net.BridgeEvent
import dev.maqam.mizanbridge.net.MizanSseClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.sse.EventSource
import kotlin.math.min

/**
 * Persistent low-power Foreground Service maintaining a direct LAN/Tailscale SSE connection
 * to Mizan (:4321) with exponential backoff reconnect and lock-screen inline Approve/Reject.
 */
class MizanSseForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val sseClient = MizanSseClient()
    private var activeSource: EventSource? = null
    private var reconnectJob: Job? = null
    private var backoffMs = INITIAL_BACKOFF_MS
    private var isStopping = false

    override fun onCreate() {
        super.onCreate()
        NotificationChannels.ensureCreated(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopBridge()
            return START_NOT_STICKY
        }

        val notif = buildForegroundNotification("Connecting to Mizan daemon...")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NotificationChannels.DAEMON_NOTIFICATION_ID,
                notif,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            )
        } else {
            startForeground(NotificationChannels.DAEMON_NOTIFICATION_ID, notif)
        }

        _running.value = true
        connectNow()
        return START_STICKY
    }

    private fun connectNow() {
        if (isStopping) return
        val host = TokenStore(applicationContext).load()
        if (host == null) {
            updateStatus("Stopped: Not paired")
            stopBridge()
            return
        }

        activeSource?.cancel()
        updateStatus("Connecting to ${host.baseUrl}...")

        activeSource = sseClient.openStream(
            host = host,
            onOpen = {
                backoffMs = INITIAL_BACKOFF_MS
                updateStatus("Live SSE connected")
            },
            onEvent = { event ->
                handleBridgeEvent(event)
            },
            onClosedOrFailure = { reason ->
                if (!isStopping) {
                    updateStatus("Reconnecting (${backoffMs / 1000}s): $reason")
                    scheduleReconnect()
                }
            }
        )
    }

    private fun scheduleReconnect() {
        reconnectJob?.cancel()
        val delayNow = backoffMs
        backoffMs = min(backoffMs * 2, MAX_BACKOFF_MS)
        reconnectJob = scope.launch {
            delay(delayNow)
            connectNow()
        }
    }

    private fun handleBridgeEvent(event: BridgeEvent) {
        if (event.type == "heartbeat") return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val notifId = 2000 + (event.id.hashCode() and 0x7FFF)

        when (event.type) {
            "approval" -> {
                addPendingGate(event)
                val approveIntent = Intent(this, ApprovalActionReceiver::class.java).apply {
                    action = ApprovalActionReceiver.ACTION_APPROVE
                    putExtra(ApprovalActionReceiver.EXTRA_DECISION_ID, event.id)
                    putExtra(ApprovalActionReceiver.EXTRA_NOTIFICATION_ID, notifId)
                }
                val rejectIntent = Intent(this, ApprovalActionReceiver::class.java).apply {
                    action = ApprovalActionReceiver.ACTION_REJECT
                    putExtra(ApprovalActionReceiver.EXTRA_DECISION_ID, event.id)
                    putExtra(ApprovalActionReceiver.EXTRA_NOTIFICATION_ID, notifId)
                }

                val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                val approvePi = PendingIntent.getBroadcast(this, notifId * 2, approveIntent, piFlags)
                val rejectPi = PendingIntent.getBroadcast(this, notifId * 2 + 1, rejectIntent, piFlags)

                val notif = NotificationCompat.Builder(this, NotificationChannels.CHANNEL_APPROVALS)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle("[${event.agentId}] ${event.title}")
                    .setContentText(event.summary)
                    .setStyle(NotificationCompat.BigTextStyle().bigText(event.summary))
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .addAction(android.R.drawable.ic_menu_send, "Approve", approvePi)
                    .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Reject", rejectPi)
                    .setAutoCancel(false)
                    .build()

                nm.notify(notifId, notif)
            }
            "alert" -> {
                val notif = NotificationCompat.Builder(this, NotificationChannels.CHANNEL_ALERTS)
                    .setSmallIcon(android.R.drawable.stat_sys_warning)
                    .setContentTitle(event.title)
                    .setContentText(event.summary)
                    .setAutoCancel(true)
                    .build()
                nm.notify(notifId, notif)
            }
            else -> {
                val notif = NotificationCompat.Builder(this, NotificationChannels.CHANNEL_RUNS)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(event.title)
                    .setContentText(event.summary)
                    .setAutoCancel(true)
                    .build()
                nm.notify(notifId, notif)
            }
        }
    }

    private fun updateStatus(text: String) {
        _status.value = text
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NotificationChannels.DAEMON_NOTIFICATION_ID, buildForegroundNotification(text))
    }

    private fun buildForegroundNotification(statusText: String): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, MizanSseForegroundService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, NotificationChannels.CHANNEL_DAEMON)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Mizan Bridge")
            .setContentText(statusText)
            .setOngoing(true)
            .setContentIntent(openPi)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPi)
            .build()
    }

    private fun stopBridge() {
        isStopping = true
        reconnectJob?.cancel()
        activeSource?.cancel()
        activeSource = null
        _running.value = false
        _status.value = "Stopped"
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        isStopping = true
        reconnectJob?.cancel()
        activeSource?.cancel()
        scope.cancel()
        _running.value = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "dev.maqam.mizanbridge.START_SSE"
        const val ACTION_STOP = "dev.maqam.mizanbridge.STOP_SSE"
        private const val INITIAL_BACKOFF_MS = 2_000L
        private const val MAX_BACKOFF_MS = 60_000L

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        private val _status = MutableStateFlow("Idle")
        val status: StateFlow<String> = _status.asStateFlow()

        private val _pendingGates = MutableStateFlow<List<BridgeEvent>>(emptyList())
        val pendingGates: StateFlow<List<BridgeEvent>> = _pendingGates.asStateFlow()

        fun addPendingGate(event: BridgeEvent) {
            val current = _pendingGates.value.filterNot { it.id == event.id }
            _pendingGates.value = listOf(event) + current.take(24)
        }

        fun removePendingGate(decisionId: String) {
            _pendingGates.value = _pendingGates.value.filterNot { it.id == decisionId }
        }

        fun start(context: Context) {
            val intent = Intent(context, MizanSseForegroundService::class.java).apply {
                action = ACTION_START
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, MizanSseForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
        }
    }
}
