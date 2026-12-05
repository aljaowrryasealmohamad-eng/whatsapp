package com.alaseelpro.amani.windows

import java.util.Base64
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.Test

class ChannelCompatibilityTest {
    @Test
    fun aes256GcmRoundTripUsesAndroidAadContract() {
        val key = AesGcmCrypto.generateChannelKeyBase64()
        assertEquals(32, Base64.getDecoder().decode(key).size)
        val aad = "CH-12345678|P02|P01|packet-001"
        val (iv, encrypted) = AesGcmCrypto.encrypt("""{"type":"HEARTBEAT","value":"أرجوان"}""", key, aad)
        assertEquals(12, Base64.getDecoder().decode(iv).size)
        assertEquals("""{"type":"HEARTBEAT","value":"أرجوان"}""", AesGcmCrypto.decrypt(encrypted, iv, key, aad))
        assertThrows(Exception::class.java) {
            AesGcmCrypto.decrypt(encrypted, iv, key, "$aad|tampered")
        }
    }

    @Test
    fun decryptsPublishedAes256GcmKnownAnswerVector() {
        val key = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
        val iv = "AAAAAAAAAAAAAAAA"
        val tag = "Uw+K+8dFNrm pY7TxxMtziw==".replace(" ", "")
        assertEquals("", AesGcmCrypto.decrypt(tag, iv, key, ""))
    }

    @Test
    fun pairingCodeMatchesPoslinkBase64Format() {
        val key = AesGcmCrypto.generateChannelKeyBase64()
        val token = PairingCode.generateTransportToken()
        val code = PairingCode.create("CH-ABC12345", "P02", "فرع الاختبار", key, "http://192.168.1.5:8765/", token)
        assertTrue(code.startsWith("POSLINK://"))
        val parsed = PairingCode.parse(code)
        assertNotNull(parsed)
        assertEquals("CH-ABC12345", parsed!!.channelId)
        assertEquals("P02", parsed.assignedPointCode)
        assertEquals(key, parsed.masterKeyBase64)
        assertEquals(token, parsed.transportToken)
        assertFalse(token.contains("="))
    }
    @Test
    fun directServerPingSnapshotPermissionsAndRoomDatabaseTransfer() {
        if (RoleConfig.IS_BRANCH_APP) return
        val temp = java.nio.file.Files.createTempDirectory("amani-windows-channel-test")
        val database = WindowsPosDatabase.openAt(temp.resolve("main.db"))
        val scope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
        )
        val repository = WindowsPosRepository(database)
        val server = WindowsDirectMainPointServer(repository, scope, 0)
        try {
            val roomTables = database.queryRows("SELECT name FROM sqlite_master WHERE type='table'")
                .map { it["name"].toString() }.toSet()
            assertTrue(
                setOf(
                    "ProductEntity", "CustomerEntity", "CustomerLedgerEntity", "InvoiceEntity",
                    "InvoiceItemEntity", "LocalSettingsEntity", "SyncOutboxEntity", "branches",
                    "suppliers", "purchases", "purchase_items", "supplier_ledger", "expenses",
                    "issued_reports", "room_master_table"
                ).all { it in roomTables }
            )
            val productColumns = database.queryRows("PRAGMA table_info('ProductEntity')")
                .map { it["name"].toString() }.toSet()
            assertTrue("costPrice" in productColumns && "price" in productColumns)
            val roomHash = database.queryRows("SELECT identity_hash FROM room_master_table WHERE id=42")
                .single()["identity_hash"].toString()
            assertEquals(RoleConfig.ROOM_SCHEMA_IDENTITY_HASH, roomHash)

            repository.configureMainChannel("http://127.0.0.1:8765/")
            database.transaction { connection ->
                connection.prepareStatement(
                    """INSERT INTO ProductEntity
                       (productId,name,barcode,price,isActive,updatedAt,stockQty,minStockAlert,costPrice)
                       VALUES('product-test','منتج اختبار','12345',20.0,1,1000,7,2,12.5)"""
                ).use { it.executeUpdate() }
                connection.prepareStatement(
                    """INSERT INTO suppliers(supplierId,name,phone,balanceOwed,notes,updatedAt)
                       VALUES('supplier-test','مورد اختبار','0500000000',0.0,'',1000)"""
                ).use { it.executeUpdate() }
            }
            repository.registerBranch("P02", "فرع بلا مشتريات", false)
            repository.registerBranch("P03", "فرع بصلاحية مشتريات", true)
            server.start()
            val endpoint = "http://127.0.0.1:${server.boundPort}/"
            val channelId = repository.currentChannelId()
            val key = repository.currentChannelKey()
            val token = repository.currentTransportToken()

            val deniedTransport = HttpRelayTransport(endpoint, token, channelId)
            assertEquals("P01", deniedTransport.testConnection())
            val deniedManager = EncryptedChannelManager(channelId, "P02", key, deniedTransport)
            val (deniedPackets, deniedIds) = deniedManager.receiveAndDecrypt()
            assertEquals(1, deniedPackets.size)
            assertEquals(SyncMessageType.MASTER_SNAPSHOT, deniedPackets.single().type)
            assertEquals("P01", deniedPackets.single().senderPointCode)
            val deniedSnapshot = com.google.gson.JsonParser.parseString(
                deniedPackets.single().payloadJson
            ).asJsonObject
            val hiddenProduct = deniedSnapshot.getAsJsonArray("products").first {
                it.asJsonObject.get("productId").asString == "product-test"
            }.asJsonObject
            assertEquals(0.0, hiddenProduct.get("costPrice").asDouble)
            assertEquals(0, deniedSnapshot.getAsJsonArray("suppliers").size())
            assertTrue(deniedManager.confirmReceived(deniedIds))

            val allowedTransport = HttpRelayTransport(endpoint, token, channelId)
            val allowedManager = EncryptedChannelManager(channelId, "P03", key, allowedTransport)
            val (allowedPackets, _) = allowedManager.receiveAndDecrypt()
            val allowedSnapshot = com.google.gson.JsonParser.parseString(
                allowedPackets.single().payloadJson
            ).asJsonObject
            val allowedProduct = allowedSnapshot.getAsJsonArray("products").first {
                it.asJsonObject.get("productId").asString == "product-test"
            }.asJsonObject
            assertEquals(12.5, allowedProduct.get("costPrice").asDouble)
            assertEquals(1, allowedSnapshot.getAsJsonArray("suppliers").size())

            val backup = temp.resolve("exported-room-v16.db")
            database.exportTo(backup)
            val restored = WindowsPosDatabase.openAt(temp.resolve("restored.db"))
            try {
                restored.importFrom(backup)
                val restoredRepository = WindowsPosRepository(restored)
                assertEquals(channelId, restoredRepository.currentChannelId())
                assertTrue(restored.queryRows("SELECT productId FROM ProductEntity").any { it["productId"] == "product-test" })
            } finally {
                restored.close()
            }
        } finally {
            server.stop()
            scope.cancel()
            database.close()
            temp.toFile().deleteRecursively()
        }
    }

    @Test
    fun branchRoleStartsAsUnpairedBranchDatabase() {
        if (!RoleConfig.IS_BRANCH_APP) return
        val temp = java.nio.file.Files.createTempDirectory("amani-windows-branch-test")
        val database = WindowsPosDatabase.openAt(temp.resolve("branch.db"))
        try {
            val repository = WindowsPosRepository(database)
            assertEquals("P00", repository.pointCode())
            assertEquals(0, (repository.settings()["isMainPoint"] as Number).toInt())
            assertEquals(0, database.queryRows("SELECT productId FROM ProductEntity").size)
        } finally {
            database.close()
            temp.toFile().deleteRecursively()
        }
    }

}
