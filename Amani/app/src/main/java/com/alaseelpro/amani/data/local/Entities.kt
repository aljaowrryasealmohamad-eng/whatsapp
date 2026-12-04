package com.alaseelpro.amani.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.util.UUID

@Entity(indices = [Index("barcode")])
data class ProductEntity(
    @PrimaryKey val productId: String = UUID.randomUUID().toString(),
    val name: String, val barcode: String?, val price: Double,
    val isActive: Boolean = true, val updatedAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0") val stockQty: Int = 0, @ColumnInfo(defaultValue = "5") val minStockAlert: Int = 5,
    @ColumnInfo(defaultValue = "0") val costPrice: Double = 0.0
)

@Entity(indices = [Index("phone")])
data class CustomerEntity(
    @PrimaryKey val customerId: String = UUID.randomUUID().toString(),
    val name: String, val phone: String?, val creditLimit: Double = 0.0,
    val balance: Double = 0.0, val updatedAt: Long = System.currentTimeMillis()
)

@Entity(
    foreignKeys = [ForeignKey(entity = CustomerEntity::class, parentColumns = ["customerId"], childColumns = ["customerId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("customerId"), Index("createdAt")]
)
data class CustomerLedgerEntity(
    @PrimaryKey val ledgerId: String = UUID.randomUUID().toString(),
    val customerId: String, val createdAt: Long = System.currentTimeMillis(),
    val description: String, val debit: Double = 0.0, val credit: Double = 0.0,
    val balanceAfter: Double, val paymentMethod: String? = null, val note: String? = null
)

@Entity(
    foreignKeys = [ForeignKey(entity = CustomerEntity::class, parentColumns = ["customerId"], childColumns = ["customerId"], onDelete = ForeignKey.RESTRICT)],
    indices = [Index("customerId"), Index(value = ["invoiceNumber"], unique = true)]
)
data class InvoiceEntity(
    @PrimaryKey val invoiceUuid: String = UUID.randomUUID().toString(),
    val invoiceNumber: String, val pointCode: String = "P01", val customerId: String,
    val customerName: String, val customerPhone: String?, val paymentMethod: String,
    val subtotal: Double, val discount: Double, val taxRate: Double = 0.0,
    val taxAmount: Double = 0.0, val total: Double, val qrPayload: String?,
    val createdAt: Long = System.currentTimeMillis(), val syncStatus: String = "PENDING"
)

@Entity(
    foreignKeys = [ForeignKey(entity = InvoiceEntity::class, parentColumns = ["invoiceUuid"], childColumns = ["invoiceUuid"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("invoiceUuid")]
)
data class InvoiceItemEntity(
    @PrimaryKey val itemUuid: String = UUID.randomUUID().toString(),
    val invoiceUuid: String, val itemName: String, val quantity: Double,
    val unitPrice: Double, val lineTotal: Double, val productId: String? = null,
    @ColumnInfo(defaultValue = "0") val unitCostAtSale: Double = 0.0
)

@Entity
data class LocalSettingsEntity(
    @PrimaryKey val id: Int = 1, val pointCode: String = "P01",
    val storeName: String = "", val storePhone: String = "", val footerText: String = "",
    val paperWidthMm: Int = 58, val showQr: Boolean = true, val isTaxEnabled: Boolean = false,\n    @ColumnInfo(defaultValue = "15.0") val taxRate: Double = 15.0,
    val printerName: String? = null, val printerMac: String? = null, val nextInvoiceSeq: Long = 1,
    @ColumnInfo(defaultValue = "1") val isMainPoint: Boolean = true,
    @ColumnInfo(defaultValue = "''") val channelId: String = "",
    @ColumnInfo(defaultValue = "''") val channelMasterKey: String = "",
    @ColumnInfo(defaultValue = "''") val transportEndpoint: String = "",
    @ColumnInfo(defaultValue = "''") val transportToken: String = "",
    @ColumnInfo(defaultValue = "0") val lastSyncAt: Long = 0L,
    @ColumnInfo(defaultValue = "''") val lastSyncError: String = "",
    @ColumnInfo(defaultValue = "''") val storeAddress: String = "",
    @ColumnInfo(defaultValue = "''") val storeLogoPath: String = "",
    @ColumnInfo(defaultValue = "'BLUETOOTH'") val printerType: String = "BLUETOOTH",
    @ColumnInfo(defaultValue = "''") val printerIp: String = "",
    @ColumnInfo(defaultValue = "9100") val printerPort: Int = 9100,
    @ColumnInfo(defaultValue = "0") val directServerEnabled: Boolean = false,
    @ColumnInfo(defaultValue = "0") val canAccessPurchases: Boolean = false,
    @ColumnInfo(defaultValue = "0") val openingCapital: Double = 0.0,
    @ColumnInfo(defaultValue = "'إدارة الحسابات'") val departmentName: String = "إدارة الحسابات",
    @ColumnInfo(defaultValue = "''") val storeEmail: String = "",
    @ColumnInfo(defaultValue = "''") val storeWebsite: String = ""
) {
    companion object {
        const val PRINTER_TYPE_BLUETOOTH = "BLUETOOTH"
        const val PRINTER_TYPE_WIFI = "WIFI"
        const val PRINTER_TYPE_WIFI_DIRECT = "WIFI_DIRECT"
        const val PRINTER_TYPE_SYSTEM_PRINT = "SYSTEM_PRINT"

        const val PAPER_WIDTH_58_MM = 58
        const val PAPER_WIDTH_80_MM = 80
        const val PAPER_WIDTH_A4_MM = 210
    }
}

@Entity(indices = [Index("status"), Index("createdAt")])
data class SyncOutboxEntity(
    @PrimaryKey val outboxId: String = UUID.randomUUID().toString(),
    val entityType: String, val entityUuid: String, val payloadJson: String,
    val status: String = "PENDING", val retryCount: Int = 0,
    val createdAt: Long = System.currentTimeMillis()
)


@Entity(tableName = "branches")
data class BranchEntity(
    @PrimaryKey val pointCode: String,
    val branchName: String,
    val isActive: Boolean = true,
    val lastSyncAt: Long = 0L,
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(defaultValue = "0") val allowPurchases: Boolean = false
)


@Entity(tableName = "suppliers")
data class SupplierEntity(
    @PrimaryKey val supplierId: String = UUID.randomUUID().toString(),
    val name: String,
    val phone: String = "",
    val balanceOwed: Double = 0.0,
    val notes: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "purchases", indices = [Index("supplierId"), Index("createdAt")])
data class PurchaseEntity(
    @PrimaryKey val purchaseUuid: String = UUID.randomUUID().toString(),
    val purchaseNumber: String,
    val pointCode: String = "P01",
    val supplierInvoiceRef: String = "",
    val supplierId: String,
    val supplierName: String,
    val paymentMethod: String,
    val subtotal: Double,
    val discount: Double = 0.0,
    val total: Double,
    val createdAt: Long = System.currentTimeMillis(),
    val syncStatus: String = "SYNCED",
    @ColumnInfo(defaultValue = "0") val invoiceDate: Long = createdAt,
    val invoiceImageWebpBase64: String? = null,
    @ColumnInfo(defaultValue = "''") val invoiceImagePath: String = ""
)

@Entity(
    tableName = "purchase_items",
    foreignKeys = [ForeignKey(entity = PurchaseEntity::class, parentColumns = ["purchaseUuid"], childColumns = ["purchaseUuid"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("purchaseUuid")]
)
data class PurchaseItemEntity(
    @PrimaryKey val itemUuid: String = UUID.randomUUID().toString(),
    val purchaseUuid: String,
    val productId: String? = null,
    val itemName: String,
    val quantity: Int,
    val unitCost: Double,
    val lineTotal: Double,
    @ColumnInfo(defaultValue = "0") val updateSellingPrice: Boolean = false,
    @ColumnInfo(defaultValue = "0.0") val sellingPrice: Double = 0.0
)

@Entity(
    tableName = "supplier_ledger",
    foreignKeys = [ForeignKey(entity = SupplierEntity::class, parentColumns = ["supplierId"], childColumns = ["supplierId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("supplierId")]
)
data class SupplierLedgerEntity(
    @PrimaryKey val ledgerId: String = UUID.randomUUID().toString(),
    val supplierId: String,
    val createdAt: Long = System.currentTimeMillis(),
    val description: String,
    val creditForSupplier: Double = 0.0,
    val paidToSupplier: Double = 0.0,
    val balanceAfter: Double
)


@Entity(tableName = "expenses", indices = [Index("createdAt"), Index("pointCode")])
data class ExpenseEntity(
    @PrimaryKey val expenseUuid: String = UUID.randomUUID().toString(),
    val expenseRef: String,
    val pointCode: String = "P01",
    val category: String,
    val note: String,
    val amount: Double,
    val paymentMethod: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(tableName = "issued_reports", indices = [Index("issuedAt")])
data class IssuedReportEntity(
    @PrimaryKey val reportRef: String,
    val reportType: String,
    val title: String,
    val branchFilter: String,
    val dateFromMs: Long,
    val dateToMs: Long,
    val summaryAmount: Double,
    val issuedAt: Long = System.currentTimeMillis()
)
