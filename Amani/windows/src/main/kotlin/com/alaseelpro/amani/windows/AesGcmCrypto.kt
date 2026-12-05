package com.alaseelpro.amani.windows

import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import com.google.gson.Gson

/**
 * Byte-for-byte compatible with Android AesGcmCrypto:
 * AES/GCM/NoPadding, 256-bit key, 96-bit IV, 128-bit tag, UTF-8 AAD,
 * standard padded Base64 for key/IV/ciphertext.
 */
internal object AesGcmCrypto {
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val TAG_LENGTH_BITS = 128
    private const val IV_LENGTH_BYTES = 12
    private const val KEY_LENGTH_BYTES = 32
    private val random = SecureRandom()

    fun generateChannelKeyBase64(): String {
        val generator = KeyGenerator.getInstance("AES")
        generator.init(256, random)
        return Base64.getEncoder().encodeToString(generator.generateKey().encoded)
    }

    fun encrypt(plainText: String, keyBase64: String, associatedData: String): Pair<String, String> {
        val key = decodeKey(keyBase64)
        val iv = ByteArray(IV_LENGTH_BYTES).also(random::nextBytes)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_LENGTH_BITS, iv))
        cipher.updateAAD(associatedData.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return Base64.getEncoder().encodeToString(iv) to Base64.getEncoder().encodeToString(encrypted)
    }

    fun decrypt(cipherTextBase64: String, ivBase64: String, keyBase64: String, associatedData: String): String {
        val key = decodeKey(keyBase64)
        val iv = Base64.getDecoder().decode(ivBase64)
        require(iv.size == IV_LENGTH_BYTES) { "Invalid AES-GCM IV length" }
        val cipherText = Base64.getDecoder().decode(cipherTextBase64)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_LENGTH_BITS, iv))
        cipher.updateAAD(associatedData.toByteArray(Charsets.UTF_8))
        return String(cipher.doFinal(cipherText), Charsets.UTF_8)
    }

    private fun decodeKey(value: String): ByteArray =
        Base64.getDecoder().decode(value).also {
            require(it.size == KEY_LENGTH_BYTES) { "Channel key must be 256 bits" }
        }
}

internal object PairingCode {
    private const val PREFIX = "POSLINK://"
    private val gson = Gson()

    fun create(
        channelId: String,
        pointCode: String,
        pointName: String,
        masterKeyBase64: String,
        endpoint: String,
        transportToken: String
    ): String {
        val config = PairingConfig(channelId, pointCode, pointName, masterKeyBase64, endpoint, transportToken)
        val payload = gson.toJson(config).toByteArray(Charsets.UTF_8)
        return PREFIX + Base64.getEncoder().encodeToString(payload)
    }

    fun parse(code: String): PairingConfig? {
        if (!code.startsWith(PREFIX)) return null
        return runCatching {
            val json = String(Base64.getDecoder().decode(code.removePrefix(PREFIX)), Charsets.UTF_8)
            gson.fromJson(json, PairingConfig::class.java)
        }.getOrNull()?.takeIf {
            val keyIs256Bit = runCatching { Base64.getDecoder().decode(it.masterKeyBase64).size == 32 }.getOrDefault(false)
            val tokenIs32Bytes = runCatching { Base64.getUrlDecoder().decode(it.transportToken).size == 32 }.getOrDefault(false)
            it.channelId.isNotBlank() && it.assignedPointCode.matches(Regex("P[0-9]{2,4}")) &&
                it.assignedPointCode != "P01" && keyIs256Bit && tokenIs32Bytes &&
                (it.transportEndpoint.startsWith("http://") || it.transportEndpoint.startsWith("https://"))
        }
    }

    fun newChannelId(): String = "CH-" + UUID.randomUUID().toString().take(8).uppercase()

    fun generateTransportToken(): String {
        val bytes = ByteArray(32).also(SecureRandom()::nextBytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun aad(channelId: String, sender: String, target: String, packetId: String): String =
        "$channelId|$sender|$target|$packetId"
}
