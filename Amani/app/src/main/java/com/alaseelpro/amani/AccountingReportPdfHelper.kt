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

    suspend fun save(context: Context, dao: PosDao, type: String, fromMs: Long, toMs: Long, branch: String): File =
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
                    listOf(listOf("ملخص", "المبيعات", "صافي الربح", moneyFmt.format(snapshot.netProfit)))
                "BALANCE" -> listOf(
                    listOf("الأصول", "الصندوق", "", moneyFmt.format(snapshot.cash)),
                    listOf("الأصول", "البنك/الشبكة", "", moneyFmt.format(snapshot.bank)),
                    listOf("الأصول", "ذمم العملاء", "", moneyFmt.format(snapshot.customerReceivables)),
                    listOf("الأصول", "المخزون بالتكلفة", "", moneyFmt.format(snapshot.inventoryAtCost)),
                    listOf("الالتزامات", "ذمم الموردين", "", moneyFmt.format(snapshot.supplierPayables)),
                    listOf("الالتزامات", "ضريبة المخرجات", "", moneyFmt.format(snapshot.vatCollected)),
                    listOf("حقوق الملكية", "رأس المال + نتيجة الفترة", "", moneyFmt.format(snapshot.equity))
                )
                else -> invoices.map { listOf(it.invoiceNumber, it.customerName, "ضريبة", moneyFmt.format(it.taxAmount)) }
            }
            val titles = mapOf("SALES" to "تقرير المبيعات", "PURCHASES" to "تقرير المشتريات",
                "DEBTS" to "تقرير مديونية العملاء والموردين", "EXPENSES" to "تقرير المصروفات والأرباح",
                "BALANCE" to "تقرير الميزانية العمومية", "VAT" to "تقرير ضريبة القيمة المضافة")
            val reportRef = "RPT-" + type + "-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) + "-" +
                (System.currentTimeMillis() % 1000).toString().padStart(3, '0')
            val qrPayload = "REF:" + reportRef + "|DATE:" + dateFmt.format(Date()) +
                "|FROM:" + dateFmt.format(Date(fromMs)) + "|TO:" + dateFmt.format(Date(toMs))
            val summary = when (type) {
                "SALES" -> snapshot.sales
                "PURCHASES" -> snapshot.purchaseTotal
                "DEBTS" -> snapshot.customerReceivables + snapshot.supplierPayables
                "EXPENSES" -> snapshot.netProfit
                "BALANCE" -> snapshot.assets
                else -> snapshot.vatCollected
            }
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "AmaniReports")
            check(dir.exists() || dir.mkdirs()) { "تعذر إنشاء مجلد Downloads/AmaniReports" }
            val target = File(dir, reportRef + ".pdf")
            val document = PdfDocument()
            val pageRows = 22
            val pageCount = maxOf(1, ceil(rows.size / pageRows.toDouble()).toInt())
            val qr = createQr(qrPayload)
            val dark = Color.rgb(25, 42, 67)
            val accent = when (type) {
                "SALES" -> Color.rgb(20, 125, 110)
                "PURCHASES" -> Color.rgb(45, 105, 170)
                "DEBTS" -> Color.rgb(138, 86, 150)
                "EXPENSES" -> Color.rgb(180, 110, 35)
                "BALANCE" -> Color.rgb(70, 95, 135)
                else -> Color.rgb(30, 130, 150)
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            fun drawText(canvas: Canvas, value: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false, align: Paint.Align = Paint.Align.LEFT) {
                paint.color = color
                paint.textSize = size
                paint.textAlign = align
                paint.typeface = if (bold) android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD) else android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.NORMAL)
                canvas.drawText(value, x, y, paint)
            }
            for (pageIndex in 0 until pageCount) {
                val info = PdfDocument.PageInfo.Builder(595, 842, pageIndex + 1).create()
                val page = document.startPage(info)
                val canvas = page.canvas
                canvas.drawColor(Color.WHITE)
                paint.color = dark
                canvas.drawRect(0f, 0f, 595f, 112f, paint)
                // Brand identity on the right; report metadata on the left.
                settings.storeLogoPath.takeIf { it.isNotBlank() }?.let { logoPath ->
                    runCatching { BitmapFactory.decodeFile(logoPath) }.getOrNull()?.let { logo ->
                        val logoRect = RectF(520f, 14f, 574f, 68f)
                        val clipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
                        canvas.drawRoundRect(logoRect, 8f, 8f, clipPaint)
                        canvas.save()
                        val clipPath = Path().apply { addRoundRect(logoRect, 8f, 8f, Path.Direction.CW) }
                        canvas.clipPath(clipPath)
                        canvas.drawBitmap(logo, null, logoRect, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                        canvas.restore()
                        logo.recycle()
                    }
                }
                drawText(canvas, settings.storeName.ifBlank { "أرجوان الخير" }, 508f, 34f, 18f, Color.WHITE, true, Paint.Align.RIGHT)
                drawText(canvas, settings.storeAddress.take(55), 508f, 53f, 10f, Color.LTGRAY, false, Paint.Align.RIGHT)
                drawText(canvas, settings.storePhone, 508f, 69f, 10f, Color.LTGRAY, false, Paint.Align.RIGHT)
                drawText(canvas, titles[type].orEmpty(), 28f, 34f, 15f, Color.WHITE, true)
                drawText(canvas, "الفرع: " + if (branch == "ALL") "كل الفروع" else branch, 28f, 54f, 10f, Color.WHITE)
                drawText(canvas, "من " + dateFmt.format(Date(fromMs)) + " إلى " + dateFmt.format(Date(toMs)), 28f, 72f, 10f, Color.LTGRAY)

                val kpis = listOf("الإجمالي" to (moneyFmt.format(summary) + " ر.س"), "صافي الربح" to (moneyFmt.format(snapshot.netProfit) + " ر.س"), "المصروفات" to (moneyFmt.format(snapshot.expenses) + " ر.س"))
                kpis.forEachIndexed { index, item ->
                    val left = 28f + index * 183f
                    val center = left + 85f
                    paint.color = Color.rgb(242, 245, 249)
                    canvas.drawRoundRect(RectF(left, 126f, left + 170f, 184f), 8f, 8f, paint)
                    drawText(canvas, item.first, center, 148f, 10f, dark, true, Paint.Align.CENTER)
                    drawText(canvas, item.second, center, 171f, 15f, accent, true, Paint.Align.CENTER)
                }
                val subset = rows.drop(pageIndex * pageRows).take(pageRows)
                val headers = listOf("المرجع / النوع", "الاسم / البيان", "التفصيل", "المبلغ (ر.س)")
                val top = 205f
                paint.color = accent
                canvas.drawRect(28f, top, 567f, top + 30f, paint)
                val x = floatArrayOf(548f, 402f, 230f, 48f)
                headers.forEachIndexed { index, header ->
                    drawText(canvas, header, x[index], top + 20f, 10f, Color.WHITE, true,
                        if (index == 3) Paint.Align.LEFT else Paint.Align.RIGHT)
                }
                if (rows.isEmpty()) {
                    drawText(canvas, "لا توجد عمليات مسجلة في هذه الفترة", 297.5f, top + 58f, 12f, Color.DKGRAY, true, Paint.Align.CENTER)
                } else {
                    subset.forEachIndexed { index, row ->
                        val y = top + 30f + index * 20f
                        paint.color = if (index % 2 == 0) Color.rgb(246, 248, 251) else Color.WHITE
                        canvas.drawRect(28f, y, 567f, y + 20f, paint)
                        row.take(4).forEachIndexed { col, value ->
                            drawText(canvas, value.take(25), x[col], y + 14f, 9f, Color.DKGRAY, false,
                                if (col == 3) Paint.Align.LEFT else Paint.Align.RIGHT)
                        }
                    }
                }
                if (pageIndex == pageCount - 1) {
                    val left = (595f - 88f) / 2f
                    canvas.drawBitmap(qr, null, RectF(left, 735f, left + 88f, 823f), Paint(Paint.FILTER_BITMAP_FLAG))
                }
                document.finishPage(page)
            }
            target.outputStream().use { document.writeTo(it) }
            document.close()
            dao.insertIssuedReport(IssuedReportEntity(reportRef, type, titles[type].orEmpty(), branch, fromMs, toMs, summary))
            runCatching { DatabaseBackupManager.autoSyncToFixedFile(context.applicationContext).getOrThrow() }
            target
        }

    fun share(context: Context, file: File) {
        val uri: Uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "application/pdf"
            putExtra(Intent.EXTRA_STREAM, uri)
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
        val matrix = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, 88, 88,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 0))
        val bitmap = Bitmap.createBitmap(88, 88, Bitmap.Config.ARGB_8888)
        for (x in 0 until 88) for (y in 0 until 88) bitmap.setPixel(x, y, if (matrix[x, y]) Color.BLACK else Color.WHITE)
        return bitmap
    }
}
