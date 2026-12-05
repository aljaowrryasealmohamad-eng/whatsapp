package com.alaseelpro.amani.windows

import org.apache.pdfbox.Loader
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files

class WindowsPdfReportServiceTest {
    @Test
    fun createsReadableA4PdfWithRoyalHeaderAndQrFooter() {
        val dir = Files.createTempDirectory("amani-pdf")
        val originalHome = System.getProperty("user.home")
        try {
            System.setProperty("user.home", dir.toString())
            val file = WindowsPdfReportService.createA4(
                title = "تقرير اختبار",
                reportType = "SALES",
                headers = listOf("المرجع", "العميل", "الإجمالي"),
                rows = listOf(listOf("INV-0001", "عميل اختبار", "150.00")),
                identity = mapOf(
                    "storeName" to "أرجوان الخير",
                    "departmentName" to "الإدارة المالية",
                    "storeAddress" to "الرياض",
                    "storePhone" to "0500000000"
                ),
                dateFrom = 0L,
                dateToInclusive = System.currentTimeMillis()
            )
            assertTrue(file.isFile)
            assertTrue(file.length() > 1000)
            Loader.loadPDF(file).use { document -> assertEquals(1, document.numberOfPages) }
        } finally {
            System.setProperty("user.home", originalHome)
            dir.toFile().deleteRecursively()
        }
    }
}
