package com.alaseelpro.amani.util

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.FileProvider
import com.alaseelpro.amani.data.local.LocalSettingsEntity
import com.alaseelpro.amani.data.local.PurchaseWithItems
import com.alaseelpro.amani.data.local.SupplierEntity
import com.alaseelpro.amani.data.local.SupplierLedgerEntity
import java.io.File
import java.io.FileOutputStream
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class SupplierStatementFilter(val arabicLabel: String, val fileSuffix: String) {
    ALL("الكل", "ALL"), CREDIT("الآجل فقط", "CREDIT"),
    CARD("الشبكة فقط", "CARD"), CASH("النقد فقط", "CASH")
}

data class SupplierStatementRow(
    val timestamp: Long, val date: String, val reference: String, val details: String,
    val payment: String, val amount: Double, val credit: Double, val paid: Double, val balance: Double, val category: String
)

object SupplierStatementPdfHelper {
    private const val PAGE_WIDTH = 595
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 30f
    private val money = DecimalFormat("#,##0.00")

    fun buildRows(purchases: List<PurchaseWithItems>, ledger: List<SupplierLedgerEntity>, filter: SupplierStatementFilter): List<SupplierStatementRow> {
        val rows = mutableListOf<SupplierStatementRow>()
        purchases.forEach { relation ->
            val p = relation.purchase
            val payment = when (p.paymentMethod) { "CREDIT" -> "آجل"; "CARD" -> "الشبكة"; else -> "نقدي" }
            val detail = relation.items.joinToString("، ") { "${it.itemName} × ${it.quantity} @ ${fmt(it.unitCost)}" }
            rows += SupplierStatementRow(p.createdAt, date(p.createdAt),
                listOf(p.purchaseNumber, p.supplierInvoiceRef).filter { it.isNotBlank() }.joinToString(" / "),
                "فاتورة مشتريات: $detail", payment, p.total,
                if (p.paymentMethod == "CREDIT") p.total else 0.0,
                0.0, 0.0, p.paymentMethod)
        }
        ledger.forEach { entry ->
            if (entry.paidToSupplier <= 0.0) return@forEach
            val card = entry.description.contains("CARD", true) || entry.description.contains("الشبكة")
            rows += SupplierStatementRow(entry.createdAt, date(entry.createdAt), "سند صرف",
                entry.description, if (card) "الشبكة" else "نقدي", entry.paidToSupplier, 0.0, entry.paidToSupplier, 0.0, if (card) "CARD" else "CASH")
        }
        var balance = 0.0
        val balancedRows = rows.sortedWith(compareBy<SupplierStatementRow> { it.timestamp }.thenBy { it.reference }).map {
            balance += it.credit - it.paid
            it.copy(balance = balance)
        }
        return balancedRows.filter { row ->
            when (filter) {
                SupplierStatementFilter.ALL -> true
                SupplierStatementFilter.CREDIT -> row.category == "CREDIT"
                SupplierStatementFilter.CARD -> row.category == "CARD"
                SupplierStatementFilter.CASH -> row.category == "CASH"
            }
        }
    }

    fun createSupplierStatementPdfFile(context: Context, supplier: SupplierEntity, purchases: List<PurchaseWithItems>,
        ledger: List<SupplierLedgerEntity>, settings: LocalSettingsEntity, filter: SupplierStatementFilter): File {
        val rows = buildRows(purchases, ledger, filter)
        val logo = settings.storeLogoPath.takeIf { it.isNotBlank() }?.let { BitmapFactory.decodeFile(it) }
        val doc = PdfDocument()
        val regular = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.BLACK; textSize = 9.5f; typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
        val bold = Paint(regular).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD) }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.LTGRAY; strokeWidth = 0.7f; style = Paint.Style.STROKE }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.rgb(242, 245, 248); style = Paint.Style.FILL }
        val left = MARGIN
        val right = PAGE_WIDTH - MARGIN
        val widths = floatArrayOf(78f, 64f, 126f, 82f, 72f, 83f)
        val rights = FloatArray(widths.size)
        var edge = right
        widths.indices.forEach { i -> rights[i] = edge; edge -= widths[i] }
        var pageNumber = 0
        var page: PdfDocument.Page? = null
        var canvas: Canvas? = null
        var y = 0f
        fun drawRight(text: String, x: Float, baseline: Float, source: Paint = regular, maxWidth: Float = 1000f) {
            var value = text
            while (value.isNotEmpty() && source.measureText(value) > maxWidth) value = value.dropLast(1)
            canvas?.drawText(value, x, baseline, Paint(source).apply { textAlign = Paint.Align.RIGHT })
        }
        fun drawCenter(text: String, x: Float, baseline: Float, source: Paint = regular) {
            canvas?.drawText(text, x, baseline, Paint(source).apply { textAlign = Paint.Align.CENTER })
        }
        fun tableHeader() {
            val c = canvas ?: return
            c.drawRect(left, y, right, y + 29f, fill); c.drawRect(left, y, right, y + 29f, stroke)
            val labels = arrayOf("اليوم والتاريخ", "رقم الفاتورة", "البيان والأصناف", "الدفع", "المبلغ", "الرصيد")
            labels.indices.forEach { i ->
                drawRight(labels[i], rights[i] - 4f, y + 19f, bold, widths[i] - 7f)
                if (i > 0) c.drawLine(rights[i], y, rights[i], y + 29f, stroke)
            }
            y += 29f
        }
        fun finishPage() {
            drawCenter("صفحة $pageNumber", PAGE_WIDTH / 2f, PAGE_HEIGHT - 15f)
            page?.let { doc.finishPage(it) }; page = null; canvas = null
        }
        fun beginPage(first: Boolean) {
            pageNumber++
            page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNumber).create())
            canvas = page!!.canvas
            y = 32f
            if (first) {
                logo?.let { bmp ->
                    val scale = minOf(88f / bmp.width, 58f / bmp.height)
                    canvas!!.drawBitmap(bmp, null, RectF(left, y, left + bmp.width * scale, y + bmp.height * scale), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                }
                drawRight(settings.storeName.ifBlank { "أرجوان الخير" }, right, y + 16f, Paint(bold).apply { textSize = 16f }, 360f)
                drawRight(settings.storeAddress, right, y + 33f, regular, 360f)
                drawRight("الهاتف: ${settings.storePhone}", right, y + 48f, regular, 360f)
                y += 72f
                drawCenter("كشف حساب مورد تفصيلي", PAGE_WIDTH / 2f, y + 8f, Paint(bold).apply { textSize = 16f })
                drawCenter("نوع الكشف: ${filter.arabicLabel}", PAGE_WIDTH / 2f, y + 26f, bold)
                drawCenter("تاريخ الإصدار: ${SimpleDateFormat("yyyy/MM/dd HH:mm", Locale("ar")).format(Date())}", PAGE_WIDTH / 2f, y + 43f)
                y += 55f
                val card = RectF(left, y, right, y + 68f)
                canvas!!.drawRoundRect(card, 7f, 7f, fill); canvas!!.drawRoundRect(card, 7f, 7f, stroke)
                drawRight("بيانات المورد: ${supplier.name}", right - 10f, y + 18f, bold, 500f)
                drawRight("الجوال: ${supplier.phone.ifBlank { "—" }}", right - 10f, y + 37f, regular, 500f)
                drawRight("الرصيد المستحق حالياً: ${fmt(supplier.balanceOwed)} ر.س", right - 10f, y + 55f, bold, 500f)
                y += 82f
            } else {
                drawRight("كشف حساب المورد: ${supplier.name}", right, y + 5f, bold, 520f)
                y += 18f
            }
            tableHeader()
        }
        try {
            beginPage(true)
            rows.forEach { row ->
                val detailLines = wrapText(row.details, widths[2] - 10f, regular, maxLines = 5)
                val rowHeight = maxOf(40f, detailLines.size * 12f + 16f)
                if (y + rowHeight > PAGE_HEIGHT - 38f) { finishPage(); beginPage(false) }
                val top = y
                canvas!!.drawRect(left, top, right, top + rowHeight, stroke)
                val cells = arrayOf(row.date, row.reference, "", row.payment, fmt(row.amount), fmt(row.balance))
                cells.indices.filter { it != 2 }.forEach { i ->
                    drawRight(cells[i], rights[i] - 4f, top + rowHeight / 2f + 3f, if (i == 5) bold else regular, widths[i] - 7f)
                }
                detailLines.forEachIndexed { index, line ->
                    drawRight(line, rights[2] - 4f, top + 13f + index * 12f, regular, widths[2] - 7f)
                }
                y += rowHeight
            }
            if (y + 88f > PAGE_HEIGHT - 35f) { finishPage(); beginPage(false) }
            val top = y + 8f
            val summary = RectF(left, top, right, top + 66f)
            canvas!!.drawRoundRect(summary, 7f, 7f, fill); canvas!!.drawRoundRect(summary, 7f, 7f, stroke)
            drawRight("إجمالي المشتريات المعروضة: ${fmt(rows.filter { it.reference != "سند صرف" }.sumOf { it.amount })} ر.س", right - 10f, top + 20f, bold, 510f)
            drawRight("إجمالي سندات الصرف: ${fmt(rows.sumOf { it.paid })} ر.س", right - 10f, top + 40f, regular, 510f)
            drawRight("الرصيد المستحق الحالي: ${fmt(supplier.balanceOwed)} ر.س", right - 10f, top + 58f, bold, 510f)
            finishPage()
            val folder = File(context.cacheDir, "supplier-statements").apply { mkdirs() }
            val safe = supplier.name.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").take(55)
            val file = File(folder, "Supplier_${safe}_${filter.fileSuffix}.pdf")
            FileOutputStream(file).use { doc.writeTo(it) }
            return file
        } finally { doc.close(); logo?.recycle() }
    }

    fun saveSupplierStatementPdfToDownloads(context: Context, supplier: SupplierEntity, purchases: List<PurchaseWithItems>,
        ledger: List<SupplierLedgerEntity>, settings: LocalSettingsEntity, filter: SupplierStatementFilter): Result<String> = runCatching {
        val source = createSupplierStatementPdfFile(context, supplier, purchases, ledger, settings, filter)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, source.name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/AmaniStatements")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("تعذر إنشاء ملف كشف المورد في التنزيلات")
            try {
                resolver.openOutputStream(uri)?.use { output -> source.inputStream().use { it.copyTo(output) } } ?: error("تعذر فتح ملف كشف المورد")
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (error: Exception) { resolver.delete(uri, null, null); throw error }
        } else {
            @Suppress("DEPRECATION")
            val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AmaniStatements")
            check(folder.exists() || folder.mkdirs()) { "تعذر إنشاء مجلد التنزيلات" }
            source.copyTo(File(folder, source.name), overwrite = true)
        }
        "Downloads/AmaniStatements/${source.name}"
    }

    fun shareSupplierStatementAsPdf(context: Context, supplier: SupplierEntity, purchases: List<PurchaseWithItems>,
        ledger: List<SupplierLedgerEntity>, settings: LocalSettingsEntity, filter: SupplierStatementFilter) {
        val file = createSupplierStatementPdfFile(context, supplier, purchases, ledger, settings, filter)
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply { type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val chooser = Intent.createChooser(send, "مشاركة كشف حساب المورد PDF")
        if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }

    private fun wrapText(text: String, maxWidth: Float, paint: Paint, maxLines: Int): List<String> {
        if (text.isBlank()) return listOf("")
        val words = text.split(Regex("\\s+"))
        val lines = mutableListOf<String>()
        var current = ""
        words.forEach { word ->
            val candidate = if (current.isEmpty()) word else "$current $word"
            if (paint.measureText(candidate) <= maxWidth) {
                current = candidate
            } else {
                if (current.isNotEmpty()) lines += current
                current = word
            }
        }
        if (current.isNotEmpty()) lines += current
        if (lines.size <= maxLines) return lines
        val visible = lines.take(maxLines).toMutableList()
        var last = visible.last()
        while (last.isNotEmpty() && paint.measureText("$last…") > maxWidth) last = last.dropLast(1)
        visible[visible.lastIndex] = "$last…"
        return visible
    }

    private fun fmt(value: Double): String = money.format(value)
    private fun date(timestamp: Long): String = SimpleDateFormat("EEE yyyy/MM/dd", Locale("ar")).format(Date(timestamp))
}
