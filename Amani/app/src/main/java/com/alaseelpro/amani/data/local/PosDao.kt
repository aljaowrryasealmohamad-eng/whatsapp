package com.alaseelpro.amani.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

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

    @Query("UPDATE CustomerEntity SET balance = balance + :delta, updatedAt = :updatedAt WHERE customerId = :customerId")
    abstract suspend fun adjustCustomerBalance(customerId: String, delta: Double, updatedAt: Long): Int

    @Transaction
    open suspend fun saveInvoiceAtomically(
        invoice: InvoiceEntity,
        items: List<InvoiceItemEntity>,
        ledgerEntry: CustomerLedgerEntity?,
        outboxEntry: SyncOutboxEntity,
        customerBalanceDelta: Double
    ) {
        insertInvoice(invoice)
        if (items.isNotEmpty()) insertInvoiceItems(items)
        if (customerBalanceDelta != 0.0) {
            check(adjustCustomerBalance(invoice.customerId, customerBalanceDelta, System.currentTimeMillis()) == 1) {
                "Customer not found; invoice transaction cancelled"
            }
        }
        ledgerEntry?.let { insertLedgerEntry(it) }
        insertOutbox(outboxEntry)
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
