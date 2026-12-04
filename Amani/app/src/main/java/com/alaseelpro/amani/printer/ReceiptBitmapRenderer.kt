package com.alaseelpro.amani.printer

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PathEffect
import android.graphics.DashPathEffect
import android.graphics.RectF
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import com.alaseelpro.amani.data.local.QrCodeGenerator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

data class ReceiptLine(
    val name: String,
    val quantity: Double,
    val unitPrice: Double,
    val lineTotal: Double
)

data class ReceiptData(
    val storeName: String,
    val storePhone: String,
    val invoiceNumber: String,
    val pointCode: String,
    val customerName: String,
    val customerPhone: String?,
    val paymentMethod: String,
    val createdAt: Long,
    val items: List<ReceiptLine>,
    val discount: Double,
    val subtotal: Double,
    val total: Double,
    val footerText: String,
    val qrPayload: String,
    val paperWidthMm: Int,
    val storeAddress: String = "",
    val storeLogoPath: String = "",
    val taxRate: Double = 0.0,
    val taxAmount: Double = 0.0
)

/**
 * Renders Arabic text with Android StaticLayout (bidi + Arabic shaping) before
 * converting it to a monochrome-ready bitmap for ESC/POS raster printing.
 */
object ReceiptBitmapRenderer {
    private const val BLACK = Color.BLACK
    private const val WHITE = Color.WHITE

    fun render(data: ReceiptData, renderScale: Float = 1.0f): Bitmap {
        require(renderScale.isFinite() && renderScale > 0f) { "Render scale must be positive" }
        require(data.paperWidthMm == 58 || data.paperWidthMm == 80 || data.paperWidthMm == 210) { "Paper width must be 58mm, 80mm or A4" }
        // A4 invoices are rendered by InvoicePdfHelper; this bitmap is only the compact preview.
        val is80 = data.paperWidthMm != 58
        val widthPx = if (is80) 576 else 384
        val width = widthPx
        val scale = widthPx / 384f
        val outputWidth = (width * renderScale).toInt().coerceAtLeast(1)
        val pad = if (is80) 36f else 24f
        val leftX = pad.toInt()
        val rightX = widthPx - pad.toInt()
        val estimatedHeight = 1200 + data.items.size * 125
        val working = Bitmap.createBitmap(outputWidth, (estimatedHeight * renderScale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(working)
        canvas.scale(renderScale, renderScale)
        canvas.drawColor(WHITE)
        val center = width / 2f
        val contentWidth = rightX - leftX
        var y = 22

        val rulePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BLACK
            style = Paint.Style.STROKE
            strokeWidth = 2f
            pathEffect = DashPathEffect(floatArrayOf(7f, 6f), 0f)
        }
        val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BLACK
            style = Paint.Style.STROKE
            strokeWidth = 2f
        }
        val logoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BLACK
            style = Paint.Style.STROKE
            strokeWidth = 3f
        }

        if (data.storeLogoPath.isNotBlank()) {
            runCatching {
                val logo = android.graphics.BitmapFactory.decodeFile(data.storeLogoPath)
                if (logo != null) {
                    val maxLogoW = ((widthPx - pad * 2f) * 0.68f).toInt()
                    val maxLogoH = (124 * scale).toInt()
                    val ratio = min(maxLogoW.toFloat() / logo.width, maxLogoH.toFloat() / logo.height)
                    val logoW = (logo.width * ratio).toInt().coerceAtLeast(1)
                    val logoH = (logo.height * ratio).toInt().coerceAtLeast(1)
                    val scaled = Bitmap.createScaledBitmap(logo, logoW, logoH, true)
                    canvas.drawBitmap(scaled, (width - logoW) / 2f, y.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG))
                    if (scaled !== logo) scaled.recycle()
                    logo.recycle()
                    y += logoH + 12
                }
            }
        }
        y += drawBlock(canvas, data.storeName.ifBlank { "أرجوان الخير" }, leftX, y, contentWidth, 26f, true, Layout.Alignment.ALIGN_CENTER)
        if (data.storeAddress.isNotBlank()) y += drawBlock(canvas, data.storeAddress, leftX, y + 2, contentWidth, 20f, false, Layout.Alignment.ALIGN_CENTER)

        if (data.storePhone.isNotBlank()) {
            y += drawBlock(canvas, "هاتف المتجر: " + data.storePhone, leftX, y + 2, contentWidth, 21f, false, Layout.Alignment.ALIGN_CENTER)
        }
        val dateText = SimpleDateFormat("yyyy/MM/dd hh:mma", Locale.US).format(Date(data.createdAt))
        y += drawBlock(canvas, dateText, leftX, y + 4, contentWidth, 19f, false, Layout.Alignment.ALIGN_CENTER) + 12

        canvas.drawLine(leftX.toFloat(), y.toFloat(), rightX.toFloat(), y.toFloat(), rulePaint)
        y += 12
        y += drawBlock(canvas, "فاتورة #" + data.invoiceNumber, leftX, y, contentWidth, 26f, true, Layout.Alignment.ALIGN_CENTER) + 8
        canvas.drawLine(leftX.toFloat(), y.toFloat(), rightX.toFloat(), y.toFloat(), rulePaint)
        y += 14

        y += drawAlignedText(canvas, "العميل: " + data.customerName, rightX.toFloat(), y, 18f, true, Paint.Align.RIGHT)
        y += drawAlignedText(canvas, "الجوال: " + (data.customerPhone ?: "—"), rightX.toFloat(), y + 2, 18f, true, Paint.Align.RIGHT)
        y += drawAlignedText(canvas, "النقطة الرئيسية: " + data.pointCode, rightX.toFloat(), y + 2, 18f, true, Paint.Align.RIGHT)
        y += drawAlignedText(canvas, "طريقة الدفع: " + paymentLabel(data.paymentMethod), rightX.toFloat(), y + 2, 18f, true, Paint.Align.RIGHT) + 12

        canvas.drawLine(leftX.toFloat(), y.toFloat(), rightX.toFloat(), y.toFloat(), rulePaint)
        y += 8
        val nameW = (contentWidth * 0.42f).toInt()
        val qtyW = (contentWidth * 0.14f).toInt()
        val priceW = (contentWidth * 0.21f).toInt()
        val totalW = contentWidth - nameW - qtyW - priceW
        val right = rightX
        val columns = listOf(
            (right - nameW) to nameW,
            (right - nameW - qtyW) to qtyW,
            (right - nameW - qtyW - priceW) to priceW,
            leftX to totalW
        )
        val headers = listOf("الصنف", "الكمية", "السعر", "المجموع")
        headers.forEachIndexed { index, title ->
            when (index) {
                0 -> drawAlignedText(canvas, title, rightX.toFloat(), y, 16f, true, Paint.Align.RIGHT)
                3 -> drawAlignedText(canvas, title, leftX.toFloat(), y, 16f, true, Paint.Align.LEFT)
                else -> {
                    val (left, cellWidth) = columns[index]
                    drawBlock(canvas, title, left, y, cellWidth, 16f, true, Layout.Alignment.ALIGN_CENTER)
                }
            }
        }
        y += 30
        canvas.drawLine(leftX.toFloat(), y.toFloat(), rightX.toFloat(), y.toFloat(), rulePaint)
        y += 8

        data.items.forEach { item ->
            val values = listOf(item.name, number(item.quantity), money(item.unitPrice), money(item.lineTotal))
            var rowHeight = 0
            values.forEachIndexed { index, value ->
                val height = when (index) {
                    0 -> drawAlignedText(canvas, value, rightX.toFloat(), y, 16f, true, Paint.Align.RIGHT)
                    3 -> drawAlignedText(canvas, value, leftX.toFloat(), y, 16f, true, Paint.Align.LEFT)
                    else -> {
                        val (left, cellWidth) = columns[index]
                        drawBlock(canvas, value, left, y, cellWidth, 16f, true, Layout.Alignment.ALIGN_CENTER)
                    }
                }
                rowHeight = max(rowHeight, height)
            }
            y += max(28, rowHeight + 8)
        }
        canvas.drawLine(leftX.toFloat(), y.toFloat(), rightX.toFloat(), y.toFloat(), rulePaint)
        y += 13
        canvas.drawLine(leftX.toFloat(), y.toFloat(), rightX.toFloat(), y.toFloat(), solidPaint)
        canvas.drawLine(leftX.toFloat(), (y + 5).toFloat(), rightX.toFloat(), (y + 5).toFloat(), solidPaint)
        y += 18
        y += drawAmount(canvas, "الخصم", data.discount, leftX, rightX, y, false)
        y += drawAmount(canvas, "المجموع الفرعي", data.subtotal, leftX, rightX, y, false) + 5
        if (data.taxAmount > 0.0) y += drawAmount(canvas, "ضريبة القيمة المضافة (${data.taxRate}%)", data.taxAmount, leftX, rightX, y, false) + 4
        canvas.drawLine(leftX.toFloat(), y.toFloat(), rightX.toFloat(), y.toFloat(), solidPaint)
        canvas.drawLine(leftX.toFloat(), (y + 5).toFloat(), rightX.toFloat(), (y + 5).toFloat(), solidPaint)
        y += 18
        y += drawAmount(canvas, "الإجمالي", data.total, leftX, rightX, y, true) + 7
        canvas.drawLine(leftX.toFloat(), y.toFloat(), rightX.toFloat(), y.toFloat(), solidPaint)
        canvas.drawLine(leftX.toFloat(), (y + 5).toFloat(), rightX.toFloat(), (y + 5).toFloat(), solidPaint)
        y += 22

        if (data.qrPayload.isNotBlank()) {
            val qrSize = min(190, width - 100)
            val qr = QrCodeGenerator.createBitmap(data.qrPayload, max(128, qrSize))
            canvas.drawBitmap(qr, null, RectF(center - qrSize / 2f, y.toFloat(), center + qrSize / 2f, (y + qrSize).toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
            qr.recycle()
            y += qrSize + 12
        }
        y += drawBlock(canvas, "شكراً لزيارتكم", leftX, y, contentWidth, 23f, true, Layout.Alignment.ALIGN_CENTER) + 5
        if (data.footerText.isNotBlank()) {
            y += drawBlock(canvas, data.footerText, leftX, y, contentWidth, 19f, false, Layout.Alignment.ALIGN_CENTER)
        }
        y += 24

        val finalHeight = (y.coerceAtMost(estimatedHeight) * renderScale).toInt().coerceIn(1, working.height)
        val result = Bitmap.createBitmap(working, 0, 0, outputWidth, finalHeight)
        working.recycle()
        return result
    }

    private fun drawAmount(canvas: Canvas, label: String, value: Double, leftX: Int, rightX: Int, top: Int, bold: Boolean): Int {
        val textSize = if (bold) 23f else 18.5f
        val rightBold = createTextPaint(textSize, true).apply { textAlign = Paint.Align.RIGHT }
        val leftBold = createTextPaint(textSize, true).apply { textAlign = Paint.Align.LEFT }
        val baseline = top - rightBold.fontMetrics.ascent
        canvas.drawText(label, rightX.toFloat(), baseline, rightBold)
        canvas.drawText(money(value) + " ر.س", leftX.toFloat(), baseline, leftBold)
        return ceil((rightBold.fontMetrics.descent - rightBold.fontMetrics.ascent).toDouble()).toInt() + 4
    }

    private fun drawAlignedText(
        canvas: Canvas,
        text: String,
        x: Float,
        top: Int,
        textSize: Float,
        bold: Boolean,
        alignment: Paint.Align
    ): Int {
        val paint = createTextPaint(textSize, bold).apply { textAlign = alignment; if (alignment == Paint.Align.RIGHT) isFakeBoldText = true }
        val baseline = top - paint.fontMetrics.ascent
        canvas.drawText(text.ifBlank { " " }, x, baseline, paint)
        return ceil((paint.fontMetrics.descent - paint.fontMetrics.ascent).toDouble()).toInt()
    }

    private fun createTextPaint(textSize: Float, bold: Boolean): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = BLACK
        this.textSize = textSize
        isFakeBoldText = bold
        typeface = android.graphics.Typeface.create(
            "sans-serif",
            if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
        )
    }

    private fun drawBlock(
        canvas: Canvas,
        text: String,
        left: Int,
        top: Int,
        width: Int,
        textSize: Float,
        bold: Boolean,
        alignment: Layout.Alignment
    ): Int {
        val safeText = text.ifBlank { " " }
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = BLACK
            this.textSize = textSize
            isFakeBoldText = bold
            typeface = android.graphics.Typeface.create(
                "sans-serif",
                if (bold) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL
            )
        }
        val layout = StaticLayout.Builder.obtain(safeText, 0, safeText.length, paint, width.coerceAtLeast(1))
            .setAlignment(alignment)
            .setTextDirection(TextDirectionHeuristics.RTL)
            .setIncludePad(false)
            .setLineSpacing(1f, 1.08f)
            .build()
        canvas.save()
        canvas.translate(left.toFloat(), top.toFloat())
        layout.draw(canvas)
        canvas.restore()
        return layout.height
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
}
