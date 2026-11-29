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
        return adapter.bondedDevices.orEmpty().map { device: BluetoothDevice ->
            PairedThermalPrinter(device.name ?: "طابعة بدون اسم", device.address)
        }.sortedBy { it.name.lowercase() }
    }
    @Suppress("MissingPermission")
    suspend fun print(context: Context, macAddress: String, bitmap: Bitmap) = withContext(Dispatchers.IO) {
        require(macAddress.isNotBlank()) { "اختر الطابعة أولاً" }
        check(hasRuntimePermissions(context)) { "يلزم السماح بصلاحيات البلوتوث أولاً" }
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = manager.adapter ?: error("البلوتوث غير متوفر")
        check(adapter.isEnabled) { "يرجى تشغيل البلوتوث" }
        val socket = adapter.getRemoteDevice(macAddress).createRfcommSocketToServiceRecord(SPP_UUID)
        try {
            adapter.cancelDiscovery()
            socket.connect()
            EscPosRasterEncoder.writeBitmapInSlices(socket.outputStream, bitmap, 24, 35L)
        } finally { runCatching { socket.close() } }
    }
}