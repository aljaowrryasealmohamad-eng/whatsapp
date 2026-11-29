package com.alaseelpro.amani.sync.channel

import android.util.Base64
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object AesGcmCrypto {

    private const val ALGORITHM = "AES"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_LENGTH_BITS = 128
    private const val IV_LENGTH_BYTES = 12

    fun generateChannelKeyBase64(): String {
        val keyGen = KeyGenerator.getInstance(ALGORITHM)
        keyGen.init(256, SecureRandom())
        return Base64.encodeToString(keyGen.generateKey().encoded, Base64.NO_WRAP)
    }

    fun encrypt(plainText: String, keyBase64: String, associatedData: String): Pair<String, String> {
        val keyBytes = Base64.decode(keyBase64, Base64.NO_WRAP)
        require(keyBytes.size == 32) { "Channel key must be 256 bits" }
        val secretKey = SecretKeySpec(keyBytes, ALGORITHM)

        val iv = ByteArray(IV_LENGTH_BYTES)
        SecureRandom().nextBytes(iv)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(associatedData.toByteArray(Charsets.UTF_8))

        val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) to
            Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
    }

    fun decrypt(
        cipherTextBase64: String,
        ivBase64: String,
        keyBase64: String,
        associatedData: String
    ): String {
        val keyBytes = Base64.decode(keyBase64, Base64.NO_WRAP)
        require(keyBytes.size == 32) { "Channel key must be 256 bits" }
        val iv = Base64.decode(ivBase64, Base64.NO_WRAP)
        require(iv.size == IV_LENGTH_BYTES) { "Invalid AES-GCM IV length" }
        val cipherBytes = Base64.decode(cipherTextBase64, Base64.NO_WRAP)

        val secretKey = SecretKeySpec(keyBytes, ALGORITHM)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        cipher.updateAAD(associatedData.toByteArray(Charsets.UTF_8))

        val plainBytes = cipher.doFinal(cipherBytes)
        return String(plainBytes, Charsets.UTF_8)
    }
}
