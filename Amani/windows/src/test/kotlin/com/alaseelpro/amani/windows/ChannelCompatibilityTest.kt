package com.alaseelpro.amani.windows

import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChannelCompatibilityTest {
    @Test
    fun aes256GcmRoundTripUsesAndroidAadContract() {
        val key = AesGcmCrypto.generateChannelKeyBase64()
        assertEquals(32, Base64.getDecoder().decode(key).size)
        val aad = "CH-12345678|P02|P01|packet-001"
        val (iv, encrypted) = AesGcmCrypto.encrypt("""{"type":"HEARTBEAT","value":"أرجوان"}""", key, aad)
        assertEquals(12, Base64.getDecoder().decode(iv).size)
        assertEquals("""{"type":"HEARTBEAT","value":"أرجوان"}""", AesGcmCrypto.decrypt(encrypted, iv, key, aad))
        assertThrows(Exception::class.java) {
            AesGcmCrypto.decrypt(encrypted, iv, key, "$aad|tampered")
        }
    }

    @Test
    fun decryptsPublishedAes256GcmKnownAnswerVector() {
        val key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        val iv = "AAAAAAAAAAAAAAAA"
        val tag = "Uw+K+8dFNrm pY7TxxMtziw==".replace(" ", "")
        assertEquals("", AesGcmCrypto.decrypt(tag, iv, key, ""))
    }

    @Test
    fun pairingCodeMatchesPoslinkBase64Format() {
        val key = AesGcmCrypto.generateChannelKeyBase64()
        val token = PairingCode.generateTransportToken()
        val code = PairingCode.create("CH-ABC12345", "P02", "فرع الاختبار", key, "http://192.168.1.5:8765/", token)
        assertTrue(code.startsWith("POSLINK://"))
        val parsed = PairingCode.parse(code)
        assertNotNull(parsed)
        assertEquals("CH-ABC12345", parsed!!.channelId)
        assertEquals("P02", parsed.assignedPointCode)
        assertEquals(key, parsed.masterKeyBase64)
        assertEquals(token, parsed.transportToken)
        assertFalse(token.contains("="))
    }
}
