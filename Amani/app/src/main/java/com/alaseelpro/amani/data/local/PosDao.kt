package com.alaseelpro.amani.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlin.math.abs
import kotlinx.coroutines.flow.Flow

data class CustomerSummary(val totalReceivables: Double, val customerCount: Int, val creditLimitReachedCount: Int)

@Dao
abstract class PosDao {
    @Insert(onConflict = OnConflictStrategy.ABORT) abstract suspend fun insertInvoice(invoice: InvoiceEntity)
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

    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insertProducts(products: List<ProductEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insertCustomers(customers: List<CustomerEntity>)
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun insertSettings(settings: LocalSettingsEntity)
    @Query("SELECT COUNT(*) FROM ProductEntity") abstract suspend fun productCount(): Int
    @Query("SELECT COUNT(*) FROM CustomerEntity") abstract suspend fun customerCount(): Int
    @Query("SELECT * FROM ProductEntity ORDER BY name") abstract suspend fun getProducts(): List<ProductEntity>
    @Query("SELECT * FROM CustomerEntity ORDER BY name") abstract suspend fun getCustomers(): List<CustomerEntity>
    @Query("SELECT * FROM InvoiceEntity ORDER BY createdAt DESC") abstract suspend fun getInvoices(): List<InvoiceEntity>
    @Query("SELECT * FROM LocalSettingsEntity WHERE id = 1") abstract suspend fun getSettings(): LocalSettingsEntity?
}
