package dev.chronotable.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * 网络可用性预检（H-03）。
 *
 * 旧流程里"没有网络"要等到 `HttpURLConnection` 连接超时（12 秒）才以
 * "连不上学校服务器"呈现 —— 用户干等十几秒，拿到的还是一个**误导性**的结论。
 *
 * 这里只是快速判断"当前有没有可用出口"：
 *  - 有默认网络且有 `INTERNET` 能力 → 认为在线；
 *  - 拿不到任何信息（极少数 ROM / 老版本）→ 一律返回 true，**不能因为探测失败就阻拦用户**。
 */
class Connectivity(context: Context) {

    private val cm: ConnectivityManager? =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    fun isOnline(): Boolean {
        val mgr = cm ?: return true
        return runCatching {
            val net = mgr.activeNetwork ?: return false
            val caps = mgr.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }.getOrDefault(true)
    }
}