package com.alaseelpro.amani.sync.channel

import android.util.Base64
import com.google.gson.Gson
import java.util.UUID
import java.security.SecureRandom

class EncryptedChannelManager(
    private val channelId: String,
    private val localPointCode: String,
    private val masterKeyBase64: String,
    private val transport: SyncTransport
) {

    private val gson = Gson()

    suspend fun sendPackets(packets: List<SyncPacket>): Boolean {
        val envelopes = packets.map { packet ->
            val plainJson = gson.toJson(packet)
            val aad = channelId + "|" + packet.senderPointCode + "|" + packet.targetPointCode + "|" + packet.packetId
            val (iv, cipherText) = AesGcmCrypto.encrypt(plainJson, masterKeyBase64, aad)
            EncryptedEnvelope(
                envelopeId = packet.packetId,
                channelId = channelId,
                senderPointCode = packet.senderPointCode,
                targetPointCode = packet.targetPointCode,
                ivBase64 = iv,
                cipherTextBase64 = cipherText
            )
        }
        return transport.pushEnvelopes(envelopes)
    }

    suspend fun receiveAndDecrypt(): Pair<List<SyncPacket>, List<String>> {
        val incoming = transport.pullPendingEnvelopes(localPointCode)
        val validPackets = mutableListOf<SyncPacket>()
        val validIds = mutableListOf<String>()

        for (env in incoming) {
            if (env.channelId != channelId || env.targetPointCode != localPointCode) continue
            val aad = env.channelId + "|" + env.senderPointCode + "|" + env.targetPointCode + "|" + env.envelopeId
            val decrypted = try {
                AesGcmCrypto.decrypt(env.cipherTextBase64, env.ivBase64, masterKeyBase64, aad)
            } catch (error: Exception) {
                throw IllegalStateException("تعذر فك تشفير بيانات القناة؛ تحقق من مفتاح القناة", error)
            }

            val packet = try {
                gson.fromJson(decrypted, SyncPacket::class.java)
            } catch (error: Exception) {
                throw IllegalStateException("تعذر تحليل الحزمة بعد فك تشفيرها", error)
            }
            require(packet != null && packet.packetId == env.envelopeId &&
                packet.senderPointCode == env.senderPointCode &&
                packet.targetPointCode == env.targetPointCode) {
                "هوية الحزمة المشفرة لا تطابق بيانات الغلاف"
            }
            validPackets.add(packet)
            validIds.add(env.envelopeId)
        }
        return validPackets to validIds
    }

    suspend fun confirmReceived(envelopeIds: List<String>): Boolean {
        return transport.acknowledgeEnvelopes(envelopeIds)
    }

    companion object {
        private const val QR_PREFIX = "POSLINK://"

        fun createBranchPairingQr(
            channelId: String,
            newBranchCode: String,
            newBranchName: String,
            masterKeyBase64: String,
            transportEndpoint: String,
            transportToken: String
        ): String {
            val cfg = PairingConfig(
                channelId = channelId,
                assignedPointCode = newBranchCode,
                assignedPointName = newBranchName,
                masterKeyBase64 = masterKeyBase64,
                transportEndpoint = transportEndpoint,
                transportToken = transportToken
            )
            val json = Gson().toJson(cfg)
            val encoded = Base64.encodeToString(json.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            return QR_PREFIX + encoded
        }

        fun parsePairingQr(qrText: String): PairingConfig? {
            if (!qrText.startsWith(QR_PREFIX)) return null
            return runCatching {
                val raw = Base64.decode(qrText.removePrefix(QR_PREFIX), Base64.NO_WRAP)
                Gson().fromJson(String(raw, Charsets.UTF_8), PairingConfig::class.java)
            }.getOrNull()
        }

        fun createNewChannelId(): String = "CH-" + UUID.randomUUID().toString().take(8).uppercase()

        fun generateTransportToken(): String {
            val bytes = ByteArray(32)
            SecureRandom().nextBytes(bytes)
            return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }
    }
}
