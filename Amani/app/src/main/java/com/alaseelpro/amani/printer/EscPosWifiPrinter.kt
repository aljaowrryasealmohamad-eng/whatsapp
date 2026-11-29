package com.alaseelpro.amani.printer

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.NetworkCapabilities
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

data class NetworkPrinterInfo(val ipAddress: String, val port: Int = 9100)

class EscPosWifiPrinter(private val context: Context) {
    suspend fun discoverRouterPrinters(port: Int = 9100): List<NetworkPrinterInfo> = withContext(Dispatchers.IO) {
        require(port in 1..65535) { "منفذ الشبكة غير صالح" }
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val network = manager.activeNetwork ?: return@withContext emptyList()
        val caps = manager.getNetworkCapabilities(network) ?: return@withContext emptyList()
        if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) return@withContext emptyList()
        val props = manager.getLinkProperties(network) ?: return@withContext emptyList()
        val hosts = props.linkAddresses.mapNotNull { subnetHosts(it) }.flatten().distinct()
        coroutineScope {
            hosts.chunked(32).flatMap { group ->
                group.map { ip -> async {
                    if (isPortOpen(ip, port, 280)) NetworkPrinterInfo(ip.hostAddress ?: return@async null, port) else null
                } }.awaitAll().filterNotNull()
            }
        }
    }

    suspend fun printBitmap(ipAddress: String, port: Int, bitmap: Bitmap) = withContext(Dispatchers.IO) {
        require(port in 1..65535) { "منفذ الشبكة غير صالح" }
        val address = InetAddress.getByName(ipAddress.trim())
        require(address is Inet4Address && !address.isAnyLocalAddress && !address.isLoopbackAddress) { "عنوان IP غير صالح" }
        runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(address, port), 4000)
                socket.soTimeout = 5000
                EscPosRasterEncoder.writeBitmapInSlices(socket.getOutputStream(), bitmap, 24, 25L)
            }
        }
    }

    private fun subnetHosts(link: LinkAddress): List<Inet4Address> {
        val own = link.address as? Inet4Address ?: return emptyList()
        val prefix = link.prefixLength
        if (prefix !in 16..30) return emptyList()
        val ip = own.address.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 255) }
        val mask = (0xffffffffL shl (32 - prefix)) and 0xffffffffL
        val net = ip and mask
        val broadcast = net or (mask xor 0xffffffffL)
        val count = broadcast - net - 1
        if (count !in 1..1022) return emptyList()
        return (net + 1 until broadcast).mapNotNull { value ->
            val bytes = byteArrayOf((value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte())
            (InetAddress.getByAddress(bytes) as? Inet4Address)?.takeIf { it != own }
        }
    }

    private fun isPortOpen(ip: Inet4Address, port: Int, timeout: Int): Boolean =
        try { Socket().use { it.connect(InetSocketAddress(ip, port), timeout); true } } catch (_: Exception) { false }
}
