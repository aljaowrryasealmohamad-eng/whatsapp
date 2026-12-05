package com.alaseelpro.amani.sync.direct

import android.util.Log
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.File
import java.io.FileOutputStream
import com.alaseelpro.amani.BuildConfig
import com.alaseelpro.amani.data.backup.DatabaseBackupManager
import com.alaseelpro.amani.data.local.CustomerEntity
import com.alaseelpro.amani.data.local.CustomerLedgerEntity
import com.alaseelpro.amani.data.local.InvoiceEntity
import com.alaseelpro.amani.data.local.InvoiceItemEntity
import com.alaseelpro.amani.data.local.PosDatabase
import com.alaseelpro.amani.data.local.BranchEntity
import com.alaseelpro.amani.data.local.SupplierEntity
import com.alaseelpro.amani.data.local.PurchaseEntity
import com.alaseelpro.amani.data.local.PurchaseItemEntity
import com.alaseelpro.amani.data.local.SupplierLedgerEntity
import com.alaseelpro.amani.sync.channel.AesGcmCrypto
import com.alaseelpro.amani.sync.channel.EncryptedEnvelope
import com.alaseelpro.amani.sync.channel.SyncMessageType
import com.alaseelpro.amani.sync.channel.SyncPacket
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Collections

class DirectMainPointServer(
    context: android.content.Context,
    private val scope: CoroutineScope,
    private val port: Int = 8765
) {
    private val appContext = context.applicationContext
    private val dao = PosDatabase.getInstance(appContext).posDao()
    private val gson = Gson()
    @Volatile private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null

    fun start() {
        if (acceptJob?.isActive == true) return
        acceptJob = scope.launch(Dispatchers.IO) {
            try {
                val server = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress("0.0.0.0", port))
                }
                serverSocket = server
                while (isActive) {
                    val client = server.accept()
                    scope.launch(Dispatchers.IO) { handleClient(client) }
                }
            } catch (error: Exception) {
                if (isActive) Log.e(TAG, "Direct server stopped unexpectedly", error)
            } finally {
                runCatching { serverSocket?.close() }
                serverSocket = null
            }
        }
    }

    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptJob?.cancel()
        acceptJob = null
    }

    private suspend fun handleClient(socket: Socket) = withContext(Dispatchers.IO) {
        socket.use { client ->
            client.soTimeout = 30_000
            val body = readRequestBody(client)
            val response = try {
                processRequest(JSONObject(body))
            } catch (error: SecurityException) {
                JSONObject().put("ok", false).put("error", error.message ?: "Unauthorized")
            } catch (error: Exception) {
                Log.w(TAG, "Rejected direct sync request", error)
                JSONObject().put("ok", false).put("error", error.message ?: "Invalid request")
            }
            val bytes = response.toString().toByteArray(Charsets.UTF_8)
            val header = buildString {
                append("HTTP/1.1 200 OK")
                append('\r')
                append('\n')
                append("Content-Type: application/json; charset=utf-8")
                append('\r')
                append('\n')
                append("Content-Length: ")
                append(bytes.size)
                append('\r')
                append('\n')
                append("Connection: close")
                append('\r')
                append('\n')
                append('\r')
                append('\n')
            }.toByteArray(Charsets.US_ASCII)
            client.getOutputStream().apply { write(header); write(bytes); flush() }
        }
    }

    private fun readRequestBody(socket: Socket): String {
        val input = BufferedInputStream(socket.getInputStream())
        fun line(): String {
            val out = ByteArrayOutputStream()
            var previous = -1
            while (true) {
                val value = input.read()
                if (value == -1) error("Incomplete HTTP request")
                if (previous == 13 && value == 10) break
                if (previous >= 0) out.write(previous)
                previous = value
                require(out.size() < 16_384) { "HTTP header is too large" }
            }
            return out.toString(Charsets.US_ASCII.name())
        }
        val requestLine = line()
        require(requestLine.startsWith("POST ")) { "Only HTTP POST is supported" }
        var contentLength = -1
        while (true) {
            val header = line()
            if (header.isEmpty()) break
            if (header.startsWith("Content-Length:", ignoreCase = true)) {
                contentLength = header.substringAfter(":").trim().toIntOrNull() ?: -1
            }
        }
        require(contentLength in 1..10_000_000) { "Invalid HTTP content length" }
        val body = ByteArray(contentLength)
        var offset = 0
        while (offset < contentLength) {
            val count = input.read(body, offset, contentLength - offset)
            if (count <= 0) error("Incomplete HTTP body")
            offset += count
        }
        return String(body, Charsets.UTF_8)
    }

    private fun encodeStoreLogo(path: String): String {
        if (path.isBlank()) return ""
        val file = File(path)
        if (!file.isFile || file.length() <= 0L) return ""
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return ""
        var sample = 1
        while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > 512) sample *= 2
        val bitmap = BitmapFactory.decodeFile(file.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: return ""
        return try {
            ByteArrayOutputStream().use { output ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)
                Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            }
        } finally {
            bitmap.recycle()
        }
    }

    private suspend fun processRequest(request: JSONObject): JSONObject {
        val settings = dao.getSettings() ?: throw SecurityException("Local settings are unavailable")
        if (!settings.isMainPoint || settings.pointCode != "P01") throw SecurityException("This device is not the P01 main point")
        val suppliedToken = request.optString("token")
        val tokenMatches = MessageDigest.isEqual(
            suppliedToken.toByteArray(Charsets.UTF_8),
            settings.transportToken.toByteArray(Charsets.UTF_8)
        )
        if (settings.transportToken.isBlank() || !tokenMatches) throw SecurityException("Invalid transport token")
        if (request.optString("channelId") != settings.channelId || settings.channelId.isBlank()) {
            throw SecurityException("Invalid channel")
        }
        return when (request.optString("action")) {
            "PING" -> JSONObject().put("ok", true).put("pointCode", "P01")
            "PUSH_ENVELOPES" -> {
                val array = request.optJSONArray("envelopes") ?: JSONArray()
                for (index in 0 until array.length()) {
                    val envelope = gson.fromJson(array.getJSONObject(index).toString(), EncryptedEnvelope::class.java)
                    acceptEnvelope(envelope, settings.channelId, settings.channelMasterKey)
                }
                JSONObject().put("ok", true)
            }
            "PULL_ENVELOPES" -> {
                val receiver = request.optString("receiverPointCode")
                require(receiver.startsWith("P") && receiver != "P01") { "Invalid receiver point code" }
                val branch = dao.getBranch(receiver)
                require(branch?.isActive == true) { "Branch is not registered or inactive" }
                val packet = SyncPacket(
                    type = SyncMessageType.MASTER_SNAPSHOT,
                    senderPointCode = settings.pointCode,
                    targetPointCode = receiver,
                    payloadJson = gson.toJson(mapOf(
                        "products" to dao.getAllProductsOnce().map { product -> if (branch.allowPurchases) product else product.copy(costPrice = 0.0) },
                        "customers" to dao.getAllCustomersOnce(),
                        "allowPurchases" to branch.allowPurchases,
                        "storeName" to settings.storeName,
                        "storeAddress" to settings.storeAddress,
                        "storePhone" to settings.storePhone,
                        "departmentName" to settings.departmentName,
                        "storeEmail" to settings.storeEmail,
                        "storeWebsite" to settings.storeWebsite,
                        "footerText" to settings.footerText,
                        "showQr" to settings.showQr,
                        "isTaxEnabled" to settings.isTaxEnabled,
                        "taxRate" to settings.taxRate,
                        "storeLogoBase64" to encodeStoreLogo(settings.storeLogoPath),
                        "suppliers" to if (branch.allowPurchases) dao.getAllSuppliersOnce() else emptyList<SupplierEntity>()
                    ))
                )
                val aad = settings.channelId + "|" + packet.senderPointCode + "|" +
                    packet.targetPointCode + "|" + packet.packetId
                val encrypted = AesGcmCrypto.encrypt(gson.toJson(packet), settings.channelMasterKey, aad)
                val envelope = EncryptedEnvelope(
                    envelopeId = packet.packetId,
                    channelId = settings.channelId,
                    senderPointCode = packet.senderPointCode,
                    targetPointCode = packet.targetPointCode,
                    ivBase64 = encrypted.first,
                    cipherTextBase64 = encrypted.second
                )
                dao.updateBranchLastSync(receiver, System.currentTimeMillis())
                JSONObject().put("ok", true).put("envelopes", JSONArray().put(JSONObject(gson.toJson(envelope))))
            }
            "ACK_ENVELOPES" -> JSONObject().put("ok", true)
            else -> JSONObject().put("ok", false).put("error", "Unsupported action")
        }
    }

    private suspend fun acceptEnvelope(envelope: EncryptedEnvelope, channelId: String, masterKey: String) {
        require(envelope.channelId == channelId) { "Envelope channel mismatch" }
        require(envelope.targetPointCode == "P01") { "Envelope target mismatch" }
        require(envelope.senderPointCode.startsWith("P") && envelope.senderPointCode != "P01") {
            "Invalid sender point code"
        }
        val branch = dao.getBranch(envelope.senderPointCode)
        require(branch?.isActive == true) { "Sender branch is not registered or active" }
        val aad = envelope.channelId + "|" + envelope.senderPointCode + "|" +
            envelope.targetPointCode + "|" + envelope.envelopeId
        val plain = AesGcmCrypto.decrypt(envelope.cipherTextBase64, envelope.ivBase64, masterKey, aad)
        val packet = gson.fromJson(plain, SyncPacket::class.java)
        require(packet.packetId == envelope.envelopeId &&
            packet.senderPointCode == envelope.senderPointCode &&
            packet.targetPointCode == envelope.targetPointCode) { "Encrypted packet identity mismatch" }

        if (packet.type in setOf(SyncMessageType.PURCHASE_PUSH, SyncMessageType.SUPPLIER_PAYMENT_PUSH)) {
            require(branch.allowPurchases) { "الفرع غير مخوّل باستخدام المشتريات والموردين" }
        }
        when (packet.type) {
            SyncMessageType.INVOICE_PUSH -> acceptInvoice(packet)
            SyncMessageType.PAYMENT_PUSH -> acceptPayment(packet)
            SyncMessageType.CUSTOMER_PUSH -> acceptCustomer(packet)
            SyncMessageType.PURCHASE_PUSH -> acceptPurchase(packet)
            SyncMessageType.PURCHASE_UPDATE_PUSH -> acceptPurchase(packet, isUpdate = true)
            SyncMessageType.SUPPLIER_PAYMENT_PUSH -> acceptSupplierPayment(packet)
            else -> error("Packet type is not accepted by the main point")
        }
        dao.updateBranchLastSync(envelope.senderPointCode, System.currentTimeMillis())
        if (!BuildConfig.IS_BRANCH_APP) {
            if (DatabaseBackupManager.hasAllFilesAccess()) {
                DatabaseBackupManager.autoSyncToFixedFile(appContext)
                    .onFailure { Log.w(TAG, "Fixed-path database backup after branch sync failed", it) }
            }
            if (DatabaseBackupManager.hasPersistentTree(appContext)) {
                DatabaseBackupManager.syncToPersistentMasterFile(appContext)
                    .onFailure { Log.w(TAG, "Legacy persistent database backup after branch sync failed", it) }
            }
        }
    }

    private suspend fun acceptCustomer(packet: SyncPacket) {
        val data = JSONObject(packet.payloadJson)
        val id = data.getString("customerId")
        val updated = data.optLong("updatedAt", packet.createdAt)
        val customer = CustomerEntity(
            customerId = id,
            name = data.optString("name"),
            phone = data.optString("phone").takeIf { it.isNotBlank() && it != "null" },
            creditLimit = data.optDouble("creditLimit", 0.0),
            balance = data.optDouble("balance", 0.0),
            updatedAt = updated
        )
        dao.applyRemoteCustomer(customer, customer.balance)
    }

    private suspend fun acceptInvoice(packet: SyncPacket) {
        val data = JSONObject(packet.payloadJson)
        val customerId = data.getString("customerId")
        if (dao.findCustomer(customerId) == null) {
            dao.applyRemoteCustomer(CustomerEntity(
                customerId = customerId,
                name = data.optString("customerName", "عميل فرع"),
                phone = data.optString("customerPhone").takeIf { it.isNotBlank() && it != "null" },
                updatedAt = packet.createdAt
            ))
        }
        val invoiceId = data.getString("invoiceUuid")
        if (dao.invoiceExists(invoiceId)) return
        val invoice = InvoiceEntity(
            invoiceUuid = invoiceId,
            invoiceNumber = data.getString("invoiceNumber"),
            pointCode = packet.senderPointCode,
            customerId = customerId,
            customerName = data.optString("customerName"),
            customerPhone = data.optString("customerPhone").takeIf { it.isNotBlank() && it != "null" },
            paymentMethod = data.getString("paymentMethod"),
            subtotal = data.optDouble("subtotal"),
            discount = data.optDouble("discount"),
            taxRate = data.optDouble("taxRate"),
            taxAmount = data.optDouble("taxAmount"),
            total = data.getDouble("total"),
            qrPayload = data.optString("qrPayload").takeIf { it.isNotBlank() && it != "null" },
            createdAt = data.optLong("createdAt", packet.createdAt),
            syncStatus = "SYNCED"
        )
        val itemArray = data.optJSONArray("items") ?: JSONArray()
        val items = (0 until itemArray.length()).map { index ->
            val item = itemArray.getJSONObject(index)
            InvoiceItemEntity(
                invoiceUuid = invoiceId,
                itemName = item.optString("itemName"),
                quantity = item.optDouble("quantity"),
                unitPrice = item.optDouble("unitPrice"),
                lineTotal = item.optDouble("lineTotal"),
                productId = item.optString("productId").takeIf { it.isNotBlank() && it != "null" },
                unitCostAtSale = item.optDouble("unitCostAtSale", 0.0)
            )
        }
        dao.saveRemoteInvoiceAtomically(invoice, items)
    }

    private suspend fun acceptPurchase(packet: SyncPacket, isUpdate: Boolean = false) {
        val data = JSONObject(packet.payloadJson)
        val supplierId = data.getString("supplierId")
        if (dao.getSupplier(supplierId) == null) {
            val supplierJson = data.optJSONObject("supplier")
            val supplier = SupplierEntity(
                supplierId = supplierId,
                name = supplierJson?.optString("name")?.takeIf { !it.isNullOrBlank() } ?: data.optString("supplierName"),
                phone = supplierJson?.optString("phone").orEmpty(),
                notes = supplierJson?.optString("notes").orEmpty(),
                updatedAt = packet.createdAt
            )
            dao.insertSupplierIfMissing(supplier)
        }
        val purchaseId = data.getString("purchaseUuid")
        val existingPurchase = dao.getPurchase(purchaseId)
        if (!isUpdate && existingPurchase != null) return
        if (isUpdate && existingPurchase == null) error("فاتورة المشتريات المطلوب تعديلها غير موجودة على الرئيسي")
        val imageBase64 = data.optString("invoiceImageJpegBase64").takeIf { it.isNotBlank() && it != "null" }
        val invoiceImagePath = imageBase64?.let { encoded ->
            require(encoded.length <= 8_100_000) { "Purchase invoice image is too large" }
            val bytes = Base64.decode(encoded, Base64.DEFAULT)
            require(bytes.size in 1..6_000_000) { "Invalid purchase invoice image" }
            val folder = File(appContext.filesDir, "purchase_invoices")
            check(folder.exists() || folder.mkdirs()) { "Cannot create purchase invoice folder" }
            val fileName = "pur_${java.util.UUID.randomUUID()}.jpg"
            val target = File(folder, fileName)
            FileOutputStream(target).use { output -> output.write(bytes); output.fd.sync() }
            "purchase_invoices/$fileName"
        } ?: if (isUpdate && data.optString("invoiceImagePath").isNotBlank()) existingPurchase!!.invoiceImagePath else ""
        val purchase = PurchaseEntity(
            purchaseUuid = purchaseId,
            purchaseNumber = data.getString("purchaseNumber"),
            pointCode = packet.senderPointCode,
            supplierInvoiceRef = data.optString("supplierInvoiceRef"),
            supplierId = supplierId,
            supplierName = data.optString("supplierName"),
            paymentMethod = data.getString("paymentMethod"),
            subtotal = data.getDouble("subtotal"),
            discount = data.optDouble("discount", 0.0),
            total = data.getDouble("total"),
            createdAt = data.optLong("createdAt", packet.createdAt),
            syncStatus = "SYNCED",
            invoiceDate = data.optLong("invoiceDate", data.optLong("createdAt", packet.createdAt)),
            invoiceImageWebpBase64 = null,
            invoiceImagePath = invoiceImagePath
        )
        val array = data.optJSONArray("items") ?: JSONArray()
        val items = (0 until array.length()).map { index ->
            val item = array.getJSONObject(index)
            PurchaseItemEntity(
                itemUuid = item.optString("itemUuid").ifBlank { java.util.UUID.randomUUID().toString() },
                purchaseUuid = purchaseId,
                productId = item.optString("productId").takeIf { it.isNotBlank() && it != "null" },
                itemName = item.getString("itemName"),
                quantity = item.getInt("quantity"),
                unitCost = item.getDouble("unitCost"),
                lineTotal = item.getDouble("lineTotal"),
                updateSellingPrice = item.optBoolean("updateSellingPrice", false)
            )
        }
        if (isUpdate) {
            dao.updatePurchaseAtomically(purchase, items, enforceBranchPermission = false)
            if (existingPurchase!!.invoiceImagePath.isNotBlank() && existingPurchase.invoiceImagePath != invoiceImagePath) {
                File(appContext.filesDir, existingPurchase.invoiceImagePath).delete()
            }
        } else dao.saveRemotePurchaseAtomically(purchase, items)
    }

    private suspend fun acceptSupplierPayment(packet: SyncPacket) {
        val data = JSONObject(packet.payloadJson)
        val entry = SupplierLedgerEntity(
            ledgerId = data.getString("ledgerId"),
            supplierId = data.getString("supplierId"),
            createdAt = data.optLong("createdAt", packet.createdAt),
            description = data.optString("description", "سند صرف وارد من الفرع"),
            paidToSupplier = data.getDouble("amount"),
            balanceAfter = data.optDouble("balanceAfter", 0.0)
        )
        dao.saveRemoteSupplierPaymentAtomically(entry)
    }

    private suspend fun acceptPayment(packet: SyncPacket) {
        val data = JSONObject(packet.payloadJson)
        val receiptId = data.optString("receiptId", packet.packetId)
        val entry = CustomerLedgerEntity(
            ledgerId = receiptId,
            customerId = data.getString("customerId"),
            createdAt = data.optLong("createdAt", packet.createdAt),
            description = "سند قبض",
            credit = data.getDouble("amount"),
            balanceAfter = data.optDouble("balanceAfter"),
            paymentMethod = data.optString("paymentMethod").takeIf { it.isNotBlank() },
            note = data.optString("note").takeIf { it.isNotBlank() && it != "null" }
        )
        dao.saveRemotePaymentAtomically(entry)
    }

    companion object {
        private const val TAG = "DirectMainPointServer"
    }
}

data class DetectedIp(val ip: String, val label: String)

fun getDeviceIpv4Addresses(): List<DetectedIp> {
    return try {
        val result = mutableListOf<DetectedIp>()
        var hasWifiAddress = false
        var hasTailscaleAddress = false
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()

        for (intf in interfaces) {
            if (!intf.isUp || intf.isLoopback) continue
            val name = intf.name.lowercase()

            for (addr in intf.inetAddresses) {
                if (addr.isLoopbackAddress || addr !is Inet4Address) continue
                val ip = addr.hostAddress ?: continue
                val parts = ip.split(".").mapNotNull { it.toIntOrNull() }
                if (parts.size != 4) continue

                // Keep only one genuine Tailscale address from a tun interface in 100.64.0.0/10.
                if (!hasTailscaleAddress && name.startsWith("tun") &&
                    parts[0] == 100 && parts[1] in 64..127
                ) {
                    result.add(DetectedIp(ip, "Tailscale (ثابت عن بُعد)"))
                    hasTailscaleAddress = true
                }
                // Keep only one genuine local Wi-Fi address from wlan or access-point interfaces.
                else if (!hasWifiAddress && (name.startsWith("wlan") || name.startsWith("ap"))) {
                    result.add(DetectedIp(ip, "Wi-Fi (محلي)"))
                    hasWifiAddress = true
                }
            }
        }
        result.distinctBy { it.ip }
    } catch (_: Exception) {
        emptyList()
    }
}
