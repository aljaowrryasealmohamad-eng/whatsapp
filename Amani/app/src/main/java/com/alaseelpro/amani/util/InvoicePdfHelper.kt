package com.alaseelpro.amani.util

import androidx.room.Embedded
import androidx.room.Relation
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.pdf.PdfDocument
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.alaseelpro.amani.data.local.InvoiceEntity
import com.alaseelpro.amani.data.local.InvoiceItemEntity
import com.alaseelpro.amani.data.local.LocalSettingsEntity
import com.alaseelpro.amani.printer.ReceiptBitmapRenderer
import com.alaseelpro.amani.printer.ReceiptData
import com.alaseelpro.amani.printer.ReceiptLine
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max

data class InvoiceWithItems(
    @Embedded val invoice: InvoiceEntity,
    @Relation(parentColumn = "invoiceUuid", entityColumn = "invoiceUuid") val items: List<InvoiceItemEntity>
)

object InvoicePdfHelper {
    fun createInvoicePdfFile(context: Context, invoiceWithItems: InvoiceWithItems, settings: LocalSettingsEntity): File =
        if (settings.paperWidthMm == 210) createA4InvoicePdfFile(context, invoiceWithItems, settings)
        else createReceiptInvoicePdfFile(context, invoiceWithItems, settings)

    private fun createReceiptInvoicePdfFile(context: Context, invoiceWithItems: InvoiceWithItems, settings: LocalSettingsEntity): File {
        val invoice = invoiceWithItems.invoice
        val data = ReceiptData(
            storeName = settings.storeName.ifBlank { "أرجوان الخير" },
            storePhone = settings.storePhone,
            invoiceNumber = invoice.invoiceNumber,
            pointCode = invoice.pointCode,
            customerName = invoice.customerName,
            customerPhone = invoice.customerPhone,
            paymentMethod = invoice.paymentMethod,
            createdAt = invoice.createdAt,
            items = invoiceWithItems.items.map { ReceiptLine(it.itemName, it.quantity, it.unitPrice, it.lineTotal) },
            discount = invoice.discount,
            subtotal = invoice.subtotal,
            total = invoice.total,
            taxRate = invoice.taxRate,
            taxAmount = invoice.taxAmount,
            footerText = settings.footerText,
            qrPayload = invoice.qrPayload ?: ("REF:INV-" + invoice.invoiceNumber + "|DATE:" + java.text.SimpleDateFormat("yyyy/MM/dd", java.util.Locale.US).format(java.util.Date(invoice.createdAt))),
            paperWidthMm = settings.paperWidthMm,
            storeAddress = settings.storeAddress,
            storeLogoPath = settings.storeLogoPath
        )
        val bitmap = ReceiptBitmapRenderer.render(data, renderScale = 2.0f)
        val document = PdfDocument()
        try {
            val pageWidth = (settings.paperWidthMm * 72f / 25.4f).toInt().coerceAtLeast(1)
            val pageHeight = (pageWidth * bitmap.height.toFloat() / bitmap.width).toInt().coerceAtLeast(1)
            val pageInfo = PdfDocument.PageInfo.Builder(pageWidth, pageHeight, 1).create()
            val page = document.startPage(pageInfo)
            page.canvas.drawBitmap(bitmap, null, RectF(0f, 0f, pageWidth.toFloat(), pageHeight.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
            document.finishPage(page)
            val directory = File(context.cacheDir, "invoices").apply { mkdirs() }
            val safeNumber = invoice.invoiceNumber.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val file = File(directory, "Invoice_${safeNumber}.pdf")
            FileOutputStream(file).use { document.writeTo(it) }
            return file
        } finally {
            document.close()
            bitmap.recycle()
        }
    }

    /**
     * Creates a standards-sized 595 x 842 point A4 invoice PDF.
     * Item rows flow across pages; the table heading repeats on continuation pages.
     */
    fun createA4InvoicePdfFile(
        context: Context,
        invoiceWithItems: InvoiceWithItems,
        settings: LocalSettingsEntity
    ): File {
        val invoice = invoiceWithItems.invoice
        val document = PdfDocument()
        val pageWidth = 595
        val pageHeight = 842
        val margin = 36f
        val right = pageWidth - margin
        val contentWidth = pageWidth - (margin * 2).toInt()
        val ink = Color.rgb(28, 37, 48)
        val muted = Color.rgb(92, 103, 115)
        val line = Color.rgb(218, 224, 230)
        val headerFill = Color.rgb(239, 243, 247)
        val rowFill = Color.rgb(250, 251, 252)
        var pageNumber = 1
        var page = document.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
        var canvas = page.canvas

        fun paint(size: Float, bold: Boolean = false, color: Int = ink): TextPaint =
            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = size
                this.color = color
                typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            }

        fun textLayout(value: String, width: Int, size: Float, bold: Boolean = false, color: Int = ink): StaticLayout {
            val safe = value.ifBlank { " " }
            return StaticLayout.Builder.obtain(safe, 0, safe.length, paint(size, bold, color), width.coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setTextDirection(TextDirectionHeuristics.RTL)
                .setIncludePad(false)
                .setLineSpacing(1f, 1.08f)
                .build()
        }

        fun drawText(value: String, x: Float, y: Float, width: Int, size: Float, bold: Boolean = false, color: Int = ink): Int {
            val layout = textLayout(value, width, size, bold, color)
            canvas.save()
            canvas.translate(x, y)
            layout.draw(canvas)
            canvas.restore()
            return layout.height
        }

        fun drawPageHeader(continuation: Boolean): Float {
            var y = 30f
            val logoFile = settings.storeLogoPath.takeIf { it.isNotBlank() }?.let(::File)
            if (!continuation && logoFile?.isFile == true) {
                runCatching {
                    val logo = android.graphics.BitmapFactory.decodeFile(logoFile.absolutePath)
                    if (logo != null) {
                        val maxW = 86f
                        val maxH = 62f
                        val scale = minOf(maxW / logo.width, maxH / logo.height)
                        val w = (logo.width * scale).coerceAtLeast(1f)
                        val h = (logo.height * scale).coerceAtLeast(1f)
                        canvas.drawBitmap(logo, null, RectF((pageWidth - w) / 2f, y, (pageWidth + w) / 2f, y + h), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                        y += h + 8f
                        logo.recycle()
                    }
                }
            }
            y += drawText(settings.storeName.ifBlank { "أرجوان الخير" }, margin, y, contentWidth, if (continuation) 18f else 22f, true)
            if (!continuation && settings.storeAddress.isNotBlank()) {
                y += drawText(settings.storeAddress, margin, y + 3f, contentWidth, 10.5f, false, muted) + 2f
            }
            if (!continuation && settings.storePhone.isNotBlank()) {
                y += drawText("الهاتف: ${settings.storePhone}", margin, y + 2f, contentWidth, 10.5f, false, muted) + 2f
            }
            y += drawText(
                if (continuation) "فاتورة ${invoice.invoiceNumber} — متابعة" else "فاتورة مبيعات",
                margin, y + 5f, contentWidth, 15f, true
            ) + 3f
            val date = SimpleDateFormat("yyyy/MM/dd  HH:mm", Locale.US).format(Date(invoice.createdAt))
            val info = "رقم الفاتورة: ${invoice.invoiceNumber}     التاريخ: $date"
            y += drawText(info, margin, y, contentWidth, 10.5f, true, muted) + 10f
            canvas.drawLine(margin, y, right, y, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = line; strokeWidth = 1f })
            return y + 12f
        }

        fun drawCustomerCard(top: Float): Float {
            val height = 78f
            val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = headerFill }
            canvas.drawRoundRect(RectF(margin, top, right, top + height), 8f, 8f, cardPaint)
            val colWidth = (contentWidth / 2f - 12f).toInt()
            drawText("بيانات العميل: ${invoice.customerName}", margin + 10f, top + 10f, colWidth, 11f, true)
            drawText("الجوال: ${invoice.customerPhone ?: "—"}", margin + 10f, top + 37f, colWidth, 10f, false, muted)
            drawText("النقطة: ${invoice.pointCode}", margin + contentWidth / 2f, top + 10f, colWidth, 11f, true)
            drawText("طريقة الدفع: ${paymentLabel(invoice.paymentMethod)}", margin + contentWidth / 2f, top + 37f, colWidth, 10f, false, muted)
            return top + height + 18f
        }

        val nameWidth = 238
        val quantityWidth = 68
        val priceWidth = 104
        val totalWidth = contentWidth - nameWidth - quantityWidth - priceWidth
        val nameLeft = right - nameWidth
        val quantityLeft = nameLeft - quantityWidth
        val priceLeft = quantityLeft - priceWidth
        val totalLeft = margin

        fun drawTableHeader(top: Float): Float {
            val h = 30f
            canvas.drawRoundRect(RectF(margin, top, right, top + h), 5f, 5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = headerFill })
            drawText("الصنف", nameLeft, top + 8f, nameWidth, 10.5f, true)
            drawText("الكمية", quantityLeft, top + 8f, quantityWidth, 10.5f, true)
            drawText("السعر", priceLeft, top + 8f, priceWidth, 10.5f, true)
            drawText("المجموع", totalLeft, top + 8f, totalWidth, 10.5f, true)
            return top + h
        }

        fun newContinuationPage(): Float {
            document.finishPage(page)
            pageNumber++
            page = document.startPage(PdfDocument.PageInfo.Builder(pageWidth, pageHeight, pageNumber).create())
            canvas = page.canvas
            return drawTableHeader(drawPageHeader(true) + 6f)
        }

        try {
            var y = drawPageHeader(false)
            y = drawCustomerCard(y)
            y = drawTableHeader(y)
            val rowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = rowFill }
            val dividerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = line; strokeWidth = 0.7f }

            invoiceWithItems.items.forEachIndexed { index, item ->
                val nameLayout = textLayout(item.itemName, nameWidth - 12, 10.5f)
                val rowHeight = max(34f, nameLayout.height + 14f)
                if (y + rowHeight > 690f) y = newContinuationPage()
                if (index % 2 == 0) canvas.drawRect(margin, y, right, y + rowHeight, rowPaint)
                canvas.save()
                canvas.translate(nameLeft + 6f, y + 7f)
                nameLayout.draw(canvas)
                canvas.restore()
                drawText(number(item.quantity), quantityLeft, y + 10f, quantityWidth, 10f)
                drawText(money(item.unitPrice), priceLeft, y + 10f, priceWidth, 10f)
                drawText(money(item.lineTotal), totalLeft, y + 10f, totalWidth, 10f, true)
                canvas.drawLine(margin, y + rowHeight, right, y + rowHeight, dividerPaint)
                y += rowHeight
            }

            if (y + 190f > 800f) y = newContinuationPage()
            y += 18f
            val amountPaint = paint(11f, false)
            val boldAmountPaint = paint(14f, true)
            fun amountRow(label: String, value: Double, bold: Boolean = false) {
                val p = if (bold) boldAmountPaint else amountPaint
                p.textAlign = Paint.Align.RIGHT
                val baseline = y - p.fontMetrics.ascent
                canvas.drawText(label, right, baseline, p)
                p.textAlign = Paint.Align.LEFT
                canvas.drawText("${money(value)} ر.س", margin, baseline, p)
                y += if (bold) 27f else 22f
            }
            amountRow("المجموع الفرعي", invoice.subtotal)
            amountRow("الخصم", invoice.discount)
            canvas.drawLine(margin, y, right, y, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = line; strokeWidth = 1f })
            y += 8f
            amountRow("الإجمالي النهائي", invoice.total, true)

            val qrPayload = invoice.qrPayload ?: ("REF:INV-" + invoice.invoiceNumber + "|DATE:" + java.text.SimpleDateFormat("yyyy/MM/dd", java.util.Locale.US).format(java.util.Date(invoice.createdAt)))
            val qr = com.alaseelpro.amani.data.local.QrCodeGenerator.createBitmap(qrPayload, 92)
            canvas.drawBitmap(qr, null, RectF(margin, y + 4f, margin + 92f, y + 96f), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            qr.recycle()
            drawText("شكراً لثقتكم", margin + 104f, y + 25f, (contentWidth - 104).toInt(), 17f, true)
            if (settings.footerText.isNotBlank()) {
                drawText(settings.footerText, margin + 104f, y + 52f, (contentWidth - 104).toInt(), 10f, false, muted)
            }
            val pageLabel = paint(8f, false, muted).apply { textAlign = Paint.Align.CENTER }
            canvas.drawText("صفحة $pageNumber", pageWidth / 2f, 824f, pageLabel)

            document.finishPage(page)
            val directory = File(context.cacheDir, "invoices").apply { mkdirs() }
            val safeNumber = invoice.invoiceNumber.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val file = File(directory, "Invoice_${safeNumber}_A4.pdf")
            FileOutputStream(file).use { document.writeTo(it) }
            return file
        } finally {
            document.close()
        }
    }

    private fun paymentLabel(value: String): String = when (value) {
        "CASH" -> "نقدي"
        "CARD" -> "شبكة / تحويل"
        "CREDIT" -> "آجل"
        else -> value
    }

    private fun number(value: Double): String =
        if (value % 1.0 == 0.0) value.toLong().toString() else String.format(Locale.US, "%.2f", value)

    private fun money(value: Double): String = String.format(Locale.US, "%,.2f", value)

    fun savePdfToDownloads(context: Context, invoiceWithItems: InvoiceWithItems, settings: LocalSettingsEntity): Result<String> = runCatching {
        val source = createInvoicePdfFile(context, invoiceWithItems, settings)
        val name = source.name
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/AmaniInvoices")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("تعذر إنشاء ملف في مجلد التنزيلات")
            try {
                resolver.openOutputStream(uri)?.use { output -> source.inputStream().use { it.copyTo(output) } }
                    ?: error("تعذر فتح ملف التنزيلات")
                val completed = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
                resolver.update(uri, completed, null, null)
            } catch (error: Exception) {
                resolver.delete(uri, null, null)
                throw error
            }
        } else {
            @Suppress("DEPRECATION")
            val directory = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AmaniInvoices")
            check(directory.exists() || directory.mkdirs()) { "تعذر إنشاء مجلد التنزيلات" }
            source.copyTo(File(directory, name), overwrite = true)
        }
        "Downloads/AmaniInvoices/$name"
    }

    fun shareInvoiceAsPdf(context: Context, invoiceWithItems: InvoiceWithItems, settings: LocalSettingsEntity) {
        val file = createInvoicePdfFile(context, invoiceWithItems, settings)
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "مشاركة الفاتورة PDF")
        if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }
}
