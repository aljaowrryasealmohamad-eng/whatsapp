package com.alaseelpro.amani.printer

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

data class PairedThermalPrinter(val name: String, val address: String)

object EscPosBluetoothPrinter {
    private val SPP_UUID: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

    fun hasRuntimePermissions(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
    }

    @Suppress("MissingPermission")
    fun getPairedPrinters(context: Context): List<PairedThermalPrinter> {
        check(hasRuntimePermissions(context)) { "يلزم السماح بصلاحيات البلوتوث أولاً" }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter: BluetoothAdapter = manager.adapter ?: error("البلوتوث غير متوفر على هذا الجهاز")
        check(adapter.isEnabled) { "يرجى تشغيل البلوتوث" }
        return adapter.bondedDevices.orEmpty()
            .map { device: BluetoothDevice -> PairedThermalPrinter(device.name ?: "طابعة بدون اسم", device.address) }
            .sortedBy { it.name.lowercase() }
    }

    suspend fun print(context: Context, macAddress: String, bitmap: Bitmap) = withContext(Dispatchers.IO) {
        require(macAddress.isNotBlank()) { "اختر الطابعة أولاً" }
        check(hasRuntimePermissions(context)) { "يلزم السماح بصلاحيات البلوتوث أولاً" }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = manager.adapter ?: error("البلوتوث غير متوفر")
        check(adapter.isEnabled) { "يرجى تشغيل البلوتوث" }
        val device = adapter.getRemoteDevice(macAddress)
        val socket = device.createRfcommSocketToServiceRecord(SPP_UUID)
        try {
            socket.connect()
            val output = socket.outputStream
            output.write(byteArrayOf(0x1B, 0x40))
            writeRaster(output, bitmap)
            output.write(byteArrayOf(0x1B, 0x64, 0x04))
            output.write(byteArrayOf(0x1D, 0x56, 0x00))
            output.flush()
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun writeRaster(output: java.io.OutputStream, bitmap: Bitmap) {
        val widthBytes = (bitmap.width + 7) / 8
        val widthLow = widthBytes and 0xFF
        val widthHigh = (widthBytes shr 8) and 0xFF
        val heightLow = bitmap.height and 0xFF
        val heightHigh = (bitmap.height shr 8) and 0xFF
        output.write(byteArrayOf(
            0x1D, 0x76, 0x30, 0x00,
            widthLow.toByte(), widthHigh.toByte(),
            heightLow.toByte(), heightHigh.toByte()
        ))
        val row = ByteArray(widthBytes)
        for (y in 0 until bitmap.height) {
            row.fill(0)
            for (x in 0 until bitmap.width) {
                val pixel = bitmap.getPixel(x, y)
                val luminance = (android.graphics.Color.red(pixel) * 299 +
                    android.graphics.Color.green(pixel) * 587 +
                    android.graphics.Color.blue(pixel) * 114) / 1000
                if (luminance < 160) {
                    val byteIndex = x / 8
                    row[byteIndex] = (row[byteIndex].toInt() or (0x80 shr (x % 8))).toByte()
                }
            }
            output.write(row)
        }
    }
}
