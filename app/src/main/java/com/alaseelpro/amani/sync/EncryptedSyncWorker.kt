package com.alaseelpro.amani.sync

import android.content.Context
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
import com.alaseelpro.amani.sync.channel.EncryptedChannelManager
import com.alaseelpro.amani.sync.channel.HttpRelayTransport
import com.alaseelpro.amani.sync.channel.SyncMessageType
import com.alaseelpro.amani.sync.channel.SyncPacket
import com.google.gson.Gson
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class EncryptedSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val dao = PosDatabase.getInstance(context.applicationContext).posDao()
    private val gson = Gson()

    override suspend fun doWork(): Result {
        return try {
            val settings = dao.getSettings() ?: return Result.failure()
            if (settings.isMainPoint) return Result.success()
            if (settings.channelId.isBlank() || settings.channelMasterKey.isBlank() ||
                settings.transportToken.isBlank() || settings.transportEndpoint.isBlank()) return Result.failure()

            val transport = HttpRelayTransport(
                settings.transportEndpoint,
                settings.transportToken,
                settings.channelId
            )
            val manager = EncryptedChannelManager(
                settings.channelId,
                settings.pointCode,
                settings.channelMasterKey,
                transport
            )

            val pending = dao.getPendingOutbox()
            val packetPairs = pending.mapNotNull { entry ->
                val type = when (entry.entityType) {
                    "INVOICE" -> SyncMessageType.INVOICE_PUSH
                    "CUSTOMER_RECEIPT" -> SyncMessageType.PAYMENT_PUSH
                    "CUSTOMER" -> SyncMessageType.CUSTOMER_PUSH
                    else -> null
                } ?: return@mapNotNull null
                entry to SyncPacket(
                    type = type,
                    senderPointCode = settings.pointCode,
                    targetPointCode = "P01",
                    createdAt = entry.createdAt,
                    payloadJson = entry.payloadJson
                )
            }
            packetPairs.chunked(50).forEach { batch ->
                val sent = manager.sendPackets(batch.map { it.second })
                if (!sent) return Result.retry()
                dao.markOutboxSynced(batch.map { it.first.outboxId })
                val invoiceIds = batch.filter { it.first.entityType == "INVOICE" }.map { it.first.entityUuid }
                if (invoiceIds.isNotEmpty()) dao.markInvoicesSynced(invoiceIds)
            }

            val (incoming, envelopeIds) = manager.receiveAndDecrypt()
            incoming.filter { it.type == SyncMessageType.MASTER_SNAPSHOT }.forEach { packet ->
                require(packet.senderPointCode == "P01" && packet.targetPointCode == settings.pointCode) {
                    "Snapshot identity does not match this branch"
                }
                val snapshot = JSONObject(packet.payloadJson)
                val products = gson.fromJson(snapshot.optJSONArray("products")?.toString() ?: "[]", Array<ProductEntity>::class.java)
                val customers = gson.fromJson(snapshot.optJSONArray("customers")?.toString() ?: "[]", Array<CustomerEntity>::class.java)
                products.forEach { dao.upsertProduct(it) }
                customers.forEach { dao.upsertRemoteCustomer(it) }
            }
            if (envelopeIds.isNotEmpty() && !manager.confirmReceived(envelopeIds)) return Result.retry()
            dao.updateSettings(settings.copy(lastSyncAt = System.currentTimeMillis()))
            Result.success()
        } catch (error: Exception) {
            Result.retry()
        }
    }

    companion object {
        private const val IMMEDIATE_WORK = "amani-encrypted-direct-sync"
        private const val PERIODIC_WORK = "amani-encrypted-direct-sync-periodic"

        private fun constraints() = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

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
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }
    }
}
