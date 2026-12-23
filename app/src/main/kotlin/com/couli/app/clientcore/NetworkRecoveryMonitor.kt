package com.couli.app.clientcore

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log

/**
 * 网络从不通变为可用时调一次 [onRecovered]（系统的回调线程上，接收方自己切线程）。两种情形：没有默认网络 → 有；有网络但上不了网
 * （如需要认证的 Wi-Fi）→ 系统确认能上网。只记这两个布尔值，不读网络名称、地址等信息。
 * 监听不上（系统拒绝）时只是没有这个时机，设备注册照常按退避重试，下次 [start] 再试。
 */
class NetworkRecoveryMonitor(
    private val context: Context,
    private val onRecovered: () -> Unit,
) {
    private var callback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var online = false

    @Volatile
    private var validated = false

    /** 开始监听；已在监听时不重复。 */
    @Synchronized
    fun start() {
        if (callback != null) return
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val created =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val recovered = !online
                    online = true
                    if (recovered) onRecovered()
                }

                override fun onCapabilitiesChanged(
                    network: Network,
                    capabilities: NetworkCapabilities,
                ) {
                    val before = validated
                    validated = capabilities.canReachInternet()
                    if (validated && !before) onRecovered()
                }

                override fun onLost(network: Network) = markOffline()
            }
        runCatching {
            val current = manager.activeNetwork
            online = current != null
            validated = manager.getNetworkCapabilities(current)?.canReachInternet() == true
            manager.registerDefaultNetworkCallback(created)
            callback = created
            // 读初始状态与监听生效之间断网的，系统不会再通知断开：重读一次
            if (manager.activeNetwork == null) markOffline()
        }.onFailure { Log.w(TAG, "network recovery monitor unavailable", it) }
    }

    /** 停止监听（撤回同意）。 */
    @Synchronized
    fun stop() {
        val registered = callback ?: return
        callback = null
        runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(registered) }
            .onFailure { Log.w(TAG, "network recovery monitor stop failed", it) }
    }

    private fun markOffline() {
        online = false
        validated = false
    }

    private fun NetworkCapabilities.canReachInternet() = hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

    private companion object {
        const val TAG = "CouliNetwork"
    }
}
