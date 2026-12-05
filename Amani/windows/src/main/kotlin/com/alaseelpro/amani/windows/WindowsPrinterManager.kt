package com.alaseelpro.amani.windows

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.awt.Color as AwtColor
import java.awt.Desktop
import java.awt.Font
import java.awt.RenderingHints
import java.awt.font.TextLayout
import java.text.AttributedString
import java.awt.font.TextAttribute
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.util.Base64
import javax.print.Doc
import javax.print.DocFlavor
import javax.print.PrintService
import javax.print.PrintServiceLookup
import javax.print.SimpleDoc
import javax.imageio.ImageIO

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
        val image = renderReceipt(widthMm, lines, qrPayload)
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
        val fields = listOf(sellerName, sellerVatNumber, timestamp, totalWithVat, vatAmount)
        val output = ByteArrayOutputStream()
        fields.forEachIndexed { index, value ->
            val bytes = value.toByteArray(StandardCharsets.UTF_8)
            require(bytes.size <= 255) { "حقل TLV أطول من الحد المسموح" }
            output.write(index + 1)
            output.write(bytes.size)
            output.write(bytes)
        }
        return Base64.getEncoder().encodeToString(output.toByteArray())
    }

    fun writeReceiptPreview(
        destination: File,
        widthMm: Int,
        lines: List<String>,
        qrPayload: String
    ): File {
        require(widthMm == 58 || widthMm == 80) { "عرض الورق المدعوم 58 أو 80 مم" }
        destination.absoluteFile.parentFile?.mkdirs()
        val image = renderReceipt(widthMm, lines, qrPayload)
        check(ImageIO.write(image, "png", destination)) { "تعذر حفظ معاينة الإيصال PNG" }
        return destination
    }

    private fun renderReceipt(widthMm: Int, lines: List<String>, qrPayload: String): BufferedImage {
        val width = if (widthMm == 58) 384 else 576
        val qr = qrPayload.takeIf { it.isNotBlank() }?.let { value ->
            QRCodeWriter().encode(value, BarcodeFormat.QR_CODE, 180, 180, mapOf(EncodeHintType.MARGIN to 1))
        }
        val lineHeight = if (widthMm == 58) 34 else 40
        val height = 38 + lines.size * lineHeight + if (qr == null) 30 else 220
        val image = BufferedImage(width, height, BufferedImage.TYPE_BYTE_BINARY)
        val g = image.createGraphics()
        try {
            g.color = AwtColor.WHITE
            g.fillRect(0, 0, width, height)
            g.color = AwtColor.BLACK
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            var y = 34
            lines.forEachIndexed { index, line ->
                val font = Font(
                    if (index == 0) "Tahoma" else "Arial",
                    if (index == 0) Font.BOLD else Font.PLAIN,
                    if (index == 0) 25 else 21
                )
                drawReceiptLine(g, line, width, y, font)
                y += lineHeight
            }
            if (qr != null) {
                val qrSize = 180
                val left = (width - qrSize) / 2
                val top = y + 6
                for (row in 0 until qr.height) for (col in 0 until qr.width) {
                    if (qr[col, row]) g.fillRect(left + col, top + row, 1, 1)
                }
            }
        } finally {
            g.dispose()
        }
        return image
    }

    private fun drawReceiptLine(
        graphics: java.awt.Graphics2D,
        value: String,
        canvasWidth: Int,
        baseline: Int,
        font: Font
    ) {
        if (value.isBlank()) return
        val attributed = AttributedString(value)
        attributed.addAttribute(TextAttribute.FONT, font)
        attributed.addAttribute(TextAttribute.RUN_DIRECTION, TextAttribute.RUN_DIRECTION_RTL)
        val layout = TextLayout(attributed.iterator, graphics.fontRenderContext)
        graphics.color = AwtColor.BLACK
        layout.draw(graphics, ((canvasWidth - layout.advance) / 2f).coerceAtLeast(2f), baseline.toFloat())
    }

    private fun encodeEscPosRaster(image: BufferedImage): ByteArray {
        val widthBytes = (image.width + 7) / 8
        val height = image.height
        val raster = ByteArray(widthBytes * height)
        for (y in 0 until height) {
            for (x in 0 until image.width) {
                val rgb = image.getRGB(x, y)
                val luminance = (((rgb shr 16) and 0xFF) * 299 +
                    ((rgb shr 8) and 0xFF) * 587 + (rgb and 0xFF) * 114) / 1000
                if (luminance < 160) {
                    val offset = y * widthBytes + x / 8
                    raster[offset] = (raster[offset].toInt() or (0x80 shr (x % 8))).toByte()
                }
            }
        }
        val xL = widthBytes and 0xFF
        val xH = (widthBytes shr 8) and 0xFF
        val yL = height and 0xFF
        val yH = (height shr 8) and 0xFF
        return byteArrayOf(0x1D, 0x76, 0x30, 0x00, xL.toByte(), xH.toByte(), yL.toByte(), yH.toByte()) + raster
    }
}
