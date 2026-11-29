package com.alaseelpro.amani.util

import androidx.room.Embedded
import androidx.room.Relation
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.pdf.PdfDocument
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

data class InvoiceWithItems(
    @Embedded val invoice: InvoiceEntity,
    @Relation(parentColumn = "invoiceUuid", entityColumn = "invoiceUuid") val items: List<InvoiceItemEntity>
)

object InvoicePdfHelper {
    fun createInvoicePdfFile(context: Context, invoiceWithItems: InvoiceWithItems, settings: LocalSettingsEntity): File {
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
            footerText = settings.footerText,
            qrPayload = invoice.qrPayload ?: "${invoice.invoiceNumber}|${invoice.total}",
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
