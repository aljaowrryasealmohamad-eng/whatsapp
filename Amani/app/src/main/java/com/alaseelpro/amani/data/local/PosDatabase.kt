package com.alaseelpro.amani.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.RoomDatabase.Callback
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@Database(
    entities = [
        ProductEntity::class, CustomerEntity::class, CustomerLedgerEntity::class,
        InvoiceEntity::class, InvoiceItemEntity::class, LocalSettingsEntity::class,
        SyncOutboxEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class PosDatabase : RoomDatabase() {
    abstract fun posDao(): PosDao

    companion object {
        @Volatile private var INSTANCE: PosDatabase? = null

        fun getInstance(context: Context): PosDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                PosDatabase::class.java,
                "amani_pos.db"
            ).addCallback(object : Callback() {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    super.onCreate(db)
                    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
                    scope.launch {
                        INSTANCE?.posDao()?.let { dao ->
                            if (dao.productCount() == 0) {
                                dao.insertProducts(
                                    listOf(
                                        ProductEntity(name = "ماء", barcode = "628100000001", price = 1.0),
                                        ProductEntity(name = "قهوة", barcode = "628100000002", price = 8.0),
                                        ProductEntity(name = "دفتر", barcode = "628100000003", price = 5.0)
                                    )
                                )
                            }
                            if (dao.customerCount() == 0) {
                                dao.insertCustomers(
                                    listOf(
                                        CustomerEntity(name = "عميل نقدي تجريبي", phone = null),
                                        CustomerEntity(name = "عميل آجل تجريبي", phone = "0500000000", creditLimit = 1000.0)
                                    )
                                )
                            }
                            dao.insertSettings(LocalSettingsEntity())
                        }
                    }
                }
            }).build().also { INSTANCE = it }
        }
    }
}
