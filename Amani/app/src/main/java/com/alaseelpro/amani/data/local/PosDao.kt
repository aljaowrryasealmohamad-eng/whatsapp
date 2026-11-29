package com.alaseelpro.amani.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlin.math.abs

@Dao
abstract class PosDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertInvoice(invoice: InvoiceEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertInvoiceItems(items: List<InvoiceItemEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertLedgerEntry(entry: CustomerLedgerEntity)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertOutbox(entry: SyncOutboxEntity)

    @Query("SELECT * FROM CustomerEntity WHERE customerId = :customerId LIMIT 1")
    abstract suspend fun findCustomer(customerId: String): CustomerEntity?

    @Query("UPDATE CustomerEntity SET balance = balance + :delta, updatedAt = :updatedAt WHERE customerId = :customerId")
    abstract suspend fun adjustCustomerBalance(customerId: String, delta: Double, updatedAt: Long): Int

    @Query("UPDATE LocalSettingsEntity SET nextInvoiceSeq = nextInvoiceSeq + 1 WHERE id = 1 AND nextInvoiceSeq = :expectedSequence")
    abstract suspend fun advanceInvoiceSequence(expectedSequence: Long): Int

    @Transaction
    open suspend fun saveInvoiceAtomically(
        invoice: InvoiceEntity,
        items: List<InvoiceItemEntity>,
        ledgerEntry: CustomerLedgerEntity?,
        outboxEntry: SyncOutboxEntity,
        customerBalanceDelta: Double
    ) {
        val settings = getSettings()
            ?: error("Local settings are missing; invoice transaction cancelled")
        val expectedNumber = "${settings.pointCode}-${settings.nextInvoiceSeq.toString().padStart(4, '0')}"
        check(invoice.pointCode == settings.pointCode && invoice.invoiceNumber == expectedNumber) {
            "Invoice number is not the next sequence; invoice transaction cancelled"
        }
        check(invoice.paymentMethod in setOf("CASH", "CARD", "CREDIT")) {
            "Unsupported invoice payment method"
        }
        check(items.all { it.invoiceUuid == invoice.invoiceUuid }) {
            "Invoice item belongs to another invoice"
        }
        check(outboxEntry.entityType == "INVOICE" && outboxEntry.entityUuid == invoice.invoiceUuid) {
            "Outbox entry must reference this invoice"
        }

        val customer = findCustomer(invoice.customerId)
            ?: error("Customer not found; invoice transaction cancelled")
        ledgerEntry?.let {
            check(it.customerId == invoice.customerId) {
                "Ledger entry customer does not match invoice customer"
            }
        }
        if (customerBalanceDelta != 0.0) {
            val entry = ledgerEntry
                ?: error("A ledger entry is required when the customer balance changes")
            val expectedBalance = customer.balance + customerBalanceDelta
            check(abs(entry.balanceAfter - expectedBalance) < 0.000001) {
                "Ledger balance does not match the resulting customer balance"
            }
        } else if (ledgerEntry != null) {
            check(abs(ledgerEntry.balanceAfter - customer.balance) < 0.000001) {
                "Ledger balance does not match the unchanged customer balance"
            }
        }

        insertInvoice(invoice)
        if (items.isNotEmpty()) insertInvoiceItems(items)
        if (customerBalanceDelta != 0.0) {
            check(
                adjustCustomerBalance(
                    invoice.customerId,
                    customerBalanceDelta,
                    System.currentTimeMillis()
                ) == 1
            ) { "Customer balance update failed; invoice transaction cancelled" }
        }
        ledgerEntry?.let { insertLedgerEntry(it) }
        insertOutbox(outboxEntry)
        check(advanceInvoiceSequence(settings.nextInvoiceSeq) == 1) {
            "Invoice sequence changed concurrently; transaction cancelled"
        }
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertProducts(products: List<ProductEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertCustomers(customers: List<CustomerEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertSettings(settings: LocalSettingsEntity)

    @Query("SELECT COUNT(*) FROM ProductEntity")
    abstract suspend fun productCount(): Int

    @Query("SELECT COUNT(*) FROM CustomerEntity")
    abstract suspend fun customerCount(): Int

    @Query("SELECT * FROM ProductEntity ORDER BY name")
    abstract suspend fun getProducts(): List<ProductEntity>

    @Query("SELECT * FROM CustomerEntity ORDER BY name")
    abstract suspend fun getCustomers(): List<CustomerEntity>

    @Query("SELECT * FROM InvoiceEntity ORDER BY createdAt DESC")
    abstract suspend fun getInvoices(): List<InvoiceEntity>

    @Query("SELECT * FROM LocalSettingsEntity WHERE id = 1")
    abstract suspend fun getSettings(): LocalSettingsEntity?
}
