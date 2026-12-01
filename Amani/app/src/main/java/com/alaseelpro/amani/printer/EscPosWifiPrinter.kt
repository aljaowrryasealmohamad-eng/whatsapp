package com.alaseelpro.amani.printer

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkAddress
import android.net.NetworkCapabilities
import android.net.Network
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket

data class NetworkPrinterInfo(val ipAddress: String, val port: Int = 9100)

class EscPosWifiPrinter(private val context: Context) {
    suspend fun discoverRouterPrinters(port: Int = 9100): List<NetworkPrinterInfo> = withContext(Dispatchers.IO) {
        require(port in 1..65535) { "منفذ الشبكة غير صالح" }
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val wifiNet = findPhysicalWifiNetwork()
        val physicalWifiHosts = wifiNet
            ?.let { cm?.getLinkProperties(it)?.linkAddresses }
            .orEmpty()
            .flatMap(::subnetHosts)
            .distinct()
        val hosts = if (physicalWifiHosts.isNotEmpty()) {
            physicalWifiHosts
        } else {
            val prefix = getLocalSubnetPrefix() ?: return@withContext emptyList()
            (1..254).mapNotNull { suffix ->
                runCatching { InetAddress.getByName("$prefix.$suffix") as? Inet4Address }.getOrNull()
            }
        }
        coroutineScope {
            hosts.chunked(32).flatMap { group ->
                group.map { ip -> async {
                    if (isPortOpen(ip, port, 350)) NetworkPrinterInfo(ip.hostAddress ?: return@async null, port) else null
                } }.awaitAll().filterNotNull()
            }
        }
    }

    private fun findPhysicalWifiNetwork(): Network? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        return cm.allNetworks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }

    private fun getLocalSubnetPrefix(): String? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val wifiNet = findPhysicalWifiNetwork()
        val wifiAddresses = wifiNet?.let { cm?.getLinkProperties(it)?.linkAddresses }.orEmpty()
        for (link in wifiAddresses) {
            val address = link.address as? Inet4Address ?: continue
            if (address.isLoopbackAddress || address.isLinkLocalAddress) continue
            val bytes = address.address
            val prefix = link.prefixLength
            if (prefix !in 16..30) continue
            val mask = (0xffffffffL shl (32 - prefix)) and 0xffffffffL
            val ip = bytes.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 255) }
            val network = ip and mask
            val networkBytes = byteArrayOf((network shr 24).toByte(), (network shr 16).toByte(), (network shr 8).toByte(), network.toByte())
            val networkAddress = (InetAddress.getByAddress(networkBytes) as Inet4Address).hostAddress
            if (networkAddress != null) return networkAddress.substringBeforeLast(".")
        }
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
        var fallbackPrivate: String? = null

        for (intf in interfaces) {
            if (!intf.isUp || intf.isLoopback) continue
            val name = intf.name.lowercase()
            if (name.startsWith("tun") || name.startsWith("tap") || name.contains("rmnet") ||
                name.contains("ccmni") || name.contains("dummy") || name.contains("clat")) {
                continue
            }

            for (addr in intf.inetAddresses) {
                if (addr.isLoopbackAddress || addr !is Inet4Address) continue
                val ip = addr.hostAddress ?: continue
                if (ip.startsWith("100.") || ip.startsWith("192.0.0.") || ip.startsWith("169.254.")) continue

                val parts = ip.split(".")
                if (parts.size == 4) {
                    val prefix = "${parts[0]}.${parts[1]}.${parts[2]}"
                    if (name.startsWith("wlan") || name.startsWith("ap")) return prefix
                    if (ip.startsWith("192.168.") || ip.startsWith("10.")) fallbackPrivate = prefix
                }
            }
        }
        return fallbackPrivate
    }

    suspend fun printBitmap(ipAddress: String, port: Int, bitmap: Bitmap) = withContext(Dispatchers.IO) {
        require(port in 1..65535) { "منفذ الشبكة غير صالح" }
        val address = InetAddress.getByName(ipAddress.trim())
        require(address is Inet4Address && !address.isAnyLocalAddress && !address.isLoopbackAddress) { "عنوان IP غير صالح" }
        runCatching {
            val wifiNet = findPhysicalWifiNetwork()
            val socket = wifiNet?.socketFactory?.createSocket() ?: Socket()
            socket.use { socket ->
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
        try {
            val wifiNet = findPhysicalWifiNetwork()
            val socket = wifiNet?.socketFactory?.createSocket() ?: Socket()
            socket.use { it.connect(InetSocketAddress(ip, port), timeout); true }
        } catch (_: Exception) { false }
}
