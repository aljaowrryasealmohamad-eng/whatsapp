package com.alaseelpro.amani.windows

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.font.TextLayout
import java.awt.image.BufferedImage
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.imageio.ImageIO
import java.text.AttributedString
import java.awt.font.TextAttribute

internal object WindowsPdfReportService {
    private const val PAGE_W = 1240
    private const val PAGE_H = 1754
    private val navy = Color(0x16, 0x2B, 0x49)
    private val gold = Color(0xC5, 0xA0, 0x59)
    private val ink = Color(0x22, 0x2B, 0x38)
    private val muted = Color(0x67, 0x73, 0x85)
    private val cardBackground = Color(0xF3, 0xF4, 0xF6)
    private val expenseRed = Color(0xB9, 0x1C, 0x1C)
    private val profitGreen = Color(0x15, 0x80, 0x3D)

    fun createA4(
        title: String,
        reportType: String,
        headers: List<String>,
        rows: List<List<String>>,
        identity: Map<String, Any?>,
        dateFrom: Long,
        dateToInclusive: Long,
        qrPayloadOverride: String? = null,
        summary: Map<String, Double> = emptyMap(),
        branchLabel: String = "كل الفروع"
    ): File {
        require(title.isNotBlank() && headers.isNotEmpty()) { "عنوان التقرير وأعمدته مطلوبة" }
        val reportRef = "RPT-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + "-" + UUID.randomUUID().toString().take(4).uppercase()
        val folder = File(System.getProperty("user.home"), "Documents/ArjwanAlkhair/Reports")
        check(folder.mkdirs() || folder.isDirectory) { "تعذر إنشاء مجلد التقارير" }
        val file = File(folder, "$reportRef.pdf")
        val chunks = rows.ifEmpty { listOf(listOf("لا توجد بيانات ضمن الفترة المحددة")) }.chunked(20)
        PDDocument().use { document ->
            chunks.forEachIndexed { pageIndex, pageRows ->
                val image = renderPage(
                    title, headers, pageRows, identity, dateFrom, dateToInclusive,
                    reportRef, pageIndex + 1, chunks.size, qrPayloadOverride, summary, branchLabel
                )
                val page = PDPage(PDRectangle.A4)
                document.addPage(page)
                val pdImage = LosslessFactory.createFromImage(document, image)
                PDPageContentStream(document, page).use { stream ->
                    stream.drawImage(pdImage, 0f, 0f, page.mediaBox.width, page.mediaBox.height)
                }
                image.flush()
            }
            document.documentInformation.title = title
            document.documentInformation.subject = "تقرير أرجوان الخير — $reportType — $reportRef"
            document.documentInformation.author = identity["storeName"]?.toString().orEmpty()
            document.save(file)
        }
        return file
    }

    fun createStatement(
        title: String,
        headers: List<String>,
        rows: List<List<String>>,
        identity: Map<String, Any?>,
        customerOrSupplierName: String
    ): File = createA4(
        "$title — $customerOrSupplierName", title, headers, rows, identity,
        0L, System.currentTimeMillis()
    )

    private fun renderPage(
        title: String,
        headers: List<String>,
        rows: List<List<String>>,
        identity: Map<String, Any?>,
        from: Long,
        to: Long,
        reportRef: String,
        pageNumber: Int,
        pageCount: Int,
        qrPayloadOverride: String?,
        summary: Map<String, Double>,
        branchLabel: String
    ): BufferedImage {
        val image = BufferedImage(PAGE_W, PAGE_H, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.color = Color.WHITE
            g.fillRect(0, 0, PAGE_W, PAGE_H)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)

            val store = identity["storeName"]?.toString().orEmpty().ifBlank { "أرجوان الخير" }
            val department = identity["departmentName"]?.toString().orEmpty().ifBlank { "إدارة الحسابات" }
            drawRtl(g, department, PAGE_W - 58, 72, Font("Tahoma", Font.BOLD, 25), navy)
            drawLtr(g, title, 58, 72, Font("Tahoma", Font.BOLD, 25), navy)
            drawLogo(g, identity["storeLogoPath"]?.toString().orEmpty())
            drawCentered(g, store, PAGE_W / 2, 174, Font("Tahoma", Font.BOLD, 25), navy)

            g.color = navy
            g.fillRect(0, 218, 260, 9)
            g.color = gold
            g.fillRect(260, 218, 720, 9)
            g.color = navy
            g.fillRect(980, 218, 260, 9)

            val stripX = 55
            val stripY = 258
            val stripW = PAGE_W - 110
            val stripH = 66
            g.color = navy
            g.drawRoundRect(stripX, stripY, stripW, stripH, 12, 12)
            g.drawLine(PAGE_W / 2, stripY + 8, PAGE_W / 2, stripY + stripH - 8)
            val period = if (from == 0L) "الفترة: من بداية السجل إلى \${date(to)}"
                else "الفترة: من \${date(from)} إلى \${date(to)}"
            drawRtl(g, period, PAGE_W - 82, stripY + 41, Font("Tahoma", Font.BOLD, 18), ink)
            drawRtl(g, "الفرع: \${branchLabel.ifBlank { "كل الفروع" }}", PAGE_W / 2 - 28, stripY + 41, Font("Tahoma", Font.BOLD, 18), ink)

            val cardY = 356
            val cardH = 142
            val cardW = 370
            val cardGap = 25
            val cards = listOf(
                Triple("المصروفات", summary["expenses"] ?: 0.0, expenseRed),
                Triple("صافي الربح", summary["netProfit"] ?: 0.0, profitGreen),
                Triple("الإجمالي", summary["sales"] ?: 0.0, navy)
            )
            cards.forEachIndexed { index, metric ->
                val x = PAGE_W - 55 - cardW - index * (cardW + cardGap)
                g.color = cardBackground
                g.fillRoundRect(x, cardY, cardW, cardH, 24, 24)
                drawCentered(g, metric.first, x + cardW / 2, cardY + 48, Font("Tahoma", Font.BOLD, 22), metric.third)
                drawCentered(g, money(metric.second) + " ر.س", x + cardW / 2, cardY + 100, Font("Tahoma", Font.BOLD, 27), metric.third)
            }

            drawRtl(g, "التقرير المرجعي: $reportRef", PAGE_W - 60, 540, Font("Tahoma", Font.PLAIN, 15), muted)
            val tableTop = 565
            val tableLeft = 55
            val tableWidth = PAGE_W - 110
            val colCount = headers.size
            val colWidth = tableWidth.toFloat() / colCount
            val headerHeight = 54
            g.color = navy
            g.fillRoundRect(tableLeft, tableTop, tableWidth, headerHeight, 10, 10)
            headers.forEachIndexed { index, header ->
                val x = tableLeft + tableWidth - ((index + 1) * colWidth).toInt()
                drawCentered(g, header, x + colWidth.toInt() / 2, tableTop + 35, Font("Tahoma", Font.BOLD, 17), Color.WHITE)
            }
            var y = tableTop + headerHeight
            rows.forEachIndexed { rowIndex, row ->
                val rowHeight = 40
                g.color = if (rowIndex % 2 == 0) Color(0xF8, 0xF9, 0xFB) else Color.WHITE
                g.fillRect(tableLeft, y, tableWidth, rowHeight)
                g.color = Color(0xE0, 0xE5, 0xEC)
                g.drawLine(tableLeft, y + rowHeight, tableLeft + tableWidth, y + rowHeight)
                row.take(colCount).forEachIndexed { index, rawValue ->
                    val x = tableLeft + tableWidth - ((index + 1) * colWidth).toInt()
                    val value = localizedCell(rawValue, headers.getOrNull(index).orEmpty(), index == colCount - 1)
                    drawCentered(g, value.take(46), x + colWidth.toInt() / 2, y + 27, Font("Tahoma", Font.PLAIN, 15), ink)
                }
                y += rowHeight
            }
            if (rows.isEmpty()) drawCentered(g, "لا توجد بيانات", PAGE_W / 2, y + 35, Font("Tahoma", Font.PLAIN, 20), muted)

            val footerTop = PAGE_H - 235
            g.color = gold
            g.fillRect(0, footerTop, PAGE_W, 4)
            val qrPayload = qrPayloadOverride ?: "REF:$reportRef|DATE:\${date(System.currentTimeMillis())}|STORE:$store|TYPE:$title"
            if (qrPayload.isNotBlank()) {
                val qrSize = 132
                val qrX = PAGE_W / 2 - qrSize / 2
                val qrY = footerTop + 20
                drawQr(g, qrPayload, qrX, qrY, qrSize)
                drawCentered(g, "رمز التحقق المرجعي", PAGE_W / 2, PAGE_H - 48, Font("Tahoma", Font.BOLD, 15), navy)
            }
            val address = identity["storeAddress"]?.toString().orEmpty()
            val phone = identity["storePhone"]?.toString().orEmpty()
            val email = identity["storeEmail"]?.toString().orEmpty()
            val website = identity["storeWebsite"]?.toString().orEmpty()
            drawRtl(g, address, PAGE_W - 60, footerTop + 62, Font("Tahoma", Font.PLAIN, 16), muted)
            drawRtl(g, phone, PAGE_W - 60, footerTop + 96, Font("Tahoma", Font.PLAIN, 16), muted)
            drawLtr(g, email, 60, footerTop + 62, Font("Arial", Font.PLAIN, 15), muted)
            drawLtr(g, website, 60, footerTop + 96, Font("Arial", Font.PLAIN, 15), muted)
            drawCentered(g, "صفحة $pageNumber من $pageCount", PAGE_W / 2, PAGE_H - 16, Font("Tahoma", Font.PLAIN, 14), muted)
        } finally {
            g.dispose()
        }
        return image
    }

    private fun localizedCell(value: String, header: String, isLastColumn: Boolean): String {
        val payment = when (value.trim().uppercase(Locale.ROOT)) {
            "CASH" -> "نقدي"
            "CARD", "NETWORK", "TRANSFER" -> "شبكة"
            "CREDIT" -> "آجل"
            else -> null
        }
        if (payment != null) return payment
        val numericHeader = header.contains("إجمالي") || header.contains("المجموع") ||
            header.contains("السعر") || header.contains("المبلغ") || header.contains("قيمة")
        val number = value.trim().toDoubleOrNull()
        return if (number != null && (numericHeader || isLastColumn)) money(number) + " ر.س" else value
    }

    private fun money(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun drawLogo(g: java.awt.Graphics2D, path: String) {
        val size = 84
        val x = PAGE_W / 2 - size / 2
        val y = 28
        if (path.isNotBlank()) {
            val source = runCatching { ImageIO.read(File(path)) }.getOrNull()
            if (source != null) {
                val clipped = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
                val cg = clipped.createGraphics()
                try {
                    cg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
                    cg.setClip(java.awt.geom.Ellipse2D.Float(0f, 0f, size.toFloat(), size.toFloat()))
                    cg.drawImage(source, 0, 0, size, size, null)
                } finally {
                    cg.dispose()
                    source.flush()
                }
                g.drawImage(clipped, x, y, null)
                clipped.flush()
            }
        }
        g.color = gold
        g.stroke = java.awt.BasicStroke(3f)
        g.drawOval(x, y, size, size)
    }

    private fun drawQr(g: java.awt.Graphics2D, value: String, x: Int, y: Int, size: Int) {
        val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        g.color = Color.WHITE
        g.fillRect(x - 15, y - 15, size + 30, size + 30)
        for (row in 0 until matrix.height) for (col in 0 until matrix.width) {
            g.color = if (matrix[col, row]) Color.BLACK else Color.WHITE
            g.fillRect(x + col, y + row, 1, 1)
        }
        val arm = 22
        val thick = 5
        g.color = navy
        g.fillRect(x - 13, y - 13, arm, thick)
        g.fillRect(x - 13, y - 13, thick, arm)
        g.fillRect(x + size - arm + 13, y - 13, arm, thick)
        g.fillRect(x + size + 8, y - 13, thick, arm)
        g.fillRect(x - 13, y + size + 8, arm, thick)
        g.fillRect(x - 13, y + size - arm + 13, thick, arm)
        g.color = gold
        g.fillRect(x - 8, y - 8, 11, 2)
        g.fillRect(x - 8, y - 8, 2, 11)
        g.fillRect(x + size - 3, y - 8, 11, 2)
        g.fillRect(x + size + 6, y - 8, 2, 11)
        g.fillRect(x - 8, y + size + 6, 11, 2)
        g.fillRect(x - 8, y + size - 3, 2, 11)
    }

    private fun drawRtl(g: java.awt.Graphics2D, value: String, right: Int, baseline: Int, font: Font, color: Color) {
        if (value.isBlank()) return
        val attributed = AttributedString(value)
        attributed.addAttribute(TextAttribute.FONT, font)
        attributed.addAttribute(TextAttribute.RUN_DIRECTION, TextAttribute.RUN_DIRECTION_RTL)
        val layout = TextLayout(attributed.iterator, g.fontRenderContext)
        g.color = color
        layout.draw(g, right - layout.advance, baseline.toFloat())
    }

    private fun drawLtr(g: java.awt.Graphics2D, value: String, left: Int, baseline: Int, font: Font, color: Color) {
        if (value.isBlank()) return
        g.font = font
        g.color = color
        g.drawString(value, left, baseline)
    }

    private fun drawCentered(g: java.awt.Graphics2D, value: String, center: Int, baseline: Int, font: Font, color: Color) {
        if (value.isBlank()) return
        val attributed = AttributedString(value)
        attributed.addAttribute(TextAttribute.FONT, font)
        attributed.addAttribute(TextAttribute.RUN_DIRECTION, TextAttribute.RUN_DIRECTION_RTL)
        val layout = TextLayout(attributed.iterator, g.fontRenderContext)
        g.color = color
        layout.draw(g, center - layout.advance / 2f, baseline.toFloat())
    }

    private fun date(value: Long): String = SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(value))
}
