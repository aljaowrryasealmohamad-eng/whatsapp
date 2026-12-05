package com.alaseelpro.amani.windows

import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

internal class EncryptedChannelManager(
    private val channelId: String,
    private val localPointCode: String,
    private val masterKeyBase64: String,
    private val transport: HttpRelayTransport
) {
    private val gson = Gson()

    fun sendPackets(packets: List<SyncPacket>): Boolean {
        val envelopes = packets.map { packet ->
            require(packet.senderPointCode == localPointCode)
            val aad = PairingCode.aad(channelId, packet.senderPointCode, packet.targetPointCode, packet.packetId)
            val (iv, cipherText) = AesGcmCrypto.encrypt(gson.toJson(packet), masterKeyBase64, aad)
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

    fun receiveAndDecrypt(): Pair<List<SyncPacket>, List<String>> {
        val incoming = transport.pullPendingEnvelopes(localPointCode)
        val packets = mutableListOf<SyncPacket>()
        val validIds = mutableListOf<String>()
        for (envelope in incoming) {
            if (envelope.channelId != channelId || envelope.targetPointCode != localPointCode) continue
            val aad = PairingCode.aad(channelId, envelope.senderPointCode, envelope.targetPointCode, envelope.envelopeId)
            val plain = AesGcmCrypto.decrypt(envelope.cipherTextBase64, envelope.ivBase64, masterKeyBase64, aad)
            val packet = gson.fromJson(plain, SyncPacket::class.java)
            require(packet.packetId == envelope.envelopeId &&
                packet.senderPointCode == envelope.senderPointCode &&
                packet.targetPointCode == envelope.targetPointCode) {
                "Encrypted packet identity mismatch"
            }
            packets += packet
            validIds += envelope.envelopeId
        }
        return packets to validIds
    }

    fun confirmReceived(ids: List<String>): Boolean = transport.acknowledgeEnvelopes(ids)
}
