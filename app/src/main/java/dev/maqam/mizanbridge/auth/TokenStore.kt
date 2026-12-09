package dev.maqam.mizanbridge.auth

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import java.nio.ByteBuffer
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class PairedHost(
    val baseUrl: String,
    val bearerToken: String,
    val totpSecretBase32: String? = null
)

/**
 * Hardware-backed Android Keystore storage for Mizan daemon credentials
 * + offline RFC 6238 TOTP generator (compatible with Mizan qr-totp-offline).
 */
class TokenStore(context: Context) {
    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        "mizan_bridge_keystore",
        MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun save(host: PairedHost) {
        prefs.edit()
            .putString(KEY_BASE_URL, host.baseUrl.trimEnd('/'))
            .putString(KEY_TOKEN, host.bearerToken.trim())
            .putString(KEY_TOTP, host.totpSecretBase32?.trim())
            .apply()
    }

    fun load(): PairedHost? {
        val url = prefs.getString(KEY_BASE_URL, null) ?: return null
        val token = prefs.getString(KEY_TOKEN, null) ?: return null
        return PairedHost(
            baseUrl = url,
            bearerToken = token,
            totpSecretBase32 = prefs.getString(KEY_TOTP, null)
        )
    }

    fun clear() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_TOKEN = "bearer_token"
        private const val KEY_TOTP = "totp_secret"

        /**
         * Generates a 6-digit RFC 6238 TOTP code (HMAC-SHA1, 30s step).
         */
        fun generateTotp(base32Secret: String, epochSeconds: Long = System.currentTimeMillis() / 1000L): String {
            val key = decodeBase32(base32Secret)
            val counter = epochSeconds / 30L
            val msg = ByteBuffer.allocate(8).putLong(counter).array()
            val mac = Mac.getInstance("HmacSHA1")
            mac.init(SecretKeySpec(key, "HmacSHA1"))
            val hash = mac.doFinal(msg)
            val offset = hash[hash.size - 1].toInt() and 0x0F
            val binary = ((hash[offset].toInt() and 0x7F) shl 24) or
                ((hash[offset + 1].toInt() and 0xFF) shl 16) or
                ((hash[offset + 2].toInt() and 0xFF) shl 8) or
                (hash[offset + 3].toInt() and 0xFF)
            val otp = binary % 1_000_000
            return otp.toString().padStart(6, '0')
        }

        private fun decodeBase32(input: String): ByteArray {
            val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
            val cleaned = input.uppercase().replace("=", "").replace(Regex("[^A-Z2-7]"), "")
            val out = ArrayList<Byte>(cleaned.length * 5 / 8)
            var buffer = 0
            var bitsLeft = 0
            for (ch in cleaned) {
                val value = alphabet.indexOf(ch)
                if (value < 0) continue
                buffer = (buffer shl 5) or value
                bitsLeft += 5
                if (bitsLeft >= 8) {
                    out.add(((buffer shr (bitsLeft - 8)) and 0xFF).toByte())
                    bitsLeft -= 8
                }
            }
            return out.toByteArray()
        }
    }
}
