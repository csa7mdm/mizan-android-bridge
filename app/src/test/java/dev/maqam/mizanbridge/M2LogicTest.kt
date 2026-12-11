package dev.maqam.mizanbridge

import dev.maqam.mizanbridge.auth.TokenStore
import dev.maqam.mizanbridge.net.BridgeEventParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M2LogicTest {

    @Test
    fun rfc6238TotpVectorMatchesStandard() {
        // RFC 6238 SHA-1 test vector secret "12345678901234567890" -> Base32 GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ
        val code = TokenStore.generateTotp("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ", epochSeconds = 59L)
        assertEquals("287082", code)
    }

    @Test
    fun parsesDecisionEventAsApprovalGate() {
        val raw = """{"id":"dec-42","type":"decision_required","title":"Deploy prod?","summary":"Merge PR #17","agentId":"codex"}"""
        val ev = BridgeEventParser.parse("decision_required", raw)
        assertNotNull(ev)
        assertEquals("approval", ev!!.type)
        assertEquals("dec-42", ev.id)
        assertEquals("codex", ev.agentId)
    }

    @Test
    fun ignoresEmptyHeartbeatPayload() {
        assertNull(BridgeEventParser.parse("ping", ""))
        assertNull(BridgeEventParser.parse(null, "{}"))
    }

    @Test
    fun buildsSignedActionBodyWithNonceAndTotp() {
        val body = BridgeEventParser.buildSignedActionBody(
            decisionId = "dec-99",
            action = "approve",
            nonce = "nonce-123",
            totpCode = "123456"
        )
        assertTrue(body.contains("\"decisionId\":\"dec-99\""))
        assertTrue(body.contains("\"action\":\"approve\""))
        assertTrue(body.contains("\"confirm_nonce\":\"nonce-123\""))
        assertTrue(body.contains("\"totp\":\"123456\""))
    }
}
