package com.alaseelpro.amani.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.RoomDatabase.Callback
import androidx.sqlite.db.SupportSQLiteDatabase
import java.util.UUID

@Database(
    entities = [
        ProductEntity::class,
        CustomerEntity::class,
        CustomerLedgerEntity::class,
        InvoiceEntity::class,
        InvoiceItemEntity::class,
        LocalSettingsEntity::class,
        SyncOutboxEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class PosDatabase : RoomDatabase() {
    abstract fun posDao(): PosDao

    companion object {
        @Volatile
        private var INSTANCE: PosDatabase? = null

        fun getInstance(context: Context): PosDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                PosDatabase::class.java,
                "arjwan_alkhair_pos.db"
            ).addCallback(object : Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    super.onCreate(db)
                    seedInitialData(db)
                }
            }).build().also { INSTANCE = it }
        }

        private fun seedInitialData(db: SupportSQLiteDatabase) {
            val now = System.currentTimeMillis()

            val products = listOf(
                Triple("ماء", "628100000001", 1.0),
                Triple("قهوة", "628100000002", 8.0),
                Triple("دفتر", "628100000003", 5.0)
            )
            products.forEach { (name, barcode, price) ->
                db.execSQL(
                    "INSERT INTO ProductEntity (productId, name, barcode, price, isActive, updatedAt) VALUES (?, ?, ?, ?, ?, ?)",
                    arrayOf(UUID.randomUUID().toString(), name, barcode, price, 1, now)
                )
            }

            val customers = listOf(
                Triple("عميل نقدي تجريبي", null, 0.0),
                Triple("عميل آجل تجريبي", "0500000000", 1000.0)
            )
            customers.forEach { (name, phone, creditLimit) ->
                db.execSQL(
                    "INSERT INTO CustomerEntity (customerId, name, phone, creditLimit, balance, updatedAt) VALUES (?, ?, ?, ?, ?, ?)",
                    arrayOf(UUID.randomUUID().toString(), name, phone, creditLimit, 0.0, now)
                )
            }

            db.execSQL(
                "INSERT INTO LocalSettingsEntity (id, pointCode, storeName, storePhone, footerText, paperWidthMm, showQr, isTaxEnabled, printerName, printerMac, nextInvoiceSeq) VALUES (1, 'P01', '', '', '', 58, 1, 0, NULL, NULL, 1)"
            )
        }
    }
}
