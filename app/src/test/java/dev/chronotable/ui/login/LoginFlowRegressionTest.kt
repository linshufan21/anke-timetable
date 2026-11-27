package dev.chronotable.ui.login

import dev.chronotable.core.net.AhstuEndpoints
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 登录功能缺陷的回归测试。
 *
 * 锁住两类曾经"能编译、能打包，但功能完全失效"的问题：
 *  1. WebView 从未 loadUrl → 整页空白（由源码级断言守护）；
 *  2. looksLoggedIn 与 CAS 回跳链矛盾 → 登录后永远识别不出来。
 */
class LoginFlowRegressionTest {

    // ---------------------------------------------------------------- 根因：loadUrl

    /**
     * 曾经的致命缺陷：configureSchoolWebView 只装配置、不调用 loadUrl，
     * 导致 WebView 永远停留空白页。源码中必须存在对 startUrl 的实际加载调用。
     */
    @Test
    fun webViewActuallyLoadsStartUrl() {
        val source = verifyWebViewSource()
        assertTrue(
            "VerifyWebView.kt 必须调用 loadUrl(startUrl)，否则登录页永远空白",
            source.contains("loadUrl(startUrl)"),
        )
        // startUrl 必须真正作为参数传进配置函数，而不是只声明在 composable 签名里
        assertTrue(
            "configureSchoolWebView 必须接收 startUrl 参数",
            source.contains("startUrl = startUrl"),
        )
    }

    // ---------------------------------------------------------------- 登录检测：CAS 回跳

    @Test
    fun casCallbackWithTicketIsRecognizedAsLoggedIn() {
        // CAS 认证成功后必然先回跳到 service=login.action 并带 ticket
        assertTrue(looksLoggedIn("https://jwxt.ahstu.edu.cn/eams/login.action?ticket=ST-123456-abcdef"))
        assertTrue(looksLoggedIn("https://jwxt.ahstu.edu.cn/eams/login.action;jsessionid=ABC?ticket=ST-999"))
    }

    @Test
    fun eamsLandingPageIsRecognizedAsLoggedIn() {
        // 消费 ticket 后的落地页
        assertTrue(looksLoggedIn("https://jwxt.ahstu.edu.cn/eams/courseTableForStd.action"))
        assertTrue(looksLoggedIn("https://jwxt.ahstu.edu.cn/eams/index.action"))
    }

    @Test
    fun loginPageIsNotMistakenForLoggedIn() {
        // sfzt 登录页 URL 的 service 参数是编码过的目标地址，不能误判为已登录
        assertFalse(
            looksLoggedIn(
                "https://sfzt.ahstu.edu.cn/auth/#/login?service=https%3A%2F%2Fjwxt.ahstu.edu.cn%2Feams%2Flogin.action",
            ),
        )
        assertFalse(looksLoggedIn("https://sfzt.ahstu.edu.cn/sso/login"))
        assertFalse(looksLoggedIn(""))
    }

    @Test
    fun serviceUrlStillPointsToLoginAction() {
        // 固定契约：service 指向 login.action，所以登录检测必须兼容 login.action?ticket=
        val url = AhstuEndpoints.casLoginUrl()
        assertTrue(url.contains("sfzt.ahstu.edu.cn/sso/login"))
        assertTrue(url.contains("login.action"))
    }

    // ---------------------------------------------------------------- 自动填表：选择器

    /**
     * 真实登录页是 Vue SPA，输入框没有 id/name，只有中文 placeholder。
     * 注入脚本必须按 placeholder 文案定位，否则必然返回 no-form。
     * 这里用源码断言守护，避免改回只找 #username / input[name=username]。
     */
    @Test
    fun injectCredentialsUsesChinesePlaceholders() {
        val source = verifyWebViewSource()
        assertTrue(
            "必须按 placeholder 定位账号框（学校 SPA 无稳定 id/name）",
            source.contains("请输入账号名"),
        )
        assertTrue(
            "必须按 placeholder 定位密码框",
            source.contains("请输入登录密码") || source.contains("请输入密码"),
        )
        assertTrue(
            "必须沿父链检查可见性（Vue v-show 隐藏的 tab 不可填）",
            source.contains("parentElement"),
        )
    }

    // ---------------------------------------------------------------- 导入成功后回主界面

    /**
     * 曾经的缺陷：导入成功后只把 phase 改成 Done，从未把 login.open 置 false。
     * AppRoot 以 login.open 决定是否渲染登录向导，于是 "完成 / 正在打开课表…"
     * 兜底页永久停留，用户必须杀进程重启才看得到课表。
     *
     * 成功分支必须显式关闭登录层。这里用源码断言守护，防止"注释说关闭、代码忘了"复发。
     */
    @Test
    fun successfulImportClosesLoginOverlay() {
        val source = readSource("app/src/main/java/dev/chronotable/app/login/TimetableImportUseCase.kt")
        assertTrue(
            "导入成功后必须调用 store.closeLogin()，否则停在 Done 兜底页无法回课表",
            source.contains("store.closeLogin()"),
        )
    }

    private fun verifyWebViewSource(): String =
        readSource("app/src/main/java/dev/chronotable/ui/login/VerifyWebView.kt")

    private fun readSource(path: String): String {
        for (candidate in listOf(path, path.removePrefix("app/"))) {
            val f = java.io.File(candidate)
            if (f.exists()) return f.readText()
        }
        throw AssertionError("找不到源文件 $path，请在模块根目录运行测试")
    }
}
