package dev.chronotable.core.net

import java.net.InetSocketAddress
import java.net.Socket

/**
 * 学校服务器可达性预检（TCP 层）。
 *
 * ## 为什么需要这个
 *
 * 真机实测：手机用**校园网和移动流量都打不开**教务系统时，WebView 的
 * `loadUrl()` 会卡在 TCP 握手阶段 —— `onPageStarted` 不回调、`onReceivedError`
 * 也不回调，界面就一直是「纯白 + 没有失败页」。用户完全无法区分是
 * 「App 坏了」还是「学校服务器挂了」，只能反复换版本试。
 *
 * 实际根因往往是学校侧：防火墙丢弃 443、服务器维护、或对本机 IP 限流。
 * 这种情况下任何客户端改动都无效 —— 所以必须在打开网页**之前**给出确定结论。
 *
 * ## 实现要点
 *
 *  - 纯 TCP connect，不发任何应用层请求：不打扰学校服务器，也不触发业务日志；
 *  - 默认 5 秒超时：比 WebView 自身 20 秒以上的 TCP 超时短得多，能更早出结论；
 *  - 只用 `java.net`，不依赖 Android 框架，可在 JVM 单测里真跑。
 */
object SchoolReachability {

    sealed class Result {
        /** 端口可连接；[elapsedMs] 是握手耗时，可用来判断链路质量 */
        data class Reachable(val host: String, val port: Int, val elapsedMs: Long) : Result()

        /** 连不上：host/port 没有响应，或 DNS 解析失败 */
        data class Unreachable(
            val host: String,
            val port: Int,
            val detail: String,
        ) : Result()

        /** URL 解析不出 host（不该发生），不做判定，直接放行交给 WebView */
        object Skipped : Result()
    }

    /**
     * @param rawUrl 要打开的页面地址，端口缺省时按 scheme 推断（http→80，其余→443）
     */
    fun probe(rawUrl: String, timeoutMs: Int = DEFAULT_TIMEOUT_MS): Result {
        val uri = runCatching { java.net.URI(rawUrl) }.getOrNull() ?: return Result.Skipped
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return Result.Skipped
        val port = when {
            uri.port > 0 -> uri.port
            uri.scheme.equals("http", ignoreCase = true) -> 80
            else -> 443
        }
        val startedNs = System.nanoTime()
        return runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
            }
            Result.Reachable(host, port, (System.nanoTime() - startedNs) / 1_000_000)
        }.getOrElse { t ->
            Result.Unreachable(host, port, describe(t))
        }
    }

    /** 把异常翻成人话，失败页里直接可读 */
    private fun describe(t: Throwable): String = when (t) {
        is java.net.SocketTimeoutException -> "连接超时，端口没有任何响应"
        is java.net.UnknownHostException -> "域名解析失败，请检查 DNS 或网络"
        is java.net.ConnectException -> "连接被拒绝，服务器可能没在监听该端口"
        is java.net.NoRouteToHostException -> "无法路由到该地址，可能被网络策略拦截"
        else -> "${t.javaClass.simpleName}${t.message?.let { "：$it" } ?: ""}"
    }

    /** 5 秒：足够覆盖慢速移动网络的握手，又远短于 WebView 的 TCP 超时 */
    const val DEFAULT_TIMEOUT_MS = 5_000
}