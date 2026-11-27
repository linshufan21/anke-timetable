package dev.chronotable.ui.login

import android.net.http.SslError
import android.webkit.SslErrorHandler

/**
 * 登录模块的 TLS 策略 —— **1.4.2 起彻底放行，不做任何判定**。
 *
 * 演进（每一步都是真机反馈驱动的回退）：
 *  - 1.3.1 及以前：`onReceivedSslError` 无条件 `proceed()`，登录可用；
 *  - 1.4.0：按攻击报告改成「默认 cancel，仅校域 + `SSL_UNTRUSTED` 放行」，
 *    本校证书错误类型不是这一个 → 登录页整页打不开，课表导不进来；
 *  - 1.4.1：撤掉错误码判定，但仍保留校域 host 白名单 → SSO 一旦跳到白名单外照样被拦；
 *  - 1.4.2：用户明确要求「彻底放行这个登录模块」，连域名与协议判定一并撤掉。
 *
 * ## 现在的行为
 * 任何 `SslError` 都继续加载：不 `cancel()`、不出失败页、不解析 URL、不判 host、
 * 不判错误码。`VerifyWebView` 里的跳转拦截、登录页判据的 scheme/host 限制、
 * 自动填充 JS 的 `location.protocol` / `location.host` 二次校验也全部删除。
 *
 * ## 风险（用户已知悉并主动选择）
 * 校园网或任意 WiFi 下的中间人可以用一张自签证书伪造登录页，
 * 自动填入的学号密码会被读走。保留的只有「凭据加密落盘」和「更新链路的清单 RSA
 * 验签」——它们与登录页是否放行无关。
 * 日后若要重新收紧，必须先在真机上拿到确切的 `primaryError` 与实际跳转 host，
 * 再按真实值加白名单；**不要离线猜学校环境**。
 */
object SchoolWebSecurity {

    /**
     * 始终放行。保留这个函数是为了给日后恢复策略留一个明确的落点；
     * 当前 `VerifyWebView` 不依赖它的返回值，而是无条件 `proceed()`。
     */
    @Suppress("UNUSED_PARAMETER")
    fun shouldProceed(
        handler: SslErrorHandler?,
        error: SslError?,
        fallbackUrl: String? = null,
    ): Boolean = true

    /** 界面上的一行说明：写清错误码便于诊断，但不再声称「已停止加载」 */
    fun explain(error: SslError?): String =
        "证书校验未通过（错误码 ${error?.primaryError ?: -1}），已继续加载。"
}
