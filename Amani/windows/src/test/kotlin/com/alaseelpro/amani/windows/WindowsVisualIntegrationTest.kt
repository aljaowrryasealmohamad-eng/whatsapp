package com.alaseelpro.amani.windows

import androidx.compose.runtime.Composable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.renderComposeScene
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalLayoutDirection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import org.jetbrains.skia.EncodedImageFormat
import java.nio.file.Files
import javax.imageio.ImageIO
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory

class WindowsVisualIntegrationTest {
    @Test
    fun encryptedMainHubBranchCycleAndVisualEvidence() {
        val outputSetting = System.getenv("WINDOWS_VISUAL_OUTPUT")?.takeIf { it.isNotBlank() } ?: return
        val output = File(outputSetting).absoluteFile.apply { mkdirs() }
        val root = Files.createTempDirectory("amani-windows-e2e")
        val oldHome = System.getProperty("user.home")
        val mainDb = WindowsPosDatabase.openAt(root.resolve("main.db"))
        val branchDb = WindowsPosDatabase.openAt(root.resolve("branch.db"))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val server = WindowsDirectMainPointServer(WindowsPosRepository(mainDb), scope, 0)

        try {
            System.setProperty("user.home", root.toString())

            // The test process is built with branchPos; explicitly prepare the paired MainHub database.
            mainDb.transaction { c ->
                c.createStatement().use {
                    it.executeUpdate("UPDATE LocalSettingsEntity SET isMainPoint=1,pointCode='P01' WHERE id=1")
                }
            }
            val mainPos = WindowsPosRepository(mainDb)
            val mainBusiness = WindowsBusinessRepository(mainDb, "mainHub")
            val productId = mainBusiness.saveProduct(null, "صنف اختبار مرئي", "9912345678901", 42.0, 18.0, 20, 2)
            val supplierId = mainBusiness.saveSupplier(null, "مورد اختبار التكامل", "0550000000", "مورد دورة الاختبار")
            mainBusiness.addExpense("تشغيل", "مصروف اختبار التكامل", 25.0, "CASH")

            server.start()
            val endpoint = "http://127.0.0.1:${server.boundPort}/"
            val (channelId, transportToken) = mainPos.configureMainChannel(endpoint)
            val masterKey = mainPos.currentChannelKey()
            mainPos.registerBranch("P02", "فرع اختبار التكامل", allowPurchases = false)

            val branchPos = WindowsPosRepository(branchDb)
            branchPos.applyPairingConfig(
                PairingConfig(
                    channelId = channelId,
                    assignedPointCode = "P02",
                    assignedPointName = "فرع اختبار التكامل",
                    masterKeyBase64 = masterKey,
                    transportEndpoint = endpoint,
                    transportToken = transportToken
                )
            )
            val branchBusiness = WindowsBusinessRepository(branchDb, "branchPos")
            val sync = WindowsBranchSyncService(branchPos, scope)

            // First encrypted snapshot must hide supplier data and cost when the branch is not authorized.
            runBlocking { sync.syncOnce() }
            assertFalse(branchBusiness.canSeeCost(), "Branch must start without purchase permission")
            assertEquals(0.0, (branchDb.queryRows(
                "SELECT costPrice FROM ProductEntity WHERE productId='$productId'"
            ).single()["costPrice"] as Number).toDouble())
            assertTrue(branchBusiness.suppliers().isEmpty(), "Unauthorized branch must not receive suppliers")

            // Grant permission centrally, then receive the authorized snapshot over the same AES-GCM channel.
            mainPos.setBranchPurchasesPermission("P02", true)
            runBlocking { sync.syncOnce() }
            assertTrue(branchBusiness.canSeeCost())
            assertEquals(18.0, (branchDb.queryRows(
                "SELECT costPrice FROM ProductEntity WHERE productId='$productId'"
            ).single()["costPrice"] as Number).toDouble())
            assertTrue(branchBusiness.suppliers().any { it["supplierId"] == supplierId })

            // Create the sale customer on BranchPos, then synchronize that customer before invoicing.
            // This exercises the branch-to-main CUSTOMER_PUSH path and avoids assuming a master snapshot
            // customer is already available when the branch first comes online.
            val branchCustomerId = branchBusiness.saveCustomer(
                null, "عميل اختبار التكامل", "0500000000", 5000.0
            )
            runBlocking { sync.syncOnce() }
            assertEquals(1, mainDb.queryRows(
                "SELECT customerId FROM CustomerEntity WHERE customerId='$branchCustomerId'"
            ).size, "Branch-created customer must reach MainHub before its sales invoice")

            val branchProduct = branchDb.queryRows(
                "SELECT isActive,stockQty FROM ProductEntity WHERE productId='$productId'"
            ).single()
            assertEquals(
                1,
                (branchProduct["isActive"] as Number).toInt(),
                "Encrypted master snapshot must preserve SQLite isActive=1 as true on BranchPos"
            )
            val branchStock = (branchProduct["stockQty"] as Number).toInt()
            assertTrue(branchStock >= 1, "Branch must have stock available before creating the sale invoice")

            val invoiceId = branchBusiness.saveInvoice(
                branchCustomerId,
                listOf(WindowsSaleLine("صنف اختبار مرئي", 1.0, 42.0, productId)),
                0.0,
                "CASH",
                false
            )
            val purchaseId = branchBusiness.savePurchase(
                null,
                supplierId,
                "VISUAL-SUP-001",
                "CREDIT",
                0.0,
                listOf(WindowsPurchaseLine("صنف اختبار مرئي", 3, 18.0, productId, true, 42.0)),
                System.currentTimeMillis()
            )

            // MainHub receives both business documents as encrypted outbox envelopes.
            runBlocking { sync.syncOnce() }
            assertEquals(1, mainDb.queryRows(
                "SELECT invoiceUuid FROM InvoiceEntity WHERE invoiceUuid='$invoiceId'"
            ).size)
            assertEquals(1, mainDb.queryRows(
                "SELECT purchaseUuid FROM purchases WHERE purchaseUuid='$purchaseId'"
            ).size)
            assertTrue(mainDb.queryRows("SELECT * FROM expenses WHERE note='مصروف اختبار التكامل'").isNotEmpty())
            assertTrue(branchPos.pendingOutbox().isEmpty(), "Successfully synchronized outbox must be acknowledged")

            // Revoke permission and prove the next encrypted snapshot redacts the branch's stored cost.
            mainPos.setBranchPurchasesPermission("P02", false)
            runBlocking { sync.syncOnce() }
            assertFalse(branchBusiness.canSeeCost())
            assertEquals(0.0, (branchDb.queryRows(
                "SELECT costPrice FROM ProductEntity WHERE productId='$productId'"
            ).single()["costPrice"] as Number).toDouble())
            assertTrue(branchBusiness.suppliers().isEmpty())

            val invoice = branchDb.queryRows(
                "SELECT * FROM InvoiceEntity WHERE invoiceUuid='$invoiceId'"
            ).single()
            val invoiceItems = branchDb.queryRows(
                "SELECT itemName,quantity,unitPrice,lineTotal FROM InvoiceItemEntity WHERE invoiceUuid='$invoiceId' ORDER BY rowid"
            ).map { item ->
                WindowsReceiptItem(
                    name = item.string("itemName"),
                    quantity = item.double("quantity"),
                    unitPrice = item.double("unitPrice"),
                    lineTotal = item.double("lineTotal")
                )
            }
            val receiptSettings = branchPos.settings()
            // A deterministic test-only store logo proves the receipt renderer embeds and centers a logo.
            val visualLogoFile = File(root.toFile(), "windows_visual_test_store_logo.png")
            val visualLogo = java.awt.image.BufferedImage(480, 160, java.awt.image.BufferedImage.TYPE_INT_RGB)
            val logoGraphics = visualLogo.createGraphics()
            try {
                logoGraphics.color = java.awt.Color.WHITE
                logoGraphics.fillRect(0, 0, visualLogo.width, visualLogo.height)
                logoGraphics.color = java.awt.Color.BLACK
                logoGraphics.stroke = java.awt.BasicStroke(6f)
                logoGraphics.drawRoundRect(8, 8, visualLogo.width - 16, visualLogo.height - 16, 28, 28)
                logoGraphics.font = java.awt.Font("Tahoma", java.awt.Font.BOLD, 54)
                val logoText = "أرجوان الخير"
                val metrics = logoGraphics.fontMetrics
                logoGraphics.drawString(logoText, (visualLogo.width - metrics.stringWidth(logoText)) / 2, 100)
            } finally {
                logoGraphics.dispose()
            }
            check(ImageIO.write(visualLogo, "png", visualLogoFile)) { "Could not create visual test store logo" }
            visualLogo.flush()
            assertTrue(visualLogoFile.isFile && visualLogoFile.length() > 1000, "Experimental store logo was not created")
            val invoiceSubtotal = invoice.double("subtotal")
            val invoiceDiscount = invoice.double("discount")
            val invoiceTax = invoice.double("taxAmount")
            val taxEnabled = invoice.double("taxRate") > 0.0
            WindowsPrinterManager.writeReceiptPreview(
                File(output, "windows_receipt_preview.png"),
                WindowsReceiptData(
                    storeName = receiptSettings.string("storeName").ifBlank { "أرجوان الخير" },
                    storeAddress = receiptSettings.string("storeAddress"),
                    storePhone = receiptSettings.string("storePhone"),
                    storeLogoPath = visualLogoFile.absolutePath,
                    invoiceNumber = invoice.string("invoiceNumber"),
                    customerName = invoice.string("customerName"),
                    customerPhone = invoice.string("customerPhone").takeIf { it.isNotBlank() },
                    pointCode = invoice.string("pointCode"),
                    paymentMethod = invoice.string("paymentMethod"),
                    createdAt = (invoice["createdAt"] as Number).toLong(),
                    items = invoiceItems,
                    discount = invoiceDiscount,
                    subtotal = invoiceSubtotal,
                    beforeTax = invoiceSubtotal - invoiceDiscount,
                    taxRate = invoice.double("taxRate"),
                    taxAmount = invoiceTax,
                    taxEnabled = taxEnabled,
                    total = invoice.double("total"),
                    footerText = receiptSettings.string("footerText"),
                    qrPayload = if (receiptSettings.int("showQr") == 1) invoice.string("qrPayload") else "",
                    paperWidthMm = receiptSettings.int("paperWidthMm").let { if (it == 58) 58 else 80 }
                )
            )

            // Export the exact full-height raster receipt to a thermal-sized PDF page.
            // The PDF page uses the physical paper width and the image's complete aspect ratio;
            // drawing the image across the whole page preserves every pixel without cropping.
            val receiptPng = File(output, "windows_receipt_preview.png")
            val receiptPdf = File(output, "windows_receipt_preview.pdf")
            val receiptImage = ImageIO.read(receiptPng)
                ?: error("Could not decode the complete thermal receipt PNG")
            val receiptWidthPt = receiptSettings.int("paperWidthMm").let { if (it == 58) 58.0 else 80.0 } * 72.0 / 25.4
            val receiptHeightPt = receiptWidthPt * receiptImage.height.toDouble() / receiptImage.width.toDouble()
            val receiptHeight = receiptImage.height
            assertTrue(receiptHeight >= 650, "Thermal receipt image must retain the complete upper section (height=$receiptHeight)")
            PDDocument().use { document ->
                val page = PDPage(PDRectangle(receiptWidthPt.toFloat(), receiptHeightPt.toFloat()))
                document.addPage(page)
                val pdfImage = LosslessFactory.createFromImage(document, receiptImage)
                PDPageContentStream(document, page).use { stream ->
                    stream.drawImage(pdfImage, 0f, 0f, receiptWidthPt.toFloat(), receiptHeightPt.toFloat())
                }
                document.save(receiptPdf)
            }
            receiptImage.flush()
            Loader.loadPDF(receiptPdf).use { document ->
                assertEquals(1, document.numberOfPages, "Thermal receipt PDF must contain exactly one full-page receipt")
                val page = document.getPage(0).mediaBox
                assertTrue(kotlin.math.abs(page.width - receiptWidthPt) < 0.1f, "PDF width must match the selected thermal paper width")
                assertTrue(kotlin.math.abs(page.height - receiptHeightPt) < 0.1f, "PDF height must preserve the complete receipt image without cropping")
            }

            val salesRows = mainBusiness.accountingReportRows("SALES", 0L, Long.MAX_VALUE)
            val identity = mainBusiness.settings()
            val generatedPdf = WindowsPdfReportService.createA4(
                title = "تقرير المبيعات",
                reportType = "SALES",
                headers = listOf("رقم الفاتورة", "العميل", "طريقة الدفع", "الإجمالي"),
                rows = salesRows,
                identity = identity,
                dateFrom = 0L,
                dateToInclusive = System.currentTimeMillis(),
                summary = mainBusiness.accountingTotals(0L, System.currentTimeMillis() + 1L),
                branchLabel = "كل الفروع"
            )
            val finalPdf = File(output, "windows_sales_report.pdf")
            generatedPdf.copyTo(finalPdf, overwrite = true)

            if (!RoleConfig.IS_BRANCH_APP) {
                renderUiScreenshot(output, "ui_pos_screen.png", "نقطة البيع") {
                    ManualPosScreen(mainBusiness) { }
                }
                renderUiScreenshot(output, "ui_customers_screen.png", "العملاء") {
                    CustomersScreen(mainBusiness) { }
                }
                renderUiScreenshot(output, "ui_inventory_purchases_screen.png", "المخزون والمشتريات والموردين") {
                    InventoryAndPurchasesScreen(mainBusiness) { }
                }
                renderUiScreenshot(output, "ui_accounting_screen.png", "المحاسبة والمخططات") {
                    AccountingScreen(mainBusiness) { }
                }
            }

            assertTrue(File(output, "windows_receipt_preview.png").length() > 1000)
            assertTrue(finalPdf.length() > 1000)
            assertTrue(receiptPdf.length() > 1000, "Full thermal receipt PDF was not generated")
            assertTrue(receiptPdf.readBytes().take(5).toByteArray().decodeToString().startsWith("%PDF-"))
            assertTrue(finalPdf.readBytes().take(5).toByteArray().decodeToString().startsWith("%PDF-"))
            if (!RoleConfig.IS_BRANCH_APP) {
                listOf("ui_pos_screen.png", "ui_customers_screen.png", "ui_inventory_purchases_screen.png", "ui_accounting_screen.png").forEach { name ->
                    assertTrue(File(output, name).length() > 1000, "Missing real Compose UI screenshot: $name")
                }
            }
        } finally {
            server.stop()
            scope.cancel()
            mainDb.close()
            branchDb.close()
            System.setProperty("user.home", oldHome)
            root.toFile().deleteRecursively()
        }
    }
    private fun renderUiScreenshot(
        output: File,
        fileName: String,
        screenTitle: String,
        content: @Composable () -> Unit
    ) {
        val skiaImage = renderComposeScene(
            width = 1280,
            height = 800,
            density = Density(1f)
        ) {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme(colorScheme = lightColorScheme()) {
                    Surface(Modifier.fillMaxSize()) {
                        Row(Modifier.fillMaxSize().background(Color(0xFFF4F6FA))) {
                            Column(
                                Modifier.width(220.dp).fillMaxHeight().background(Color(0xFF17243A)).padding(18.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Text("أرجوان الخير", color = Color.White, style = MaterialTheme.typography.titleLarge)
                                listOf("الرئيسية", "نقطة البيع", "العملاء", "الفواتير", "المخزون", "التقارير", "الإعدادات").forEach {
                                    Text(it, color = Color(0xFFE6EDF7), modifier = Modifier.fillMaxWidth().padding(vertical = 5.dp))
                                }
                            }
                            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                                Text(screenTitle, style = MaterialTheme.typography.headlineMedium, color = Color(0xFF17243A))
                                content()
                            }
                        }
                    }
                }
            }
        }
        try {
            val pngBytes = skiaImage.encodeToData(EncodedImageFormat.PNG)?.bytes
                ?: error("Skia could not encode Compose screenshot as PNG: $fileName")
            val file = File(output, fileName)
            file.writeBytes(pngBytes)
            check(file.length() > 1000) { "Compose screenshot is empty: $fileName" }
        } finally {
            skiaImage.close()
        }
    }

}
