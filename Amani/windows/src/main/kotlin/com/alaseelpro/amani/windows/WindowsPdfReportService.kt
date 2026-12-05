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

    fun createA4(
        title: String,
        reportType: String,
        headers: List<String>,
        rows: List<List<String>>,
        identity: Map<String, Any?>,
        dateFrom: Long,
        dateToInclusive: Long,
        qrPayloadOverride: String? = null
    ): File {
        require(title.isNotBlank() && headers.isNotEmpty()) { "عنوان التقرير وأعمدته مطلوبة" }
        val reportRef = "RPT-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + "-" + UUID.randomUUID().toString().take(4).uppercase()
        val folder = File(System.getProperty("user.home"), "Documents/ArjwanAlkhair/Reports")
        check(folder.mkdirs() || folder.isDirectory) { "تعذر إنشاء مجلد التقارير" }
        val file = File(folder, "$reportRef.pdf")
        val chunks = rows.ifEmpty { listOf(listOf("لا توجد بيانات ضمن الفترة المحددة")) }.chunked(23)
        PDDocument().use { document ->
            chunks.forEachIndexed { pageIndex, pageRows ->
                val image = renderPage(
                    title, headers, pageRows, identity, dateFrom, dateToInclusive,
                    reportRef, pageIndex + 1, chunks.size, qrPayloadOverride
                )
                val page = PDPage(PDRectangle.A4)
                document.addPage(page)
                val pdImage = LosslessFactory.createFromImage(document, image)
                PDPageContentStream(document, page).use { stream ->
                    stream.drawImage(pdImage, 0f, 0f, page.mediaBox.width, page.mediaBox.height)
                }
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
        qrPayloadOverride: String?
    ): BufferedImage {
        val image = BufferedImage(PAGE_W, PAGE_H, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        try {
            g.color = Color.WHITE
            g.fillRect(0, 0, PAGE_W, PAGE_H)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)

            g.color = navy
            g.fillRect(0, 0, PAGE_W, 220)
            g.color = gold
            g.fillRect(0, 220, PAGE_W, 8)
            val store = identity["storeName"]?.toString().orEmpty().ifBlank { "أرجوان الخير" }
            val department = identity["departmentName"]?.toString().orEmpty().ifBlank { "إدارة الحسابات" }
            drawRtl(g, store, 1120, 72, Font("Tahoma", Font.BOLD, 34), Color.WHITE)
            drawCentered(g, department, PAGE_W / 2, 72, Font("Tahoma", Font.BOLD, 27), Color(0xF2,0xE8,0xD4))
            drawLtr(g, title, 70, 72, Font("Tahoma", Font.BOLD, 26), Color.WHITE)
            drawRtl(g, identity["storeAddress"]?.toString().orEmpty(), 1120, 125, Font("Tahoma", Font.PLAIN, 20), Color(0xD9,0xE1,0xEB))
            drawRtl(g, identity["storePhone"]?.toString().orEmpty(), 1120, 160, Font("Tahoma", Font.PLAIN, 18), Color(0xD9,0xE1,0xEB))
            drawLtr(g, identity["storeEmail"]?.toString().orEmpty(), 70, 160, Font("Arial", Font.PLAIN, 16), Color(0xD9,0xE1,0xEB))
            drawLogo(g, identity["storeLogoPath"]?.toString().orEmpty())
            drawRtl(g, "التقرير: $reportRef", 1120, 280, Font("Tahoma", Font.BOLD, 20), navy)
            val period = if (from == 0L) "من بداية السجل حتى ${date(to)}" else "من ${date(from)} إلى ${date(to)}"
            drawRtl(g, period, 1120, 318, Font("Tahoma", Font.PLAIN, 18), muted)

            val tableTop = 370
            val tableLeft = 55
            val tableWidth = PAGE_W - 110
            val colCount = headers.size
            val colWidth = tableWidth.toFloat() / colCount
            val headerHeight = 54
            g.color = navy
            g.fillRoundRect(tableLeft, tableTop, tableWidth, headerHeight, 10, 10)
            headers.forEachIndexed { index, header ->
                val x = tableLeft + tableWidth - ((index + 1) * colWidth).toInt()
                drawCentered(g, header, x + colWidth.toInt()/2, tableTop + 35, Font("Tahoma", Font.BOLD, 17), Color.WHITE)
            }
            var y = tableTop + headerHeight
            rows.forEachIndexed { rowIndex, row ->
                val rowHeight = 43
                g.color = if (rowIndex % 2 == 0) Color(0xF3,0xF6,0xFA) else Color.WHITE
                g.fillRect(tableLeft, y, tableWidth, rowHeight)
                g.color = Color(0xE0,0xE5,0xEC)
                g.drawLine(tableLeft, y + rowHeight, tableLeft + tableWidth, y + rowHeight)
                row.take(colCount).forEachIndexed { index, value ->
                    val x = tableLeft + tableWidth - ((index + 1) * colWidth).toInt()
                    drawCentered(g, value.take(46), x + colWidth.toInt()/2, y + 28, Font("Tahoma", Font.PLAIN, 15), ink)
                }
                y += rowHeight
            }
            if (rows.isEmpty()) drawCentered(g, "لا توجد بيانات", PAGE_W/2, y+35, Font("Tahoma",Font.PLAIN,20), muted)

            val footerTop = PAGE_H - 255
            g.color = gold
            g.fillRect(0, footerTop, PAGE_W, 4)
            val qrPayload = qrPayloadOverride ?: "REF:$reportRef|DATE:${date(System.currentTimeMillis())}|STORE:$store|TYPE:$title"
            if (qrPayload.isNotBlank()) {
                drawQr(g, qrPayload, PAGE_W/2 - 76, footerTop + 24, 152)
                drawCentered(g, "رمز التحقق المرجعي", PAGE_W/2, PAGE_H - 52, Font("Tahoma", Font.BOLD, 16), navy)
            }
            drawRtl(g, identity["storeWebsite"]?.toString().orEmpty(), PAGE_W - 60, PAGE_H - 70, Font("Arial", Font.PLAIN, 15), muted)
            drawLtr(g, "Page $pageNumber / $pageCount", 60, PAGE_H - 70, Font("Arial", Font.PLAIN, 14), muted)
        } finally {
            g.dispose()
        }
        return image
    }

    private fun drawLogo(g: java.awt.Graphics2D, path: String) {
        if (path.isBlank()) return
        val source = runCatching { ImageIO.read(File(path)) }.getOrNull() ?: return
        val x = PAGE_W/2 - 36; val y = 135; val size = 72
        val clipped = BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB)
        val cg = clipped.createGraphics()
        try {
            cg.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            cg.setClip(java.awt.geom.Ellipse2D.Float(0f,0f,size.toFloat(),size.toFloat()))
            cg.drawImage(source,0,0,size,size,null)
        } finally { cg.dispose() }
        g.drawImage(clipped,x,y,null)
        g.color = gold
        g.drawOval(x,y,size,size)
    }

    private fun drawQr(g: java.awt.Graphics2D, value: String, x: Int, y: Int, size: Int) {
        val matrix = QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        g.color = Color.WHITE
        g.fillRect(x-12,y-12,size+24,size+24)
        for (row in 0 until matrix.height) for (col in 0 until matrix.width) {
            g.color = if (matrix[col,row]) Color.BLACK else Color.WHITE
            g.fillRect(x+col,y+row,1,1)
        }
        g.color = navy; g.drawRoundRect(x-12,y-12,size+24,size+24,14,14)
        g.color = gold; g.drawRect(x-7,y-7,14,14); g.drawRect(x+size-7,y-7,14,14); g.drawRect(x-7,y+size-7,14,14)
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
        g.font = font; g.color = color; g.drawString(value, left, baseline)
    }

    private fun drawCentered(g: java.awt.Graphics2D, value: String, center: Int, baseline: Int, font: Font, color: Color) {
        if (value.isBlank()) return
        val attributed = AttributedString(value)
        attributed.addAttribute(TextAttribute.FONT, font)
        attributed.addAttribute(TextAttribute.RUN_DIRECTION, TextAttribute.RUN_DIRECTION_RTL)
        val layout = TextLayout(attributed.iterator, g.fontRenderContext)
        g.color = color
        layout.draw(g, center - layout.advance/2f, baseline.toFloat())
    }

    private fun date(value: Long): String = SimpleDateFormat("yyyy/MM/dd", Locale.US).format(Date(value))
}
