package dev.maqam.mizanbridge.notify

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

object NotificationChannels {
    const val CHANNEL_DAEMON = "mizan_daemon_sync"
    const val CHANNEL_APPROVALS = "mizan_approvals"
    const val CHANNEL_ALERTS = "mizan_alerts"
    const val CHANNEL_RUNS = "mizan_runs"

    const val DAEMON_NOTIFICATION_ID = 1001

    fun ensureCreated(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val daemon = NotificationChannel(
            CHANNEL_DAEMON,
            "Mizan Bridge Sync",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Persistent LAN/Tailscale SSE link to Mizan daemon"
            setShowBadge(false)
        }

        val approvals = NotificationChannel(
            CHANNEL_APPROVALS,
            "Approval Gates",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "High-priority lock-screen Approve/Reject gates for AI agents"
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            enableVibration(true)
        }

        val alerts = NotificationChannel(
            CHANNEL_ALERTS,
            "Budget & Quota Alerts",
            NotificationManager.IMPORTANCE_DEFAULT
        ).apply {
            description = "Soft-cap, circuit breaker, and fleet quota warnings"
        }

        val runs = NotificationChannel(
            CHANNEL_RUNS,
            "Completed Runs",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Notifications when background agent missions finish"
        }

        nm.createNotificationChannels(listOf(daemon, approvals, alerts, runs))
    }
}
