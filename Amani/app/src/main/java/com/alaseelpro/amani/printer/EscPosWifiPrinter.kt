package com.alaseelpro.amani.printer

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

data class NetworkPrinterInfo(val ipAddress: String, val port: Int = 9100)

data class WifiScanResult(
    val scannedSubnet: String?,
    val printers: List<NetworkPrinterInfo>,
    val errorMessage: String?
)

class EscPosWifiPrinter(private val context: Context) {

    suspend fun discoverRouterPrinters(port: Int = 9100): WifiScanResult = withContext(Dispatchers.IO) {
        if (port !in 1..65535) {
            return@withContext WifiScanResult(null, emptyList(), "منفذ الشبكة غير صالح")
        }
        val wifiNet = findPhysicalWifiNetwork()
            ?: return@withContext WifiScanResult(null, emptyList(), "الجوال غير متصل بشبكة Wi-Fi حالياً")
        val prefix = getLocalSubnetPrefix(wifiNet)
            ?: return@withContext WifiScanResult(null, emptyList(), "تعذر قراءة عنوان شبكة Wi-Fi الفيزيائية")
        val subnet = "$prefix.x"
        val semaphore = Semaphore(32)
        val printers = coroutineScope {
            (1..254).map { suffix ->
                async {
                    semaphore.withPermit {
                        val ip = runCatching {
                            InetAddress.getByName("$prefix.$suffix") as Inet4Address
                        }.getOrNull() ?: return@withPermit null
                        if (isPortOpen(wifiNet, ip, port, 450)) {
                            NetworkPrinterInfo(ip.hostAddress ?: return@withPermit null, port)
                        } else null
                    }
                }
            }.awaitAll().filterNotNull()
        }
        WifiScanResult(subnet, printers, null)
    }

    suspend fun testPrinterConnection(ip: String, port: Int): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            require(port in 1..65535) { "منفذ الشبكة غير صالح" }
            val address = InetAddress.getByName(ip.trim())
            require(address is Inet4Address && !address.isAnyLocalAddress && !address.isLoopbackAddress &&
                !address.isLinkLocalAddress && !address.hostAddress.orEmpty().startsWith("100.")) {
                "عنوان IP للطابعة غير صالح"
            }
            val wifiNet = findPhysicalWifiNetwork()
                ?: error("الجوال غير متصل بشبكة Wi-Fi حالياً")
            wifiNet.socketFactory.createSocket().use { socket ->
                socket.connect(InetSocketAddress(address, port), 2000)
                socket.soTimeout = 2000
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

    private fun getLocalSubnetPrefix(wifiNet: Network): String? {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return null
        val links = cm.getLinkProperties(wifiNet)?.linkAddresses ?: return null
        for (link in links) {
            val address = link.address as? Inet4Address ?: continue
            if (address.isLoopbackAddress || address.isLinkLocalAddress) continue
            val ip = address.hostAddress ?: continue
            if (ip.startsWith("100.")) continue
            val octets = ip.split(".")
            if (octets.size != 4) continue
            val prefixLength = link.prefixLength
            if (prefixLength !in 16..30) continue
            return octets.take(3).joinToString(".")
        }
        return null
    }

    suspend fun printBitmap(ipAddress: String, port: Int, bitmap: Bitmap) = withContext(Dispatchers.IO) {
        require(port in 1..65535) { "منفذ الشبكة غير صالح" }
        val address = InetAddress.getByName(ipAddress.trim())
        require(address is Inet4Address && !address.isAnyLocalAddress && !address.isLoopbackAddress) {
            "عنوان IP غير صالح"
        }
        val wifiNet = findPhysicalWifiNetwork()
            ?: error("الجوال غير متصل بشبكة Wi-Fi حالياً")
        runCatching {
            wifiNet.socketFactory.createSocket().use { socket ->
                socket.connect(InetSocketAddress(address, port), 4000)
                socket.soTimeout = 5000
                EscPosRasterEncoder.writeBitmapInSlices(socket.getOutputStream(), bitmap, 24, 25L)
            }
        }
    }

    private fun isPortOpen(
        wifiNet: Network,
        ip: Inet4Address,
        port: Int,
        timeoutMs: Int
    ): Boolean = try {
        wifiNet.socketFactory.createSocket().use { socket ->
            socket.connect(InetSocketAddress(ip, port), timeoutMs)
            true
        }
    } catch (_: Exception) {
        false
    }
}
