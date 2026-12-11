package dev.maqam.mizanbridge.notify

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import dev.maqam.mizanbridge.auth.TokenStore
import dev.maqam.mizanbridge.net.MizanSseClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Handles inline Approve / Reject taps directly from the Android lock screen or notification shade.
 * Uses goAsync() + hardware Keystore token + 30s RFC 6238 TOTP + single-use nonce.
 */
class ApprovalActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = when (intent.action) {
            ACTION_APPROVE -> "approve"
            ACTION_REJECT -> "reject"
            else -> return
        }
        val decisionId = intent.getStringExtra(EXTRA_DECISION_ID) ?: return
        val notifId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, decisionId.hashCode())
        val pendingResult = goAsync()

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val host = TokenStore(context.applicationContext).load()
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (host == null) {
                    postFeedback(context, nm, notifId, "Not paired", "Pair Mizan Bridge before approving.")
                    return@launch
                }

                val result = MizanSseClient().sendApprovalAction(host, decisionId, action)
                result.onSuccess {
                    MizanSseForegroundService.removePendingGate(decisionId)
                    nm.cancel(notifId)
                    postFeedback(
                        context,
                        nm,
                        notifId,
                        "Mizan: ${action.uppercase()} sent",
                        "Gate $decisionId resolved via signed ACK."
                    )
                }.onFailure { err ->
                    postFeedback(
                        context,
                        nm,
                        notifId,
                        "Mizan ACK failed",
                        "Gate $decisionId ($action): ${err.message}"
                    )
                }
            } finally {
                pendingResult.finish()
            }
        }
    }

    private fun postFeedback(
        context: Context,
        nm: NotificationManager,
        notifId: Int,
        title: String,
        body: String
    ) {
        NotificationChannels.ensureCreated(context)
        val notif = NotificationCompat.Builder(context, NotificationChannels.CHANNEL_RUNS)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true)
            .setTimeoutAfter(8_000L)
            .build()
        nm.notify(notifId, notif)
    }

    companion object {
        const val ACTION_APPROVE = "dev.maqam.mizanbridge.ACTION_APPROVE"
        const val ACTION_REJECT = "dev.maqam.mizanbridge.ACTION_REJECT"
        const val EXTRA_DECISION_ID = "extra_decision_id"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
    }
}
