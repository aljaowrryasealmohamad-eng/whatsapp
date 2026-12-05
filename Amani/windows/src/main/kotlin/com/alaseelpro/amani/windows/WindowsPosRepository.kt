package com.alaseelpro.amani.windows

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.nio.file.Files
import java.nio.file.Path
import java.sql.Connection
import java.util.Base64
import java.util.UUID

internal class WindowsPosRepository(private val database: WindowsPosDatabase) {
    private val gson = Gson()

    fun settings(): Map<String, Any?> =
        database.queryRows("SELECT * FROM LocalSettingsEntity WHERE id=1").singleOrNull()
            ?: error("إعدادات النظام غير موجودة")

    fun isMainPoint(): Boolean = settings().int("isMainPoint") == 1

    fun pointCode(): String = settings().string("pointCode")

    fun configureMainChannel(endpoint: String): Pair<String, String> {
        val channelId = PairingCode.newChannelId()
        val key = AesGcmCrypto.generateChannelKeyBase64()
        val token = PairingCode.generateTransportToken()
        database.transaction { connection ->
            connection.prepareStatement(
                """UPDATE LocalSettingsEntity SET channelId=?, channelMasterKey=?, transportEndpoint=?,
                   transportToken=?, directServerEnabled=1, isMainPoint=1, pointCode='P01' WHERE id=1"""
            ).use { ps ->
                ps.setString(1, channelId)
                ps.setString(2, key)
                ps.setString(3, endpoint)
                ps.setString(4, token)
                check(ps.executeUpdate() == 1)
            }
        }
        return channelId to token
    }

    fun setMainEndpoint(endpoint: String) {
        require(endpoint.startsWith("http://") || endpoint.startsWith("https://"))
        database.transaction { connection ->
            connection.prepareStatement("UPDATE LocalSettingsEntity SET transportEndpoint=? WHERE id=1").use {
                it.setString(1, endpoint); it.executeUpdate()
            }
        }
    }

    fun applyPairingConfig(config: PairingConfig) {
        require(config.assignedPointCode.startsWith("P") && config.assignedPointCode != "P01")
        require(config.masterKeyBase64.isNotBlank() && config.transportToken.isNotBlank())
        database.transaction { connection ->
            connection.prepareStatement(
                """UPDATE LocalSettingsEntity SET pointCode=?, isMainPoint=0, channelId=?, channelMasterKey=?,
                   transportEndpoint=?, transportToken=?, directServerEnabled=0, canAccessPurchases=0,
                   lastSyncAt=0, lastSyncError='' WHERE id=1"""
            ).use { ps ->
                ps.setString(1, config.assignedPointCode)
                ps.setString(2, config.channelId)
                ps.setString(3, config.masterKeyBase64)
                ps.setString(4, config.transportEndpoint)
                ps.setString(5, config.transportToken)
                check(ps.executeUpdate() == 1)
            }
        }
    }

    fun createPairingCode(pointCode: String, pointName: String, allowPurchases: Boolean): String {
        val s = settings()
        require(s.string("channelId").isNotBlank() && s.string("channelMasterKey").isNotBlank() &&
            s.string("transportToken").isNotBlank()) { "أنشئ القناة الرئيسية أولاً" }
        val endpoint = s.string("transportEndpoint")
        require(endpoint.isNotBlank() && !endpoint.contains("127.0.0.1") && !endpoint.contains("localhost")) {
            "ضع عنوان IP للشبكة المحلية في إعداد الاتصال قبل إنشاء QR"
        }
        registerBranch(pointCode, pointName, allowPurchases)
        return PairingCode.create(
            s.string("channelId"), pointCode, pointName, s.string("channelMasterKey"),
            endpoint, s.string("transportToken")
        )
    }

    fun currentChannelKey(): String = settings().string("channelMasterKey")
    fun currentChannelId(): String = settings().string("channelId")
    fun currentTransportToken(): String = settings().string("transportToken")
    fun transportEndpoint(): String = settings().string("transportEndpoint")

    fun registerBranch(pointCode: String, branchName: String, allowPurchases: Boolean) {
        require(pointCode.matches(Regex("P[0-9]{2,4}")) && pointCode != "P01")
        database.transaction { connection ->
            connection.prepareStatement(
                """INSERT OR REPLACE INTO branches
                   (pointCode, branchName, isActive, lastSyncAt, createdAt, allowPurchases)
                   VALUES (?, ?, 1, COALESCE((SELECT lastSyncAt FROM branches WHERE pointCode=?),0),
                   COALESCE((SELECT createdAt FROM branches WHERE pointCode=?),?), ?)"""
            ).use { ps ->
                val now = System.currentTimeMillis()
                ps.setString(1, pointCode)
                ps.setString(2, branchName)
                ps.setString(3, pointCode)
                ps.setString(4, pointCode)
                ps.setLong(5, now)
                ps.setInt(6, if (allowPurchases) 1 else 0)
                ps.executeUpdate()
            }
        }
    }

    fun nextBranchCode(): String {
        val used = database.queryRows("SELECT pointCode FROM branches").map { it.string("pointCode") }
            .mapNotNull { it.removePrefix("P").toIntOrNull() }
        return "P" + ((used.maxOrNull() ?: 1) + 1).toString().padStart(2, '0')
    }

    fun activeBranch(pointCode: String): Map<String, Any?>? =
        database.queryRows("SELECT * FROM branches WHERE pointCode=? AND isActive=1") {
            it.setString(1, pointCode)
        }.singleOrNull()

    fun branches(): List<Map<String, Any?>> =
        database.queryRows("SELECT * FROM branches WHERE isActive=1 ORDER BY pointCode")

    fun setBranchPurchasesPermission(pointCode: String, allowed: Boolean) {
        database.transaction { connection ->
            connection.prepareStatement(
                "UPDATE branches SET allowPurchases=? WHERE pointCode=? AND isActive=1"
            ).use { ps ->
                ps.setInt(1, if (allowed) 1 else 0)
                ps.setString(2, pointCode)
                check(ps.executeUpdate() == 1) { "الفرع غير موجود أو غير نشط" }
            }
        }
    }

    fun updateBranchLastSync(pointCode: String) {
        database.transaction { connection ->
            connection.prepareStatement("UPDATE branches SET lastSyncAt=? WHERE pointCode=?").use { ps ->
                ps.setLong(1, System.currentTimeMillis())
                ps.setString(2, pointCode)
                ps.executeUpdate()
            }
        }
    }

    fun buildMasterSnapshot(receiverPointCode: String, allowPurchases: Boolean): SyncPacket {
        val products = database.queryRows("SELECT * FROM ProductEntity ORDER BY name COLLATE NOCASE")
            .map { row ->
                row.toMutableMap().apply {
                    if (!allowPurchases) this["costPrice"] = 0.0
                }
            }
        val customers = database.queryRows("SELECT * FROM CustomerEntity ORDER BY name COLLATE NOCASE")
        val suppliers = if (allowPurchases) {
            database.queryRows("SELECT * FROM suppliers ORDER BY name COLLATE NOCASE")
        } else emptyList()
        val s = settings()
        val payload = mapOf(
            "products" to products,
            "customers" to customers,
            "allowPurchases" to allowPurchases,
            "storeName" to s.string("storeName"),
            "storeAddress" to s.string("storeAddress"),
            "storePhone" to s.string("storePhone"),
            "departmentName" to s.string("departmentName"),
            "storeEmail" to s.string("storeEmail"),
            "storeWebsite" to s.string("storeWebsite"),
            "footerText" to s.string("footerText"),
            "showQr" to (s.int("showQr") != 0),
            "isTaxEnabled" to (s.int("isTaxEnabled") != 0),
            "taxRate" to s.double("taxRate"),
            "isPriceTaxInclusive" to WindowsExtendedSettings.read().isPriceTaxInclusive,
            "sellerVatNumber" to WindowsExtendedSettings.read().sellerVatNumber,
            "storeLogoBase64" to encodeLogo(s.string("storeLogoPath")),
            "suppliers" to suppliers
        )
        return SyncPacket(
            type = SyncMessageType.MASTER_SNAPSHOT,
            senderPointCode = "P01",
            targetPointCode = receiverPointCode,
            payloadJson = gson.toJson(payload)
        )
    }

    fun applyMasterSnapshot(packet: SyncPacket) {
        require(packet.type == SyncMessageType.MASTER_SNAPSHOT)
        require(packet.senderPointCode == "P01" && packet.targetPointCode == pointCode()) {
            "هوية لقطة بيانات الرئيسي لا تطابق رمز هذا الفرع"
        }
        val snapshot = JsonParser.parseString(packet.payloadJson).asJsonObject
        val permission = snapshot.get("allowPurchases")?.asBoolean ?: false
        database.transaction { connection ->
            snapshot.array("products").forEach { element ->
                val p = element.asJsonObject
                connection.prepareStatement(
                    """INSERT INTO ProductEntity
                       (productId,name,barcode,price,isActive,updatedAt,stockQty,minStockAlert,costPrice)
                       VALUES (?,?,?,?,?,?,?,?,?)
                       ON CONFLICT(productId) DO UPDATE SET name=excluded.name,barcode=excluded.barcode,
                       price=excluded.price,isActive=excluded.isActive,updatedAt=excluded.updatedAt,
                       stockQty=excluded.stockQty,minStockAlert=excluded.minStockAlert,costPrice=excluded.costPrice"""
                ).use { ps ->
                    ps.setString(1, p.requiredString("productId"))
                    ps.setString(2, p.requiredString("name"))
                    ps.setNullableString(3, p.nullableString("barcode"))
                    ps.setDouble(4, p.requiredDouble("price"))
                    ps.setInt(5, if (p.bool("isActive", true)) 1 else 0)
                    ps.setLong(6, p.long("updatedAt", packet.createdAt))
                    ps.setInt(7, p.int("stockQty", 0))
                    ps.setInt(8, p.int("minStockAlert", 5))
                    ps.setDouble(9, if (permission) p.double("costPrice", 0.0) else 0.0)
                    ps.executeUpdate()
                }
            }
            snapshot.array("customers").forEach { element ->
                val c = element.asJsonObject
                connection.prepareStatement(
                    """INSERT INTO CustomerEntity
                       (customerId,name,phone,creditLimit,balance,updatedAt) VALUES (?,?,?,?,?,?)
                       ON CONFLICT(customerId) DO UPDATE SET name=excluded.name,phone=excluded.phone,
                       creditLimit=excluded.creditLimit,balance=excluded.balance,updatedAt=excluded.updatedAt"""
                ).use { ps ->
                    ps.setString(1, c.requiredString("customerId"))
                    ps.setString(2, c.requiredString("name"))
                    ps.setNullableString(3, c.nullableString("phone"))
                    ps.setDouble(4, c.double("creditLimit", 0.0))
                    ps.setDouble(5, c.double("balance", 0.0))
                    ps.setLong(6, c.long("updatedAt", packet.createdAt))
                    ps.executeUpdate()
                }
            }
            if (permission) {
                val pendingSupplierIds = connection.createStatement().use { st ->
                    st.executeQuery(
                        """SELECT payloadJson FROM SyncOutboxEntity WHERE status='PENDING'
                           AND entityType IN ('PURCHASE_PUSH','PURCHASE_UPDATE_PUSH','SUPPLIER_PAYMENT_PUSH')"""
                    ).use { rs ->
                        buildSet {
                            while (rs.next()) {
                                runCatching {
                                    JsonParser.parseString(rs.getString(1)).asJsonObject.string("supplierId")
                                }.getOrNull()?.takeIf { it.isNotBlank() }?.let(::add)
                            }
                        }
                    }
                }
                snapshot.array("suppliers").forEach { element ->
                    val s = element.asJsonObject
                    val supplierId = s.requiredString("supplierId")
                    val balance = if (supplierId in pendingSupplierIds) {
                        connection.prepareStatement("SELECT balanceOwed FROM suppliers WHERE supplierId=?").use { ps ->
                            ps.setString(1, supplierId)
                            ps.executeQuery().use { rs -> if (rs.next()) rs.getDouble(1) else s.double("balanceOwed", 0.0) }
                        }
                    } else s.double("balanceOwed", 0.0)
                    connection.prepareStatement(
                        """INSERT INTO suppliers
                           (supplierId,name,phone,balanceOwed,notes,updatedAt) VALUES (?,?,?,?,?,?)
                           ON CONFLICT(supplierId) DO UPDATE SET name=excluded.name,phone=excluded.phone,
                           balanceOwed=excluded.balanceOwed,notes=excluded.notes,updatedAt=excluded.updatedAt"""
                    ).use { ps ->
                        ps.setString(1, supplierId)
                        ps.setString(2, s.requiredString("name"))
                        ps.setString(3, s.string("phone"))
                        ps.setDouble(4, balance)
                        ps.setString(5, s.string("notes"))
                        ps.setLong(6, s.long("updatedAt", packet.createdAt))
                        ps.executeUpdate()
                    }
                }
            }
            val logoBytes = snapshot.string("storeLogoBase64").takeIf { it.isNotBlank() }?.let {
                Base64.getDecoder().decode(it).also { bytes -> require(bytes.size <= 2_000_000) }
            }
            val logoPath = if (logoBytes != null) {
                val path = database.file.parent.resolve("store_logo.png")
                val temp = path.resolveSibling("store_logo.png.tmp")
                Files.write(temp, logoBytes)
                Files.move(temp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                path.toString()
            } else {
                Files.deleteIfExists(database.file.parent.resolve("store_logo.png"))
                ""
            }
            connection.prepareStatement(
                """UPDATE LocalSettingsEntity SET canAccessPurchases=?, storeName=?, storeAddress=?,
                   storePhone=?, departmentName=?, storeEmail=?, storeWebsite=?, footerText=?, showQr=?,
                   isTaxEnabled=?, taxRate=?, storeLogoPath=?, lastSyncAt=? WHERE id=1"""
            ).use { ps ->
                ps.setInt(1, if (permission) 1 else 0)
                ps.setString(2, snapshot.string("storeName"))
                ps.setString(3, snapshot.string("storeAddress"))
                ps.setString(4, snapshot.string("storePhone"))
                ps.setString(5, snapshot.string("departmentName"))
                ps.setString(6, snapshot.string("storeEmail"))
                ps.setString(7, snapshot.string("storeWebsite"))
                ps.setString(8, snapshot.string("footerText"))
                ps.setInt(9, if (snapshot.bool("showQr", true)) 1 else 0)
                ps.setInt(10, if (snapshot.bool("isTaxEnabled", false)) 1 else 0)
                ps.setDouble(11, snapshot.double("taxRate", 15.0))
                ps.setString(12, logoPath)
                ps.setLong(13, System.currentTimeMillis())
                ps.executeUpdate()
            }
        }
        WindowsExtendedSettings.write(
            WindowsTaxExtras(
                isPriceTaxInclusive = snapshot.bool("isPriceTaxInclusive", false),
                sellerVatNumber = snapshot.string("sellerVatNumber")
            )
        )
    }

    fun pendingOutbox(): List<Map<String, Any?>> =
        database.queryRows("SELECT * FROM SyncOutboxEntity WHERE status='PENDING' ORDER BY createdAt ASC")

    fun markOutboxSynced(entries: List<Map<String, Any?>>) {
        if (entries.isEmpty()) return
        database.transaction { connection ->
            entries.forEach { entry ->
                connection.prepareStatement("UPDATE SyncOutboxEntity SET status='SYNCED' WHERE outboxId=?").use {
                    it.setString(1, entry.string("outboxId")); it.executeUpdate()
                }
                if (entry.string("entityType") == "INVOICE") {
                    connection.prepareStatement("UPDATE InvoiceEntity SET syncStatus='SYNCED' WHERE invoiceUuid=?").use {
                        it.setString(1, entry.string("entityUuid")); it.executeUpdate()
                    }
                }
                if (entry.string("entityType") == "PURCHASE_PUSH" || entry.string("entityType") == "PURCHASE_UPDATE_PUSH") {
                    connection.prepareStatement("UPDATE purchases SET syncStatus='SYNCED' WHERE purchaseUuid=?").use {
                        it.setString(1, entry.string("entityUuid")); it.executeUpdate()
                    }
                }
            }
        }
    }

    fun acceptPacket(packet: SyncPacket, branch: Map<String, Any?>) {
        val allowed = branch.int("allowPurchases") == 1
        if (packet.type in setOf(SyncMessageType.PURCHASE_PUSH, SyncMessageType.PURCHASE_UPDATE_PUSH,
                SyncMessageType.SUPPLIER_PAYMENT_PUSH)) {
            require(allowed) { "الفرع غير مخوّل باستخدام المشتريات والموردين" }
        }
        val data = JsonParser.parseString(packet.payloadJson).asJsonObject
        database.transaction { connection ->
            when (packet.type) {
                SyncMessageType.CUSTOMER_PUSH -> acceptCustomer(connection, data, packet.createdAt)
                SyncMessageType.INVOICE_PUSH -> acceptInvoice(connection, data, packet)
                SyncMessageType.PAYMENT_PUSH -> acceptPayment(connection, data, packet)
                SyncMessageType.PURCHASE_PUSH -> acceptPurchase(connection, data, packet, false)
                SyncMessageType.PURCHASE_UPDATE_PUSH -> acceptPurchase(connection, data, packet, true)
                SyncMessageType.SUPPLIER_PAYMENT_PUSH -> acceptSupplierPayment(connection, data, packet)
                else -> error("Packet type is not accepted by the main point")
            }
        }
    }

    private fun acceptCustomer(c: Connection, data: JsonObject, createdAt: Long) {
        val id = data.requiredString("customerId")
        val existing = c.prepareStatement("SELECT customerId FROM CustomerEntity WHERE customerId=?").use {
            it.setString(1, id); it.executeQuery().use { rs -> rs.next() }
        }
        if (!existing) {
            val balance = data.double("balance", 0.0).coerceAtLeast(0.0)
            c.prepareStatement(
                """INSERT INTO CustomerEntity(customerId,name,phone,creditLimit,balance,updatedAt)
                   VALUES(?,?,?,?,?,?)"""
            ).use { ps ->
                ps.setString(1, id); ps.setString(2, data.string("name"))
                ps.setNullableString(3, data.nullableString("phone"))
                ps.setDouble(4, data.double("creditLimit", 0.0)); ps.setDouble(5, balance)
                ps.setLong(6, data.long("updatedAt", createdAt)); ps.executeUpdate()
            }
            if (balance > 0.0) insertCustomerLedger(c, "sync-opening-$id", id, createdAt, "رصيد افتتاحي", balance, 0.0, balance, null, null)
        } else {
            c.prepareStatement("UPDATE CustomerEntity SET name=?,phone=?,creditLimit=?,updatedAt=? WHERE customerId=?").use { ps ->
                ps.setString(1, data.string("name")); ps.setNullableString(2, data.nullableString("phone"))
                ps.setDouble(3, data.double("creditLimit", 0.0)); ps.setLong(4, data.long("updatedAt", createdAt))
                ps.setString(5, id); ps.executeUpdate()
            }
        }
    }

    private fun acceptInvoice(c: Connection, data: JsonObject, packet: SyncPacket) {
        val id = data.requiredString("invoiceUuid")
        if (exists(c, "SELECT 1 FROM InvoiceEntity WHERE invoiceUuid=?", id)) return
        val customerId = data.requiredString("customerId")
        if (!exists(c, "SELECT 1 FROM CustomerEntity WHERE customerId=?", customerId)) {
            c.prepareStatement(
                """INSERT INTO CustomerEntity(customerId,name,phone,creditLimit,balance,updatedAt)
                   VALUES(?,?,?,0,0,?)"""
            ).use { ps ->
                ps.setString(1, customerId); ps.setString(2, data.string("customerName", "عميل فرع"))
                ps.setNullableString(3, data.nullableString("customerPhone")); ps.setLong(4, packet.createdAt); ps.executeUpdate()
            }
        }
        val now = data.long("createdAt", packet.createdAt)
        c.prepareStatement(
            """INSERT INTO InvoiceEntity(invoiceUuid,invoiceNumber,pointCode,customerId,customerName,customerPhone,
               paymentMethod,subtotal,discount,taxRate,taxAmount,total,qrPayload,createdAt,syncStatus)
               VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"""
        ).use { ps ->
            ps.setString(1, id); ps.setString(2, data.requiredString("invoiceNumber")); ps.setString(3, packet.senderPointCode)
            ps.setString(4, customerId); ps.setString(5, data.string("customerName"))
            ps.setNullableString(6, data.nullableString("customerPhone")); ps.setString(7, data.string("paymentMethod"))
            ps.setDouble(8, data.double("subtotal", 0.0)); ps.setDouble(9, data.double("discount", 0.0))
            ps.setDouble(10, data.double("taxRate", 0.0)); ps.setDouble(11, data.double("taxAmount", 0.0))
            ps.setDouble(12, data.double("total", 0.0)); ps.setNullableString(13, data.nullableString("qrPayload"))
            ps.setLong(14, now); ps.setString(15, "SYNCED"); ps.executeUpdate()
        }
        data.array("items").forEach { itemElement ->
            val item = itemElement.asJsonObject
            c.prepareStatement(
                """INSERT INTO InvoiceItemEntity(itemUuid,invoiceUuid,itemName,quantity,unitPrice,lineTotal,productId,unitCostAtSale)
                   VALUES(?,?,?,?,?,?,?,?)"""
            ).use { ps ->
                ps.setString(1, UUID.randomUUID().toString()); ps.setString(2, id); ps.setString(3, item.string("itemName"))
                ps.setDouble(4, item.double("quantity", 0.0)); ps.setDouble(5, item.double("unitPrice", 0.0))
                ps.setDouble(6, item.double("lineTotal", 0.0)); ps.setNullableString(7, item.nullableString("productId"))
                ps.setDouble(8, item.double("unitCostAtSale", 0.0)); ps.executeUpdate()
            }
            val productId = item.nullableString("productId")
            val quantity = item.double("quantity", 0.0)
            if (productId != null && quantity > 0 && quantity % 1.0 == 0.0) {
                c.prepareStatement("UPDATE ProductEntity SET stockQty=stockQty-?,updatedAt=? WHERE productId=?").use { ps ->
                    ps.setInt(1, quantity.toInt()); ps.setLong(2, now); ps.setString(3, productId); ps.executeUpdate()
                }
            }
        }
        if (data.string("paymentMethod") == "CREDIT") {
            val total = data.double("total", 0.0)
            c.prepareStatement("UPDATE CustomerEntity SET balance=balance+?,updatedAt=? WHERE customerId=?").use { ps ->
                ps.setDouble(1, total); ps.setLong(2, now); ps.setString(3, customerId); ps.executeUpdate()
            }
            val balance = c.prepareStatement("SELECT balance FROM CustomerEntity WHERE customerId=?").use { ps ->
                ps.setString(1, customerId); ps.executeQuery().use { rs -> rs.next(); rs.getDouble(1) }
            }
            insertCustomerLedger(c, "sync-invoice-$id", customerId, now,
                "فاتورة آجلة رقم ${data.string("invoiceNumber")}", total, 0.0, balance, null,
                "فاتورة واردة من ${packet.senderPointCode}")
        }
    }

    private fun acceptPayment(c: Connection, data: JsonObject, packet: SyncPacket) {
        val ledgerId = data.string("receiptId", packet.packetId)
        if (exists(c, "SELECT 1 FROM CustomerLedgerEntity WHERE ledgerId=?", ledgerId)) return
        val customerId = data.requiredString("customerId")
        val amount = data.double("amount", 0.0)
        require(amount > 0.0)
        val current = c.prepareStatement("SELECT balance FROM CustomerEntity WHERE customerId=?").use { ps ->
            ps.setString(1, customerId); ps.executeQuery().use { rs -> require(rs.next()) { "العميل غير موجود لسند القبض" }; rs.getDouble(1) }
        }
        require(current + 0.000001 >= amount) { "سند القبض وصل قبل فاتورة الآجل المرتبطة؛ ستتم إعادة المحاولة" }
        val balance = (current - amount).coerceAtLeast(0.0)
        c.prepareStatement("UPDATE CustomerEntity SET balance=?,updatedAt=? WHERE customerId=?").use { ps ->
            ps.setDouble(1, balance); ps.setLong(2, data.long("createdAt", packet.createdAt)); ps.setString(3, customerId); ps.executeUpdate()
        }
        insertCustomerLedger(c, ledgerId, customerId, data.long("createdAt", packet.createdAt), "سند قبض",
            0.0, amount, balance, data.nullableString("paymentMethod"), data.nullableString("note"))
    }

    private fun acceptPurchase(c: Connection, data: JsonObject, packet: SyncPacket, update: Boolean) {
        val purchaseId = data.requiredString("purchaseUuid")
        val old = c.prepareStatement(
            """SELECT purchaseNumber,pointCode,supplierId,paymentMethod,createdAt,invoiceImagePath
               FROM purchases WHERE purchaseUuid=?"""
        ).use { ps ->
            ps.setString(1, purchaseId)
            ps.executeQuery().use { rs ->
                if (!rs.next()) null else mapOf(
                    "purchaseNumber" to rs.getString("purchaseNumber"),
                    "pointCode" to rs.getString("pointCode"),
                    "supplierId" to rs.getString("supplierId"),
                    "paymentMethod" to rs.getString("paymentMethod"),
                    "createdAt" to rs.getLong("createdAt"),
                    "invoiceImagePath" to rs.getString("invoiceImagePath")
                )
            }
        }
        if (!update && old != null) return
        require(!update || old != null) { "فاتورة المشتريات المطلوب تعديلها غير موجودة على الرئيسي" }
        val supplierId = data.requiredString("supplierId")
        if (old != null) {
            require(old["pointCode"] == packet.senderPointCode && old["supplierId"] == supplierId) {
                "لا يمكن تغيير نقطة البيع أو المورد عند تعديل الفاتورة"
            }
        }
        val supplier = c.prepareStatement("SELECT balanceOwed FROM suppliers WHERE supplierId=?").use { ps ->
            ps.setString(1, supplierId)
            ps.executeQuery().use { rs -> if (rs.next()) rs.getDouble(1) else null }
        }
        if (update) require(supplier != null) { "المورد غير موجود لتعديل فاتورة المشتريات" }
        if (supplier == null) {
            val supplierJson = data.getAsJsonObject("supplier")
            c.prepareStatement(
                "INSERT INTO suppliers(supplierId,name,phone,balanceOwed,notes,updatedAt) VALUES(?,?,?,0,?,?)"
            ).use { ps ->
                ps.setString(1, supplierId)
                ps.setString(2, supplierJson?.string("name") ?: data.string("supplierName"))
                ps.setString(3, supplierJson?.string("phone") ?: "")
                ps.setString(4, supplierJson?.string("notes") ?: "")
                ps.setLong(5, packet.createdAt)
                ps.executeUpdate()
            }
        }

        val now = data.long("createdAt", packet.createdAt)
        val purchaseNumber = data.requiredString("purchaseNumber")
        val paymentMethod = data.string("paymentMethod")
        require(paymentMethod in setOf("CASH", "CARD", "CREDIT")) { "طريقة دفع المشتريات غير مدعومة" }
        val subtotal = data.double("subtotal", 0.0)
        val discount = data.double("discount", 0.0)
        val total = data.double("total", 0.0)
        require(subtotal.isFinite() && discount.isFinite() && total.isFinite() &&
            subtotal >= 0.0 && discount >= 0.0 && discount <= subtotal &&
            kotlin.math.abs(total - (subtotal - discount)) < 0.000001) { "إجمالي فاتورة المشتريات غير صحيح" }

        val incomingItems = data.array("items").map { it.asJsonObject }
        require(incomingItems.isNotEmpty()) { "فاتورة المشتريات لا تحتوي أصنافاً" }
        incomingItems.forEach { item ->
            val quantity = item.int("quantity", 0)
            val cost = item.double("unitCost", 0.0)
            val line = item.double("lineTotal", quantity * cost)
            require(quantity > 0 && cost.isFinite() && cost >= 0.0 &&
                kotlin.math.abs(line - quantity * cost) < 0.000001) { "تفاصيل فاتورة المشتريات غير صحيحة" }
        }

        if (update && old != null) {
            val oldItems = c.prepareStatement(
                "SELECT productId,quantity,itemName FROM purchase_items WHERE purchaseUuid=?"
            ).use { ps ->
                ps.setString(1, purchaseId)
                ps.executeQuery().use { rs ->
                    buildList {
                        while (rs.next()) add(
                            Triple(rs.getString("productId"), rs.getInt("quantity"), rs.getString("itemName"))
                        )
                    }
                }
            }
            oldItems.filter { it.first != null }.groupBy { it.first!! }.forEach { (productId, rows) ->
                val quantity = rows.sumOf { it.second }
                val changed = c.prepareStatement(
                    "UPDATE ProductEntity SET stockQty=stockQty-?,updatedAt=? WHERE productId=? AND stockQty>=?"
                ).use { ps ->
                    ps.setInt(1, quantity); ps.setLong(2, now); ps.setString(3, productId); ps.setInt(4, quantity)
                    ps.executeUpdate()
                }
                check(changed == 1) { "تعذر عكس كمية الصنف القديم: ${rows.first().third}" }
            }
        }

        val imageBase64 = data.string("invoiceImageJpegBase64").takeIf { it.isNotBlank() && it != "null" }
        var newImagePath = old?.get("invoiceImagePath")?.toString().orEmpty()
        if (imageBase64 != null) {
            require(imageBase64.length <= 8_100_000) { "Purchase invoice image is too large" }
            val bytes = java.util.Base64.getMimeDecoder().decode(imageBase64)
            require(bytes.size in 1..6_000_000) { "Invalid purchase invoice image" }
            val folder = database.file.parent.resolve("purchase_invoices")
            java.nio.file.Files.createDirectories(folder)
            val fileName = "pur_${UUID.randomUUID()}.jpg"
            java.nio.file.Files.write(folder.resolve(fileName), bytes)
            newImagePath = "purchase_invoices/$fileName"
        } else if (!update) {
            newImagePath = ""
        }

        if (update) {
            c.prepareStatement("DELETE FROM purchase_items WHERE purchaseUuid=?").use {
                it.setString(1, purchaseId); it.executeUpdate()
            }
        }
        c.prepareStatement(
            """INSERT OR REPLACE INTO purchases(purchaseUuid,purchaseNumber,pointCode,supplierInvoiceRef,supplierId,
               supplierName,paymentMethod,subtotal,discount,total,createdAt,syncStatus,invoiceDate,invoiceImageWebpBase64,invoiceImagePath)
               VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)"""
        ).use { ps ->
            ps.setString(1, purchaseId); ps.setString(2, purchaseNumber); ps.setString(3, packet.senderPointCode)
            ps.setString(4, data.string("supplierInvoiceRef")); ps.setString(5, supplierId)
            ps.setString(6, data.string("supplierName")); ps.setString(7, paymentMethod)
            ps.setDouble(8, subtotal); ps.setDouble(9, discount); ps.setDouble(10, total)
            ps.setLong(11, now); ps.setString(12, "SYNCED"); ps.setLong(13, data.long("invoiceDate", now))
            ps.setNull(14, java.sql.Types.VARCHAR); ps.setString(15, newImagePath); ps.executeUpdate()
        }

        incomingItems.forEach { item ->
            val itemId = item.string("itemUuid").ifBlank { UUID.randomUUID().toString() }
            val quantity = item.int("quantity", 0)
            val unitCost = item.double("unitCost", 0.0)
            val lineTotal = item.double("lineTotal", quantity * unitCost)
            val productId = item.nullableString("productId")
            val updateSellingPrice = item.bool("updateSellingPrice", false)
            // Android DirectMainPointServer builds PurchaseItemEntity without reading sellingPrice; keep the same wire behavior.
            val sellingPrice = 0.0
            c.prepareStatement(
                """INSERT INTO purchase_items(itemUuid,purchaseUuid,productId,itemName,quantity,unitCost,lineTotal,updateSellingPrice,sellingPrice)
                   VALUES(?,?,?,?,?,?,?,?,?)"""
            ).use { ps ->
                ps.setString(1, itemId); ps.setString(2, purchaseId); ps.setNullableString(3, productId)
                ps.setString(4, item.string("itemName")); ps.setInt(5, quantity); ps.setDouble(6, unitCost)
                ps.setDouble(7, lineTotal); ps.setInt(8, if (updateSellingPrice) 1 else 0)
                ps.setDouble(9, sellingPrice); ps.executeUpdate()
            }
            if (productId != null) {
                val changed = c.prepareStatement(
                    """UPDATE ProductEntity SET stockQty=stockQty+?,costPrice=?,
                       price=CASE WHEN ?=1 AND ?>0 THEN ? ELSE price END,updatedAt=?
                       WHERE productId=? AND isActive=1"""
                ).use { ps ->
                    ps.setInt(1, quantity); ps.setDouble(2, unitCost); ps.setInt(3, if (updateSellingPrice) 1 else 0)
                    ps.setDouble(4, sellingPrice); ps.setDouble(5, sellingPrice); ps.setLong(6, now)
                    ps.setString(7, productId); ps.executeUpdate()
                }
                if (update) check(changed == 1) { "الصنف المرتبط بالمخزون غير موجود أو غير نشط" }
            }
        }

        val ledgerId = "purchase-$purchaseId"
        if (update && old != null) {
            if (old["paymentMethod"] == "CREDIT" || paymentMethod == "CREDIT") {
                val oldBalance = supplier ?: 0.0
                val ledgerRows = c.prepareStatement(
                    """SELECT ledgerId,createdAt,description,creditForSupplier,paidToSupplier
                       FROM supplier_ledger WHERE supplierId=? ORDER BY createdAt ASC,ledgerId ASC"""
                ).use { ps ->
                    ps.setString(1, supplierId)
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) add(
                                listOf(
                                    rs.getString("ledgerId"), rs.getLong("createdAt"), rs.getString("description"),
                                    rs.getDouble("creditForSupplier"), rs.getDouble("paidToSupplier")
                                )
                            )
                        }
                    }
                }
                val netLedger = ledgerRows.sumOf { (it[3] as Double) - (it[4] as Double) }
                val openingBalance = oldBalance - netLedger
                val existingEntry = ledgerRows.firstOrNull { it[0] == ledgerId }
                if (paymentMethod == "CREDIT") {
                    val description = "فاتورة مشتريات آجلة ${old["purchaseNumber"]}"
                    if (existingEntry == null) {
                        c.prepareStatement(
                            """INSERT INTO supplier_ledger(ledgerId,supplierId,createdAt,description,creditForSupplier,paidToSupplier,balanceAfter)
                               VALUES(?,?,?,?,?,0,0)"""
                        ).use { ps ->
                            ps.setString(1, ledgerId); ps.setString(2, supplierId)
                            ps.setLong(3, old["createdAt"] as Long); ps.setString(4, description); ps.setDouble(5, total)
                            ps.executeUpdate()
                        }
                    } else {
                        c.prepareStatement(
                            "UPDATE supplier_ledger SET description=?,creditForSupplier=?,paidToSupplier=0 WHERE ledgerId=?"
                        ).use { ps ->
                            ps.setString(1, description); ps.setDouble(2, total); ps.setString(3, ledgerId); ps.executeUpdate()
                        }
                    }
                } else if (existingEntry != null) {
                    c.prepareStatement("DELETE FROM supplier_ledger WHERE ledgerId=?").use {
                        it.setString(1, ledgerId); it.executeUpdate()
                    }
                }
                var running = openingBalance
                val refreshed = c.prepareStatement(
                    "SELECT ledgerId,creditForSupplier,paidToSupplier FROM supplier_ledger WHERE supplierId=? ORDER BY createdAt ASC,ledgerId ASC"
                ).use { ps ->
                    ps.setString(1, supplierId)
                    ps.executeQuery().use { rs ->
                        buildList {
                            while (rs.next()) add(Triple(rs.getString(1), rs.getDouble(2), rs.getDouble(3)))
                        }
                    }
                }
                refreshed.forEach { row ->
                    running += row.second - row.third
                    c.prepareStatement("UPDATE supplier_ledger SET balanceAfter=? WHERE ledgerId=?").use {
                        it.setDouble(1, running); it.setString(2, row.first); it.executeUpdate()
                    }
                }
                c.prepareStatement("UPDATE suppliers SET balanceOwed=?,updatedAt=? WHERE supplierId=?").use { ps ->
                    ps.setDouble(1, running); ps.setLong(2, System.currentTimeMillis()); ps.setString(3, supplierId)
                    ps.executeUpdate()
                }
            }
        }else if (paymentMethod == "CREDIT") {
            val currentBalance = supplier ?: 0.0
            val balance = currentBalance + total
            c.prepareStatement("UPDATE suppliers SET balanceOwed=?,updatedAt=? WHERE supplierId=?").use { ps ->
                ps.setDouble(1, balance); ps.setLong(2, now); ps.setString(3, supplierId); ps.executeUpdate()
            }
            c.prepareStatement(
                """INSERT OR IGNORE INTO supplier_ledger(ledgerId,supplierId,createdAt,description,creditForSupplier,paidToSupplier,balanceAfter)
                   VALUES(?,?,?,?,?,0,?)"""
            ).use { ps ->
                ps.setString(1, ledgerId); ps.setString(2, supplierId); ps.setLong(3, now)
                ps.setString(4, "فاتورة مشتريات آجلة $purchaseNumber"); ps.setDouble(5, total); ps.setDouble(6, balance)
                ps.executeUpdate()
            }
        }

    }

    private fun acceptSupplierPayment(c: Connection, data: JsonObject, packet: SyncPacket) {
        val id = data.requiredString("ledgerId")
        if (exists(c, "SELECT 1 FROM supplier_ledger WHERE ledgerId=?", id)) return
        val supplierId = data.requiredString("supplierId")
        val amount = data.double("amount", 0.0)
        val current = c.prepareStatement("SELECT balanceOwed FROM suppliers WHERE supplierId=?").use { ps ->
            ps.setString(1, supplierId); ps.executeQuery().use { rs -> require(rs.next()) { "المورد غير موجود" }; rs.getDouble(1) }
        }
        require(amount > 0.0 && amount <= current + 0.000001)
        val balance = (current - amount).coerceAtLeast(0.0)
        c.prepareStatement("UPDATE suppliers SET balanceOwed=?,updatedAt=? WHERE supplierId=?").use { ps ->
            ps.setDouble(1, balance); ps.setLong(2, data.long("createdAt", packet.createdAt)); ps.setString(3, supplierId); ps.executeUpdate()
        }
        c.prepareStatement(
            """INSERT INTO supplier_ledger(ledgerId,supplierId,createdAt,description,creditForSupplier,paidToSupplier,balanceAfter)
               VALUES(?,?,?,?,0,?,?)"""
        ).use { ps ->
            ps.setString(1, id); ps.setString(2, supplierId); ps.setLong(3, data.long("createdAt", packet.createdAt))
            ps.setString(4, data.string("description", "سند صرف وارد من الفرع")); ps.setDouble(5, amount)
            ps.setDouble(6, balance); ps.executeUpdate()
        }
    }

    private fun insertCustomerLedger(
        c: Connection, id: String, customerId: String, createdAt: Long, description: String,
        debit: Double, credit: Double, balance: Double, method: String?, note: String?
    ) {
        c.prepareStatement(
            """INSERT OR IGNORE INTO CustomerLedgerEntity
               (ledgerId,customerId,createdAt,description,debit,credit,balanceAfter,paymentMethod,note)
               VALUES(?,?,?,?,?,?,?,?,?)"""
        ).use { ps ->
            ps.setString(1, id); ps.setString(2, customerId); ps.setLong(3, createdAt); ps.setString(4, description)
            ps.setDouble(5, debit); ps.setDouble(6, credit); ps.setDouble(7, balance)
            ps.setNullableString(8, method); ps.setNullableString(9, note); ps.executeUpdate()
        }
    }

    private fun exists(c: Connection, sql: String, id: String): Boolean =
        c.prepareStatement(sql).use { ps -> ps.setString(1, id); ps.executeQuery().use { it.next() } }

    private fun encodeLogo(path: String): String {
        if (path.isBlank()) return ""
        val file = Path.of(path)
        if (!Files.isRegularFile(file)) return ""
        return runCatching {
            val source = javax.imageio.ImageIO.read(file.toFile()) ?: return ""
            val scale = minOf(1.0, 512.0 / maxOf(source.width, source.height))
            val width = maxOf(1, (source.width * scale).toInt())
            val height = maxOf(1, (source.height * scale).toInt())
            val image = java.awt.image.BufferedImage(width, height, java.awt.image.BufferedImage.TYPE_INT_ARGB)
            val graphics = image.createGraphics()
            try {
                graphics.setRenderingHint(
                    java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR
                )
                graphics.drawImage(source, 0, 0, width, height, null)
            } finally {
                graphics.dispose()
            }
            java.io.ByteArrayOutputStream().use { output ->
                javax.imageio.ImageIO.write(image, "png", output)
                Base64.getEncoder().encodeToString(output.toByteArray())
            }
        }.getOrDefault("")
    }
}

internal fun Map<String, Any?>.string(key: String, fallback: String = ""): String =
    this[key]?.toString() ?: fallback
internal fun Map<String, Any?>.int(key: String): Int = (this[key] as? Number)?.toInt() ?: this[key]?.toString()?.toIntOrNull() ?: 0
internal fun Map<String, Any?>.double(key: String): Double = (this[key] as? Number)?.toDouble() ?: this[key]?.toString()?.toDoubleOrNull() ?: 0.0
private fun JsonObject.string(key: String, fallback: String = ""): String =
    get(key)?.takeUnless { it.isJsonNull }?.asString ?: fallback
private fun JsonObject.requiredString(key: String): String =
    string(key).also { require(it.isNotBlank()) { "Missing required field: $key" } }
private fun JsonObject.nullableString(key: String): String? =
    get(key)?.takeUnless { it.isJsonNull }?.asString?.takeIf { it.isNotBlank() }
private fun JsonObject.double(key: String, fallback: Double): Double =
    get(key)?.takeUnless { it.isJsonNull }?.asDouble ?: fallback
private fun JsonObject.requiredDouble(key: String): Double =
    get(key)?.asDouble ?: error("Missing required field: $key")
private fun JsonObject.int(key: String, fallback: Int): Int =
    get(key)?.takeUnless { it.isJsonNull }?.asInt ?: fallback
private fun JsonObject.long(key: String, fallback: Long): Long =
    get(key)?.takeUnless { it.isJsonNull }?.asLong ?: fallback
private fun JsonObject.bool(key: String, fallback: Boolean): Boolean {
    val value = get(key)?.takeUnless { it.isJsonNull } ?: return fallback
    if (!value.isJsonPrimitive) return fallback
    return when (value.asJsonPrimitive.asString.trim().lowercase()) {
        "true", "1" -> true
        "false", "0" -> false
        else -> value.asJsonPrimitive.asString.trim().toDoubleOrNull()?.let { it != 0.0 } ?: fallback
    }
}
private fun JsonObject.array(key: String): JsonArray =
    get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
private fun java.sql.PreparedStatement.setNullableString(index: Int, value: String?) {
    if (value == null) setNull(index, java.sql.Types.VARCHAR) else setString(index, value)
}
