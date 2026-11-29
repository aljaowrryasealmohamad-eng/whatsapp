package com.alaseelpro.amani.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID

@Database(
    entities = [ProductEntity::class, CustomerEntity::class, CustomerLedgerEntity::class, InvoiceEntity::class, InvoiceItemEntity::class, LocalSettingsEntity::class, SyncOutboxEntity::class],
    version = 2,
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

        @Volatile private var INSTANCE: PosDatabase? = null

        fun getInstance(context: Context): PosDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(context.applicationContext, PosDatabase::class.java, "arjwan_alkhair_pos.db")
                .addMigrations(MIGRATION_1_2)
                .addCallback(object : RoomDatabase.Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        seedInitialData(db)
                    }
                }).build().also { INSTANCE = it }
        }

        private fun seedInitialData(db: SupportSQLiteDatabase) {
            val now = System.currentTimeMillis()
            listOf(Triple("ماء", "628100000001", 1.0), Triple("قهوة", "628100000002", 8.0), Triple("دفتر", "628100000003", 5.0)).forEach { (name, barcode, price) ->
                db.execSQL("INSERT INTO ProductEntity (productId, name, barcode, price, isActive, updatedAt) VALUES (?, ?, ?, ?, ?, ?)", arrayOf(UUID.randomUUID().toString(), name, barcode, price, 1, now))
            }
            listOf(Triple("عميل نقدي تجريبي", null, 0.0), Triple("عميل آجل تجريبي", "0500000000", 1000.0)).forEach { (name, phone, limit) ->
                db.execSQL("INSERT INTO CustomerEntity (customerId, name, phone, creditLimit, balance, updatedAt) VALUES (?, ?, ?, ?, ?, ?)", arrayOf(UUID.randomUUID().toString(), name, phone, limit, 0.0, now))
            }
            db.execSQL("INSERT INTO LocalSettingsEntity (id, pointCode, storeName, storePhone, footerText, paperWidthMm, showQr, isTaxEnabled, printerName, printerMac, nextInvoiceSeq) VALUES (1, 'P01', '', '', '', 58, 1, 0, NULL, NULL, 1)")
        }
    }
}
