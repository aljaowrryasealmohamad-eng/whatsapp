package com.alaseelpro.amani.windows

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class WindowsBranchSyncService(
    private val repository: WindowsPosRepository,
    private val scope: CoroutineScope
) {
    @Volatile private var syncJob: Job? = null
    private val syncMutex = Mutex()
    @Volatile var lastStatus: String = "لم تبدأ المزامنة"
        private set
    @Volatile var onSnapshotApplied: (() -> Unit)? = null

    fun start() {
        if (syncJob?.isActive == true) return
        syncJob = scope.launch {
            while (isActive) {
                runCatching { syncOnce() }
                    .onFailure { lastStatus = "تعذرت المزامنة: ${it.message ?: "خطأ غير معروف"}" }
                delay(30_000)
            }
        }
    }

    fun stop() {
        syncJob?.cancel()
        syncJob = null
    }

    suspend fun syncOnce() = syncMutex.withLock {
        withContext(Dispatchers.IO) {
        val settings = repository.settings()
        require(settings.intValue("isMainPoint") == 0) { "هذه النسخة ليست فرعاً" }
        val pointCode = settings.stringValue("pointCode")
        require(pointCode.startsWith("P") && pointCode != "P01") { "أكمل إقران الفرع أولاً" }
        val channelId = settings.stringValue("channelId")
        val masterKey = settings.stringValue("channelMasterKey")
        val endpoint = settings.stringValue("transportEndpoint")
        val token = settings.stringValue("transportToken")
        require(channelId.isNotBlank() && masterKey.isNotBlank() && endpoint.isNotBlank() && token.isNotBlank()) {
            "بيانات القناة غير مكتملة"
        }

        val transport = HttpRelayTransport(endpoint, token, channelId)
        val manager = EncryptedChannelManager(channelId, pointCode, masterKey, transport)
        val (incoming, envelopeIds) = manager.receiveAndDecrypt()
        incoming.filter { it.type == SyncMessageType.MASTER_SNAPSHOT }.forEach {
            repository.applyMasterSnapshot(it)
            onSnapshotApplied?.invoke()
        }
        check(manager.confirmReceived(envelopeIds)) { "تعذر تأكيد استلام الحزم" }

        val current = repository.settings()
        val canPurchase = current.intValue("canAccessPurchases") == 1
        val pending = repository.pendingOutbox()
        val packetEntries = pending.mapNotNull { entry ->
            val type = when (entry.stringValue("entityType")) {
                "INVOICE" -> SyncMessageType.INVOICE_PUSH
                "CUSTOMER_RECEIPT" -> SyncMessageType.PAYMENT_PUSH
                "CUSTOMER" -> SyncMessageType.CUSTOMER_PUSH
                "PURCHASE_PUSH" -> if (canPurchase) SyncMessageType.PURCHASE_PUSH else null
                "PURCHASE_UPDATE_PUSH" -> if (canPurchase) SyncMessageType.PURCHASE_UPDATE_PUSH else null
                "SUPPLIER_PAYMENT_PUSH" -> if (canPurchase) SyncMessageType.SUPPLIER_PAYMENT_PUSH else null
                else -> null
            } ?: return@mapNotNull null
            entry to SyncPacket(
                type = type,
                senderPointCode = pointCode,
                targetPointCode = "P01",
                createdAt = entry.longValue("createdAt"),
                payloadJson = entry.stringValue("payloadJson")
            )
        }
        packetEntries.chunked(50).forEach { batch ->
            check(manager.sendPackets(batch.map { it.second })) { "رفضت النقطة الرئيسية استلام دفعة المزامنة" }
            repository.markOutboxSynced(batch.map { it.first })
        }
        lastStatus = "المزامنة ناجحة — ${System.currentTimeMillis()}"
        }
    }
}

private fun Map<String, Any?>.stringValue(key: String): String = this[key]?.toString() ?: ""
private fun Map<String, Any?>.intValue(key: String): Int = (this[key] as? Number)?.toInt() ?: this[key]?.toString()?.toIntOrNull() ?: 0
private fun Map<String, Any?>.longValue(key: String): Long = (this[key] as? Number)?.toLong() ?: this[key]?.toString()?.toLongOrNull() ?: 0L
