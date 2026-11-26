package com.deviceconnect.shared

import com.deviceconnect.shared.protocol.ClientApkMetadata
import com.deviceconnect.shared.protocol.ProtocolHelper
import com.deviceconnect.shared.protocol.QrPairingPayload
import com.deviceconnect.shared.protocol.WsEvent
import com.deviceconnect.shared.security.SecurityCrypto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedCoreTest {

    @Test
    fun passwordHashingAndVerification() {
        val hash = SecurityCrypto.hashPassword("StrongAdminPass!2026")
        assertTrue(hash.startsWith("pbkdf2$"))
        assertFalse(hash.contains("StrongAdminPass"))
        assertTrue(SecurityCrypto.verifyPassword("StrongAdminPass!2026", hash))
        assertFalse(SecurityCrypto.verifyPassword("wrong-password", hash))
        assertFalse(SecurityCrypto.verifyPassword("454", hash))
    }

    @Test
    fun pairingCodeGenerationAndNormalization() {
        val code = SecurityCrypto.generatePairingCode()
        assertEquals(9, code.length)
        assertEquals('-', code[4])
        assertEquals(8, SecurityCrypto.normalizePairingCode(code).length)
        assertEquals("ABCD1234", SecurityCrypto.normalizePairingCode("abcd-1234"))
    }

    @Test
    fun tokenHashingDiffersFromPlaintext() {
        val tok = SecurityCrypto.generateToken(32)
        assertEquals(64, tok.length)
        val hashed = SecurityCrypto.sha256(tok)
        assertNotEquals(tok, hashed)
        assertEquals(64, hashed.length)
    }

    @Test
    fun qrPairingPayloadRoundTripAndValidation() {
        val payload = QrPairingPayload(
            serverUrl = "http://192.168.1.34:8448",
            pairingCode = "K7M2-9P4Q",
            serverName = "Device Connect Admin",
            expiresAt = 1795700000000L
        )
        val json = payload.toJsonString()
        val parsed = QrPairingPayload.fromJsonString(json)
        assertNotNull(parsed)
        assertEquals("http://192.168.1.34:8448", parsed!!.serverUrl)
        assertEquals("K7M2-9P4Q", parsed.pairingCode)
        assertNull(QrPairingPayload.fromJsonString("not-valid-json"))
        assertNull(QrPairingPayload.fromJsonString("""{"url":"ftp://bad","code":"1234"}"""))
    }

    @Test
    fun protocolEnvelopeAndMetadataParsing() {
        val raw = ProtocolHelper.envelope(WsEvent.CLIENT_STATUS)
        val parsed = ProtocolHelper.parseEnvelope(raw)
        assertNotNull(parsed)
        assertEquals(WsEvent.CLIENT_STATUS, parsed!!.first)

        val meta = ClientApkMetadata.fromJson(
            """{"appName":"Device Connect Client","packageName":"com.deviceconnect.client","versionName":"2.0.0","versionCode":2,"fileName":"Device-Connect-Client.apk","sizeBytes":52428800,"sha256":"abc123","buildType":"debug","builtAt":1}"""
        )
        assertNotNull(meta)
        assertEquals("50.00 MB", meta!!.formattedSize())
    }
}
