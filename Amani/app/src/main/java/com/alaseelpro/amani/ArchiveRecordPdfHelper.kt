package com.alaseelpro.amani

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object ArchiveRecordPdfHelper {
    fun create(
        context: Context,
        title: String,
        reference: String,
        date: Long,
        details: List<String>,
        amount: Double,
        attachmentPath: String? = null
    ): File {
        val folder = File(context.cacheDir, "pdf_previews")
        check(folder.exists() || folder.mkdirs()) { "تعذر إنشاء مجلد المعاينة" }
        val safeRef = reference.replace(Regex("[^A-Za-z0-9_-]"), "_").take(48).ifBlank { "record" }
        val target = File(folder, "${safeRef}-${System.currentTimeMillis()}.pdf")
        val document = PdfDocument()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val pageInfo = PdfDocument.PageInfo.Builder(595, 842, 1).create()
        val page = document.startPage(pageInfo)
        val canvas = page.canvas
        canvas.drawColor(Color.WHITE)
        fun text(value: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false, align: Paint.Align = Paint.Align.RIGHT) {
            paint.color = color
            paint.textSize = size
            paint.textAlign = align
            paint.typeface = android.graphics.Typeface.create("sans-serif", if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            canvas.drawText(value.take(72), x, y, paint)
        }
        val navy = Color.rgb(0x16, 0x2B, 0x49)
        val gold = Color.rgb(0xC5, 0xA0, 0x59)
        paint.color = navy
        canvas.drawRect(0f, 0f, 595f, 16f, paint)
        text("أرجوان الخير", 565f, 70f, 25f, navy, true)
        text(title, 565f, 112f, 20f, navy, true)
        paint.color = gold
        canvas.drawRect(30f, 132f, 565f, 136f, paint)
        text("المرجع: $reference", 565f, 174f, 13f, navy, true)
        text("التاريخ: " + SimpleDateFormat("yyyy/MM/dd hh:mm a", Locale.US).format(Date(date)), 565f, 202f, 12f, navy)
        var y = 250f
        details.filter { it.isNotBlank() }.take(18).forEach { detail ->
            text(detail, 550f, y, 13f, Color.DKGRAY)
            y += 27f
        }
        paint.color = Color.rgb(243, 244, 246)
        canvas.drawRoundRect(RectF(30f, maxOf(y + 12f, 430f), 565f, maxOf(y + 76f, 494f)), 9f, 9f, paint)
        text("الإجمالي", 545f, maxOf(y + 51f, 469f), 16f, navy, true)
        text(String.format(Locale.US, "%,.2f ر.س", amount), 70f, maxOf(y + 51f, 469f), 16f, navy, true, Paint.Align.LEFT)
        attachmentPath?.takeIf { it.isNotBlank() }?.let { relative ->
            val attachment = File(context.filesDir, relative)
            if (attachment.isFile) {
                BitmapFactory.decodeFile(attachment.absolutePath)?.let { bitmap ->
                    val bounds = RectF(100f, 530f, 495f, 760f)
                    val src = Rect(0, 0, bitmap.width, bitmap.height)
                    val scale = minOf(bounds.width() / bitmap.width, bounds.height() / bitmap.height)
                    val w = bitmap.width * scale
                    val h = bitmap.height * scale
                    val dst = RectF(bounds.centerX() - w / 2f, bounds.centerY() - h / 2f, bounds.centerX() + w / 2f, bounds.centerY() + h / 2f)
                    canvas.drawBitmap(bitmap, src, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                    bitmap.recycle()
                }
            }
        }
        val qr = QRCodeWriter().encode("REF:$reference|DATE:$date|AMOUNT:$amount", BarcodeFormat.QR_CODE, 100, 100,
            mapOf(EncodeHintType.MARGIN to 1))
        val qrBitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)
        for (x in 0 until 100) for (yy in 0 until 100) qrBitmap.setPixel(x, yy, if (qr[x, yy]) Color.BLACK else Color.WHITE)
        canvas.drawBitmap(qrBitmap, null, RectF(247.5f, 720f, 347.5f, 820f), Paint(Paint.FILTER_BITMAP_FLAG))
        qrBitmap.recycle()
        text("رمز التحقق المرجعي", 297.5f, 710f, 10f, navy, false, Paint.Align.CENTER)
        document.finishPage(page)
        target.outputStream().use { document.writeTo(it) }
        document.close()
        return target
    }
}
