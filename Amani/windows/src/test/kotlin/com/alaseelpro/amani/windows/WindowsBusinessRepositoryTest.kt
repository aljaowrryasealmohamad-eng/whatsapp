package com.alaseelpro.amani.windows

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import com.google.gson.JsonParser
import org.junit.jupiter.api.Test
import java.nio.file.Files

class WindowsBusinessRepositoryTest {
    @Test
    fun saleIsAtomicAndUpdatesInventoryCustomerLedgerAndOutbox() {
        if (RoleConfig.IS_BRANCH_APP) return
        val dir = Files.createTempDirectory("amani-business-sale")
        val db = WindowsPosDatabase.openAt(dir.resolve("main.db"))
        try {
            val repo = WindowsBusinessRepository(db)
            val customerId = repo.customers().first().getValue("customerId").toString()
            val productId = repo.saveProduct(null, "اختبار بيع", "99000001", 25.0, 12.0, 8, 1)
            val invoiceId = repo.saveInvoice(
                customerId,
                listOf(WindowsSaleLine("اختبار بيع", 2.0, 25.0, productId)),
                0.0,
                "CREDIT",
                true
            )
            val invoice = db.queryRows("SELECT * FROM InvoiceEntity WHERE invoiceUuid='$invoiceId'").single()
            assertEquals(50.0, (invoice["total"] as Number).toDouble())
            val stock = db.queryRows("SELECT stockQty FROM ProductEntity WHERE productId='$productId'").single()
            assertEquals(6, (stock["stockQty"] as Number).toInt())
            val customer = db.queryRows("SELECT balance FROM CustomerEntity WHERE customerId='$customerId'").single()
            assertEquals(50.0, (customer["balance"] as Number).toDouble())
            assertTrue(db.queryRows("SELECT * FROM CustomerLedgerEntity WHERE ledgerId='sale-$invoiceId'").size == 1)
            val outbox = db.queryRows("SELECT payloadJson FROM SyncOutboxEntity WHERE entityType='INVOICE' AND entityUuid='$invoiceId'").single()
            val payload = JsonParser.parseString(outbox["payloadJson"].toString()).asJsonObject
            assertEquals(50.0, payload.get("total").asDouble)
            assertTrue(payload.has("createdAt"))
            assertEquals(1, db.queryRows("SELECT nextInvoiceSeq FROM LocalSettingsEntity WHERE id=1").single()["nextInvoiceSeq"].let { (it as Number).toInt() })
        } finally {
            db.close()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun taxInclusivePricingExtractsVatWithoutIncreasingInvoiceTotal() {
        if (RoleConfig.IS_BRANCH_APP) return
        val dir = Files.createTempDirectory("amani-business-tax")
        val originalHome = System.getProperty("user.home")
        val db = WindowsPosDatabase.openAt(dir.resolve("main.db"))
        try {
            System.setProperty("user.home", dir.toString())
            WindowsExtendedSettings.write(WindowsTaxExtras(isPriceTaxInclusive = true, sellerVatNumber = "310000000000003"))
            db.transaction { c ->
                c.createStatement().use { it.executeUpdate("UPDATE LocalSettingsEntity SET isTaxEnabled=1,taxRate=15 WHERE id=1") }
            }
            val repo = WindowsBusinessRepository(db)
            val customerId = repo.customers().first().getValue("customerId").toString()
            val invoiceId = repo.saveInvoice(customerId,listOf(WindowsSaleLine("خدمة",1.0,100.0)),0.0,"CASH",false)
            val invoice = db.queryRows("SELECT total,taxAmount FROM InvoiceEntity WHERE invoiceUuid='$invoiceId'").single()
            assertEquals(100.0,(invoice["total"] as Number).toDouble())
            assertEquals(13.04,(invoice["taxAmount"] as Number).toDouble(),0.01)
        } finally {
            System.setProperty("user.home", originalHome)
            db.close()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun receiptCannotExceedCustomerBalanceAndCreatesRcvReference() {
        if (RoleConfig.IS_BRANCH_APP) return
        val dir = Files.createTempDirectory("amani-business-receipt")
        val db = WindowsPosDatabase.openAt(dir.resolve("main.db"))
        try {
            val repo = WindowsBusinessRepository(db)
            val id = repo.saveCustomer(null, "عميل اختبار", null, 1000.0, 300.0)
            val ref = repo.saveReceipt(id, 125.0, "CASH", "دفعة نقدية")
            assertTrue(ref.startsWith("RCV-"))
            assertEquals(175.0, (db.queryRows("SELECT balance FROM CustomerEntity WHERE customerId='$id'").single()["balance"] as Number).toDouble())
            assertThrows(IllegalArgumentException::class.java) { repo.saveReceipt(id, 500.0, "CASH") }
        } finally {
            db.close()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun purchaseAddsStockAndSeparatesCostFromSellingPrice() {
        if (RoleConfig.IS_BRANCH_APP) return
        val dir = Files.createTempDirectory("amani-business-purchase")
        val db = WindowsPosDatabase.openAt(dir.resolve("main.db"))
        try {
            val repo = WindowsBusinessRepository(db)
            val supplierId = repo.saveSupplier(null, "مورد اختبار", "0500000000", "")
            val productId = repo.saveProduct(null, "صنف مشتريات", "99000002", 30.0, 10.0, 0, 2)
            repo.savePurchase(
                null, supplierId, "SUP-001", "CREDIT", 0.0,
                listOf(WindowsPurchaseLine("صنف مشتريات", 4, 14.0, productId, true, 35.0)),
                System.currentTimeMillis()
            )
            val product = db.queryRows("SELECT * FROM ProductEntity WHERE productId='$productId'").single()
            assertEquals(4, (product["stockQty"] as Number).toInt())
            assertEquals(14.0, (product["costPrice"] as Number).toDouble())
            assertEquals(35.0, (product["price"] as Number).toDouble())
            assertEquals(56.0, (db.queryRows("SELECT balanceOwed FROM suppliers WHERE supplierId='$supplierId'").single()["balanceOwed"] as Number).toDouble())
        } finally {
            db.close()
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun branchCannotAccessPurchasesUntilCentralPermissionIsGranted() {
        if (!RoleConfig.IS_BRANCH_APP) return
        val dir = Files.createTempDirectory("amani-branch-permission")
        val db = WindowsPosDatabase.openAt(dir.resolve("branch.db"))
        try {
            val repo = WindowsBusinessRepository(db)
            assertFalse(repo.canSeeCost())
            assertThrows(IllegalStateException::class.java) { repo.saveSupplier(null, "مورد محظور", "", "") }
            db.transaction { c ->
                c.createStatement().use { it.executeUpdate("UPDATE LocalSettingsEntity SET canAccessPurchases=1 WHERE id=1") }
            }
            assertTrue(repo.canSeeCost())
            assertTrue(repo.saveSupplier(null, "مورد مسموح", "", "").isNotBlank())
        } finally {
            db.close()
            dir.toFile().deleteRecursively()
        }
    }
}
