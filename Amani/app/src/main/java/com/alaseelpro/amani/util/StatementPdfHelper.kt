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
import com.alaseelpro.amani.data.local.CustomerEntity
import com.alaseelpro.amani.data.local.CustomerLedgerEntity
import com.alaseelpro.amani.data.local.LocalSettingsEntity
import java.io.File
import java.io.FileOutputStream
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class StatementFilter(val arabicLabel: String, val fileSuffix: String) {
    ALL("الكل (جميع العمليات)", "ALL"),
    CREDIT("الآجل فقط", "CREDIT"),
    CARD("الشبكة / التحويل فقط", "CARD"),
    CASH("النقد فقط", "CASH")
}

data class StatementRow(
    val timestamp: Long, val dayAndDate: String, val reference: String, val details: String,
    val amount: Double, val debit: Double, val credit: Double, val runningBalance: Double
)

object StatementPdfHelper {
    private const val PAGE_WIDTH = 595
    private const val PAGE_HEIGHT = 842
    private const val MARGIN = 30f
    private val moneyFormat = DecimalFormat("#,##0.00")
    private data class RawRow(
        val timestamp: Long, val reference: String, val details: String, val amount: Double,
        val debit: Double, val credit: Double, val category: String, val sequence: Int
    )

    fun buildStatementRows(invoices: List<InvoiceWithItems>, ledger: List<CustomerLedgerEntity>, filter: StatementFilter): List<StatementRow> {
        val raw = mutableListOf<RawRow>()
        invoices.forEach { relation ->
            val invoice = relation.invoice
            val label = when (invoice.paymentMethod) { "CREDIT" -> "آجل"; "CARD" -> "الشبكة"; else -> "نقدي" }
            val settled = invoice.paymentMethod != "CREDIT"
            raw += RawRow(invoice.createdAt, invoice.invoiceNumber, "فاتورة مبيعات - $label",
                invoice.total, invoice.total, if (settled) invoice.total else 0.0, invoice.paymentMethod, 1)
        }
        ledger.forEach { entry ->
            if (entry.debit > 0.0 && entry.description.startsWith("فاتورة آجلة رقم")) return@forEach
            if (entry.debit > 0.0) {
                raw += RawRow(entry.createdAt, "—", entry.description, entry.debit, entry.debit, 0.0, "OPENING", 0)
            } else if (entry.credit > 0.0) {
                val method = entry.paymentMethod ?: "CASH"
                val category = if (method in setOf("MADA", "BANK_TRANSFER", "CARD")) "CARD_PAYMENT" else "CASH_PAYMENT"
                val methodLabel = when (method) { "MADA" -> "شبكة مدى"; "BANK_TRANSFER" -> "تحويل بنكي"; else -> "نقدي" }
                val detail = buildString {
                    append(entry.description); append(" - "); append(methodLabel)
                    entry.note?.takeIf { it.isNotBlank() }?.let { append(" - "); append(it) }
                }
                raw += RawRow(entry.createdAt, "سند قبض", detail, entry.credit, 0.0, entry.credit, category, 2)
            }
        }
        var balance = 0.0
        val allRows = raw.sortedWith(compareBy<RawRow> { it.timestamp }.thenBy { it.sequence }.thenBy { it.reference }).map { item ->
            balance += item.debit - item.credit
            StatementRow(item.timestamp, SimpleDateFormat("EEEE yyyy/MM/dd", Locale("ar")).format(Date(item.timestamp)),
                item.reference, item.details, item.amount, item.debit, item.credit, balance) to item.category
        }
        return allRows.filter { (_, category) ->
            when (filter) {
                StatementFilter.ALL -> true
                StatementFilter.CREDIT -> category == "CREDIT" || category == "OPENING"
                StatementFilter.CARD -> category == "CARD" || category == "CARD_PAYMENT"
                StatementFilter.CASH -> category == "CASH" || category == "CASH_PAYMENT"
            }
        }.map { it.first }
    }

    fun createStatementPdfFile(context: Context, customer: CustomerEntity, invoices: List<InvoiceWithItems>,
        ledger: List<CustomerLedgerEntity>, settings: LocalSettingsEntity, filter: StatementFilter): File {
        val rows = buildStatementRows(invoices, ledger, filter)
        val selectedInvoices = invoices.filter { invoiceMatches(it.invoice.paymentMethod, filter) }
        val totalSales = selectedInvoices.sumOf { it.invoice.total }
        val totalReceipts = rows.filter { it.reference == "سند قبض" }.sumOf { it.credit }
        val logo = settings.storeLogoPath.takeIf { it.isNotBlank() }?.let { BitmapFactory.decodeFile(it) }
        val doc = PdfDocument()
        var pageNo = 0
        var page: PdfDocument.Page? = null
        var canvas: Canvas? = null
        var y = 0f
        val regular = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK; textSize = 10f
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val bold = Paint(regular).apply { typeface = Typeface.create("sans-serif", Typeface.BOLD) }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.LTGRAY; strokeWidth = 0.7f; style = Paint.Style.STROKE
        }
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.rgb(242, 245, 248); style = Paint.Style.FILL
        }
        val left = MARGIN
        val right = PAGE_WIDTH - MARGIN
        val widths = floatArrayOf(85f, 70f, 145f, 75f, 75f, 85f)
        val rights = FloatArray(6)
        var x = right
        for (i in widths.indices) { rights[i] = x; x -= widths[i] }

        fun drawRight(text: String, edge: Float, baseline: Float, source: Paint = regular, maxWidth: Float = 1000f) {
            var value = text
            while (value.isNotEmpty() && source.measureText(value) > maxWidth) value = value.dropLast(1)
            canvas?.drawText(value, edge, baseline, Paint(source).apply { textAlign = Paint.Align.RIGHT })
        }
        fun drawCenter(text: String, center: Float, baseline: Float, source: Paint = regular) {
            canvas?.drawText(text, center, baseline, Paint(source).apply { textAlign = Paint.Align.CENTER })
        }
        fun tableHeader() {
            val c = canvas ?: return
            val top = y
            val bottom = y + 30f
            c.drawRect(left, top, right, bottom, fill); c.drawRect(left, top, right, bottom, stroke)
            val labels = arrayOf("اليوم والتاريخ", "رقم الفاتورة", "البيان / الدفع", "مدين", "دائن (سداد)", "الرصيد")
            var edge = left
            for (i in widths.indices.reversed()) { c.drawLine(edge, top, edge, bottom, stroke); edge += widths[i] }
            labels.indices.forEach { i -> drawRight(labels[i], rights[i] - 5f, top + 19f, bold, widths[i] - 8f) }
            y = bottom
        }
        fun finishPage() {
            drawCenter("صفحة $pageNo", PAGE_WIDTH / 2f, PAGE_HEIGHT - 15f)
            page?.let { doc.finishPage(it) }
            page = null; canvas = null
        }
        fun beginPage(first: Boolean) {
            pageNo++
            page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_WIDTH, PAGE_HEIGHT, pageNo).create())
            canvas = page!!.canvas
            y = 34f
            if (first) {
                logo?.let { bmp ->
                    val scale = minOf(92f / bmp.width, 62f / bmp.height)
                    canvas!!.drawBitmap(bmp, null, RectF(left, y, left + bmp.width * scale, y + bmp.height * scale),
                        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                }
                drawRight(settings.storeName.ifBlank { "أرجوان الخير" }, right, y + 17f, Paint(bold).apply { textSize = 17f }, 360f)
                drawRight(settings.storeAddress, right, y + 34f, regular, 360f)
                drawRight("الهاتف: ${settings.storePhone}", right, y + 49f, regular, 360f)
                y += 76f
                drawCenter("كشف حساب عميل تفصيلي", PAGE_WIDTH / 2f, y + 8f, Paint(bold).apply { textSize = 16f })
                drawCenter("نوع الكشف: ${filter.arabicLabel}", PAGE_WIDTH / 2f, y + 26f, bold)
                val issued = SimpleDateFormat("yyyy/MM/dd HH:mm", Locale("ar")).format(Date())
                drawCenter("تاريخ الإصدار: $issued", PAGE_WIDTH / 2f, y + 43f)
                y += 56f
                val card = RectF(left, y, right, y + 72f)
                canvas!!.drawRoundRect(card, 7f, 7f, fill); canvas!!.drawRoundRect(card, 7f, 7f, stroke)
                drawRight("بيانات العميل: ${customer.name}", right - 10f, y + 18f, bold, 510f)
                drawRight("الجوال: ${customer.phone ?: "—"}", right - 10f, y + 36f, regular, 510f)
                drawRight("حد الائتمان: ${fmt(customer.creditLimit)} ر.س", right - 10f, y + 54f, regular, 245f)
                drawRight("الرصيد الحالي المستحق: ${fmt(customer.balance)} ر.س", left + 250f, y + 54f,
                    Paint(bold).apply { color = android.graphics.Color.rgb(170, 30, 30) }, 245f)
                y += 86f
            } else {
                drawRight("كشف حساب: ${customer.name}", right, y + 5f, bold, 520f)
                y += 18f
            }
            tableHeader()
        }
        try {
            beginPage(true)
            rows.forEach { row ->
                if (y + 34f > PAGE_HEIGHT - 38f) { finishPage(); beginPage(false) }
                val top = y
                canvas!!.drawRect(left, top, right, top + 34f, stroke)
                val cells = arrayOf(row.dayAndDate, row.reference, row.details,
                    if (row.debit > 0.0) fmt(row.debit) else "—",
                    if (row.credit > 0.0) fmt(row.credit) else "—", fmt(row.runningBalance))
                cells.indices.forEach { i ->
                    drawRight(cells[i], rights[i] - 4f, top + 21f, if (i == 5) bold else regular, widths[i] - 7f)
                }
                y += 34f
            }
            if (y + 105f > PAGE_HEIGHT - 36f) { finishPage(); beginPage(false) }
            val top = y + 10f
            val summary = RectF(left, top, right, top + 82f)
            canvas!!.drawRoundRect(summary, 7f, 7f, fill); canvas!!.drawRoundRect(summary, 7f, 7f, stroke)
            drawRight("الملخص الختامي", right - 10f, top + 18f, bold)
            drawRight("عدد الفواتير: ${selectedInvoices.size}", right - 10f, top + 38f, regular, 250f)
            drawRight("إجمالي المبيعات: ${fmt(totalSales)} ر.س", right - 10f, top + 58f, regular, 250f)
            drawRight("إجمالي السداد: ${fmt(totalReceipts)} ر.س", left + 250f, top + 38f, regular, 240f)
            drawRight("الرصيد النهائي المستحق: ${fmt(customer.balance)} ر.س", left + 250f, top + 58f, bold, 240f)
            finishPage()
            val folder = File(context.cacheDir, "statements").apply { mkdirs() }
            val safeName = customer.name.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").take(60)
            val file = File(folder, "Statement_${safeName}_${filter.fileSuffix}.pdf")
            FileOutputStream(file).use { doc.writeTo(it) }
            return file
        } finally { doc.close(); logo?.recycle() }
    }

    fun saveStatementPdfToDownloads(context: Context, customer: CustomerEntity, invoices: List<InvoiceWithItems>,
        ledger: List<CustomerLedgerEntity>, settings: LocalSettingsEntity, filter: StatementFilter): Result<String> = runCatching {
        val source = createStatementPdfFile(context, customer, invoices, ledger, settings, filter)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, source.name)
                put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/AmaniStatements")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("تعذر إنشاء ملف كشف الحساب في التنزيلات")
            try {
                resolver.openOutputStream(uri)?.use { output -> source.inputStream().use { it.copyTo(output) } }
                    ?: error("تعذر فتح ملف كشف الحساب")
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

    fun shareStatementAsPdf(context: Context, customer: CustomerEntity, invoices: List<InvoiceWithItems>,
        ledger: List<CustomerLedgerEntity>, settings: LocalSettingsEntity, filter: StatementFilter) {
        val file = createStatementPdfFile(context, customer, invoices, ledger, settings, filter)
        val uri: Uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "مشاركة كشف الحساب PDF")
        if (context !is android.app.Activity) chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }

    private fun invoiceMatches(method: String, filter: StatementFilter): Boolean = when (filter) {
        StatementFilter.ALL -> true
        StatementFilter.CREDIT -> method == "CREDIT"
        StatementFilter.CARD -> method == "CARD"
        StatementFilter.CASH -> method == "CASH"
    }
    private fun fmt(value: Double): String = moneyFormat.format(value)
}
