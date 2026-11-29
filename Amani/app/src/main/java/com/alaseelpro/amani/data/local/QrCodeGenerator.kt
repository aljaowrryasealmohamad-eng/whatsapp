package com.alaseelpro.amani.data.local

import android.graphics.Bitmap
import android.graphics.Color
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter

/** Generates a QR bitmap entirely on-device. */
object QrCodeGenerator {
    fun createBitmap(content: String, size: Int = 512): Bitmap {
        require(content.isNotBlank()) { "QR content must not be blank" }
        require(size >= 128) { "QR bitmap size must be at least 128 pixels" }
        val matrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, size, size)
        val pixels = IntArray(size * size) { index ->
            val x = index % size
            val y = index / size
            if (matrix[x, y]) Color.BLACK else Color.WHITE
        }
        return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888)
    }
}
