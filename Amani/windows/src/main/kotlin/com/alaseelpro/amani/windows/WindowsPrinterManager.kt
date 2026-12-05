package com.alaseelpro.amani.windows

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.awt.Color as AwtColor
import java.awt.Desktop
import java.awt.Font
import java.awt.RenderingHints
import java.awt.font.LineBreakMeasurer
import java.awt.font.TextAttribute
import java.awt.font.TextLayout
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.text.AttributedString
import java.text.SimpleDateFormat
import java.util.Base64
import java.util.Date
import java.util.Locale
import javax.imageio.ImageIO
import javax.print.Doc
import javax.print.DocFlavor
import javax.print.PrintServiceLookup
import javax.print.SimpleDoc
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

internal data class WindowsReceiptItem(
    val name: String,
    val quantity: Double,
    val unitPrice: Double,
    val lineTotal: Double
)

internal data class WindowsReceiptData(
    val storeName: String,
    val storeAddress: String,
    val storePhone: String,
    val storeLogoPath: String,
    val invoiceNumber: String,
    val customerName: String,
    val customerPhone: String?,
    val pointCode: String,
    val paymentMethod: String,
    val createdAt: Long,
    val items: List<WindowsReceiptItem>,
    val discount: Double,
    val subtotal: Double,
    val beforeTax: Double,
    val taxRate: Double,
    val taxAmount: Double,
    val taxEnabled: Boolean,
    val total: Double,
    val footerText: String,
    val qrPayload: String,
    val paperWidthMm: Int
)

internal object WindowsPrinterManager {
    fun installedPrinters(): List<String> =
        PrintServiceLookup.lookupPrintServices(null, null).map { it.name }.sorted()

    fun printPdf(file: File) {
        require(file.isFile) { "ملف PDF غير موجود" }
        check(Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.PRINT)) {
            "الطباعة عبر Windows غير مدعومة على هذا الجهاز"
        }
        Desktop.getDesktop().print(file)
    }

    fun openPdfFolder(file: File) {
        require(file.isFile) { "ملف PDF غير موجود" }
        check(Desktop.isDesktopSupported()) { "فتح المجلد غير مدعوم" }
        Desktop.getDesktop().open(file.parentFile ?: file.absoluteFile.parentFile)
    }

    fun printThermalTcp(
        host: String,
        port: Int = 9100,
        widthMm: Int = 80,
        lines: List<String>,
        qrPayload: String,
        connectTimeoutMs: Int = 5000
    ) {
        require(host.isNotBlank() && port in 1..65535) { "عنوان الطابعة أو المنفذ غير صحيح" }
        require(widthMm == 58 || widthMm == 80) { "عرض الورق المدعوم 58 أو 80 مم" }
        val image = renderLegacyReceipt(widthMm, lines, qrPayload)
        sendRaster(host, port, image, connectTimeoutMs)
    }

    fun printThermalTcp(
        host: String,
        data: WindowsReceiptData,
        port: Int = 9100,
        connectTimeoutMs: Int = 5000
    ) {
        require(host.isNotBlank() && port in 1..65535) { "عنوان الطابعة أو المنفذ غير صحيح" }
        val image = renderReceipt(data)
        sendRaster(host, port, image, connectTimeoutMs)
    }

    private fun sendRaster(host: String, port: Int, image: BufferedImage, connectTimeoutMs: Int) {
        val bytes = encodeEscPosRaster(image)
        Socket().use { socket ->
            socket.connect(java.net.InetSocketAddress(host, port), connectTimeoutMs)
            socket.soTimeout = 5000
            socket.getOutputStream().use { output ->
                output.write(byteArrayOf(0x1B, 0x40))
                output.write(bytes)
                output.write(byteArrayOf(0x1B, 0x64, 0x04))
                output.flush()
            }
        }
    }

    fun printRawToWindowsPrinter(printerName: String, data: ByteArray) {
        require(data.isNotEmpty()) { "لا توجد بيانات للطباعة" }
        val service = PrintServiceLookup.lookupPrintServices(null, null)
            .firstOrNull { it.name == printerName } ?: error("طابعة Windows غير موجودة: $printerName")
        val job = service.createPrintJob()
        val doc: Doc = SimpleDoc(data, DocFlavor.BYTE_ARRAY.AUTOSENSE, null)
        job.print(doc, null)
    }

    fun zatcaTlvBase64(
        sellerName: String,
        sellerVatNumber: String,
        timestamp: String,
        totalWithVat: String,
        vatAmount: String
    ): String {
        val output = ByteArrayOutputStream()
        listOf(sellerName, sellerVatNumber, timestamp, totalWithVat, vatAmount).forEachIndexed { index, value ->
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            require(bytes.size <= 255) { "حقل TLV أطول من الحد المسموح" }
            output.write(index + 1)
            output.write(bytes.size)
            output.write(bytes)
        }
        return Base64.getEncoder().encodeToString(output.toByteArray())
    }

    fun writeReceiptPreview(destination: File, data: WindowsReceiptData): File {
        destination.absoluteFile.parentFile?.mkdirs()
        check(ImageIO.write(renderReceipt(data), "png", destination)) { "تعذر حفظ معاينة الإيصال PNG" }
        return destination
    }

    // Kept for existing callers; the visual verification and structured printing use WindowsReceiptData.
    fun writeReceiptPreview(destination: File, widthMm: Int, lines: List<String>, qrPayload: String): File {
        require(widthMm == 58 || widthMm == 80) { "عرض الورق المدعوم 58 أو 80 مم" }
        destination.absoluteFile.parentFile?.mkdirs()
        check(ImageIO.write(renderLegacyReceipt(widthMm, lines, qrPayload), "png", destination)) {
            "تعذر حفظ معاينة الإيصال PNG"
        }
        return destination
    }

    private fun renderReceipt(data: WindowsReceiptData): BufferedImage {
        require(data.paperWidthMm == 58 || data.paperWidthMm == 80) { "عرض الورق المدعوم 58 أو 80 مم" }
        val width = if (data.paperWidthMm == 58) 384 else 576
        val pad = if (data.paperWidthMm == 58) 24 else 36
        val rightX = width - pad
        val contentWidth = width - pad * 2
        val canvasHeight = 1600 + data.items.size * 48
        val image = BufferedImage(width, canvasHeight, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        var y = 28f
        var finalY = 1
        try {
            g.color = AwtColor.WHITE
            g.fillRect(0, 0, width, image.height)
            g.color = AwtColor.BLACK
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)

            val dashed = java.awt.BasicStroke(2f, java.awt.BasicStroke.CAP_BUTT, java.awt.BasicStroke.JOIN_MITER, 10f, floatArrayOf(7f, 6f), 0f)
            val solid = java.awt.BasicStroke(2f)
            val dashedRule = {
                g.stroke = dashed
                g.drawLine(pad, y.toInt(), rightX, y.toInt())
            }
            val doubleRule = {
                g.stroke = solid
                g.drawLine(pad, y.toInt(), rightX, y.toInt())
                g.drawLine(pad, y.toInt() + 5, rightX, y.toInt() + 5)
                y += 18f
            }

            val logoFile = data.storeLogoPath.takeIf { it.isNotBlank() }?.let(::File)
            if (logoFile?.isFile == true) {
                val logo = ImageIO.read(logoFile)
                if (logo != null) {
                    val logoHeight = if (data.paperWidthMm == 58) 96 else 124
                    val logoWidth = (logo.width.toFloat() * logoHeight / logo.height).toInt().coerceAtLeast(1)
                    g.drawImage(logo, (width - logoWidth) / 2, y.toInt(), logoWidth, logoHeight, null)
                    y += logoHeight + 30f
                    logo.flush()
                } else {
                    y = 48f
                }
            } else {
                y = 48f
            }

            drawWrapped(g, data.storeName.ifBlank { "أرجوان الخير" }, pad, y.toInt(), contentWidth, 26f, true, Align.CENTER)
            y += 28f
            if (data.storeAddress.isNotBlank()) drawWrapped(g, data.storeAddress, pad, y.toInt(), contentWidth, 20f, false, Align.CENTER)
            y += 22f
            if (data.storePhone.isNotBlank()) drawWrapped(g, "هاتف المتجر: ${data.storePhone}", pad, y.toInt(), contentWidth, 21f, false, Align.CENTER)
            y += 22f
            val date = SimpleDateFormat("yyyy/MM/dd hh:mma", Locale.US).format(Date(data.createdAt))
            drawWrapped(g, date, pad, y.toInt(), contentWidth, 19f, false, Align.CENTER)
            y += 22f

            y += 10f
            dashedRule()
            y += 10f
            y += drawWrapped(g, "فاتورة #${data.invoiceNumber}", pad, y.toInt(), contentWidth, 26f, true, Align.CENTER)
            y += 10f
            dashedRule()
            y += 10f

            drawWrapped(g, "العميل: ${data.customerName}", pad, y.toInt(), contentWidth, 18f, true, Align.RIGHT)
            y += 24f
            val customerPhone = data.customerPhone?.takeIf { it.isNotBlank() } ?: "—"
            drawWrapped(g, "الجوال: $customerPhone", pad, y.toInt(), contentWidth, 18f, true, Align.RIGHT)
            y += 24f
            drawWrapped(g, "النقطة: ${data.pointCode}", pad, y.toInt(), contentWidth, 18f, true, Align.RIGHT)
            y += 24f
            drawWrapped(g, "طريقة الدفع: ${paymentLabel(data.paymentMethod)}", pad, y.toInt(), contentWidth, 18f, true, Align.RIGHT)
            y += 24f

            y += 10f
            dashedRule()
            y += 10f

            val nameW = (contentWidth * 0.42f).toInt()
            val qtyW = (contentWidth * 0.14f).toInt()
            val priceW = (contentWidth * 0.21f).toInt()
            val totalW = contentWidth - nameW - qtyW - priceW
            val columns = listOf(
                Triple(rightX - nameW, nameW, Align.RIGHT),
                Triple(rightX - nameW - qtyW, qtyW, Align.CENTER),
                Triple(rightX - nameW - qtyW - priceW, priceW, Align.CENTER),
                Triple(pad, totalW, Align.LEFT)
            )
            fun drawTableRow(values: List<String>) {
                val layouts = values.map { textLayout(it.ifBlank { " " }, Font("Tahoma", Font.BOLD, 16), g) }
                val maxAscent = layouts.maxOfOrNull { it.ascent } ?: 0f
                val maxDescent = layouts.maxOfOrNull { it.descent + it.leading } ?: 0f
                val baseline = y + maxAscent
                layouts.forEachIndexed { i, layout ->
                    val (left, cellWidth, align) = columns[i]
                    val drawX = when (align) {
                        Align.LEFT -> left.toFloat()
                        Align.CENTER -> left + (cellWidth - layout.advance) / 2f
                        Align.RIGHT -> left + cellWidth - layout.advance
                    }.coerceAtLeast(left.toFloat())
                    layout.draw(g, drawX, baseline)
                }
                y += maxAscent + maxDescent + 10f
            }

            dashedRule()
            y += 10f
            drawTableRow(listOf("الصنف", "الكمية", "السعر", "المجموع"))
            dashedRule()
            y += 10f

            data.items.forEach { item ->
                drawTableRow(listOf(item.name, number(item.quantity), money(item.unitPrice), money(item.lineTotal)))
            }
            dashedRule()
            y += 12f

            doubleRule()
            y += drawAmount(g, "الخصم", data.discount, pad, rightX, y.toInt(), false)
            y += drawAmount(g, "المجموع الفرعي", data.subtotal, pad, rightX, y.toInt(), false)
            if (data.taxEnabled) {
                y += drawAmount(g, "قبل الضريبة", data.beforeTax, pad, rightX, y.toInt(), false)
                y += drawAmount(g, "ضريبة القيمة المضافة (${number(data.taxRate)}%)", data.taxAmount, pad, rightX, y.toInt(), false)
            }
            doubleRule()
            y += drawAmount(g, "الإجمالي", data.total, pad, rightX, y.toInt(), true) + 7
            doubleRule()
            y += 4f

            if (data.qrPayload.isNotBlank()) {
                val qrSize = 190
                val qrTop = y + 14f
                val qr = QRCodeWriter().encode(
                    data.qrPayload, BarcodeFormat.QR_CODE, qrSize, qrSize,
                    mapOf(EncodeHintType.MARGIN to 1)
                )
                val left = (width - qrSize) / 2
                for (row in 0 until qr.height) for (col in 0 until qr.width) {
                    if (qr[col, row]) g.fillRect(left + col, qrTop.toInt() + row, 1, 1)
                }
                y = qrTop + qrSize + 36f
            }

            val thanksLayout = textLayout("شكراً لزيارتكم", Font("Tahoma", Font.BOLD, 23), g)
            val thanksBaseline = y + thanksLayout.ascent
            thanksLayout.draw(g, ((width - thanksLayout.advance) / 2f).coerceAtLeast(pad.toFloat()), thanksBaseline)
            y = thanksBaseline + thanksLayout.descent + thanksLayout.leading + 8f
            if (data.footerText.isNotBlank()) {
                val footerLayout = textLayout(data.footerText, Font("Tahoma", Font.PLAIN, 19), g)
                val footerBaseline = y + footerLayout.ascent
                footerLayout.draw(g, ((width - footerLayout.advance) / 2f).coerceAtLeast(pad.toFloat()), footerBaseline)
                y = footerBaseline + footerLayout.descent + footerLayout.leading + 8f
            }
            finalY = (y + 28f).toInt()
        } finally {
            g.dispose()
        }
        val finalHeight = finalY.coerceAtMost(canvasHeight).coerceAtLeast(1)
        val result = image.getSubimage(0, 0, width, finalHeight)
        val copy = BufferedImage(width, finalHeight, BufferedImage.TYPE_BYTE_BINARY)
        copy.createGraphics().useGraphics { it.drawImage(result, 0, 0, null) }
        image.flush()
        return copy
    }

    private enum class Align { LEFT, CENTER, RIGHT }

    private fun drawWrapped(
        g: java.awt.Graphics2D, value: String, left: Int, top: Int, maxWidth: Int,
        size: Float, bold: Boolean, align: Align
    ): Int {
        val text = value.ifBlank { " " }
        val font = Font("Tahoma", if (bold) Font.BOLD else Font.PLAIN, size.toInt().coerceAtLeast(1))
        val attributed = AttributedString(text)
        attributed.addAttribute(TextAttribute.FONT, font)
        attributed.addAttribute(TextAttribute.RUN_DIRECTION, TextAttribute.RUN_DIRECTION_RTL)
        val iterator = attributed.iterator
        val breaker = LineBreakMeasurer(iterator, g.fontRenderContext)
        val limit = maxWidth.toFloat().coerceAtLeast(1f)
        var currentY = top.toFloat()
        var lines = 0
        while (breaker.position < iterator.endIndex) {
            val layout = breaker.nextLayout(limit) ?: break
            val drawX = when (align) {
                Align.LEFT -> left.toFloat()
                Align.CENTER -> left + (maxWidth - layout.advance) / 2f
                Align.RIGHT -> left + maxWidth - layout.advance
            }.coerceAtLeast(left.toFloat())
            val baseline = currentY + layout.ascent
            layout.draw(g, drawX, baseline)
            currentY = baseline + layout.descent + layout.leading + 2f
            lines++
        }
        return if (lines == 0) 0 else ceil(currentY - top).toInt()
    }

    private fun drawAmount(
        g: java.awt.Graphics2D, label: String, value: Double, leftX: Int, rightX: Int, top: Int, bold: Boolean
    ): Int {
        val font = Font("Tahoma", if (bold) Font.BOLD else Font.PLAIN, if (bold) 23 else 18)
        val amountFont = Font("Arial", if (bold) Font.BOLD else Font.PLAIN, if (bold) 20 else 16)
        val labelLayout = textLayout(label, font, g)
        val amountLayout = textLayout(money(value) + " ر.س", amountFont, g)
        val baseline = top + max(labelLayout.ascent, amountLayout.ascent)
        labelLayout.draw(g, rightX - labelLayout.advance, baseline)
        amountLayout.draw(g, leftX.toFloat(), baseline)
        return ceil(max(labelLayout.descent + labelLayout.ascent, amountLayout.descent + amountLayout.ascent).toDouble()).toInt() + 5
    }

    private fun textLayout(text: String, font: Font, g: java.awt.Graphics2D): TextLayout {
        val attributed = AttributedString(text)
        attributed.addAttribute(TextAttribute.FONT, font)
        attributed.addAttribute(TextAttribute.RUN_DIRECTION, TextAttribute.RUN_DIRECTION_RTL)
        return TextLayout(attributed.iterator, g.fontRenderContext)
    }

    private fun paymentLabel(value: String): String = when (value.uppercase(Locale.ROOT)) {
        "CASH" -> "نقدي"
        "CARD", "NETWORK", "TRANSFER" -> "شبكة"
        "CREDIT" -> "آجل"
        else -> value
    }

    private fun number(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else String.format(Locale.US, "%.2f", value)

    private fun money(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun renderLegacyReceipt(widthMm: Int, lines: List<String>, qrPayload: String): BufferedImage {
        require(widthMm == 58 || widthMm == 80) { "عرض الورق المدعوم 58 أو 80 مم" }
        val width = if (widthMm == 58) 384 else 576
        val qr = qrPayload.takeIf { it.isNotBlank() }?.let {
            QRCodeWriter().encode(it, BarcodeFormat.QR_CODE, 180, 180, mapOf(EncodeHintType.MARGIN to 1))
        }
        val lineHeight = if (widthMm == 58) 34 else 40
        val height = 38 + lines.size * lineHeight + if (qr == null) 30 else 220
        val image = BufferedImage(width, height, BufferedImage.TYPE_BYTE_BINARY)
        val g = image.createGraphics()
        try {
            g.color = AwtColor.WHITE
            g.fillRect(0, 0, width, height)
            g.color = AwtColor.BLACK
            var y = 34
            lines.forEachIndexed { index, line ->
                val font = Font(if (index == 0) "Tahoma" else "Arial", if (index == 0) Font.BOLD else Font.PLAIN, if (index == 0) 25 else 21)
                val layout = textLayout(line, font, g)
                val baseline = y + layout.ascent
                layout.draw(g, ((width - layout.advance) / 2f).coerceAtLeast(2f), baseline)
                y = (baseline + layout.descent + layout.leading + (lineHeight - layout.ascent - layout.descent - layout.leading).coerceAtLeast(0f)).toInt()
            }
            if (qr != null) {
                val left = (width - 180) / 2
                for (row in 0 until qr.height) for (col in 0 until qr.width) if (qr[col, row]) g.fillRect(left + col, y + 6 + row, 1, 1)
            }
        } finally { g.dispose() }
        return image
    }

    private fun encodeEscPosRaster(image: BufferedImage): ByteArray {
        val widthBytes = (image.width + 7) / 8
        val raster = ByteArray(widthBytes * image.height)
        for (y in 0 until image.height) for (x in 0 until image.width) {
            val rgb = image.getRGB(x, y)
            val luminance = (((rgb shr 16) and 0xFF) * 299 + ((rgb shr 8) and 0xFF) * 587 + (rgb and 0xFF) * 114) / 1000
            if (luminance < 160) {
                val offset = y * widthBytes + x / 8
                raster[offset] = (raster[offset].toInt() or (0x80 shr (x % 8))).toByte()
            }
        }
        val xL = widthBytes and 0xFF
        val xH = (widthBytes shr 8) and 0xFF
        val yL = image.height and 0xFF
        val yH = (image.height shr 8) and 0xFF
        return byteArrayOf(0x1D, 0x76, 0x30, 0x00, xL.toByte(), xH.toByte(), yL.toByte(), yH.toByte()) + raster
    }

    private inline fun java.awt.Graphics2D.useGraphics(block: (java.awt.Graphics2D) -> Unit) {
        try { block(this) } finally { dispose() }
    }
}
