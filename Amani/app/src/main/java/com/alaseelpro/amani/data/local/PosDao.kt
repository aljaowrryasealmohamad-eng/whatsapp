package com.alaseelpro.amani.data.local

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Relation
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow
import com.alaseelpro.amani.util.InvoiceWithItems


data class InvoiceLineInput(val name: String, val quantity: Double, val unitPrice: Double, val productId: String? = null)

data class CustomerSummary(val totalReceivables: Double, val customerCount: Int, val creditLimitReachedCount: Int)

data class PurchaseWithItems(@Embedded val purchase: PurchaseEntity, @Relation(parentColumn = "purchaseUuid", entityColumn = "purchaseUuid") val items: List<PurchaseItemEntity>)

@Dao
abstract class PosDao {

    @Query("SELECT * FROM InvoiceEntity WHERE createdAt >= :startInclusive AND createdAt < :endExclusive ORDER BY createdAt DESC")
    abstract suspend fun getInvoicesBetween(startInclusive: Long, endExclusive: Long): List<InvoiceEntity>

    @Query("SELECT * FROM InvoiceItemEntity")
    abstract suspend fun getAllInvoiceItemsOnce(): List<InvoiceItemEntity>

    @Query("SELECT * FROM purchases ORDER BY createdAt DESC")
    abstract suspend fun getAllPurchasesOnce(): List<PurchaseEntity>

    @Query("SELECT * FROM supplier_ledger ORDER BY createdAt DESC")
    abstract suspend fun getAllSupplierLedgerOnce(): List<SupplierLedgerEntity>

    @Query("SELECT * FROM branches ORDER BY pointCode")
    abstract suspend fun getAllBranchesOnce(): List<BranchEntity>
    @Insert(onConflict = OnConflictStrategy.ABORT) abstract suspend fun insertInvoice(invoice: InvoiceEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) abstract suspend fun insertSupplier(supplier: SupplierEntity)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insertSupplierIfMissing(supplier: SupplierEntity): Long
    @Query("UPDATE suppliers SET name = :name, phone = :phone, balanceOwed = :balanceOwed, notes = :notes, updatedAt = :updatedAt WHERE supplierId = :supplierId")
    abstract suspend fun updateSupplierFields(supplierId: String, name: String, phone: String, balanceOwed: Double, notes: String, updatedAt: Long): Int
    @Insert(onConflict = OnConflictStrategy.ABORT) abstract suspend fun insertPurchase(purchase: PurchaseEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) abstract suspend fun insertPurchaseItems(items: List<PurchaseItemEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insertRemotePurchase(purchase: PurchaseEntity): Long
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insertRemotePurchaseItems(items: List<PurchaseItemEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insertSupplierLedger(entry: SupplierLedgerEntity): Long

    @Query("SELECT * FROM suppliers ORDER BY name COLLATE NOCASE")
    abstract fun observeSuppliers(): Flow<List<SupplierEntity>>
    @Query("SELECT * FROM suppliers ORDER BY name COLLATE NOCASE")
    abstract suspend fun getAllSuppliersOnce(): List<SupplierEntity>
    @Transaction
    open suspend fun applyRemoteSuppliers(suppliers: List<SupplierEntity>) {
        val pendingSupplierIds = getPendingOutbox()
            .filter { it.entityType == "PURCHASE_PUSH" || it.entityType == "SUPPLIER_PAYMENT_PUSH" }
            .mapNotNull { entry -> runCatching { org.json.JSONObject(entry.payloadJson).optString("supplierId").takeIf { it.isNotBlank() } }.getOrNull() }
            .toSet()
        suppliers.forEach { supplier ->
            val existing = getSupplier(supplier.supplierId)
            if (existing == null) insertSupplierIfMissing(supplier)
            else {
                val balance = if (supplier.supplierId in pendingSupplierIds) existing.balanceOwed else supplier.balanceOwed
                updateSupplierFields(supplier.supplierId, supplier.name, supplier.phone, balance, supplier.notes, supplier.updatedAt)
            }
        }
    }

    @Query("SELECT * FROM suppliers WHERE supplierId = :supplierId LIMIT 1")
    abstract suspend fun getSupplier(supplierId: String): SupplierEntity?
    @Transaction
    @Query("SELECT * FROM purchases ORDER BY createdAt DESC, purchaseNumber DESC")
    abstract fun observePurchasesWithItems(): Flow<List<PurchaseWithItems>>
    @Transaction
    @Query("SELECT * FROM purchases WHERE supplierId = :supplierId ORDER BY createdAt ASC, purchaseNumber ASC")
    abstract fun observeSupplierPurchases(supplierId: String): Flow<List<PurchaseWithItems>>
    @Query("SELECT * FROM supplier_ledger WHERE supplierId = :supplierId ORDER BY createdAt ASC, ledgerId ASC")
    abstract fun observeSupplierLedger(supplierId: String): Flow<List<SupplierLedgerEntity>>
    @Query("UPDATE purchases SET syncStatus = 'SYNCED' WHERE purchaseUuid IN (:purchaseUuids)")
    abstract suspend fun markPurchasesSynced(purchaseUuids: List<String>): Int

    @Query("SELECT EXISTS(SELECT 1 FROM purchases WHERE purchaseUuid = :uuid)")
    abstract suspend fun purchaseExists(uuid: String): Boolean
    @Query("SELECT EXISTS(SELECT 1 FROM supplier_ledger WHERE ledgerId = :ledgerId)")
    abstract suspend fun supplierLedgerExists(ledgerId: String): Boolean
    @Query("SELECT COUNT(*) FROM purchases WHERE pointCode = :pointCode")
    abstract suspend fun countPurchasesForPoint(pointCode: String): Int
    @Query("UPDATE branches SET allowPurchases = :allow WHERE pointCode = :pointCode")
    abstract suspend fun updateBranchPurchasesPermission(pointCode: String, allow: Boolean): Int
    @Query("UPDATE ProductEntity SET stockQty = stockQty + :quantity, costPrice = :unitCost, price = CASE WHEN :updateSellingPrice AND :sellingPrice > 0 THEN :sellingPrice ELSE price END, updatedAt = :updatedAt WHERE productId = :productId AND isActive = 1")
    abstract suspend fun addPurchasedStock(productId: String, quantity: Int, unitCost: Double, updatedAt: Long, updateSellingPrice: Boolean = false, sellingPrice: Double = 0.0): Int
    @Query("UPDATE suppliers SET balanceOwed = :balance, updatedAt = :updatedAt WHERE supplierId = :supplierId")
    abstract suspend fun setSupplierBalance(supplierId: String, balance: Double, updatedAt: Long): Int

    @Query("SELECT * FROM purchases WHERE purchaseUuid = :purchaseUuid LIMIT 1")
    abstract suspend fun getPurchase(purchaseUuid: String): PurchaseEntity?
    @Query("SELECT * FROM purchase_items WHERE purchaseUuid = :purchaseUuid")
    abstract suspend fun getPurchaseItems(purchaseUuid: String): List<PurchaseItemEntity>
    @Query("DELETE FROM purchase_items WHERE purchaseUuid = :purchaseUuid")
    abstract suspend fun deletePurchaseItems(purchaseUuid: String): Int
    @Update abstract suspend fun updatePurchaseEntity(purchase: PurchaseEntity): Int
    @Query("SELECT * FROM supplier_ledger WHERE supplierId = :supplierId ORDER BY createdAt ASC, ledgerId ASC")
    abstract suspend fun getSupplierLedgerOnce(supplierId: String): List<SupplierLedgerEntity>
    @Update abstract suspend fun updateSupplierLedgerEntry(entry: SupplierLedgerEntity): Int
    @Query("DELETE FROM supplier_ledger WHERE ledgerId = :ledgerId")
    abstract suspend fun deleteSupplierLedgerEntry(ledgerId: String): Int

    @Transaction
    open suspend fun commitPurchaseAtomically(purchase: PurchaseEntity, items: List<PurchaseItemEntity>, invoiceImageJpegBase64: String? = null) {
        require(items.isNotEmpty()) { "أضف صنفاً واحداً على الأقل" }
        require(purchase.paymentMethod in setOf("CASH", "CARD", "CREDIT")) { "طريقة الدفع غير صحيحة" }
        require(purchase.subtotal.isFinite() && purchase.discount.isFinite() && purchase.total.isFinite() && purchase.subtotal >= 0.0 && purchase.discount >= 0.0 && purchase.discount <= purchase.subtotal && kotlin.math.abs(purchase.total - (purchase.subtotal - purchase.discount)) < 0.000001) { "إجمالي فاتورة المشتريات غير صحيح" }
        require(items.all { it.purchaseUuid == purchase.purchaseUuid && it.quantity > 0 && it.unitCost.isFinite() && it.unitCost >= 0.0 && it.lineTotal.isFinite() && kotlin.math.abs(it.lineTotal - it.quantity * it.unitCost) < 0.000001 }) { "تفاصيل فاتورة المشتريات غير صحيحة" }
        val settings = getSettings() ?: error("إعدادات نقطة البيع غير موجودة")
        if (com.alaseelpro.amani.BuildConfig.IS_BRANCH_APP) check(!settings.isMainPoint && settings.canAccessPurchases) { "صلاحية المشتريات والموردين غير ممنوحة لهذا الفرع" }
        val supplier = getSupplier(purchase.supplierId) ?: error("المورد المحدد غير موجود")
        check(purchase.pointCode == settings.pointCode) { "رمز نقطة البيع لا يطابق إعدادات الجهاز" }
        insertPurchase(purchase)
        insertPurchaseItems(items)
        items.filter { it.productId != null }.forEach { item ->
            check(addPurchasedStock(item.productId!!, item.quantity, item.unitCost, purchase.createdAt, item.updateSellingPrice, item.sellingPrice) == 1) { "الصنف المرتبط بالمخزون غير موجود أو غير نشط: ${item.itemName}" }
        }
        if (purchase.paymentMethod == "CREDIT") {
            val balance = supplier.balanceOwed + purchase.total
            check(setSupplierBalance(supplier.supplierId, balance, purchase.createdAt) == 1) { "تعذر تحديث رصيد المورد" }
            insertSupplierLedger(SupplierLedgerEntity(ledgerId = "purchase-" + purchase.purchaseUuid, supplierId = supplier.supplierId, createdAt = purchase.createdAt, description = "فاتورة مشتريات آجلة ${purchase.purchaseNumber}", creditForSupplier = purchase.total, balanceAfter = balance))
        }
        if (com.alaseelpro.amani.BuildConfig.IS_BRANCH_APP) {
            val payloadItems = org.json.JSONArray().apply {
                items.forEach { item -> put(org.json.JSONObject().put("itemUuid", item.itemUuid).put("productId", item.productId).put("itemName", item.itemName).put("quantity", item.quantity).put("unitCost", item.unitCost).put("lineTotal", item.lineTotal).put("updateSellingPrice", item.updateSellingPrice).put("sellingPrice", item.sellingPrice)) }
            }
            insertOutbox(SyncOutboxEntity(entityType = "PURCHASE_PUSH", entityUuid = purchase.purchaseUuid,
                payloadJson = org.json.JSONObject().put("purchaseUuid", purchase.purchaseUuid).put("purchaseNumber", purchase.purchaseNumber).put("pointCode", purchase.pointCode).put("supplierInvoiceRef", purchase.supplierInvoiceRef).put("supplierId", purchase.supplierId).put("supplierName", purchase.supplierName).put("paymentMethod", purchase.paymentMethod).put("subtotal", purchase.subtotal).put("discount", purchase.discount).put("total", purchase.total).put("createdAt", purchase.createdAt).put("invoiceDate", purchase.invoiceDate).put("invoiceImagePath", purchase.invoiceImagePath).put("invoiceImageJpegBase64", invoiceImageJpegBase64).put("supplier", org.json.JSONObject().put("name", supplier.name).put("phone", supplier.phone).put("notes", supplier.notes)).put("items", payloadItems).toString(), createdAt = purchase.createdAt))
        }
    }


    @Transaction
    open suspend fun updatePurchaseAtomically(
        purchase: PurchaseEntity,
        items: List<PurchaseItemEntity>,
        invoiceImageJpegBase64: String? = null,
        enforceBranchPermission: Boolean = true
    ) {
        require(items.isNotEmpty()) { "أضف صنفاً واحداً على الأقل" }
        require(purchase.paymentMethod in setOf("CASH", "CARD", "CREDIT")) { "طريقة الدفع غير صحيحة" }
        require(purchase.subtotal.isFinite() && purchase.discount.isFinite() && purchase.total.isFinite() &&
            purchase.subtotal >= 0.0 && purchase.discount >= 0.0 && purchase.discount <= purchase.subtotal &&
            kotlin.math.abs(purchase.total - (purchase.subtotal - purchase.discount)) < 0.000001) { "إجمالي فاتورة المشتريات غير صحيح" }
        require(items.all { it.purchaseUuid == purchase.purchaseUuid && it.quantity > 0 && it.unitCost.isFinite() &&
            it.unitCost >= 0.0 && it.lineTotal.isFinite() &&
            kotlin.math.abs(it.lineTotal - it.quantity * it.unitCost) < 0.000001 }) { "تفاصيل فاتورة المشتريات غير صحيحة" }
        val settings = getSettings() ?: error("إعدادات نقطة البيع غير موجودة")
        if (enforceBranchPermission && com.alaseelpro.amani.BuildConfig.IS_BRANCH_APP)
            check(!settings.isMainPoint && settings.canAccessPurchases) { "صلاحية المشتريات والموردين غير ممنوحة لهذا الفرع" }
        val old = getPurchase(purchase.purchaseUuid) ?: error("فاتورة المشتريات غير موجودة")
        check(old.pointCode == purchase.pointCode && old.supplierId == purchase.supplierId) { "لا يمكن تغيير نقطة البيع أو المورد عند تعديل الفاتورة" }
        val supplier = getSupplier(old.supplierId) ?: error("المورد المحدد غير موجود")
        val oldItems = getPurchaseItems(old.purchaseUuid)
        oldItems.filter { it.productId != null }.groupBy { it.productId!! }.forEach { (id, rows) ->
            val qty = rows.sumOf { it.quantity }
            check(adjustProductStock(id, -qty) == 1) { "تعذر عكس كمية الصنف القديم: ${rows.first().itemName}" }
        }
        items.filter { it.productId != null }.groupBy { it.productId!! }.forEach { (id, rows) ->
            val qty = rows.sumOf { it.quantity }
            val cost = rows.last().unitCost
            check(addPurchasedStock(id, qty, cost, purchase.createdAt, rows.any { it.updateSellingPrice }, rows.lastOrNull { it.updateSellingPrice }?.sellingPrice ?: 0.0) == 1) { "الصنف المرتبط بالمخزون غير موجود أو غير نشط: ${rows.first().itemName}" }
        }
        val ledgerId = "purchase-" + old.purchaseUuid
        val allLedger = getSupplierLedgerOnce(old.supplierId)
        val netLedger = allLedger.sumOf { it.creditForSupplier - it.paidToSupplier }
        val openingBalance = supplier.balanceOwed - netLedger
        if (old.paymentMethod == "CREDIT" || purchase.paymentMethod == "CREDIT") {
            val existingEntry = allLedger.firstOrNull { it.ledgerId == ledgerId }
            if (purchase.paymentMethod == "CREDIT") {
                val entry = SupplierLedgerEntity(
                    ledgerId = ledgerId, supplierId = old.supplierId, createdAt = old.createdAt,
                    description = "فاتورة مشتريات آجلة ${old.purchaseNumber}",
                    creditForSupplier = purchase.total, balanceAfter = 0.0
                )
                if (existingEntry == null) insertSupplierLedger(entry) else updateSupplierLedgerEntry(existingEntry.copy(
                    description = entry.description, creditForSupplier = purchase.total, paidToSupplier = 0.0
                ))
            } else if (existingEntry != null) {
                deleteSupplierLedgerEntry(ledgerId)
            }
        }
        var running = openingBalance
        getSupplierLedgerOnce(old.supplierId).forEach { entry ->
            running += entry.creditForSupplier - entry.paidToSupplier
            check(updateSupplierLedgerEntry(entry.copy(balanceAfter = running)) == 1) { "تعذر إعادة احتساب كشف حساب المورد" }
        }
        check(setSupplierBalance(old.supplierId, running, System.currentTimeMillis()) == 1) { "تعذر تحديث رصيد المورد" }
        check(updatePurchaseEntity(purchase.copy(syncStatus = if (com.alaseelpro.amani.BuildConfig.IS_BRANCH_APP) "PENDING" else "SYNCED")) == 1) { "تعذر تحديث بيانات الفاتورة" }
        deletePurchaseItems(old.purchaseUuid)
        insertPurchaseItems(items)
        if (com.alaseelpro.amani.BuildConfig.IS_BRANCH_APP) {
            val payloadItems = org.json.JSONArray().apply {
                items.forEach { item -> put(org.json.JSONObject().put("itemUuid", item.itemUuid).put("productId", item.productId)
                    .put("itemName", item.itemName).put("quantity", item.quantity).put("unitCost", item.unitCost).put("lineTotal", item.lineTotal).put("updateSellingPrice", item.updateSellingPrice)) }
            }
            val supplierJson = org.json.JSONObject().put("name", supplier.name).put("phone", supplier.phone).put("notes", supplier.notes)
            insertOutbox(SyncOutboxEntity(entityType = "PURCHASE_UPDATE_PUSH", entityUuid = purchase.purchaseUuid,
                payloadJson = org.json.JSONObject().put("purchaseUuid", purchase.purchaseUuid).put("purchaseNumber", purchase.purchaseNumber)
                    .put("pointCode", purchase.pointCode).put("supplierInvoiceRef", purchase.supplierInvoiceRef)
                    .put("supplierId", purchase.supplierId).put("supplierName", purchase.supplierName)
                    .put("paymentMethod", purchase.paymentMethod).put("subtotal", purchase.subtotal).put("discount", purchase.discount)
                    .put("total", purchase.total).put("createdAt", purchase.createdAt).put("invoiceDate", purchase.invoiceDate)
                    .put("invoiceImagePath", purchase.invoiceImagePath).put("invoiceImageJpegBase64", invoiceImageJpegBase64)
                    .put("supplier", supplierJson).put("items", payloadItems).toString(), createdAt = System.currentTimeMillis()))
        }
    }

    @Transaction
    open suspend fun commitSupplierPaymentAtomically(supplierId: String, amount: Double, paymentMethod: String, note: String? = null): SupplierLedgerEntity {
        require(amount.isFinite() && amount > 0.0) { "مبلغ سند الصرف يجب أن يكون أكبر من صفر" }
        require(paymentMethod in setOf("CASH", "CARD")) { "طريقة صرف غير مدعومة" }
        val settings = getSettings() ?: error("إعدادات نقطة البيع غير موجودة")
        if (com.alaseelpro.amani.BuildConfig.IS_BRANCH_APP) check(!settings.isMainPoint && settings.canAccessPurchases) { "صلاحية المشتريات والموردين غير ممنوحة لهذا الفرع" }
        val supplier = getSupplier(supplierId) ?: error("المورد غير موجود")
        check(amount <= supplier.balanceOwed + 0.000001) { "مبلغ السداد أكبر من رصيد المورد المستحق" }
        val now = System.currentTimeMillis()
        val balance = (supplier.balanceOwed - amount).coerceAtLeast(0.0)
        check(setSupplierBalance(supplierId, balance, now) == 1) { "تعذر تحديث رصيد المورد" }
        val ledgerId = java.util.UUID.randomUUID().toString()
        val entry = SupplierLedgerEntity(ledgerId = ledgerId, supplierId = supplierId, createdAt = now, description = "سند صرف للمورد - $paymentMethod" + (note?.trim()?.takeIf { it.isNotEmpty() }?.let { " - $it" } ?: ""), paidToSupplier = amount, balanceAfter = balance)
        insertSupplierLedger(entry)
        if (com.alaseelpro.amani.BuildConfig.IS_BRANCH_APP) {
            insertOutbox(SyncOutboxEntity(entityType = "SUPPLIER_PAYMENT_PUSH", entityUuid = ledgerId,
                payloadJson = org.json.JSONObject().put("ledgerId", ledgerId).put("supplierId", supplierId).put("createdAt", now).put("description", entry.description).put("amount", amount).put("balanceAfter", balance).toString(), createdAt = now))
        }
        return entry
    }

    @Transaction
    open suspend fun saveRemotePurchaseAtomically(purchase: PurchaseEntity, items: List<PurchaseItemEntity>) {
        if (purchaseExists(purchase.purchaseUuid)) return
        val supplier = getSupplier(purchase.supplierId) ?: error("المورد غير موجود لاستقبال فاتورة المشتريات")
        check(insertRemotePurchase(purchase.copy(syncStatus = "SYNCED")) != -1L) { "تعذر حفظ فاتورة المشتريات الواردة" }
        if (items.isNotEmpty()) insertRemotePurchaseItems(items)
        items.filter { it.productId != null }.forEach { addPurchasedStock(it.productId!!, it.quantity, it.unitCost, purchase.createdAt, it.updateSellingPrice) }
        if (purchase.paymentMethod == "CREDIT") {
            val balance = supplier.balanceOwed + purchase.total
            setSupplierBalance(supplier.supplierId, balance, purchase.createdAt)
            insertSupplierLedger(SupplierLedgerEntity(ledgerId = "purchase-" + purchase.purchaseUuid, supplierId = supplier.supplierId, createdAt = purchase.createdAt, description = "فاتورة مشتريات آجلة ${purchase.purchaseNumber}", creditForSupplier = purchase.total, balanceAfter = balance))
        }
    }

    @Transaction
    open suspend fun saveRemoteSupplierPaymentAtomically(entry: SupplierLedgerEntity) {
        if (supplierLedgerExists(entry.ledgerId)) return
        val supplier = getSupplier(entry.supplierId) ?: error("المورد غير موجود لسند الصرف الوارد")
        require(entry.paidToSupplier > 0.0 && entry.paidToSupplier <= supplier.balanceOwed + 0.000001) { "سند الصرف أكبر من الرصيد المستحق أو غير صحيح" }
        val balance = (supplier.balanceOwed - entry.paidToSupplier).coerceAtLeast(0.0)
        check(setSupplierBalance(supplier.supplierId, balance, entry.createdAt) == 1) { "تعذر تحديث رصيد المورد" }
        insertSupplierLedger(entry.copy(balanceAfter = balance))
    }

    @Insert(onConflict = OnConflictStrategy.ABORT) abstract suspend fun insertInvoiceItems(items: List<InvoiceItemEntity>)
    @Insert(onConflict = OnConflictStrategy.ABORT) abstract suspend fun insertLedgerEntry(entry: CustomerLedgerEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) abstract suspend fun insertOutbox(entry: SyncOutboxEntity)
    @Insert(onConflict = OnConflictStrategy.ABORT) abstract suspend fun insertCustomer(customer: CustomerEntity)
    @Update abstract suspend fun updateCustomer(customer: CustomerEntity): Int

    @Query("SELECT * FROM CustomerEntity WHERE customerId = :customerId LIMIT 1")
    abstract suspend fun findCustomer(customerId: String): CustomerEntity?

    @Query("SELECT * FROM CustomerEntity WHERE (:query = '' OR name LIKE '%' || :query || '%' OR COALESCE(phone, '') LIKE '%' || :query || '%') ORDER BY name COLLATE NOCASE")
    abstract fun observeCustomers(query: String): Flow<List<CustomerEntity>>

    @Query("SELECT COALESCE(SUM(balance), 0.0) AS totalReceivables, COUNT(*) AS customerCount, COALESCE(SUM(CASE WHEN creditLimit > 0 AND balance >= creditLimit THEN 1 ELSE 0 END), 0) AS creditLimitReachedCount FROM CustomerEntity")
    abstract fun observeCustomerSummary(): Flow<CustomerSummary>

    @Query("SELECT * FROM CustomerLedgerEntity WHERE customerId = :customerId ORDER BY createdAt ASC, ledgerId ASC")
    abstract fun observeCustomerLedger(customerId: String): Flow<List<CustomerLedgerEntity>>

    @Transaction
    @Query("SELECT * FROM InvoiceEntity WHERE customerId = :customerId ORDER BY createdAt ASC")
    abstract fun observeCustomerInvoices(customerId: String): Flow<List<InvoiceWithItems>>

    @Query("SELECT * FROM branches WHERE isActive = 1 ORDER BY pointCode")
    abstract fun observeBranches(): Flow<List<BranchEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertBranch(branch: BranchEntity)

    @Query("UPDATE branches SET lastSyncAt = :timestamp WHERE pointCode = :pointCode")
    abstract suspend fun updateBranchLastSync(pointCode: String, timestamp: Long): Int

    @Query("SELECT * FROM SyncOutboxEntity WHERE status = 'PENDING' ORDER BY createdAt ASC")
    abstract suspend fun getPendingOutbox(): List<SyncOutboxEntity>

    @Query("UPDATE SyncOutboxEntity SET status = 'SYNCED' WHERE outboxId IN (:outboxIds)")
    abstract suspend fun markOutboxSynced(outboxIds: List<String>): Int

    @Query("UPDATE InvoiceEntity SET syncStatus = 'SYNCED' WHERE invoiceUuid IN (:invoiceUuids)")
    abstract suspend fun markInvoicesSynced(invoiceUuids: List<String>): Int

    @Query("SELECT * FROM ProductEntity ORDER BY name COLLATE NOCASE")
    abstract suspend fun getAllProductsOnce(): List<ProductEntity>

    @Query("SELECT * FROM CustomerEntity ORDER BY name COLLATE NOCASE")
    abstract suspend fun getAllCustomersOnce(): List<CustomerEntity>

    @Query("SELECT EXISTS(SELECT 1 FROM InvoiceEntity WHERE invoiceUuid = :uuid)")
    abstract suspend fun invoiceExists(uuid: String): Boolean

    @Query("SELECT * FROM CustomerLedgerEntity WHERE ledgerId = :ledgerId LIMIT 1")
    abstract suspend fun getLedgerEntry(ledgerId: String): CustomerLedgerEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertRemoteInvoice(invoice: InvoiceEntity): Long

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertRemoteInvoiceItems(items: List<InvoiceItemEntity>)

    @Query("UPDATE ProductEntity SET stockQty = stockQty - :quantity, updatedAt = :updatedAt WHERE productId = :productId")
    abstract suspend fun decrementStockFromRemoteSale(productId: String, quantity: Int, updatedAt: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertRemoteLedger(entry: CustomerLedgerEntity): Long

    @Transaction
    open suspend fun upsertRemoteCustomer(customer: CustomerEntity) {
        val existing = findCustomer(customer.customerId)
        if (existing == null) insertCustomer(customer)
        else check(updateCustomer(existing.copy(
            name = customer.name,
            phone = customer.phone,
            creditLimit = customer.creditLimit,
            balance = customer.balance,
            updatedAt = customer.updatedAt
        )) == 1) { "تعذر تحديث بيانات العميل من النقطة الرئيسية" }
    }

    @Query("SELECT COALESCE(SUM(total), 0.0) FROM InvoiceEntity WHERE pointCode = :pointCode")
    abstract fun observeBranchSalesTotal(pointCode: String): Flow<Double>

    @Query("SELECT * FROM branches WHERE pointCode = :pointCode LIMIT 1")
    abstract suspend fun getBranch(pointCode: String): BranchEntity?

    @Query("DELETE FROM branches WHERE pointCode = :pointCode")
    abstract suspend fun deleteBranch(pointCode: String)

    @Query("DELETE FROM branches")
    abstract suspend fun deleteAllBranches()

    @Transaction
    open suspend fun rotateChannel(settings: LocalSettingsEntity, clearExistingBranches: Boolean) {
        if (clearExistingBranches) deleteAllBranches()
        check(updateSettings(settings) == 1) { "تعذر حفظ القناة الجديدة" }
    }

    @Transaction
    open suspend fun applyRemoteCustomer(customer: CustomerEntity, openingBalance: Double = 0.0) {
        val existing = findCustomer(customer.customerId)
        if (existing == null) {
            val initial = openingBalance.coerceAtLeast(0.0)
            insertCustomer(customer.copy(balance = initial))
            if (initial > 0.0) {
                insertRemoteLedger(CustomerLedgerEntity(
                    ledgerId = "sync-opening-" + customer.customerId,
                    customerId = customer.customerId,
                    createdAt = customer.updatedAt,
                    description = "رصيد افتتاحي",
                    debit = initial,
                    balanceAfter = initial
                ))
            }
        } else {
            check(updateCustomer(existing.copy(
                name = customer.name,
                phone = customer.phone,
                creditLimit = customer.creditLimit,
                updatedAt = customer.updatedAt
            )) == 1) { "تعذر تحديث بيانات العميل القادم من الفرع" }
        }
    }

    @Transaction
    open suspend fun saveRemoteInvoiceAtomically(invoice: InvoiceEntity, items: List<InvoiceItemEntity>) {
        if (invoiceExists(invoice.invoiceUuid)) return
        val customer = findCustomer(invoice.customerId) ?: error("العميل غير موجود لاستقبال الفاتورة")
        check(insertRemoteInvoice(invoice) != -1L) { "تعذر إدراج الفاتورة القادمة من الفرع" }
        if (items.isNotEmpty()) insertRemoteInvoiceItems(items)
        items.filter { it.productId != null }.forEach { item ->
            require(item.quantity > 0.0 && item.quantity % 1.0 == 0.0) {
                "كمية صنف المخزون المستلمة غير صحيحة"
            }
            // A branch-only product may not exist at P01; shared products are decremented centrally.
            decrementStockFromRemoteSale(item.productId!!, item.quantity.toInt(), invoice.createdAt)
        }
        if (invoice.paymentMethod == "CREDIT") {
            val nextBalance = customer.balance + invoice.total
            check(adjustCustomerBalance(customer.customerId, invoice.total, invoice.createdAt) == 1) {
                "تعذر تحديث رصيد العميل للفاتورة المستلمة"
            }
            insertRemoteLedger(CustomerLedgerEntity(
                ledgerId = "sync-invoice-" + invoice.invoiceUuid,
                customerId = customer.customerId,
                createdAt = invoice.createdAt,
                description = "فاتورة آجلة رقم " + invoice.invoiceNumber,
                debit = invoice.total,
                balanceAfter = nextBalance,
                note = "فاتورة واردة من " + invoice.pointCode
            ))
        }
    }

    @Transaction
    open suspend fun saveRemotePaymentAtomically(entry: CustomerLedgerEntity) {
        if (getLedgerEntry(entry.ledgerId) != null) return
        require(entry.credit > 0.0) { "قيمة سند القبض المستلم غير صحيحة" }
        val customer = findCustomer(entry.customerId) ?: error("العميل غير موجود لسند القبض المستلم")
        val nextBalance = customer.balance - entry.credit
        check(nextBalance >= -0.000001) { "سند القبض وصل قبل فاتورة الآجل المرتبطة؛ ستتم إعادة المحاولة" }
        check(adjustCustomerBalance(customer.customerId, -entry.credit, entry.createdAt) == 1) {
            "تعذر تحديث رصيد العميل لسند القبض"
        }
        insertRemoteLedger(entry.copy(balanceAfter = nextBalance.coerceAtLeast(0.0)))
    }


    @Query("UPDATE CustomerEntity SET balance = balance + :delta, updatedAt = :updatedAt WHERE customerId = :customerId")
    abstract suspend fun adjustCustomerBalance(customerId: String, delta: Double, updatedAt: Long): Int

    @Query("UPDATE CustomerEntity SET balance = balance - :amount, updatedAt = :updatedAt WHERE customerId = :customerId AND balance + 0.000001 >= :amount")
    abstract suspend fun subtractCustomerBalanceIfEnough(customerId: String, amount: Double, updatedAt: Long): Int

    @Query("UPDATE LocalSettingsEntity SET nextInvoiceSeq = nextInvoiceSeq + 1 WHERE id = 1 AND nextInvoiceSeq = :expectedSequence")
    abstract suspend fun advanceInvoiceSequence(expectedSequence: Long): Int

    @Transaction
    open suspend fun saveCustomerAtomically(customerId: String?, name: String, phone: String?, creditLimit: Double, openingBalance: Double): String {
        require(name.isNotBlank()) { "اسم العميل مطلوب" }
        require(creditLimit >= 0.0 && openingBalance >= 0.0) { "لا يمكن إدخال مبالغ سالبة" }
        val now = System.currentTimeMillis()
        val id = customerId ?: java.util.UUID.randomUUID().toString()
        if (customerId == null) {
            val customer = CustomerEntity(id, name.trim(), phone?.trim()?.takeIf { it.isNotEmpty() }, creditLimit, openingBalance, now)
            insertCustomer(customer)
            if (openingBalance > 0.0) insertLedgerEntry(
                CustomerLedgerEntity(customerId = id, createdAt = now, description = "رصيد افتتاحي", debit = openingBalance, balanceAfter = openingBalance)
            )
            insertOutbox(SyncOutboxEntity(
                entityType = "CUSTOMER", entityUuid = id,
                payloadJson = org.json.JSONObject().put("customerId", id).put("name", customer.name)
                    .put("phone", customer.phone).put("creditLimit", creditLimit).put("balance", openingBalance).toString(),
                createdAt = now
            ))
        } else {
            val current = findCustomer(id) ?: error("العميل غير موجود")
            check(updateCustomer(current.copy(
                name = name.trim(), phone = phone?.trim()?.takeIf { it.isNotEmpty() },
                creditLimit = creditLimit, updatedAt = now
            )) == 1) { "تعذر تحديث العميل" }
            insertOutbox(SyncOutboxEntity(
                entityType = "CUSTOMER", entityUuid = id,
                payloadJson = org.json.JSONObject().put("customerId", id).put("name", name.trim())
                    .put("phone", phone?.trim()).put("creditLimit", creditLimit).toString(),
                createdAt = now
            ))
        }
        return id
    }

    @Transaction
    open suspend fun saveReceiptAtomically(customerId: String, amount: Double, paymentMethod: String, note: String?) {
        require(amount > 0.0) { "يجب أن يكون مبلغ القبض أكبر من صفر" }
        require(paymentMethod in setOf("CASH", "BANK_TRANSFER", "MADA")) { "طريقة قبض غير مدعومة" }
        val now = System.currentTimeMillis()
        val customer = findCustomer(customerId) ?: error("العميل غير موجود")
        check(amount <= customer.balance + 0.000001) { "مبلغ القبض أكبر من الرصيد المستحق" }
        check(subtractCustomerBalanceIfEnough(customerId, amount, now) == 1) { "تغير رصيد العميل؛ أعد المحاولة" }
        val balanceAfter = (customer.balance - amount).coerceAtLeast(0.0)
        val cleanNote = note?.trim()?.takeIf { it.isNotEmpty() }
        val receiptId = java.util.UUID.randomUUID().toString()
        insertLedgerEntry(CustomerLedgerEntity(
            ledgerId = receiptId, customerId = customerId, createdAt = now,
            description = "سند قبض", credit = amount, balanceAfter = balanceAfter,
            paymentMethod = paymentMethod, note = cleanNote
        ))
        insertOutbox(SyncOutboxEntity(
            entityType = "CUSTOMER_RECEIPT", entityUuid = receiptId,
            payloadJson = org.json.JSONObject().put("receiptId", receiptId).put("customerId", customerId)
                .put("amount", amount).put("paymentMethod", paymentMethod).put("note", cleanNote)
                .put("balanceAfter", balanceAfter).put("createdAt", now).toString(),
            createdAt = now
        ))
    }

    @Transaction
    open suspend fun saveInvoiceAtomically(invoice: InvoiceEntity, items: List<InvoiceItemEntity>, ledgerEntry: CustomerLedgerEntity?, outboxEntry: SyncOutboxEntity, customerBalanceDelta: Double) {
        val settings = getSettings() ?: error("Local settings are missing; invoice transaction cancelled")
        val expectedNumber = "${settings.pointCode}-${settings.nextInvoiceSeq.toString().padStart(4, '0')}"
        check(invoice.pointCode == settings.pointCode && invoice.invoiceNumber == expectedNumber) { "Invoice number is not the next sequence" }
        check(invoice.paymentMethod in setOf("CASH", "CARD", "CREDIT")) { "Unsupported invoice payment method" }
        check(items.all { it.invoiceUuid == invoice.invoiceUuid }) { "Invoice item belongs to another invoice" }
        check(outboxEntry.entityType == "INVOICE" && outboxEntry.entityUuid == invoice.invoiceUuid) { "Outbox entry must reference this invoice" }
        val customer = findCustomer(invoice.customerId) ?: error("Customer not found")
        ledgerEntry?.let { check(it.customerId == invoice.customerId) { "Ledger entry customer does not match invoice customer" } }
        if (customerBalanceDelta != 0.0) {
            val entry = ledgerEntry ?: error("A ledger entry is required when customer balance changes")
            check(abs(entry.balanceAfter - (customer.balance + customerBalanceDelta)) < 0.000001) { "Ledger balance mismatch" }
        } else if (ledgerEntry != null) {
            check(abs(ledgerEntry.balanceAfter - customer.balance) < 0.000001) { "Ledger balance mismatch" }
        }
        insertInvoice(invoice)
        if (items.isNotEmpty()) insertInvoiceItems(items)
        if (customerBalanceDelta != 0.0) {
            check(adjustCustomerBalance(invoice.customerId, customerBalanceDelta, System.currentTimeMillis()) == 1) { "Customer balance update failed" }
            insertLedgerEntry(ledgerEntry!!)
        } else ledgerEntry?.let { insertLedgerEntry(it) }
        insertOutbox(outboxEntry)
        check(advanceInvoiceSequence(settings.nextInvoiceSeq) == 1) { "Invoice sequence changed concurrently" }
    }


    @Query("SELECT * FROM ProductEntity WHERE isActive = 1 AND (:query = '' OR name LIKE '%' || :query || '%' OR COALESCE(barcode, '') LIKE '%' || :query || '%') ORDER BY name COLLATE NOCASE")
    abstract fun observeProducts(query: String): Flow<List<ProductEntity>>

    @Query("SELECT * FROM ProductEntity WHERE isActive = 1 ORDER BY name COLLATE NOCASE")
    abstract fun observeInventoryProducts(): Flow<List<ProductEntity>>

    @Query("SELECT * FROM ProductEntity WHERE barcode = :barcode AND isActive = 1 LIMIT 1")
    abstract suspend fun getProductByBarcode(barcode: String): ProductEntity?

    @Query("SELECT * FROM ProductEntity WHERE productId = :productId AND isActive = 1 LIMIT 1")
    abstract suspend fun getProductById(productId: String): ProductEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    abstract suspend fun upsertProduct(product: ProductEntity)

    @Query("UPDATE ProductEntity SET isActive = 0, updatedAt = :updatedAt WHERE productId = :productId")
    abstract suspend fun deleteProduct(productId: String, updatedAt: Long = System.currentTimeMillis()): Int

    @Query("UPDATE ProductEntity SET stockQty = stockQty + :delta, updatedAt = :updatedAt WHERE productId = :productId AND isActive = 1 AND stockQty + :delta >= 0")
    abstract suspend fun adjustProductStock(productId: String, delta: Int, updatedAt: Long = System.currentTimeMillis()): Int

    @Transaction
    open suspend fun commitInvoiceAtomically(
        customerId: String,
        lines: List<InvoiceLineInput>,
        discount: Double,
        paymentMethod: String,
        allowCreditLimitOverride: Boolean
    ): InvoiceEntity {
        require(customerId.isNotBlank()) { "يجب اختيار العميل قبل حفظ الفاتورة" }
        require(lines.isNotEmpty()) { "أضف صنفاً واحداً على الأقل" }
        require(paymentMethod in setOf("CASH", "CARD", "CREDIT")) { "طريقة الدفع غير صحيحة" }
        require(discount.isFinite() && discount >= 0.0) { "قيمة الخصم غير صحيحة" }
        lines.forEach {
            require(it.name.isNotBlank()) { "يوجد صنف بلا وصف" }
            require(it.quantity.isFinite() && it.quantity > 0.0) { "كمية أحد الأصناف غير صحيحة" }
            require(it.unitPrice.isFinite() && it.unitPrice >= 0.0) { "سعر أحد الأصناف غير صحيح" }
        }

        val settings = getSettings() ?: error("إعدادات نقطة البيع غير موجودة")
        val customer = findCustomer(customerId) ?: error("العميل المحدد غير موجود")
        val now = System.currentTimeMillis()
        val subtotal = lines.sumOf { it.quantity * it.unitPrice }
        require(subtotal.isFinite() && discount <= subtotal) { "الخصم يجب ألا يتجاوز المجموع الفرعي" }
        val taxableAmount = (subtotal - discount).coerceAtLeast(0.0)
        val appliedTaxRate = if (settings.isTaxEnabled) settings.taxRate.coerceIn(0.0, 100.0) else 0.0
        val taxAmount = kotlin.math.round(taxableAmount * appliedTaxRate) / 100.0
        val total = taxableAmount + taxAmount
        val balanceDelta = if (paymentMethod == "CREDIT") total else 0.0
        val projectedBalance = customer.balance + balanceDelta
        val exceedsLimit = paymentMethod == "CREDIT" &&
            customer.creditLimit > 0.0 && projectedBalance > customer.creditLimit + 0.000001
        check(!exceedsLimit || allowCreditLimitOverride) {
            "تجاوز حد الائتمان: الرصيد بعد الفاتورة ${projectedBalance} يتجاوز الحد ${customer.creditLimit}"
        }

        val invoiceId = java.util.UUID.randomUUID().toString()
        val invoiceNumber = "${settings.pointCode}-${settings.nextInvoiceSeq.toString().padStart(4, '0')}"
        val invoice = InvoiceEntity(
            invoiceUuid = invoiceId,
            invoiceNumber = invoiceNumber,
            pointCode = settings.pointCode,
            customerId = customer.customerId,
            customerName = customer.name,
            customerPhone = customer.phone,
            paymentMethod = paymentMethod,
            subtotal = subtotal,
            discount = discount,
            taxRate = appliedTaxRate,
            taxAmount = taxAmount,
            total = total,
            qrPayload = "REF:INV-" + invoiceNumber + "|DATE:" + java.text.SimpleDateFormat("yyyy/MM/dd", java.util.Locale.US).format(java.util.Date(now)),
            createdAt = now
        )
        val invoiceItems = lines.map { line ->
            InvoiceItemEntity(
                invoiceUuid = invoiceId,
                itemName = line.name.trim(),
                quantity = line.quantity,
                unitPrice = line.unitPrice,
                lineTotal = line.quantity * line.unitPrice,
                productId = line.productId,
                unitCostAtSale = line.productId?.let { getProductById(it)?.costPrice } ?: 0.0
            )
        }
        val ledger = if (balanceDelta > 0.0) CustomerLedgerEntity(
            customerId = customer.customerId,
            createdAt = now,
            description = "فاتورة آجلة رقم $invoiceNumber",
            debit = balanceDelta,
            balanceAfter = projectedBalance,
            note = "فاتورة بيع آجلة"
        ) else null

        val itemsJson = org.json.JSONArray().apply {
            invoiceItems.forEach { item ->
                put(org.json.JSONObject()
                    .put("itemName", item.itemName)
                    .put("quantity", item.quantity)
                    .put("unitPrice", item.unitPrice)
                    .put("lineTotal", item.lineTotal)
                    .put("productId", item.productId)
                    .put("unitCostAtSale", item.unitCostAtSale))
            }
        }
        val outbox = SyncOutboxEntity(
            entityType = "INVOICE",
            entityUuid = invoiceId,
            payloadJson = org.json.JSONObject()
                .put("invoiceUuid", invoiceId)
                .put("invoiceNumber", invoiceNumber)
                .put("customerId", customer.customerId)
                .put("customerName", customer.name)
                .put("customerPhone", customer.phone)
                .put("pointCode", settings.pointCode)
                .put("paymentMethod", paymentMethod)
                .put("subtotal", subtotal)
                .put("discount", discount)
                .put("taxRate", appliedTaxRate)
                .put("taxAmount", taxAmount)
                .put("qrPayload", invoice.qrPayload)
                .put("total", total)
                .put("items", itemsJson)
                .put("createdAt", now)
                .toString(),
            createdAt = now
        )

        lines.filter { it.productId != null }.forEach { line ->
            require(line.quantity % 1.0 == 0.0) { "كمية الصنف المسجل في المخزون يجب أن تكون عدداً صحيحاً" }
            check(adjustProductStock(line.productId!!, -line.quantity.toInt(), now) == 1) {
                "المخزون غير كافٍ للصنف: ${line.name} أو أن الصنف لم يعد متاحاً"
            }
        }
        insertInvoice(invoice)
        insertInvoiceItems(invoiceItems)
        if (balanceDelta > 0.0) {
            check(adjustCustomerBalance(customer.customerId, balanceDelta, now) == 1) {
                "تعذر تحديث رصيد العميل"
            }
            insertLedgerEntry(ledger!!)
        }
        insertOutbox(outbox)
        check(advanceInvoiceSequence(settings.nextInvoiceSeq) == 1) {
            "تعذر تحديث تسلسل الفواتير؛ ألغيت العملية بالكامل"
        }
        return invoice
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insertProducts(products: List<ProductEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insertCustomers(customers: List<CustomerEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insertSettings(settings: LocalSettingsEntity)
    @Query("SELECT COUNT(*) FROM ProductEntity") abstract suspend fun productCount(): Int
    @Query("SELECT COUNT(*) FROM CustomerEntity") abstract suspend fun customerCount(): Int
    @Query("SELECT * FROM ProductEntity ORDER BY name") abstract suspend fun getProducts(): List<ProductEntity>
    @Query("SELECT * FROM CustomerEntity ORDER BY name") abstract suspend fun getCustomers(): List<CustomerEntity>
    @Query("SELECT * FROM InvoiceEntity ORDER BY createdAt DESC, invoiceNumber DESC")
    abstract fun observeInvoices(): Flow<List<InvoiceEntity>>

    @Query("SELECT * FROM InvoiceItemEntity WHERE invoiceUuid = :invoiceUuid ORDER BY rowid ASC")
    abstract suspend fun getInvoiceItems(invoiceUuid: String): List<InvoiceItemEntity>

    @Query("SELECT * FROM InvoiceEntity ORDER BY createdAt DESC") abstract suspend fun getInvoices(): List<InvoiceEntity>
    @Query("SELECT * FROM LocalSettingsEntity WHERE id = 1") abstract suspend fun getSettings(): LocalSettingsEntity?

    @Query("SELECT * FROM LocalSettingsEntity WHERE id = 1") abstract fun observeSettings(): Flow<LocalSettingsEntity?>

    @Query("SELECT COUNT(*) FROM SyncOutboxEntity WHERE status = 'PENDING' AND entityType = 'INVOICE'")
    abstract fun observePendingInvoiceCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM SyncOutboxEntity WHERE status = 'PENDING'")
    abstract fun observePendingOutboxCount(): Flow<Int>

    @Update abstract suspend fun updateSettings(settings: LocalSettingsEntity): Int

    @Query("SELECT * FROM CustomerLedgerEntity ORDER BY createdAt DESC")
    abstract suspend fun getAllCustomerLedgerOnce(): List<CustomerLedgerEntity>

    @Query("SELECT * FROM expenses ORDER BY createdAt DESC")
    abstract fun observeExpenses(): Flow<List<ExpenseEntity>>
    @Query("SELECT * FROM expenses WHERE createdAt >= :fromMs AND createdAt < :toMs AND (:pointCode = 'ALL' OR pointCode = :pointCode) ORDER BY createdAt DESC")
    abstract suspend fun getExpensesBetween(fromMs: Long, toMs: Long, pointCode: String = "ALL"): List<ExpenseEntity>
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertExpense(expense: ExpenseEntity): Long
    @Query("DELETE FROM expenses WHERE expenseUuid = :expenseUuid")
    abstract suspend fun deleteExpense(expenseUuid: String): Int

    @Query("SELECT * FROM issued_reports ORDER BY issuedAt DESC")
    abstract fun observeIssuedReports(): Flow<List<IssuedReportEntity>>
    @Query("SELECT * FROM issued_reports ORDER BY issuedAt DESC")
    abstract suspend fun getAllIssuedReportsOnce(): List<IssuedReportEntity>
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertIssuedReport(report: IssuedReportEntity)
    @Query("DELETE FROM issued_reports WHERE reportRef = :reportRef")
    abstract suspend fun deleteIssuedReport(reportRef: String): Int

    @Query("SELECT * FROM purchases WHERE createdAt >= :fromMs AND createdAt < :toMs AND (:pointCode = 'ALL' OR pointCode = :pointCode) ORDER BY createdAt DESC")
    abstract suspend fun getPurchasesBetween(fromMs: Long, toMs: Long, pointCode: String = "ALL"): List<PurchaseEntity>
}
