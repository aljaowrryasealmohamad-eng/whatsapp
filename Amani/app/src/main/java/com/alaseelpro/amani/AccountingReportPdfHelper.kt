package com.alaseelpro.amani

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Environment
import androidx.core.content.FileProvider
import com.alaseelpro.amani.data.backup.DatabaseBackupManager
import com.alaseelpro.amani.data.local.IssuedReportEntity
import com.alaseelpro.amani.data.local.PosDao
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

object AccountingReportPdfHelper {
    private val dateFmt = SimpleDateFormat("yyyy/MM/dd", Locale.US)
    private val moneyFmt = java.text.DecimalFormat("#,##0.00", java.text.DecimalFormatSymbols(Locale.US))
    private val navy = Color.rgb(0x16, 0x2B, 0x49)
    private val gold = Color.rgb(0xC5, 0xA0, 0x59)
    private val cardFill = Color.rgb(0xF3, 0xF4, 0xF6)
    private val cardStroke = Color.rgb(0xCB, 0xD5, 0xE1)
    private val expenseRed = Color.rgb(0xB9, 0x1C, 0x1C)
    private val profitGreen = Color.rgb(0x15, 0x80, 0x3D)
    private val rowAlt = Color.rgb(0xF8, 0xFA, 0xFC)

    suspend fun save(context: Context, dao: PosDao, type: String, fromMs: Long, toMs: Long, branch: String, previewOnly: Boolean = false): File =
        withContext(Dispatchers.IO) {
            require(type in setOf("SALES", "PURCHASES", "DEBTS", "EXPENSES", "BALANCE", "VAT"))
            require(fromMs <= toMs)
            val settings = dao.getSettings() ?: error("إعدادات المؤسسة غير جاهزة")
            val snapshot = AccountingAnalyticsEngine.calculate(dao, fromMs, toMs, branch)
            val invoices = dao.getInvoicesBetween(fromMs, toMs).filter { branch == "ALL" || it.pointCode == branch }
            val purchases = dao.getPurchasesBetween(fromMs, toMs, branch)
            val expenses = dao.getExpensesBetween(fromMs, toMs, branch)
            val rows: List<List<String>> = when (type) {
                "SALES" -> invoices.map { listOf(it.invoiceNumber, it.customerName, it.paymentMethod, moneyFmt.format(it.total)) }
                "PURCHASES" -> purchases.map { listOf(it.purchaseNumber, it.supplierName, it.paymentMethod, moneyFmt.format(it.total)) }
                "DEBTS" -> dao.getAllCustomersOnce().map { listOf("عميل", it.name, "رصيد العميل", moneyFmt.format(it.balance)) } +
                    dao.getAllSuppliersOnce().map { listOf("مورد", it.name, "مستحق للمورد", moneyFmt.format(it.balanceOwed)) }
                "EXPENSES" -> expenses.map { listOf(it.expenseRef, it.category, it.paymentMethod, moneyFmt.format(it.amount)) } +
                    listOf(listOf("ملخص", "صافي الربح", "نتيجة الفترة", moneyFmt.format(snapshot.netProfit)))
                "BALANCE" -> listOf(
                    listOf("أصول", "الصندوق", "نقدية", moneyFmt.format(snapshot.cash)),
                    listOf("أصول", "البنك", "أرصدة بنكية/شبكة", moneyFmt.format(snapshot.bank)),
                    listOf("أصول", "ذمم العملاء", "مستحقات العملاء", moneyFmt.format(snapshot.customerReceivables)),
                    listOf("أصول", "المخزون", "القيمة بالتكلفة", moneyFmt.format(snapshot.inventoryAtCost)),
                    listOf("التزامات", "ذمم الموردين", "مستحقات الموردين", moneyFmt.format(snapshot.supplierPayables)),
                    listOf("التزامات", "ضريبة المخرجات", "ضريبة القيمة المضافة", moneyFmt.format(snapshot.vatCollected)),
                    listOf("حقوق ملكية", "رأس المال ونتيجة الفترة", "حقوق الملكية", moneyFmt.format(snapshot.equity))
                )
                else -> invoices.map { listOf(it.invoiceNumber, it.customerName, "ضريبة القيمة المضافة", moneyFmt.format(it.taxAmount)) }
            }
            val titles = mapOf("SALES" to "تقرير مبيعات", "PURCHASES" to "تقرير مشتريات",
                "DEBTS" to "تقرير المديونية", "EXPENSES" to "تقرير المصروفات",
                "BALANCE" to "الميزانية العمومية", "VAT" to "تقرير الضريبة")
            val title = titles[type].orEmpty()
            val reportRef = "RPT-" + type + "-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) + "-" +
                (System.currentTimeMillis() % 1000).toString().padStart(3, '0')
            val issuedAt = System.currentTimeMillis()
            val qrPayload = "REF:$reportRef|ISSUED:${dateFmt.format(Date(issuedAt))}|FROM:${dateFmt.format(Date(fromMs))}|TO:${dateFmt.format(Date(toMs))}|TYPE:$type|BRANCH:$branch"
            val summary = when (type) {
                "SALES" -> snapshot.sales
                "PURCHASES" -> snapshot.purchaseTotal
                "DEBTS" -> snapshot.customerReceivables + snapshot.supplierPayables
                "EXPENSES" -> snapshot.expenses
                "BALANCE" -> snapshot.assets
                else -> snapshot.vatCollected
            }
            val dir = if (previewOnly) File(context.cacheDir, "pdf_previews") else File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AmaniReports")
            check(dir.exists() || dir.mkdirs()) { "تعذر إنشاء مجلد Downloads/AmaniReports" }
            val target = File(dir, reportRef + ".pdf")
            val document = PdfDocument()
            val pageRows = 18
            val pageCount = maxOf(1, ceil(rows.size / pageRows.toDouble()).toInt())
            val qr = createQr(qrPayload)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            fun drawText(canvas: Canvas, value: String, x: Float, y: Float, size: Float, color: Int,
                bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT) {
                paint.color = color; paint.textSize = size; paint.textAlign = align
                paint.typeface = if (bold) android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
                    else android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
                canvas.drawText(value, x, y, paint)
            }
            fun line(canvas: Canvas, x1: Float, y1: Float, x2: Float, y2: Float, color: Int, width: Float) {
                paint.color = color; paint.strokeWidth = width; paint.style = Paint.Style.STROKE
                canvas.drawLine(x1, y1, x2, y2, paint); paint.style = Paint.Style.FILL
            }
            fun contact(canvas: Canvas, icon: String, value: String, x: Float, y: Float, right: Boolean) {
                if (value.isBlank()) return
                drawText(canvas, icon, x, y, 11f, gold, true, if (right) Paint.Align.RIGHT else Paint.Align.LEFT)
                drawText(canvas, value.take(46), if (right) x - 17f else x + 17f, y, 9.5f, navy, false,
                    if (right) Paint.Align.RIGHT else Paint.Align.LEFT)
            }

            for (pageIndex in 0 until pageCount) {
                val page = document.startPage(PdfDocument.PageInfo.Builder(595, 842, pageIndex + 1).create())
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)

                drawText(canvas, settings.departmentName.ifBlank { "إدارة الحسابات" }, 565f, 62f, 20f, navy, true, Paint.Align.RIGHT)
                drawText(canvas, title, 30f, 62f, 20f, navy, true, Paint.Align.LEFT)
                val cx = 297.5f; val cy = 48f
                paint.color = navy; paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.2f
                canvas.drawCircle(cx, cy, 28f, paint); paint.style = Paint.Style.FILL
                settings.storeLogoPath.takeIf { it.isNotBlank() }?.let { path ->
                    runCatching { BitmapFactory.decodeFile(path) }.getOrNull()?.let { logo ->
                        canvas.save()
                        canvas.clipPath(Path().apply { addCircle(cx, cy, 26f, Path.Direction.CW) })
                        canvas.drawBitmap(logo, null, RectF(cx - 26f, cy - 26f, cx + 26f, cy + 26f),
                            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                        canvas.restore(); logo.recycle()
                    }
                }
                drawText(canvas, settings.storeName.ifBlank { "أرجوان الخير" }, cx, 112f, 15f, navy, true, Paint.Align.CENTER)
                paint.color = navy; canvas.drawRect(0f, 132f, 24f, 137f, paint)
                paint.color = gold; canvas.drawRect(24f, 132f, 571f, 137f, paint)
                paint.color = navy; canvas.drawRect(571f, 132f, 595f, 137f, paint)

                paint.color = navy; paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f
                canvas.drawRect(30f, 151f, 565f, 190f, paint); canvas.drawLine(297.5f, 151f, 297.5f, 190f, paint)
                paint.style = Paint.Style.FILL
                drawText(canvas, "الفترة: من ${dateFmt.format(Date(fromMs))} إلى ${dateFmt.format(Date(toMs))}", 431f, 176f, 11.5f, navy, false, Paint.Align.CENTER)
                drawText(canvas, "الفرع: ${if (branch == "ALL") "كل الفروع" else branch}", 163f, 176f, 11.5f, navy, false, Paint.Align.CENTER)

                val kpis = listOf(
                    Triple("المصروفات", moneyFmt.format(snapshot.expenses) + " ر.س", expenseRed),
                    Triple("صافي الربح", moneyFmt.format(snapshot.netProfit) + " ر.س", profitGreen),
                    Triple("الإجمالي", moneyFmt.format(summary) + " ر.س", navy)
                )
                val cardXs = listOf(395f, 212f, 29f)
                kpis.forEachIndexed { index, item ->
                    val left = cardXs[index]; val rect = RectF(left, 205f, left + 171f, 263f)
                    paint.color = cardFill; canvas.drawRoundRect(rect, 10f, 10f, paint)
                    paint.color = cardStroke; paint.style = Paint.Style.STROKE; paint.strokeWidth = 1f
                    canvas.drawRoundRect(rect, 10f, 10f, paint); paint.style = Paint.Style.FILL
                    drawText(canvas, item.first, left + 85.5f, 228f, 10.5f, navy, true, Paint.Align.CENTER)
                    drawText(canvas, item.second, left + 85.5f, 250f, 14f, item.third, true, Paint.Align.CENTER)
                }

                val tableTop = 282f
                paint.color = navy; canvas.drawRect(30f, tableTop, 565f, tableTop + 31f, paint)
                val headers = listOf("المرجع / النوع", "الاسم / البيان", "التفصيل", "المبلغ (ر.س)")
                val x = floatArrayOf(548f, 405f, 225f, 48f)
                headers.forEachIndexed { index, header ->
                    drawText(canvas, header, x[index], tableTop + 21f, 11.5f, gold, true,
                        if (index == 3) Paint.Align.LEFT else Paint.Align.RIGHT)
                }
                val subset = rows.drop(pageIndex * pageRows).take(pageRows)
                if (rows.isEmpty()) {
                    paint.color = Color.rgb(0xE5, 0xE7, 0xEB)
                    canvas.drawRect(30f, tableTop + 34f, 565f, tableTop + 76f, paint)
                    drawText(canvas, "لا توجد عمليات مسجلة في هذه الفترة", 297.5f, tableTop + 60f, 12f, navy, true, Paint.Align.CENTER)
                } else subset.forEachIndexed { index, row ->
                    val top = tableTop + 31f + index * 21f
                    paint.color = if (index % 2 == 0) Color.WHITE else rowAlt
                    canvas.drawRect(30f, top, 565f, top + 21f, paint)
                    row.take(4).forEachIndexed { col, value ->
                        drawText(canvas, value.take(32), x[col], top + 15f, 9.5f, navy, false,
                            if (col == 3) Paint.Align.LEFT else Paint.Align.RIGHT)
                    }
                }

                drawText(canvas, "امسح للتحقق من السجل الرقمي", 297.5f, 713f, 9.5f, navy, false, Paint.Align.CENTER)
                val ql = 259.5f; val qt = 724f
                canvas.drawBitmap(qr, null, RectF(ql, qt, ql + 76f, qt + 76f), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                val o = 5f; val arm = 12f; val w = 3.5f
                line(canvas, ql-o, qt+arm, ql-o, qt-o, navy, w); line(canvas, ql-o, qt-o, ql+arm, qt-o, navy, w)
                line(canvas, ql+81f, qt+arm, ql+81f, qt-o, gold, w); line(canvas, ql+81f, qt-o, ql+64f, qt-o, gold, w)
                line(canvas, ql-o, qt+64f, ql-o, qt+81f, gold, w); line(canvas, ql-o, qt+81f, ql+arm, qt+81f, gold, w)
                line(canvas, ql+81f, qt+64f, ql+81f, qt+81f, navy, w); line(canvas, ql+81f, qt+81f, ql+64f, qt+81f, navy, w)
                drawText(canvas, "صفحة ${pageIndex + 1} من $pageCount", 297.5f, 823f, 9.5f, navy, false, Paint.Align.CENTER)
                contact(canvas, "✉", settings.storeEmail, 30f, 806f, false)
                contact(canvas, "◎", settings.storeWebsite, 30f, 824f, false)
                contact(canvas, "⌖", settings.storeAddress, 565f, 806f, true)
                contact(canvas, "☎", settings.storePhone, 565f, 824f, true)
                line(canvas, 0f, 775f, 237f, 775f, cardStroke, 1.2f)
                line(canvas, 358f, 775f, 595f, 775f, cardStroke, 1.2f)
                document.finishPage(page)
            }
            target.outputStream().use { document.writeTo(it) }
            document.close(); qr.recycle()
            dao.insertIssuedReport(IssuedReportEntity(reportRef, type, title, branch, fromMs, toMs, summary, issuedAt))
            runCatching { DatabaseBackupManager.autoSyncToFixedFile(context.applicationContext).getOrThrow() }
            target
        }

    fun share(context: Context, file: File) {
        val uri: Uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"; putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, "مشاركة التقرير"))
    }

    fun preview(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/pdf")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun createQr(payload: String): Bitmap {
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 76, 76,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0))
        return Bitmap.createBitmap(76, 76, Bitmap.Config.ARGB_8888).also { bitmap ->
            for (x in 0 until 76) for (y in 0 until 76)
                bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
        }
    }
}
