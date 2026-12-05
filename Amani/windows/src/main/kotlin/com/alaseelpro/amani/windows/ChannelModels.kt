package com.alaseelpro.amani.windows

import java.util.UUID

internal enum class SyncMessageType {
    INVOICE_PUSH,
    PAYMENT_PUSH,
    CUSTOMER_PUSH,
    PURCHASE_PUSH,
    PURCHASE_UPDATE_PUSH,
    SUPPLIER_PAYMENT_PUSH,
    MASTER_SNAPSHOT,
    HEARTBEAT
}

internal data class SyncPacket(
    val packetId: String = UUID.randomUUID().toString(),
    val type: SyncMessageType,
    val senderPointCode: String,
    val targetPointCode: String,
    val createdAt: Long = System.currentTimeMillis(),
    val payloadJson: String
)

internal data class EncryptedEnvelope(
    val envelopeId: String,
    val channelId: String,
    val senderPointCode: String,
    val targetPointCode: String,
    val ivBase64: String,
    val cipherTextBase64: String,
    val sentAt: Long = System.currentTimeMillis()
)

internal data class PairingConfig(
    val channelId: String,
    val assignedPointCode: String,
    val assignedPointName: String,
    val masterKeyBase64: String,
    val transportEndpoint: String,
    val transportToken: String
)
