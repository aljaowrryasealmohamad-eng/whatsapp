package com.alaseelpro.amani.printer

import android.graphics.Bitmap
import android.graphics.Color
import kotlinx.coroutines.delay
import java.io.ByteArrayOutputStream
import java.io.OutputStream

object EscPosRasterEncoder {
    suspend fun writeBitmapInSlices(out: OutputStream, bitmap: Bitmap, sliceHeight: Int = 24, sliceDelayMs: Long = 35L) {
        require(sliceHeight in 1..255) { "ارتفاع الشريحة غير صالح" }
        require(bitmap.width > 0 && bitmap.height > 0) { "صورة الإيصال فارغة" }
        out.write(byteArrayOf(0x1B, 0x40))
        out.write(byteArrayOf(0x1B, 0x33, 0x00))
        out.flush()
        delay(50)
        val bytesPerRow = (bitmap.width + 7) / 8
        var startY = 0
        while (startY < bitmap.height) {
            val h = minOf(sliceHeight, bitmap.height - startY)
            out.write(encodeSlice(bitmap, startY, h, bytesPerRow))
            out.flush()
            if (sliceDelayMs > 0) delay(sliceDelayMs)
            startY += h
        }
        out.write(byteArrayOf(0x1B, 0x32))
        out.write(byteArrayOf(0x1B, 0x64, 0x04))
        out.write(byteArrayOf(0x1D, 0x56, 0x42, 0x00))
        out.flush()
        delay(350)
    }

    private fun encodeSlice(bitmap: Bitmap, startY: Int, h: Int, bytesPerRow: Int): ByteArray {
        val out = ByteArrayOutputStream(8 + h * bytesPerRow)
        out.write(0x1D); out.write(0x76); out.write(0x30); out.write(0x00)
        out.write(bytesPerRow and 0xFF); out.write((bytesPerRow shr 8) and 0xFF)
        out.write(h and 0xFF); out.write((h shr 8) and 0xFF)
        val row = IntArray(bitmap.width)
        for (y in startY until startY + h) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            for (xb in 0 until bytesPerRow) {
                var packed = 0
                for (bit in 0..7) {
                    val x = xb * 8 + bit
                    if (x < bitmap.width) {
                        val px = row[x]
                        val lum = (Color.red(px) * 299 + Color.green(px) * 587 + Color.blue(px) * 114) / 1000
                        if (lum < 160) packed = packed or (1 shl (7 - bit))
                    }
                }
                out.write(packed)
            }
        }
        return out.toByteArray()
    }
}
