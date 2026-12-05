package com.alaseelpro.amani.windows

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.sql.Connection
import java.sql.DriverManager
import java.sql.ResultSet
import java.sql.Statement
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Windows SQLite store deliberately mirrors Room database version 16.
 * Table names follow the actual @Entity names in Android Entities.kt:
 * Room's default table names are ProductEntity, CustomerEntity, etc.
 */
internal class WindowsPosDatabase private constructor(val file: Path) : AutoCloseable {
    private val lock = ReentrantLock()
    private var connection: Connection = DriverManager.getConnection("jdbc:sqlite:${file.toAbsolutePath()}")

    init {
        connection.createStatement().use { it.execute("PRAGMA foreign_keys=ON") }
        verifyOrCreateSchema()
    }

    override fun close() = lock.withLock {
        runCatching { connection.createStatement().use { it.execute("PRAGMA wal_checkpoint(FULL)") } }
        connection.close()
    }

    fun <T> read(block: (Connection) -> T): T = lock.withLock {
        check(!connection.isClosed) { "Database is closed" }
        block(connection)
    }

    fun <T> transaction(block: (Connection) -> T): T = lock.withLock {
        check(!connection.isClosed) { "Database is closed" }
        val oldAutoCommit = connection.autoCommit
        connection.autoCommit = false
        try {
            val result = block(connection)
            connection.commit()
            result
        } catch (error: Throwable) {
            runCatching { connection.rollback() }
            throw error
        } finally {
            connection.autoCommit = oldAutoCommit
        }
    }

    fun exportTo(destination: Path) = lock.withLock {
        require(destination.toAbsolutePath() != file.toAbsolutePath()) { "Export destination is the active database" }
        Files.createDirectories(destination.toAbsolutePath().parent)
        val target = destination.toAbsolutePath()
        val temporary = target.resolveSibling(target.fileName.toString() + ".tmp")
        Files.deleteIfExists(temporary)
        connection.createStatement().use { statement ->
            statement.execute("PRAGMA wal_checkpoint(FULL)")
            statement.execute("VACUUM INTO '${temporary.toString().replace("'", "''")}'")
        }
        validateDatabase(temporary, requireIdentity = true)
        runCatching {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }.getOrElse {
            Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING)
        }
    }

    fun importFrom(source: Path): Unit = lock.withLock {
        require(Files.isRegularFile(source)) { "ملف قاعدة البيانات غير موجود" }
        validateDatabase(source, requireIdentity = true)
        connection.createStatement().use { it.execute("PRAGMA wal_checkpoint(FULL)") }
        connection.close()
        Files.deleteIfExists(file.resolveSibling(file.fileName.toString() + "-wal"))
        Files.deleteIfExists(file.resolveSibling(file.fileName.toString() + "-shm"))
        val backup = file.resolveSibling(file.fileName.toString() + ".before-restore")
        if (Files.exists(file)) Files.copy(file, backup, StandardCopyOption.REPLACE_EXISTING)
        try {
            Files.copy(source, file, StandardCopyOption.REPLACE_EXISTING)
            connection = DriverManager.getConnection("jdbc:sqlite:${file.toAbsolutePath()}")
            connection.createStatement().use { it.execute("PRAGMA foreign_keys=ON") }
            validateConnection(connection, requireIdentity = true)
            validateRole(connection)
        } catch (error: Throwable) {
            runCatching { if (!connection.isClosed) connection.close() }
            if (Files.exists(backup)) {
                Files.copy(backup, file, StandardCopyOption.REPLACE_EXISTING)
                connection = DriverManager.getConnection("jdbc:sqlite:${file.toAbsolutePath()}")
                connection.createStatement().use { it.execute("PRAGMA foreign_keys=ON") }
            }
            throw error
        }
    }

    fun queryRows(sql: String, bind: (java.sql.PreparedStatement) -> Unit = {}): List<Map<String, Any?>> =
        read { conn ->
            conn.prepareStatement(sql).use { statement ->
                bind(statement)
                statement.executeQuery().use { rs -> rs.toRows() }
            }
        }

    private fun verifyOrCreateSchema() = lock.withLock {
        val version = connection.createStatement().use { st ->
            st.executeQuery("PRAGMA user_version").use { rs -> if (rs.next()) rs.getInt(1) else 0 }
        }
        if (version == 0) {
            require(RoleConfig.ROOM_SCHEMA_IDENTITY_HASH.matches(Regex("[0-9a-fA-F]{32,64}"))) {
                "Windows build is missing the Android Room schema identity hash"
            }
            connection.autoCommit = false
            try {
                schemaStatements().forEach { sql -> connection.createStatement().use { it.execute(sql) } }
                connection.createStatement().use {
                    it.execute("CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)")
                }
                connection.prepareStatement(
                    "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES (42, ?)"
                ).use { ps ->
                    ps.setString(1, RoleConfig.ROOM_SCHEMA_IDENTITY_HASH)
                    ps.executeUpdate()
                }
                connection.createStatement().use { it.execute("PRAGMA user_version=16") }
                connection.commit()
            } catch (error: Throwable) {
                connection.rollback()
                throw error
            } finally {
                connection.autoCommit = true
            }
        }
        validateConnection(connection, requireIdentity = true)
        val settingsCount = connection.createStatement().use { st ->
            st.executeQuery("SELECT COUNT(*) FROM LocalSettingsEntity").use { rs -> rs.next(); rs.getInt(1) }
        }
        if (settingsCount == 0) {
            val pointCode = if (RoleConfig.IS_BRANCH_APP) "P00" else "P01"
            val mainFlag = if (RoleConfig.IS_BRANCH_APP) 0 else 1
            connection.prepareStatement(
                """INSERT INTO LocalSettingsEntity
                   (id, pointCode, storeName, storePhone, footerText, paperWidthMm, showQr,
                    isTaxEnabled, printerName, printerMac, nextInvoiceSeq, isMainPoint)
                   VALUES (1, ?, '', '', '', 58, 1, 0, NULL, NULL, 1, ?)"""
            ).use { ps -> ps.setString(1, pointCode); ps.setInt(2, mainFlag); ps.executeUpdate() }
        }
        if (!RoleConfig.IS_BRANCH_APP) {
            val productCount = connection.createStatement().use { st ->
                st.executeQuery("SELECT COUNT(*) FROM ProductEntity").use { rs -> rs.next(); rs.getInt(1) }
            }
            if (productCount == 0) {
                val now = System.currentTimeMillis()
                listOf(
                    Triple("ماء", "628100000001", 1.0),
                    Triple("قهوة", "628100000002", 8.0),
                    Triple("دفتر", "628100000003", 5.0)
                ).forEach { (name, barcode, price) ->
                    connection.prepareStatement(
                        """INSERT INTO ProductEntity
                           (productId,name,barcode,price,isActive,updatedAt,stockQty,minStockAlert,costPrice)
                           VALUES(?,?,?,?,1,?,0,5,0)"""
                    ).use { ps ->
                        ps.setString(1, java.util.UUID.randomUUID().toString())
                        ps.setString(2, name); ps.setString(3, barcode); ps.setDouble(4, price)
                        ps.setLong(5, now); ps.executeUpdate()
                    }
                }
            }
            val customerCount = connection.createStatement().use { st ->
                st.executeQuery("SELECT COUNT(*) FROM CustomerEntity").use { rs -> rs.next(); rs.getInt(1) }
            }
            if (customerCount == 0) {
                val now = System.currentTimeMillis()
                listOf(
                    Triple("عميل نقدي تجريبي", null as String?, 0.0),
                    Triple("عميل آجل تجريبي", "0500000000", 1000.0)
                ).forEach { (name, phone, creditLimit) ->
                    connection.prepareStatement(
                        """INSERT INTO CustomerEntity
                           (customerId,name,phone,creditLimit,balance,updatedAt) VALUES(?,?,?,?,0,?)"""
                    ).use { ps ->
                        ps.setString(1, java.util.UUID.randomUUID().toString())
                        ps.setString(2, name)
                        if (phone == null) ps.setNull(3, java.sql.Types.VARCHAR) else ps.setString(3, phone)
                        ps.setDouble(4, creditLimit); ps.setLong(5, now); ps.executeUpdate()
                    }
                }
            }
        }
    }

    companion object {
        private fun schemaStatements(): List<String> {
            val generatedRoomSchema = WindowsPosDatabase::class.java.getResourceAsStream("/room-v16-schema.sql")
            if (generatedRoomSchema != null) {
                val statements = generatedRoomSchema.bufferedReader(Charsets.UTF_8).useLines { lines ->
                    lines.map(String::trim).filter { it.isNotEmpty() }.toList()
                }
                require(statements.any { it.contains("ProductEntity") } &&
                    statements.any { it.contains("LocalSettingsEntity") }) {
                    "Generated Android Room schema resource is incomplete"
                }
                return statements
            }
            return SCHEMA
        }

        private val SCHEMA = listOf(
            """CREATE TABLE IF NOT EXISTS ProductEntity (
                productId TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, barcode TEXT, price REAL NOT NULL,
                isActive INTEGER NOT NULL, updatedAt INTEGER NOT NULL, stockQty INTEGER NOT NULL DEFAULT 0,
                minStockAlert INTEGER NOT NULL DEFAULT 5, costPrice REAL NOT NULL DEFAULT 0
            )""",
            """CREATE TABLE IF NOT EXISTS CustomerEntity (
                customerId TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, phone TEXT, creditLimit REAL NOT NULL,
                balance REAL NOT NULL, updatedAt INTEGER NOT NULL
            )""",
            """CREATE TABLE IF NOT EXISTS CustomerLedgerEntity (
                ledgerId TEXT NOT NULL PRIMARY KEY, customerId TEXT NOT NULL, createdAt INTEGER NOT NULL,
                description TEXT NOT NULL, debit REAL NOT NULL, credit REAL NOT NULL, balanceAfter REAL NOT NULL,
                paymentMethod TEXT, note TEXT,
                FOREIGN KEY(customerId) REFERENCES CustomerEntity(customerId) ON UPDATE NO ACTION ON DELETE CASCADE
            )""",
            """CREATE TABLE IF NOT EXISTS InvoiceEntity (
                invoiceUuid TEXT NOT NULL PRIMARY KEY, invoiceNumber TEXT NOT NULL, pointCode TEXT NOT NULL,
                customerId TEXT NOT NULL, customerName TEXT NOT NULL, customerPhone TEXT, paymentMethod TEXT NOT NULL,
                subtotal REAL NOT NULL, discount REAL NOT NULL, taxRate REAL NOT NULL, taxAmount REAL NOT NULL,
                total REAL NOT NULL, qrPayload TEXT, createdAt INTEGER NOT NULL, syncStatus TEXT NOT NULL,
                FOREIGN KEY(customerId) REFERENCES CustomerEntity(customerId) ON UPDATE NO ACTION ON DELETE RESTRICT
            )""",
            """CREATE TABLE IF NOT EXISTS InvoiceItemEntity (
                itemUuid TEXT NOT NULL PRIMARY KEY, invoiceUuid TEXT NOT NULL, itemName TEXT NOT NULL,
                quantity REAL NOT NULL, unitPrice REAL NOT NULL, lineTotal REAL NOT NULL, productId TEXT,
                unitCostAtSale REAL NOT NULL DEFAULT 0,
                FOREIGN KEY(invoiceUuid) REFERENCES InvoiceEntity(invoiceUuid) ON UPDATE NO ACTION ON DELETE CASCADE
            )""",
            """CREATE TABLE IF NOT EXISTS LocalSettingsEntity (
                id INTEGER NOT NULL PRIMARY KEY, pointCode TEXT NOT NULL, storeName TEXT NOT NULL,
                storePhone TEXT NOT NULL, footerText TEXT NOT NULL, paperWidthMm INTEGER NOT NULL,
                showQr INTEGER NOT NULL, isTaxEnabled INTEGER NOT NULL, taxRate REAL NOT NULL DEFAULT 15.0,
                printerName TEXT, printerMac TEXT, nextInvoiceSeq INTEGER NOT NULL,
                isMainPoint INTEGER NOT NULL DEFAULT 1, channelId TEXT NOT NULL DEFAULT '',
                channelMasterKey TEXT NOT NULL DEFAULT '', transportEndpoint TEXT NOT NULL DEFAULT '',
                transportToken TEXT NOT NULL DEFAULT '', lastSyncAt INTEGER NOT NULL DEFAULT 0,
                lastSyncError TEXT NOT NULL DEFAULT '', storeAddress TEXT NOT NULL DEFAULT '',
                storeLogoPath TEXT NOT NULL DEFAULT '', printerType TEXT NOT NULL DEFAULT 'BLUETOOTH',
                printerIp TEXT NOT NULL DEFAULT '', printerPort INTEGER NOT NULL DEFAULT 9100,
                directServerEnabled INTEGER NOT NULL DEFAULT 0, canAccessPurchases INTEGER NOT NULL DEFAULT 0,
                openingCapital REAL NOT NULL DEFAULT 0, departmentName TEXT NOT NULL DEFAULT 'إدارة الحسابات',
                storeEmail TEXT NOT NULL DEFAULT '', storeWebsite TEXT NOT NULL DEFAULT ''
            )""",
            """CREATE TABLE IF NOT EXISTS SyncOutboxEntity (
                outboxId TEXT NOT NULL PRIMARY KEY, entityType TEXT NOT NULL, entityUuid TEXT NOT NULL,
                payloadJson TEXT NOT NULL, status TEXT NOT NULL, retryCount INTEGER NOT NULL, createdAt INTEGER NOT NULL
            )""",
            """CREATE TABLE IF NOT EXISTS branches (
                pointCode TEXT NOT NULL PRIMARY KEY, branchName TEXT NOT NULL, isActive INTEGER NOT NULL,
                lastSyncAt INTEGER NOT NULL, createdAt INTEGER NOT NULL, allowPurchases INTEGER NOT NULL DEFAULT 0
            )""",
            """CREATE TABLE IF NOT EXISTS suppliers (
                supplierId TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL, phone TEXT NOT NULL,
                balanceOwed REAL NOT NULL, notes TEXT NOT NULL, updatedAt INTEGER NOT NULL
            )""",
            """CREATE TABLE IF NOT EXISTS purchases (
                purchaseUuid TEXT NOT NULL PRIMARY KEY, purchaseNumber TEXT NOT NULL, pointCode TEXT NOT NULL,
                supplierInvoiceRef TEXT NOT NULL, supplierId TEXT NOT NULL, supplierName TEXT NOT NULL,
                paymentMethod TEXT NOT NULL, subtotal REAL NOT NULL, discount REAL NOT NULL, total REAL NOT NULL,
                createdAt INTEGER NOT NULL, syncStatus TEXT NOT NULL, invoiceDate INTEGER NOT NULL DEFAULT 0,
                invoiceImageWebpBase64 TEXT, invoiceImagePath TEXT NOT NULL DEFAULT ''
            )""",
            """CREATE TABLE IF NOT EXISTS purchase_items (
                itemUuid TEXT NOT NULL PRIMARY KEY, purchaseUuid TEXT NOT NULL, productId TEXT, itemName TEXT NOT NULL,
                quantity INTEGER NOT NULL, unitCost REAL NOT NULL, lineTotal REAL NOT NULL,
                updateSellingPrice INTEGER NOT NULL DEFAULT 0, sellingPrice REAL NOT NULL DEFAULT 0.0,
                FOREIGN KEY(purchaseUuid) REFERENCES purchases(purchaseUuid) ON UPDATE NO ACTION ON DELETE CASCADE
            )""",
            """CREATE TABLE IF NOT EXISTS supplier_ledger (
                ledgerId TEXT NOT NULL PRIMARY KEY, supplierId TEXT NOT NULL, createdAt INTEGER NOT NULL,
                description TEXT NOT NULL, creditForSupplier REAL NOT NULL, paidToSupplier REAL NOT NULL,
                balanceAfter REAL NOT NULL,
                FOREIGN KEY(supplierId) REFERENCES suppliers(supplierId) ON UPDATE NO ACTION ON DELETE CASCADE
            )""",
            """CREATE TABLE IF NOT EXISTS expenses (
                expenseUuid TEXT NOT NULL PRIMARY KEY, expenseRef TEXT NOT NULL, pointCode TEXT NOT NULL,
                category TEXT NOT NULL, note TEXT NOT NULL, amount REAL NOT NULL, paymentMethod TEXT NOT NULL,
                createdAt INTEGER NOT NULL
            )""",
            """CREATE TABLE IF NOT EXISTS issued_reports (
                reportRef TEXT NOT NULL PRIMARY KEY, reportType TEXT NOT NULL, title TEXT NOT NULL,
                branchFilter TEXT NOT NULL, dateFromMs INTEGER NOT NULL, dateToMs INTEGER NOT NULL,
                summaryAmount REAL NOT NULL, issuedAt INTEGER NOT NULL
            )""",
            "CREATE INDEX IF NOT EXISTS index_ProductEntity_barcode ON ProductEntity(barcode)",
            "CREATE INDEX IF NOT EXISTS index_CustomerEntity_phone ON CustomerEntity(phone)",
            "CREATE INDEX IF NOT EXISTS index_CustomerLedgerEntity_customerId ON CustomerLedgerEntity(customerId)",
            "CREATE INDEX IF NOT EXISTS index_CustomerLedgerEntity_createdAt ON CustomerLedgerEntity(createdAt)",
            "CREATE INDEX IF NOT EXISTS index_InvoiceEntity_customerId ON InvoiceEntity(customerId)",
            "CREATE UNIQUE INDEX IF NOT EXISTS index_InvoiceEntity_invoiceNumber ON InvoiceEntity(invoiceNumber)",
            "CREATE INDEX IF NOT EXISTS index_InvoiceItemEntity_invoiceUuid ON InvoiceItemEntity(invoiceUuid)",
            "CREATE INDEX IF NOT EXISTS index_SyncOutboxEntity_status ON SyncOutboxEntity(status)",
            "CREATE INDEX IF NOT EXISTS index_SyncOutboxEntity_createdAt ON SyncOutboxEntity(createdAt)",
            "CREATE INDEX IF NOT EXISTS index_purchases_supplierId ON purchases(supplierId)",
            "CREATE INDEX IF NOT EXISTS index_purchases_createdAt ON purchases(createdAt)",
            "CREATE INDEX IF NOT EXISTS index_purchase_items_purchaseUuid ON purchase_items(purchaseUuid)",
            "CREATE INDEX IF NOT EXISTS index_supplier_ledger_supplierId ON supplier_ledger(supplierId)",
            "CREATE INDEX IF NOT EXISTS index_expenses_createdAt ON expenses(createdAt)",
            "CREATE INDEX IF NOT EXISTS index_expenses_pointCode ON expenses(pointCode)",
            "CREATE INDEX IF NOT EXISTS index_issued_reports_issuedAt ON issued_reports(issuedAt)",
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY, identity_hash TEXT)"
        )

        fun open(): WindowsPosDatabase {
            val documents = Path.of(System.getProperty("user.home"), "Documents", "ArjwanAlkhair")
            Files.createDirectories(documents)
            val fileName = if (RoleConfig.IS_BRANCH_APP) "arjwan_branch.db" else "arjwan_master.db"
            return openAt(documents.resolve(fileName))
        }

        internal fun openAt(file: Path): WindowsPosDatabase {
            Class.forName("org.sqlite.JDBC")
            Files.createDirectories(file.toAbsolutePath().parent)
            return WindowsPosDatabase(file.toAbsolutePath())
        }

        private fun validateDatabase(path: Path, requireIdentity: Boolean) {
            DriverManager.getConnection("jdbc:sqlite:${path.toAbsolutePath()}").use { conn ->
                validateConnection(conn, requireIdentity)
                validateRole(conn)
            }
        }

        private fun validateRole(conn: Connection) {
            val isMain = conn.createStatement().use { st ->
                st.executeQuery("SELECT isMainPoint FROM LocalSettingsEntity WHERE id=1").use { rs ->
                    require(rs.next()) { "LocalSettingsEntity row 1 is missing" }
                    rs.getInt(1) == 1
                }
            }
            require(isMain != RoleConfig.IS_BRANCH_APP) {
                "قاعدة البيانات تخص دوراً مختلفاً عن نسخة Windows الحالية"
            }
        }

        private fun validateConnection(conn: Connection, requireIdentity: Boolean) {
            val integrity = conn.createStatement().use { st ->
                st.executeQuery("PRAGMA quick_check").use { rs -> if (rs.next()) rs.getString(1) else "missing" }
            }
            require(integrity == "ok") { "SQLite integrity check failed: $integrity" }
            val version = conn.createStatement().use { st ->
                st.executeQuery("PRAGMA user_version").use { rs -> if (rs.next()) rs.getInt(1) else 0 }
            }
            require(version == 16) { "Unsupported Room database version: $version (expected 16)" }
            if (requireIdentity) {
                val hash = conn.createStatement().use { st ->
                    st.executeQuery("SELECT identity_hash FROM room_master_table WHERE id=42").use { rs ->
                        if (rs.next()) rs.getString(1) else null
                    }
                }
                require(hash == RoleConfig.ROOM_SCHEMA_IDENTITY_HASH) {
                    "Database Room identity hash does not match this Android build"
                }
            }
        }

        private fun ResultSet.toRows(): List<Map<String, Any?>> {
            val rows = mutableListOf<Map<String, Any?>>()
            val meta = metaData
            while (next()) {
                rows += (1..meta.columnCount).associate { index ->
                    meta.getColumnLabel(index) to getObject(index)
                }
            }
            return rows
        }
    }
}
