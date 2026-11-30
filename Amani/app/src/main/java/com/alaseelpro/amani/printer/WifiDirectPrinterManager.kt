package com.alaseelpro.amani.printer

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
import androidx.core.content.ContextCompat.registerReceiver
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

object WifiDirectPrinterManager {
    fun requiredRuntimePermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun hasRuntimePermissions(context: Context): Boolean =
        requiredRuntimePermissions().all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    private fun manager(context: Context): WifiP2pManager =
        context.applicationContext.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
            ?: error("خدمة Wi-Fi Direct غير متاحة على هذا الجهاز")

    suspend fun discoverPeers(context: Context): List<WifiP2pDevice> {
        check(hasRuntimePermissions(context)) { "يلزم منح صلاحية الأجهزة القريبة أو الموقع لاكتشاف Wi-Fi Direct" }
        val app = context.applicationContext
        val p2p = manager(app)
        val channel = p2p.initialize(app, app.mainLooper, null)
            ?: error("تعذر تهيئة قناة Wi-Fi Direct")
        return withTimeoutOrNull(15_000L) {
            suspendCancellableCoroutine { continuation ->
            var receiver: BroadcastReceiver? = null
            fun cleanup() {
                receiver?.let { runCatching { app.unregisterReceiver(it) } }
                receiver = null
            }
            receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action == WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION) {
                        @Suppress("DEPRECATION")
                        p2p.requestPeers(channel) { list ->
                            if (continuation.isActive) {
                                cleanup()
                                continuation.resume(list.deviceList.toList())
                            }
                        }
                    }
                }
            }
            registerReceiver(app, receiver, IntentFilter(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION), RECEIVER_NOT_EXPORTED)
            continuation.invokeOnCancellation { cleanup() }
                p2p.discoverPeers(channel, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() { }
                    override fun onFailure(reason: Int) {
                        if (continuation.isActive) {
                            cleanup()
                            continuation.resumeWith(Result.failure(IllegalStateException("فشل بدء اكتشاف Wi-Fi Direct (رمز $reason)")))
                        }
                    }
                })
            }
        } ?: emptyList()
    }

    suspend fun connect(context: Context, device: WifiP2pDevice): String {
        check(hasRuntimePermissions(context)) { "يلزم منح صلاحية Wi-Fi Direct أولاً" }
        val app = context.applicationContext
        val p2p = manager(app)
        val channel = p2p.initialize(app, app.mainLooper, null)
            ?: error("تعذر تهيئة قناة Wi-Fi Direct")
        return withTimeoutOrNull(30_000L) {
            suspendCancellableCoroutine { continuation ->
                var receiver: BroadcastReceiver? = null
                fun cleanup() {
                    receiver?.let { runCatching { app.unregisterReceiver(it) } }
                    receiver = null
                }
                receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        if (intent.action == WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION) {
                            @Suppress("DEPRECATION")
                            p2p.requestConnectionInfo(channel) { info ->
                                if (info.groupFormed && info.groupOwnerAddress != null && continuation.isActive) {
                                    cleanup()
                                    continuation.resume(info.groupOwnerAddress.hostAddress.orEmpty())
                                }
                            }
                        }
                    }
                }
                registerReceiver(app, receiver, IntentFilter(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION), RECEIVER_NOT_EXPORTED)
                continuation.invokeOnCancellation { cleanup() }
                val config = WifiP2pConfig().apply { deviceAddress = device.deviceAddress }
                p2p.connect(channel, config, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() { }
                    override fun onFailure(reason: Int) {
                        if (continuation.isActive) {
                            cleanup()
                            continuation.resumeWith(Result.failure(IllegalStateException("تعذر الاتصال بجهاز Wi-Fi Direct (رمز $reason)")))
                        }
                    }
                })
            }
        } ?: error("انتهت مهلة الاتصال بجهاز Wi-Fi Direct دون اكتمال الاتصال")
    }
}
