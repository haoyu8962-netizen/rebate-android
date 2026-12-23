package com.couli.app.clientcore

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.util.Log

/**
 * 网络从不通变为可用时调一次 [onRecovered]（系统的回调线程上，接收方自己切线程）。只看有没有默认网络，不读网络名称、地址等信息。
 * 监听不上（系统拒绝）时只是没有这个时机，设备注册照常按退避重试。
 */
class NetworkRecoveryMonitor(
    private val context: Context,
    private val onRecovered: () -> Unit,
) {
    private var started = false

    @Volatile
    private var online = false

    /** 开始监听；重复调用只生效一次。 */
    fun start() {
        if (started) return
        started = true
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return
        val callback =
            object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val recovered = !online
                    online = true
                    if (recovered) onRecovered()
                }

                override fun onLost(network: Network) {
                    online = false
                }
            }
        runCatching {
            online = manager.activeNetwork != null
            manager.registerDefaultNetworkCallback(callback)
        }.onFailure { Log.w("CouliNetwork", "network recovery monitor unavailable", it) }
    }
}
