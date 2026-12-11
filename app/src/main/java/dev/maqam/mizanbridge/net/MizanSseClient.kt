package dev.maqam.mizanbridge.net

import dev.maqam.mizanbridge.auth.PairedHost
import dev.maqam.mizanbridge.auth.TokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.sse.EventSource
import okhttp3.sse.EventSourceListener
import okhttp3.sse.EventSources
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

data class BridgeEvent(
    val id: String,
    val type: String, // "approval" | "alert" | "run_completed" | "heartbeat"
    val title: String,
    val summary: String,
    val agentId: String = "mizan",
    val recommendedOption: String = "approve"
)

/**
 * Parses Mizan SSE JSON payloads into normalized BridgeEvent instances.
 */
object BridgeEventParser {
    fun parse(eventType: String?, rawData: String): BridgeEvent? {
        val trimmed = rawData.trim()
        if (trimmed.isEmpty() || trimmed == "ping" || trimmed == "{}") return null
        val json = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null

        val kind = (eventType ?: json.optString("type").ifBlank { json.optString("kind") }).lowercase()
        val id = json.optString("id").ifBlank {
            json.optString("decisionId").ifBlank {
                json.optString("runId").ifBlank { UUID.randomUUID().toString().take(8) }
            }
        }
        val title = json.optString("title").ifBlank {
            json.optString("question").ifBlank { "Mizan Gate #$id" }
        }
        val summary = json.optString("summary").ifBlank {
            json.optString("reason").ifBlank { json.optString("message").ifBlank { trimmed.take(120) } }
        }
        val agentId = json.optString("agentId").ifBlank { json.optString("agent", "mizan") }

        val normalizedType = when {
            kind.contains("decision") || kind.contains("approval") || kind.contains("gate") -> "approval"
            kind.contains("budget") || kind.contains("alert") || kind.contains("cap") || kind.contains("circuit") -> "alert"
            kind.contains("run") || kind.contains("complete") || kind.contains("done") -> "run_completed"
            kind.contains("heartbeat") || kind.contains("ping") -> "heartbeat"
            else -> if (json.has("decisionId") || json.optString("status") == "pending_decision") "approval" else "run_completed"
        }

        return BridgeEvent(
            id = id,
            type = normalizedType,
            title = title,
            summary = summary,
            agentId = agentId,
            recommendedOption = json.optString("recommended", "approve")
        )
    }

    fun buildSignedActionBody(
        decisionId: String,
        action: String,
        nonce: String = UUID.randomUUID().toString(),
        totpCode: String? = null
    ): String {
        val obj = JSONObject()
            .put("id", decisionId)
            .put("decisionId", decisionId)
            .put("decision", action)
            .put("action", action)
            .put("source", "mizan-android-bridge")
            .put("confirm_nonce", nonce)
        if (!totpCode.isNullOrBlank()) {
            obj.put("totp", totpCode)
        }
        return obj.toString()
    }
}

/**
 * Low-power OkHttp SSE client for direct LAN/Tailscale connection to Mizan daemon (:4321).
 */
class MizanSseClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS) // Required for long-lived SSE
        .retryOnConnectionFailure(true)
        .build()
) {
    fun openStream(
        host: PairedHost,
        streamPath: String = "/api/runs/stream",
        onOpen: () -> Unit,
        onEvent: (BridgeEvent) -> Unit,
        onClosedOrFailure: (String) -> Unit
    ): EventSource {
        val req = Request.Builder()
            .url("${host.baseUrl}$streamPath")
            .header("Authorization", "Bearer ${host.bearerToken}")
            .header("Accept", "text/event-stream")
            .header("Cache-Control", "no-cache")
            .get()
            .build()

        return EventSources.createFactory(http).newEventSource(
            req,
            object : EventSourceListener() {
                override fun onOpen(eventSource: EventSource, response: Response) {
                    onOpen()
                }

                override fun onEvent(
                    eventSource: EventSource,
                    id: String?,
                    type: String?,
                    data: String
                ) {
                    val parsed = BridgeEventParser.parse(type, data) ?: return
                    onEvent(parsed)
                }

                override fun onClosed(eventSource: EventSource) {
                    onClosedOrFailure("Stream closed by daemon")
                }

                override fun onFailure(eventSource: EventSource, t: Throwable?, response: Response?) {
                    val reason = t?.message ?: response?.let { "HTTP ${it.code}" } ?: "Network error"
                    onClosedOrFailure(reason)
                }
            }
        )
    }

    suspend fun sendApprovalAction(
        host: PairedHost,
        decisionId: String,
        action: String
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val totp = host.totpSecretBase32
                ?.takeIf { it.isNotBlank() }
                ?.let { TokenStore.generateTotp(it) }
            val nonce = UUID.randomUUID().toString()
            val payload = BridgeEventParser.buildSignedActionBody(
                decisionId = decisionId,
                action = action,
                nonce = nonce,
                totpCode = totp
            )

            val builder = Request.Builder()
                .url("${host.baseUrl}/api/decisions/resolve")
                .header("Authorization", "Bearer ${host.bearerToken}")
                .header("X-Mizan-Nonce", nonce)
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))

            if (!totp.isNullOrBlank()) {
                builder.header("X-Mizan-TOTP", totp)
            }

            http.newCall(builder.build()).execute().use { res ->
                if (!res.isSuccessful) error("HTTP ${res.code}")
                res.body?.string().orEmpty().ifBlank { "ACK ($action)" }
            }
        }
    }
}
