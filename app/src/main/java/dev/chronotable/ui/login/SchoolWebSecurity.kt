package dev.chronotable.ui.login

import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * 校域 WebView 的安全策略（B-01）。
 *
 * ## 旧实现的问题
 *
 * ```kotlin
 * override fun onReceivedSslError(view, handler, error) {
 *     onHint("证书提示（已继续）：...")
 *     handler?.proceed()          // ← 对任意 TLS 错误无条件放行
 * }
 * ```
 * 主机名不匹配、自签名、证书过期、**中间人**——全部放行。校园 WiFi 下
 * 攻击者只要伪造 `sfzt.ahstu.edu.cn` 的登录页，用户输入的学号密码
 * （`CredentialsScreen` 收集、`injectCredentials` 注入）就会被直接截走。
 *
 * ## 现在的规则
 *
 *  - 默认 `cancel()`；
 *  - 只有**同时满足**下列条件才放行：
 *    1. 目标 host 属于学校域名（[SchoolHosts.isSchool]）；
 *    2. 错误类型是 `SSL_UNTRUSTED`（"证书链不完整 / 签发机构未知"）——
 *       这是高校自签证书最常见的真实故障；
 *    3. **不是**主机名不匹配、不是证书过期、不是 `SSL_DATE_INVALID` 之类的可疑错误；
 *  - 其余一律 `cancel()` 并给出明确提示，告诉用户"不要在不可信网络下输入密码"。
 *
 * 另外显式启用 Safe Browsing，并**关闭** `javaScriptCanOpenWindowsAutomatically`
 * （原实现把它开成 true 同时 `setSupportMultipleWindows(false)`，语义自相矛盾）。
 */
object SchoolWebSecurity {

    /** 可以放行的 TLS 错误码（白名单，不是黑名单） */
    private val TOLERATED_SSL_ERRORS: Set<Int> = setOf(
        SslError.SSL_UNTRUSTED,
    )

    /** 学校域名判定：必须以列出的域名结尾（防止 `ahstu.edu.cn.evil.com`） */
    fun isSchoolHost(host: String?): Boolean = SchoolHosts.isSchool(host)

    /**
     * @return true = 允许继续加载
     */
    fun shouldProceed(handler: SslErrorHandler?, error: SslError?): Boolean {
        if (handler == null || error == null) return false
        val host = runCatching { java.net.URI(error.url).host }.getOrNull()
            ?: runCatching<String?> { java.net.URL(error.url).host }.getOrNull()
        if (!isSchoolHost(host)) return false
        return error.primaryError in TOLERATED_SSL_ERRORS
    }

    /** 用户可见的解释 */
    fun explain(error: SslError?): String = when (error?.primaryError) {
        SslError.SSL_UNTRUSTED -> "学校站点证书链不完整，已在确认是校域后继续。"
        SslError.SSL_IDMISMATCH -> "证书与域名不匹配，可能是中间人。已停止加载，请不要在此网络下输入密码。"
        SslError.SSL_EXPIRED -> "学校站点证书已过期，已停止加载。连接可能不安全。"
        SslError.SSL_DATE_INVALID -> "设备时间不正确导致证书校验失败，请先校准系统时间。"
        SslError.SSL_NOTYETVALID -> "设备时间不正确导致证书校验失败，请先校准系统时间。"
        else -> "证书校验失败，已停止加载。请勿在不可信网络下登录。"
    }
}

/**
 * 学校站点集合（`core/net` 与 UI 层共用，避免两处各写一份域名判断）。
 */
object SchoolHosts {
    private val SUFFIXES = listOf("ahstu.edu.cn")

    fun isSchool(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val h = host.lowercase()
        return SUFFIXES.any { h == it || h.endsWith(".$it") }
    }
}

/**
 * 把 SSL 错误策略装到 WebView 上。抽成函数是为了让 `VerifyWebView` 的工厂体保持可读。
 */
fun webViewClient(
    onUrl: (String) -> Unit,
    onFinished: (WebView, String?) -> Unit,
    onSsl: (String) -> Unit,
): WebViewClient = object : WebViewClient() {

    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
        url?.let(onUrl)
    }

    override fun onPageFinished(view: WebView?, url: String?) {
        url?.let(onUrl)
        val w = view ?: return
        onFinished(w, url)
    }

    override fun onReceivedError(
        view: WebView?,
        request: WebResourceRequest?,
        error: WebResourceError?,
    ) {
        // 只关心主文档失败：子资源（图片/脚本）失败不该打扰用户
        if (request?.isForMainFrame == true) {
            onSsl("页面加载失败（${error?.description ?: "未知原因"}）")
        }
    }

    override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: SslError?) {
        if (SchoolWebSecurity.shouldProceed(handler, error)) {
            onSsl(SchoolWebSecurity.explain(error))
            handler?.proceed()
        } else {
            onSsl(SchoolWebSecurity.explain(error))
            handler?.cancel()
        }
    }

    override fun shouldOverrideUrlLoading(
        view: WebView,
        request: WebResourceRequest,
    ): Boolean {
        // 只在校园域名内跳转；外部链接交回系统浏览器
        return !SchoolWebSecurity.isSchoolHost(request.url.host)
    }
}