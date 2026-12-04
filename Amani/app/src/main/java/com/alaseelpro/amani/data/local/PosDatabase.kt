package com.alaseelpro.amani.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID

@Database(
    entities = [ProductEntity::class, CustomerEntity::class, CustomerLedgerEntity::class, InvoiceEntity::class, InvoiceItemEntity::class, LocalSettingsEntity::class, SyncOutboxEntity::class, BranchEntity::class, SupplierEntity::class, PurchaseEntity::class, PurchaseItemEntity::class, SupplierLedgerEntity::class, ExpenseEntity::class, IssuedReportEntity::class],
    version = 16,
    exportSchema = true
)
abstract class PosDatabase : RoomDatabase() {
    abstract fun posDao(): PosDao

    companion object {
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE CustomerLedgerEntity ADD COLUMN paymentMethod TEXT")
                db.execSQL("ALTER TABLE CustomerLedgerEntity ADD COLUMN note TEXT")
            }
        }

        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN isMainPoint INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN channelId TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN channelMasterKey TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN transportEndpoint TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN transportToken TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN lastSyncAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN storeAddress TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN storeLogoPath TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN printerType TEXT NOT NULL DEFAULT 'BLUETOOTH'")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN printerIp TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN printerPort INTEGER NOT NULL DEFAULT 9100")
            }
        }

        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE ProductEntity ADD COLUMN stockQty INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE ProductEntity ADD COLUMN minStockAlert INTEGER NOT NULL DEFAULT 5")
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS branches (pointCode TEXT NOT NULL PRIMARY KEY, branchName TEXT NOT NULL, isActive INTEGER NOT NULL, lastSyncAt INTEGER NOT NULL, createdAt INTEGER NOT NULL)")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN directServerEnabled INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE InvoiceItemEntity ADD COLUMN productId TEXT")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN lastSyncError TEXT NOT NULL DEFAULT ''")
            }
        }


        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE ProductEntity ADD COLUMN costPrice REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE branches ADD COLUMN allowPurchases INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN canAccessPurchases INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS suppliers (supplierId TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL, balanceOwed REAL NOT NULL, notes TEXT NOT NULL, updatedAt INTEGER NOT NULL)")
                db.execSQL("CREATE TABLE IF NOT EXISTS purchases (purchaseUuid TEXT NOT NULL PRIMARY KEY, purchaseNumber TEXT NOT NULL, pointCode TEXT NOT NULL, supplierInvoiceRef TEXT NOT NULL, supplierId TEXT NOT NULL, supplierName TEXT NOT NULL, paymentMethod TEXT NOT NULL, subtotal REAL NOT NULL, discount REAL NOT NULL, total REAL NOT NULL, createdAt INTEGER NOT NULL, syncStatus TEXT NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_purchases_supplierId ON purchases(supplierId)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_purchases_createdAt ON purchases(createdAt)")
                db.execSQL("CREATE TABLE IF NOT EXISTS purchase_items (itemUuid TEXT NOT NULL PRIMARY KEY, purchaseUuid TEXT NOT NULL, productId TEXT, itemName TEXT NOT NULL, quantity INTEGER NOT NULL, unitCost REAL NOT NULL, lineTotal REAL NOT NULL, FOREIGN KEY(purchaseUuid) REFERENCES purchases(purchaseUuid) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_purchase_items_purchaseUuid ON purchase_items(purchaseUuid)")
                db.execSQL("CREATE TABLE IF NOT EXISTS supplier_ledger (ledgerId TEXT NOT NULL PRIMARY KEY, supplierId TEXT NOT NULL, createdAt INTEGER NOT NULL, description TEXT NOT NULL, creditForSupplier REAL NOT NULL, paidToSupplier REAL NOT NULL, balanceAfter REAL NOT NULL, FOREIGN KEY(supplierId) REFERENCES suppliers(supplierId) ON UPDATE NO ACTION ON DELETE CASCADE)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_supplier_ledger_supplierId ON supplier_ledger(supplierId)")
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE purchases ADD COLUMN invoiceDate INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE purchases ADD COLUMN invoiceImageWebpBase64 TEXT")
                db.execSQL("UPDATE purchases SET invoiceDate = createdAt WHERE invoiceDate = 0")
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE purchases ADD COLUMN invoiceImagePath TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN openingCapital REAL NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE purchase_items ADD COLUMN updateSellingPrice INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE TABLE IF NOT EXISTS expenses (expenseUuid TEXT NOT NULL PRIMARY KEY, expenseRef TEXT NOT NULL, pointCode TEXT NOT NULL, category TEXT NOT NULL, note TEXT NOT NULL, amount REAL NOT NULL, paymentMethod TEXT NOT NULL, createdAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_expenses_createdAt ON expenses(createdAt)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_expenses_pointCode ON expenses(pointCode)")
                db.execSQL("CREATE TABLE IF NOT EXISTS issued_reports (reportRef TEXT NOT NULL PRIMARY KEY, reportType TEXT NOT NULL, title TEXT NOT NULL, branchFilter TEXT NOT NULL, dateFromMs INTEGER NOT NULL, dateToMs INTEGER NOT NULL, summaryAmount REAL NOT NULL, issuedAt INTEGER NOT NULL)")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_issued_reports_issuedAt ON issued_reports(issuedAt)")
            }
        }

        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE InvoiceItemEntity ADD COLUMN unitCostAtSale REAL NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE purchase_items ADD COLUMN sellingPrice REAL NOT NULL DEFAULT 0.0")
            }
        }

        private val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN departmentName TEXT NOT NULL DEFAULT 'إدارة الحسابات'")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN storeEmail TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN storeWebsite TEXT NOT NULL DEFAULT ''")
            }
        }

        private val MIGRATION_15_16 = object : Migration(15, 16) {\n            override fun migrate(db: SupportSQLiteDatabase) {\n                db.execSQL("ALTER TABLE LocalSettingsEntity ADD COLUMN taxRate REAL NOT NULL DEFAULT 15.0")\n            }\n        }\n\n        @Volatile private var INSTANCE: PosDatabase? = null

        fun closeAndResetInstance() {
            synchronized(this) {
                INSTANCE?.close()
                INSTANCE = null
            }
        }

        fun getInstance(context: Context): PosDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(context.applicationContext, PosDatabase::class.java, "arjwan_alkhair_pos.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16)
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        seedInitialData(db)
                    }
                }).build().also { INSTANCE = it }
        }

        private fun seedInitialData(db: SupportSQLiteDatabase) {
            val now = System.currentTimeMillis()
            if (!com.alaseelpro.amani.BuildConfig.IS_BRANCH_APP) {
                listOf(Triple("ماء", "628100000001", 1.0), Triple("قهوة", "628100000002", 8.0), Triple("دفتر", "628100000003", 5.0)).forEach { (name, barcode, price) ->
                    db.execSQL("INSERT INTO ProductEntity (productId, name, barcode, price, isActive, updatedAt, stockQty, minStockAlert, costPrice) VALUES (?, ?, ?, ?, ?, ?, 0, 5, 0)", arrayOf(UUID.randomUUID().toString(), name, barcode, price, 1, now))
                }
                listOf(Triple("عميل نقدي تجريبي", null, 0.0), Triple("عميل آجل تجريبي", "0500000000", 1000.0)).forEach { (name, phone, limit) ->
                    db.execSQL("INSERT INTO CustomerEntity (customerId, name, phone, creditLimit, balance, updatedAt) VALUES (?, ?, ?, ?, ?, ?)", arrayOf(UUID.randomUUID().toString(), name, phone, limit, 0.0, now))
                }
            }
            val initialPoint = if (com.alaseelpro.amani.BuildConfig.IS_BRANCH_APP) "P00" else "P01"
            val initialIsMain = if (com.alaseelpro.amani.BuildConfig.IS_BRANCH_APP) 0 else 1
            db.execSQL(
                "INSERT INTO LocalSettingsEntity (id, pointCode, storeName, storePhone, footerText, paperWidthMm, showQr, isTaxEnabled, printerName, printerMac, nextInvoiceSeq, isMainPoint) VALUES (1, ?, '', '', '', 58, 1, 0, NULL, NULL, 1, ?)",
                arrayOf(initialPoint, initialIsMain)
            )
        }
    }
}
