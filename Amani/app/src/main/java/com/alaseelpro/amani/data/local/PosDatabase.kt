package com.alaseelpro.amani.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID

@Database(
    entities = [ProductEntity::class, CustomerEntity::class, CustomerLedgerEntity::class, InvoiceEntity::class, InvoiceItemEntity::class, LocalSettingsEntity::class, SyncOutboxEntity::class, BranchEntity::class],
    version = 8,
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

        @Volatile private var INSTANCE: PosDatabase? = null

        fun getInstance(context: Context): PosDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(context.applicationContext, PosDatabase::class.java, "arjwan_alkhair_pos.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8)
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
                    db.execSQL("INSERT INTO ProductEntity (productId, name, barcode, price, isActive, updatedAt, stockQty, minStockAlert) VALUES (?, ?, ?, ?, ?, ?, 0, 5)", arrayOf(UUID.randomUUID().toString(), name, barcode, price, 1, now))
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
