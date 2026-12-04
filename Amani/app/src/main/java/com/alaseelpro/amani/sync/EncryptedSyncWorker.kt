package com.alaseelpro.amani.sync

import android.content.Context
import android.util.Base64
import java.io.File
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.alaseelpro.amani.data.local.PosDatabase
import com.alaseelpro.amani.data.local.ProductEntity
import com.alaseelpro.amani.data.local.CustomerEntity
import com.alaseelpro.amani.data.local.SupplierEntity
import com.alaseelpro.amani.sync.channel.EncryptedChannelManager
import com.alaseelpro.amani.sync.channel.HttpRelayTransport
import com.alaseelpro.amani.sync.channel.SyncMessageType
import com.alaseelpro.amani.sync.channel.SyncPacket
import com.google.gson.Gson
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit

// Shared sync entry point is also used by the branch settings screen for immediate feedback.
class EncryptedSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        syncNow(applicationContext)
        Result.success()
    } catch (_: Exception) {
        Result.retry()
    }

    companion object {
        private const val IMMEDIATE_WORK = "amani-encrypted-direct-sync"
        private const val PERIODIC_WORK = "amani-encrypted-direct-sync-periodic"

        suspend fun syncNow(context: Context) = withContext(Dispatchers.IO) {
            val dao = PosDatabase.getInstance(context.applicationContext).posDao()
            val gson = Gson()
            val initial = dao.getSettings() ?: error("إعدادات نقطة البيع المحلية غير موجودة")
            try {
                check(!initial.isMainPoint) { "المزامنة المباشرة متاحة على أجهزة الفروع فقط" }
                check(initial.channelId.isNotBlank()) { "معرّف القناة غير محفوظ؛ أعد إقران الفرع" }
                check(initial.channelMasterKey.isNotBlank()) { "مفتاح القناة غير محفوظ؛ أعد إقران الفرع" }
                check(initial.transportToken.isNotBlank()) { "رمز مصادقة النقل غير محفوظ؛ أعد إقران الفرع" }
                check(initial.transportEndpoint.isNotBlank()) { "عنوان transportEndpoint غير محفوظ" }

                val transport = HttpRelayTransport(initial.transportEndpoint, initial.transportToken, initial.channelId)
                val manager = EncryptedChannelManager(initial.channelId, initial.pointCode, initial.channelMasterKey, transport)
                // Pull the encrypted master snapshot first so a revoked permission is
                // applied locally before deciding which queued purchase messages may be sent.
                val (incoming, envelopeIds) = manager.receiveAndDecrypt()
                incoming.filter { it.type == SyncMessageType.MASTER_SNAPSHOT }.forEach { packet ->
                    require(packet.senderPointCode == "P01" && packet.targetPointCode == initial.pointCode) {
                        "هوية لقطة بيانات الرئيسي لا تطابق رمز هذا الفرع"
                    }
                    val snapshot = JSONObject(packet.payloadJson)
                    val permission = snapshot.optBoolean("allowPurchases", false)
                    val latestSettings = dao.getSettings() ?: initial
                    val logoBase64 = snapshot.optString("storeLogoBase64", "")
                    val logoPath = if (logoBase64.isNotBlank()) {
                        val logoFile = File(context.applicationContext.filesDir, "store_logo.png")
                        val tempFile = File(context.applicationContext.filesDir, "store_logo.png.tmp")
                        val bytes = Base64.decode(logoBase64, Base64.DEFAULT)
                        require(bytes.isNotEmpty() && bytes.size <= 2_000_000) { "صورة شعار المؤسسة غير صالحة أو كبيرة جداً" }
                        tempFile.outputStream().use { output -> output.write(bytes); output.fd.sync() }
                        if (logoFile.exists()) check(logoFile.delete()) { "تعذر استبدال شعار المؤسسة القديم" }
                        check(tempFile.renameTo(logoFile)) { "تعذر حفظ شعار المؤسسة" }
                        logoFile.absolutePath
                    } else {
                        File(context.applicationContext.filesDir, "store_logo.png").delete()
                        ""
                    }
                    dao.updateSettings(latestSettings.copy(
                        canAccessPurchases = permission,
                        storeName = snapshot.optString("storeName", latestSettings.storeName),
                        storeAddress = snapshot.optString("storeAddress", latestSettings.storeAddress),
                        storePhone = snapshot.optString("storePhone", latestSettings.storePhone),
                        footerText = snapshot.optString("footerText", latestSettings.footerText),
                        showQr = snapshot.optBoolean("showQr", latestSettings.showQr),\n                        isTaxEnabled = snapshot.optBoolean("isTaxEnabled", latestSettings.isTaxEnabled),\n                        taxRate = snapshot.optDouble("taxRate", latestSettings.taxRate),
                        storeLogoPath = logoPath
                    ))
                    val products = gson.fromJson(snapshot.optJSONArray("products")?.toString() ?: "[]", Array<ProductEntity>::class.java)
                    val customers = gson.fromJson(snapshot.optJSONArray("customers")?.toString() ?: "[]", Array<CustomerEntity>::class.java)
                    products.forEach { dao.upsertProduct(it) }
                    customers.forEach { dao.upsertRemoteCustomer(it) }
                    if (permission) {
                        val suppliers = gson.fromJson(snapshot.optJSONArray("suppliers")?.toString() ?: "[]", Array<SupplierEntity>::class.java)
                        dao.applyRemoteSuppliers(suppliers.toList())
                    }
                }

                val currentSettings = dao.getSettings() ?: initial
                val pending = dao.getPendingOutbox()
                val packetPairs = pending.mapNotNull { entry ->
                    val type = when (entry.entityType) {
                        "INVOICE" -> SyncMessageType.INVOICE_PUSH
                        "CUSTOMER_RECEIPT" -> SyncMessageType.PAYMENT_PUSH
                        "CUSTOMER" -> SyncMessageType.CUSTOMER_PUSH
                        "PURCHASE_PUSH" -> if (currentSettings.canAccessPurchases) SyncMessageType.PURCHASE_PUSH else null
                        "PURCHASE_UPDATE_PUSH" -> if (currentSettings.canAccessPurchases) SyncMessageType.PURCHASE_UPDATE_PUSH else null
                        "SUPPLIER_PAYMENT_PUSH" -> if (currentSettings.canAccessPurchases) SyncMessageType.SUPPLIER_PAYMENT_PUSH else null
                        else -> null
                    } ?: return@mapNotNull null
                    entry to SyncPacket(
                        type = type, senderPointCode = initial.pointCode, targetPointCode = "P01",
                        createdAt = entry.createdAt, payloadJson = entry.payloadJson
                    )
                }
                packetPairs.chunked(50).forEach { batch ->
                    check(manager.sendPackets(batch.map { it.second })) { "رفضت النقطة الرئيسية استلام دفعة المزامنة" }
                    dao.markOutboxSynced(batch.map { it.first.outboxId })
                    val invoiceIds = batch.filter { it.first.entityType == "INVOICE" }.map { it.first.entityUuid }
                    if (invoiceIds.isNotEmpty()) dao.markInvoicesSynced(invoiceIds)
                    val purchaseIds = batch.filter { it.first.entityType == "PURCHASE_PUSH" || it.first.entityType == "PURCHASE_UPDATE_PUSH" }.map { it.first.entityUuid }
                    if (purchaseIds.isNotEmpty()) dao.markPurchasesSynced(purchaseIds)
                }

                if (envelopeIds.isNotEmpty()) {
                    check(manager.confirmReceived(envelopeIds)) { "تعذر تأكيد استلام بيانات النقطة الرئيسية" }
                }
                val latest = dao.getSettings() ?: initial
                dao.updateSettings(latest.copy(lastSyncAt = System.currentTimeMillis(), lastSyncError = ""))
            } catch (error: Exception) {
                val reason = if (isMainUnavailable(error)) {
                    "بانتظار اتصال الجوال الرئيسي أو تفعيل Tailscale — ستتم المزامنة تلقائياً فور توفره"
                } else {
                    error.localizedMessage?.takeIf { it.isNotBlank() }
                        ?: error.javaClass.simpleName.ifBlank { "تعذر إكمال المزامنة" }
                }
                runCatching {
                    val latest = dao.getSettings() ?: initial
                    dao.updateSettings(latest.copy(lastSyncError = reason))
                }
                throw IllegalStateException(reason, error)
            }
        }

        private fun isMainUnavailable(error: Throwable): Boolean {
            var current: Throwable? = error
            while (current != null) {
                if (current is ConnectException || current is SocketTimeoutException) return true
                current = current.cause
            }
            return false
        }

        private fun constraints() = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        fun enqueueImmediateSync(context: Context) {
            val request = OneTimeWorkRequestBuilder<EncryptedSyncWorker>()
                .setConstraints(constraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE_WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }

        fun schedulePeriodicSync(context: Context) {
            val request = PeriodicWorkRequestBuilder<EncryptedSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC_WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
