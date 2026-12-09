package dev.maqam.mizanbridge.auth

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class PairingPayload(
    val baseUrl: String,
    val oneTimeCode: String,
    val totpSecret: String? = null
)

sealed class HealthResult {
    data class Online(val statusCode: Int, val summary: String) : HealthResult()
    data class Offline(val reason: String) : HealthResult()
}

/**
 * Handles QR payload parsing, 60s one-time code exchange, and /health verification
 * against a local/Tailscale Mizan daemon (:4321).
 */
class PairingClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()
) {
    fun parseQrUri(raw: String): PairingPayload? {
        val uri = runCatching { Uri.parse(raw.trim()) }.getOrNull() ?: return null
        val hostUrl = uri.getQueryParameter("url")
            ?: if (uri.scheme == "http" || uri.scheme == "https") {
                "${uri.scheme}://${uri.authority}"
            } else {
                null
            }
        val code = uri.getQueryParameter("code") ?: uri.getQueryParameter("pair") ?: return null
        val totp = uri.getQueryParameter("totp")
        if (hostUrl.isNullOrBlank() || code.isBlank()) return null
        return PairingPayload(baseUrl = hostUrl.trimEnd('/'), oneTimeCode = code.trim(), totpSecret = totp)
    }

    suspend fun exchangePairingCode(payload: PairingPayload): Result<PairedHost> = withContext(Dispatchers.IO) {
        runCatching {
            val bodyJson = JSONObject().put("code", payload.oneTimeCode).toString()
            val req = Request.Builder()
                .url("${payload.baseUrl}/api/pair/exchange")
                .post(bodyJson.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            http.newCall(req).execute().use { res ->
                if (!res.isSuccessful) error("Pairing failed: HTTP ${res.code}")
                val json = JSONObject(res.body?.string().orEmpty())
                val token = json.optString("token").ifBlank { error("Missing token in response") }
                val totp = json.optString("totpSecret").ifBlank { payload.totpSecret }
                PairedHost(baseUrl = payload.baseUrl, bearerToken = token, totpSecretBase32 = totp)
            }
        }
    }

    suspend fun checkHealth(host: PairedHost): HealthResult = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("${host.baseUrl}/health")
                .header("Authorization", "Bearer ${host.bearerToken}")
                .get()
                .build()
            http.newCall(req).execute().use { res ->
                if (res.isSuccessful) {
                    HealthResult.Online(res.code, res.body?.string().orEmpty().take(160))
                } else {
                    HealthResult.Offline("HTTP ${res.code}")
                }
            }
        }.getOrElse { err ->
            HealthResult.Offline(err.message ?: "Connection error")
        }
    }
}
