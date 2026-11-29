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
    val storeLogoPath: String = ""
)

/**
 * Renders Arabic text with Android StaticLayout (bidi + Arabic shaping) before
 * converting it to a monochrome-ready bitmap for ESC/POS raster printing.
 */
object ReceiptBitmapRenderer {
    private const val BLACK = Color.BLACK
    private const val WHITE = Color.WHITE
    private const val MARGIN = 14

    fun render(data: ReceiptData): Bitmap {
        require(data.paperWidthMm == 58 || data.paperWidthMm == 80) { "Paper width must be 58mm or 80mm" }
        val width = if (data.paperWidthMm == 58) 384 else 576
        val estimatedHeight = 1200 + data.items.size * 125
        val working = Bitmap.createBitmap(width, estimatedHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(working)
        canvas.drawColor(WHITE)
        val center = width / 2f
        val contentWidth = width - MARGIN * 2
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
                    val maxW = (width * 0.42f).toInt()
                    val maxH = 112
                    val ratio = min(maxW.toFloat() / logo.width, maxH.toFloat() / logo.height)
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
        y += drawBlock(canvas, data.storeName.ifBlank { "أرجوان الخير" }, MARGIN, y, contentWidth, 30f, true, Layout.Alignment.ALIGN_CENTER)
        if (data.storeAddress.isNotBlank()) y += drawBlock(canvas, data.storeAddress, MARGIN, y + 2, contentWidth, 20f, false, Layout.Alignment.ALIGN_CENTER)

        if (data.storePhone.isNotBlank()) {
            y += drawBlock(canvas, "هاتف المتجر: " + data.storePhone, MARGIN, y + 2, contentWidth, 21f, false, Layout.Alignment.ALIGN_CENTER)
        }
        val dateText = SimpleDateFormat("yyyy/MM/dd hh:mma", Locale.US).format(Date(data.createdAt))
        y += drawBlock(canvas, dateText, MARGIN, y + 4, contentWidth, 19f, false, Layout.Alignment.ALIGN_CENTER) + 12

        canvas.drawLine(MARGIN.toFloat(), y.toFloat(), (width - MARGIN).toFloat(), y.toFloat(), rulePaint)
        y += 12
        y += drawBlock(canvas, "فاتورة #" + data.invoiceNumber, MARGIN, y, contentWidth, 31f, true, Layout.Alignment.ALIGN_CENTER) + 8
        canvas.drawLine(MARGIN.toFloat(), y.toFloat(), (width - MARGIN).toFloat(), y.toFloat(), rulePaint)
        y += 14

        y += drawBlock(canvas, "العميل: " + data.customerName, MARGIN, y, contentWidth, 22f, true, Layout.Alignment.ALIGN_OPPOSITE)
        y += drawBlock(canvas, "الجوال: " + (data.customerPhone ?: "—"), MARGIN, y + 2, contentWidth, 20f, false, Layout.Alignment.ALIGN_OPPOSITE)
        y += drawBlock(canvas, "النقطة الرئيسية: " + data.pointCode, MARGIN, y + 2, contentWidth, 20f, false, Layout.Alignment.ALIGN_OPPOSITE)
        y += drawBlock(canvas, "طريقة الدفع: " + paymentLabel(data.paymentMethod), MARGIN, y + 2, contentWidth, 20f, false, Layout.Alignment.ALIGN_OPPOSITE) + 12

        canvas.drawLine(MARGIN.toFloat(), y.toFloat(), (width - MARGIN).toFloat(), y.toFloat(), rulePaint)
        y += 8
        val nameW = (contentWidth * 0.42f).toInt()
        val qtyW = (contentWidth * 0.14f).toInt()
        val priceW = (contentWidth * 0.21f).toInt()
        val totalW = contentWidth - nameW - qtyW - priceW
        val right = width - MARGIN
        val columns = listOf(
            (right - nameW) to nameW,
            (right - nameW - qtyW) to qtyW,
            (right - nameW - qtyW - priceW) to priceW,
            MARGIN to totalW
        )
        val headers = listOf("الصنف", "الكمية", "السعر", "المجموع")
        headers.forEachIndexed { index, title ->
            val (left, cellWidth) = columns[index]
            drawBlock(canvas, title, left, y, cellWidth, 18f, true, Layout.Alignment.ALIGN_CENTER)
        }
        y += 30
        canvas.drawLine(MARGIN.toFloat(), y.toFloat(), (width - MARGIN).toFloat(), y.toFloat(), rulePaint)
        y += 8

        data.items.forEach { item ->
            val values = listOf(item.name, number(item.quantity), money(item.unitPrice), money(item.lineTotal))
            var rowHeight = 0
            values.forEachIndexed { index, value ->
                val (left, cellWidth) = columns[index]
                val height = drawBlock(canvas, value, left, y, cellWidth, 18f, false, Layout.Alignment.ALIGN_CENTER)
                rowHeight = max(rowHeight, height)
            }
            y += max(28, rowHeight + 8)
        }
        canvas.drawLine(MARGIN.toFloat(), y.toFloat(), (width - MARGIN).toFloat(), y.toFloat(), rulePaint)
        y += 13
        canvas.drawLine(MARGIN.toFloat(), y.toFloat(), (width - MARGIN).toFloat(), y.toFloat(), solidPaint)
        canvas.drawLine(MARGIN.toFloat(), (y + 5).toFloat(), (width - MARGIN).toFloat(), (y + 5).toFloat(), solidPaint)
        y += 18
        y += drawAmount(canvas, "الخصم", data.discount, width, y, false)
        y += drawAmount(canvas, "المجموع الفرعي", data.subtotal, width, y, false) + 5
        canvas.drawLine(MARGIN.toFloat(), y.toFloat(), (width - MARGIN).toFloat(), y.toFloat(), solidPaint)
        canvas.drawLine(MARGIN.toFloat(), (y + 5).toFloat(), (width - MARGIN).toFloat(), (y + 5).toFloat(), solidPaint)
        y += 18
        y += drawAmount(canvas, "الإجمالي", data.total, width, y, true) + 7
        canvas.drawLine(MARGIN.toFloat(), y.toFloat(), (width - MARGIN).toFloat(), y.toFloat(), solidPaint)
        canvas.drawLine(MARGIN.toFloat(), (y + 5).toFloat(), (width - MARGIN).toFloat(), (y + 5).toFloat(), solidPaint)
        y += 22

        if (data.qrPayload.isNotBlank()) {
            val qrSize = min(190, width - 100)
            val qr = QrCodeGenerator.createBitmap(data.qrPayload, max(128, qrSize))
            canvas.drawBitmap(qr, null, RectF(center - qrSize / 2f, y.toFloat(), center + qrSize / 2f, (y + qrSize).toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
            qr.recycle()
            y += qrSize + 12
        }
        y += drawBlock(canvas, "شكراً لزيارتكم", MARGIN, y, contentWidth, 23f, true, Layout.Alignment.ALIGN_CENTER) + 5
        if (data.footerText.isNotBlank()) {
            y += drawBlock(canvas, data.footerText, MARGIN, y, contentWidth, 19f, false, Layout.Alignment.ALIGN_CENTER)
        }
        y += 24

        val finalHeight = y.coerceAtMost(estimatedHeight)
        val result = Bitmap.createBitmap(working, 0, 0, width, finalHeight)
        working.recycle()
        return result
    }

    private fun drawAmount(canvas: Canvas, label: String, value: Double, width: Int, top: Int, bold: Boolean): Int {
        val amountWidth = (width * 0.42f).toInt()
        val labelWidth = width - MARGIN * 2 - amountWidth
        val amountHeight = drawBlock(canvas, money(value) + " ر.س", MARGIN, top, amountWidth, if (bold) 24f else 20f, bold, Layout.Alignment.ALIGN_CENTER)
        val labelHeight = drawBlock(canvas, label, MARGIN + amountWidth, top, labelWidth, if (bold) 24f else 20f, bold, Layout.Alignment.ALIGN_OPPOSITE)
        return max(amountHeight, labelHeight) + 4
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
