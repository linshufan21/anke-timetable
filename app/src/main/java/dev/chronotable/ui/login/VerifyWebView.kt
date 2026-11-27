package dev.chronotable.ui.login

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.chronotable.core.net.SchoolReachability
import dev.chronotable.core.net.WebCookies
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.PrimaryButton
import dev.chronotable.ui.design.Radius
import dev.chronotable.ui.design.Space
import dev.chronotable.ui.design.TextAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * 登录第二步：内嵌网页。
 *
 * ## 设计取舍（务实且合规）
 *
 *  - 学号密码由本应用的表单收集，**注入到学校页面的输入框**里，由学校页面自己加密并提交；
 *  - 滑块验证码必须由用户本人拖动 —— 这是服务端的行为验证，没有任何"接口化"的合法办法；
 *  - 登录成功后应用读取 WebView 的 Cookie，走与浏览器完全相同的路径去取课表。
 *
 * ## 这一版为什么重写
 *
 * 真机（Android 17 / WebView 153）上曾出现"整页纯白、提示一直停在'正在打开学校登录页'"。
 * 排查过程说明**不能靠猜**：静态推断改了三处配置（UA / 视口 / 多窗口），
 * 结果一次都没命中，反而把原本可用的路径改坏了。
 *
 * 所以这一版的原则是：**把 WebView 的每一步都暴露出来**。
 *
 *  - 加载中 / 已加载 / 加载失败 / 渲染进程崩溃，四种状态各有可见反馈；
 *  - 失败不是"白屏"，而是带**可复制的原因**和**重试 / 换用系统浏览器**按钮；
 *  - 页面"加载完成但内容为空"（SPA 脚本挂了）会被专门检测出来并给出提示；
 *  - 渲染进程崩溃（`onRenderProcessGone`）自动重建一次，而不是让整页烂掉。
 *
 * WebSettings 保持与 v1.0.0 完全一致 —— 那套配置在真机上是对的，
 * 之前的问题不在配置项，而在"出错时什么也不说"。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun VerifyWebView(
    startUrl: String,
    studentId: String,
    password: String,
    hint: String,
    onHint: (String) -> Unit,
    onBack: () -> Unit,
    onLoggedIn: (List<WebCookies.Entry>) -> Unit,
    /** 导航轨迹：整批回调，避免每次跳转都提交一次全局状态 */
    onTrace: (List<String>) -> Unit = {},
) {
    val context = LocalContext.current
    val executor = remember { java.util.concurrent.Executors.newSingleThreadExecutor() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    DisposableEffect(Unit) { onDispose { runCatching { executor.shutdown() } } }

    var progress by remember { mutableStateOf(0f) }
    var currentUrl by remember { mutableStateOf(startUrl) }
    /** 加载状态：决定用户看到什么 */
    var phase by remember { mutableStateOf(WebPhase.Loading) }
    /** 失败原因（只有 phase == Failed 时有值） */
    var failure by remember { mutableStateOf<WebFailure?>(null) }
    /** 非 null 表示 WebView 组件本身不可用 */
    var fatal by remember { mutableStateOf<String?>(null) }
    /** 会话只交付一次 */
    var delivered by remember { mutableStateOf(false) }
    /** 重建 WebView 用的 key（渲染进程崩溃 / 手动重试时 +1） */
    var generation by remember { mutableStateOf(0) }
    var showDiagnostics by remember { mutableStateOf(false) }
    /** 完整事件轨迹（成功也算），供"诊断信息"面板展示 */
    val events = remember { mutableStateListOf<String>() }

    val latestLoggedIn by rememberUpdatedState(onLoggedIn)
    val latestHint by rememberUpdatedState(onHint)
    val latestTrace by rememberUpdatedState(onTrace)

    fun log(line: String) {
        // 上限 200 条，防止长时间挂着内存增长
        if (events.size >= 200) events.removeAt(0)
        events += "${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())}  $line"
        latestTrace(events.toList())
    }

    /** 唯一的"交付会话"入口：幂等 + 主线程提交 */
    fun deliver() {
        if (delivered) return
        delivered = true
        log("检测到已登录，开始采集会话")
        executor.execute {
            val snap = runCatching { WebCookies.snapshot(context) }.getOrDefault(emptyList())
            val source = WebCookies.lastSource
            mainHandler.post {
                log("Cookie: " + WebCookies.describe(snap) + " ← " + source)
                latestLoggedIn(snap)
            }
        }
    }

    DisposableEffect(Unit) {
        CookieManager.getInstance().setAcceptCookie(true)
        onDispose { }
    }

    BackHandler { onBack() }

    Column(
        Modifier
            .fillMaxSize()
            .background(AppColor.Bg)
            .windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        // —— 顶部：标题 + 当前地址 + 进度
        Row(
            Modifier.fillMaxWidth().padding(start = Space.l, end = Space.l, top = Space.s, bottom = Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextAction("返回", onClick = onBack, color = AppColor.Primary)
            Spacer(Modifier.width(Space.xs))
            Column(Modifier.weight(1f)) {
                Text(
                    hint.ifBlank { "正在打开学校登录页…" },
                    style = AppType.Sub,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(hostOf(currentUrl), style = AppType.Caption, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val p by animateFloatAsState(progress.coerceIn(0f, 1f), label = "webprog")
        Box(Modifier.fillMaxWidth().height(2.dp).background(AppColor.DividerSoft)) {
            Box(Modifier.fillMaxWidth(p).height(2.dp).background(AppColor.Primary))
        }

        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = Space.m, vertical = Space.s)
                .clip(RoundedCornerShape(Radius.l))
                .background(AppColor.Surface),
        ) {
            val fatalMessage = fatal
            when {
                fatalMessage != null -> WebViewUnavailable(fatalMessage, onBack)

                // 加载失败：不再白屏，给出原因与下一步
                phase == WebPhase.Failed -> WebLoadFailed(
                    failure = failure,
                    url = currentUrl,
                    events = events,
                    showDiagnostics = showDiagnostics,
                    onToggleDiagnostics = { showDiagnostics = !showDiagnostics },
                    onRetry = {
                        failure = null
                        phase = WebPhase.Loading
                        progress = 0f
                        generation += 1
                    },
                    onOpenInBrowser = { openInSystemBrowser(context, currentUrl.ifBlank { startUrl }) },
                    onBack = onBack,
                )

                else -> AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    // generation 变化 → 丢掉旧 WebView，建一个干净的
                    factory = { ctx ->
                        runCatching {
                            WebView(ctx).apply {
                                configureSchoolWebView(
                                    startUrl = startUrl,
                                    studentId = studentId,
                                    password = password,
                                    onUrl = { currentUrl = it },
                                    onProgress = { progress = it },
                                    onPhase = { phase = it },
                                    onFailure = {
                                        failure = it
                                        phase = WebPhase.Failed
                                    },
                                    onRenderGone = { detail ->
                                        log("渲染进程崩溃：${detail?.rendererPriorityAtExit()}")
                                        mainHandler.post {
                                            failure = WebFailure(
                                                title = "网页组件崩溃",
                                                detail = "系统回收了网页渲染进程（低内存时常见）。已自动重建，请稍候。",
                                                code = "RENDER_GONE",
                                            )
                                            phase = WebPhase.Failed
                                        }
                                    },
                                    log = ::log,
                                    onHint = latestHint,
                                    onLoggedInDetected = { deliver() },
                                )
                            }
                        }.getOrElse { t ->
                            android.util.Log.e("VerifyWebView", "WebView 不可用", t)
                            fatal = "${t.javaClass.simpleName}: ${t.message.orEmpty()}"
                            android.view.View(ctx)
                        }
                    },
                    update = { },
                )
            }
        }

        // —— 底部：状态 + 操作
        Column(Modifier.padding(horizontal = Space.l, vertical = Space.m)) {
            Text(
                when (phase) {
                    WebPhase.Loading -> "正在加载学校登录页…"
                    WebPhase.Ready -> "滑块验证需要你本人拖动 —— 这是学校的风控校验，只能由人来完成。"
                    WebPhase.Blank -> "页面已加载但内容为空：网页脚本可能没跑起来。"
                    WebPhase.Failed -> "网页没能打开，上面给出了原因。"
                },
                style = AppType.Caption,
            )

            // 加载中也能看到实时事件：卡住时用户能立刻知道停在哪一步，
            // 而不是对着白屏猜。
            if (phase == WebPhase.Loading && events.isNotEmpty()) {
                Spacer(Modifier.height(Space.xs))
                Text(
                    events.last(),
                    style = AppType.Caption.copy(fontFamily = FontFamily.Monospace, color = AppColor.TextSecondary),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(Space.s))
            PrimaryButton(
                text = "我已完成验证，抓取课表",
                enabled = fatal == null && phase != WebPhase.Failed,
                onClick = { deliver() },
            )
            if (phase == WebPhase.Blank) {
                Spacer(Modifier.height(Space.s))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.Center,
                ) {
                    TextAction("重新加载", onClick = {
                        phase = WebPhase.Loading
                        generation += 1
                    }, color = AppColor.Primary)
                    Spacer(Modifier.width(Space.l))
                    TextAction("用系统浏览器打开", onClick = {
                        openInSystemBrowser(context, currentUrl.ifBlank { startUrl })
                    }, color = AppColor.TextSecondary)
                }
            }
        }
    }

    /**
     * 进入 WebView 之前先做一次 TCP 可达性预检。
     *
     * 真机场景：学校服务器维护 / 防火墙丢包 / 对本机 IP 限流时，WebView 的
     * `loadUrl()` 会卡在 TCP 握手，`onPageStarted` 与 `onReceivedError` **都不回调**，
     * 界面表现为「纯白、无失败页」，用户只能反复换版本试。
     *
     * 这里用 5 秒 TCP 探测先给出确定结论：连不上就直接出失败页并说明是学校侧问题，
     * 不再让用户对着白屏猜。探测只在建立连接，不发业务请求，不会给学校服务器添麻烦。
     */
    LaunchedEffect(startUrl, generation) {
        if (fatal != null) return@LaunchedEffect
        if (phase != WebPhase.Loading) return@LaunchedEffect
        val result = withContext(Dispatchers.IO) { SchoolReachability.probe(startUrl) }
        when (result) {
            is SchoolReachability.Result.Unreachable -> {
                log("可达性预检失败 ${result.host}:${result.port} → ${result.detail}")
                onHint("连不上学校服务器")
                failure = WebFailure(
                    title = "连不上学校服务器",
                    detail = "已尝试连接 ${result.host}:${result.port}，${result.detail}。\n\n" +
                        "这通常是学校侧的问题（系统维护、防火墙限制、或对本机 IP 限流），" +
                        "与 App 无关，换版本也不会好。可以稍后重试，或换一个网络（校园网 / 移动流量）再试。",
                    code = "UNREACHABLE",
                )
                phase = WebPhase.Failed
            }
            is SchoolReachability.Result.Reachable -> {
                log("可达性预检通过 ${result.host}:${result.port} ${result.elapsedMs}ms")
            }
            SchoolReachability.Result.Skipped -> Unit
        }
    }

    // 兜底轮询：有些学校登录成功后不跳转，只改 DOM，靠定时检查 Cookie 收尾
    LaunchedEffect(startUrl, fatal, generation) {
        if (fatal != null) return@LaunchedEffect
        while (true) {
            delay(1000)
            val url = runCatching { currentUrl }.getOrNull()
            if (url != null && looksLoggedIn(url)) {
                deliver()
                break
            }
        }
    }

    /**
     * 加载超时看门狗。
     *
     * 真机上出现过"提示一直停在正在加载、页面纯白、什么都不发生"：
     * `onPageStarted` 来了，`onPageFinished` 和 `onReceivedError` **都没来**。
     * 这种情况下用户只能干等，且拿不到任何线索。
     *
     * 所以加一个硬超时：超过 [LOAD_TIMEOUT_MS] 还没完成，就当成失败，
     * 并把**实时事件轨迹**摆到用户面前 —— 宁可误报，也不要静默空白。
     */
    LaunchedEffect(phase, generation) {
        if (phase != WebPhase.Loading) return@LaunchedEffect
        delay(LOAD_TIMEOUT_MS)
        // 仍然停在 Loading 才判定超时
        if (phase == WebPhase.Loading) {
            log("加载超时（${LOAD_TIMEOUT_MS / 1000}s 未完成）")
            failure = WebFailure(
                title = "网页加载超时",
                detail = "已等待 ${LOAD_TIMEOUT_MS / 1000} 秒仍未完成。可能是学校服务器响应太慢，" +
                    "或页面脚本没有跑起来。可以点「重新加载」，或先用系统浏览器确认网站是否正常。",
                code = "TIMEOUT",
            )
            phase = WebPhase.Failed
        }
    }
}

/** 加载看门狗的等待时长。可达性预检已挡掉「连不上」，这里只兜「连上了但页面不出内容」 */
private const val LOAD_TIMEOUT_MS = 12_000L

/** WebView 的加载阶段 */
enum class WebPhase {
    /** 正在加载 */
    Loading,

    /** 加载完成，有内容 */
    Ready,

    /** 加载完成，但页面是空的（SPA 脚本没跑起来） */
    Blank,

    /** 加载失败 */
    Failed,
}

/** 一次加载失败的可复制描述 */
data class WebFailure(
    val title: String,
    val detail: String,
    val code: String,
)

/**
 * 是否已回到教务系统（即 CAS 认证已放行）。
 *
 * CAS 成功后的回跳链（probe 抓包证实 service 指向 login.action）：
 *   sfzt/sso/login → sfzt/auth/#/login（用户输入 + 滑块）
 *     → jwxt/eams/login.action?ticket=ST-xxx（携 ticket 回跳）
 *     → jwxt/eams/...（消费 ticket 后的落地页）
 *
 * 旧实现要求「含 /eams 且不含 login.action」，但回跳必然先落在 login.action?ticket=，
 * 导致自动检测永远不命中。现在放宽为两条任一成立即可：
 *  1. URL 携带 ticket= 参数 —— CAS 认证通过的强信号；
 *  2. host 已是 jwxt 且路径在 /eams 下 —— 未登录时会被重定向回 sfzt，
 *     不可能停在教务域，所以这是可靠信号。
 *
 * service 参数中的目标地址是 URL 编码的，不会让 sfzt 登录页被误判为 jwxt。
 */
internal fun looksLoggedIn(url: String): Boolean {
    if (url.isBlank()) return false
    val lower = url.lowercase()
    if (lower.contains("ticket=")) return true
    val host = runCatching { java.net.URL(url).host.lowercase() }.getOrNull() ?: return false
    return host == "jwxt.ahstu.edu.cn" && lower.contains("/eams")
}

/**
 * 一次性装好 WebView。
 *
 * WebSettings 与 v1.0.0 保持一致（真机验证过可用）；这一版增加的只有**观测**：
 * 每个生命周期事件都写进日志与界面状态。
 */
@SuppressLint("SetJavaScriptEnabled")
private fun WebView.configureSchoolWebView(
    startUrl: String,
    studentId: String,
    password: String,
    onUrl: (String) -> Unit,
    onProgress: (Float) -> Unit,
    onPhase: (WebPhase) -> Unit,
    onFailure: (WebFailure) -> Unit,
    onRenderGone: (RenderProcessGoneDetail?) -> Unit,
    log: (String) -> Unit,
    onHint: (String) -> Unit,
    onLoggedInDetected: () -> Unit,
) {
    layoutParams = ViewGroup.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.MATCH_PARENT,
    )

    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        databaseEnabled = true
        useWideViewPort = true
        loadWithOverviewMode = true
        javaScriptCanOpenWindowsAutomatically = true
        setSupportMultipleWindows(false)
        builtInZoomControls = false
        displayZoomControls = false
        mediaPlaybackRequiresUserGesture = false
        // 本校登录链路（sfzt / jwxt / sso）实际是 http://，页面里还可能混用 http 子资源。
        // NEVER_ALLOW 会让主文档或子资源被静默丢弃 → 整页空白且不回调 onReceivedError，
        // 真机表现为「进度条停住、没有失败页」。这里必须完全允许混合内容。
        mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        // 1.4.2 彻底放行：关闭 Safe Browsing。它会用整页警告替换「疑似不安全」的站点，
        // 学校自签/内网域名一旦被误判就等同于把登录页拦掉；登录模块不再做这类拦截。
        runCatching { setSafeBrowsingEnabled(false) }
        // 去掉 "wv" 标记，减少个别学校页面用 UA 判断"非法浏览器"
        userAgentString = userAgentString?.replace("; wv)", ")")
    }

    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

    webViewClient = object : WebViewClient() {

        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
            log("开始加载 ${url.orEmpty().take(120)}")
            url?.let(onUrl)
            onProgress(0.1f)
            onPhase(WebPhase.Loading)
        }

        override fun onPageCommitVisible(view: WebView?, url: String?) {
            log("首屏可见 ${url.orEmpty().take(120)}")
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            url?.let(onUrl)
            onProgress(1f)
            val w = view ?: return
            log("加载完成 ${url.orEmpty().take(120)}")

            // 加载完成 ≠ 有内容：SPA 脚本挂了就是一片空白。
            // 这里实测一次 DOM 尺寸，把"空白"变成一个**能被看到的状态**。
            w.evaluateJavascript(SNAPSHOT_JS) { raw ->
                val len = raw?.trim('"')?.toIntOrNull() ?: -1
                log("DOM 文本长度=$len")
                if (len >= BLANK_THRESHOLD) {
                    onPhase(WebPhase.Ready)
                    onHint(if (url.orEmpty().contains("jwxt")) "正在返回教务系统…" else "请完成滑块验证，然后点下方按钮")
                } else {
                    onPhase(WebPhase.Blank)
                }
            }

            if (looksLoggedIn(url.orEmpty())) {
                onLoggedInDetected()
                return
            }
            // 1.4.2 彻底放行：不再判 URL / 域名 / 协议，也不再用「只尝试一次」的门控。
            // 每个页面加载完都试着填一次；脚本内 window.__ct_filled 保证同一页面不会
            // 重复覆盖用户输入，找不到账号密码框就静默返回 no-form。
            fun runInject() {
                injectCredentials(w, studentId, password) { result ->
                    when (result) {
                        "ok" -> onHint("已自动填写学号与密码，请完成滑块验证")
                        "no-input" -> onHint("请手动输入学号与密码")
                        else -> Unit
                    }
                }
            }
            // SPA 由 JS 异步渲染输入框：onPageFinished 时 DOM 里可能还没有 input。
            runInject()
            longArrayOf(800L, 1800L, 3500L, 6000L).forEach { delay ->
                w.postDelayed({ runInject() }, delay)
            }
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: android.webkit.WebResourceError?,
        ) {
            if (request?.isForMainFrame != true) return
            val code = error?.errorCode ?: 0
            val desc = error?.description?.toString().orEmpty()
            log("主文档加载失败 code=$code desc=$desc url=${request.url}")
            onFailure(
                WebFailure(
                    title = explainNetError(code),
                    detail = "$desc（错误码 $code）\n地址：${request.url}",
                    code = "NET_$code",
                ),
            )
        }

        override fun onReceivedHttpError(
            view: WebView?,
            request: WebResourceRequest?,
            errorResponse: WebResourceResponse?,
        ) {
            if (request?.isForMainFrame != true) return
            val status = errorResponse?.statusCode ?: 0
            log("主文档 HTTP $status ${request.url}")
            // 只有 4xx/5xx 才算失败；302 等重定向由 WebView 自己跟
            if (status >= 400) {
                onFailure(
                    WebFailure(
                        title = if (status == 403) "学校服务器拒绝了访问" else "服务器返回 HTTP $status",
                        detail = if (status == 403) {
                            "常见原因：登录已过期，或被校园网安全网关拦截。"
                        } else {
                            "教务系统可能正在维护，或页面地址已变更。"
                        },
                        code = "HTTP_$status",
                    ),
                )
            }
        }

        override fun onReceivedSslError(view: WebView?, handler: SslErrorHandler?, error: android.net.http.SslError?) {
            // 1.4.2 彻底放行：不判错误码、不判 host、不 cancel、不出失败页。
            // 1.4.0 / 1.4.1 两轮按「猜出来的学校证书/host」收紧，都把登录页拦死过。
            // 恢复 1.3.1 的行为：任何证书问题都继续加载，交给系统 WebView 自己处理。
            log("SSL 提示（已继续）primaryError=${error?.primaryError} url=${error?.url}")
            onHint(SchoolWebSecurity.explain(error))
            handler?.proceed()
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            // 返回 true = 我们处理了，不要让系统杀进程。
            // 旧实现没接管这里：低内存时 WebView 渲染进程被回收 → 整页变白且无法恢复。
            onRenderGone(detail)
            return true
        }

        // 1.4.2：不再覆盖 shouldOverrideUrlLoading。
        // 1.4.0 加的「校域外跳转交系统浏览器」会打断 CAS / 统一身份认证的跨域回跳，
        // 用 WebView 默认行为即可：所有跳转都在本页内继续。
    }

    webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            onProgress(newProgress / 100f)
        }

        override fun onConsoleMessage(msg: android.webkit.ConsoleMessage?): Boolean {
            val m = msg ?: return false
            if (m.messageLevel() == android.webkit.ConsoleMessage.MessageLevel.ERROR) {
                log("页面脚本错误: ${m.message().take(100)}")
            }
            return true
        }

        // 默认实现会让 WebView 失去窗口焦点，表现为"页面卡住"
        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean {
            onHint(message.orEmpty().take(80))
            result?.confirm()
            return true
        }

        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: android.webkit.JsResult?): Boolean {
            onHint(message.orEmpty().take(80))
            result?.cancel()
            return true
        }
    }

    // 关键修复：构造并配置完成后必须真正发起加载，否则页面永远空白。
    // 必须在所有回调都装好之后再 loadUrl，否则首屏的回调会丢失。
    log("开始导航到 ${startUrl.take(120)}")
    loadUrl(startUrl)
}

/** 测页面上的可见文本长度，用来判断"加载完成但是空白" */
private const val SNAPSHOT_JS =
    "document.body ? document.body.innerText.replace(/\\s/g,'').length : 0"

/** 少于这个长度就认为页面没渲染出内容 */
private const val BLANK_THRESHOLD = 10

private fun explainNetError(code: Int): String = when (code) {
    WebViewClient.ERROR_HOST_LOOKUP -> "域名解析失败"
    WebViewClient.ERROR_CONNECT -> "无法连接学校服务器"
    WebViewClient.ERROR_TIMEOUT -> "连接超时"
    WebViewClient.ERROR_FAILED_SSL_HANDSHAKE -> "安全连接建立失败"
    WebViewClient.ERROR_UNSUPPORTED_SCHEME -> "不支持的地址协议"
    WebViewClient.ERROR_REDIRECT_LOOP -> "重定向次数过多"
    WebViewClient.ERROR_UNKNOWN -> "未知网络错误"
    else -> "网络错误（$code）"
}

/** 用系统浏览器打开同一地址（兜底手段：用户至少还能完成登录） */
private fun openInSystemBrowser(context: android.content.Context, url: String) {
    runCatching {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(url))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

@Composable
private fun WebLoadFailed(
    failure: WebFailure?,
    url: String,
    events: List<String>,
    showDiagnostics: Boolean,
    onToggleDiagnostics: () -> Unit,
    onRetry: () -> Unit,
    onOpenInBrowser: () -> Unit,
    onBack: () -> Unit,
) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(Space.l),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(Space.xxl))
        Text(failure?.title ?: "网页没能打开", style = AppType.Title, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.s))
        Text(
            failure?.detail.orEmpty(),
            style = AppType.Sub,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Space.xl))
        PrimaryButton("重新加载", onClick = onRetry)
        Spacer(Modifier.height(Space.s))
        PrimaryButton("用系统浏览器打开", onClick = onOpenInBrowser, color = AppColor.Grouped, contentColor = AppColor.Text)
        Spacer(Modifier.height(Space.m))
        TextAction("返回", onClick = onBack, color = AppColor.TextSecondary)
        Spacer(Modifier.height(Space.l))
        TextAction(
            if (showDiagnostics) "收起诊断信息" else "查看诊断信息",
            onClick = onToggleDiagnostics,
            color = AppColor.TextSecondary,
        )
        if (showDiagnostics) {
            Spacer(Modifier.height(Space.s))
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(Radius.m))
                    .background(AppColor.Grouped)
                    .padding(Space.m),
            ) {
                Column {
                    Text("地址：$url", style = AppType.Caption, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(Space.xs))
                    events.takeLast(40).forEach { line ->
                        Text(line, style = AppType.Caption.copy(fontFamily = FontFamily.Monospace))
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.xxl))
    }
}

@Composable
private fun WebViewUnavailable(message: String, onBack: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(Space.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text("无法打开系统网页组件", style = AppType.Title, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.s))
        Text(
            "你的设备上没有可用的 Android System WebView（部分定制系统会禁用它）。" +
                "请在应用商店安装或启用「Android System WebView」后重试。",
            style = AppType.Sub,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(Space.m))
        Text(message.take(200), style = AppType.Caption, textAlign = TextAlign.Center)
        Spacer(Modifier.height(Space.xl))
        TextAction("返回", onClick = onBack)
    }
}

/**
 * 1.4.2：登录页 URL 判据（scheme / host 白名单 / path）整体删除。
 * 不再有任何「这是不是登录页」的前置判断：每次主文档加载完都尝试注入一次，
 * 由注入脚本自己去找可见的账号密码框，找不到就静默返回 no-form。
 * [hostOf] 只保留给顶部那行域名展示用，**不参与任何放行判定**。
 */
private fun hostOf(url: String): String =
    runCatching { java.net.URL(url).host }.getOrDefault("")
        .removePrefix("www.")

/**
 * 把学号密码填进学校页面的输入框并触发 input 事件（框架靠事件同步内部状态）。
 * 只做「填表」，不做任何提交或验证码处理。
 */
private fun injectCredentials(
    view: WebView,
    studentId: String,
    password: String,
    onResult: (String) -> Unit,
) {
    if (studentId.isBlank() || password.isBlank()) {
        onResult("no-input")
        return
    }
    val id = jsString(studentId)
    val pwd = jsString(password)
    val js = """
        (function(){
          // 1.4.2 彻底放行：不再校验 location.protocol / location.host，
          // 也不再因为域名或协议"看着不对"就拒绝填表。
          if (window.__ct_filled) return 'skip';
          function visible(el){
            if (!el) return false;
            var r = el.getBoundingClientRect();
            var st = window.getComputedStyle(el);
            if (st.visibility === 'hidden' || st.display === 'none' || el.disabled || el.readOnly) return false;
            // Vue 的 v-show / tab 切换会给父节点加 display:none，必须沿父链检查
            var p = el.parentElement, n = 0;
            while (p && n < 8) {
              var ps = window.getComputedStyle(p);
              if (ps.display === 'none' || ps.visibility === 'hidden') return false;
              p = p.parentElement; n++;
            }
            return r.width > 8 && r.height > 8;
          }
          function firstVisible(list){
            for (var i=0;i<list.length;i++){ var el=list[i]; if (visible(el)) return el; }
            return null;
          }
          var allInputs = Array.prototype.slice.call(document.querySelectorAll('input'));

          // 学校登录页是 Vue SPA（probe 抓包证实 login.html 内无任何 input，
          // 字段由 assets/index-*.js 动态渲染，且没有稳定的 id / name）。
          // 真实字段只有中文 placeholder 与 v-model（xgh / password / code），
          // 所以优先按 placeholder 文案定位，避免误填到手机号或验证码框。
          var ID_PH = ['请输入账号名','请输入学工号','请输入学号/职工号','请输入账号','请输入账户名'];
          var PW_PH = ['请输入登录密码','请输入密码'];
          function byPlaceholder(labels, types){
            for (var L=0; L<labels.length; L++) {
              for (var i=0;i<allInputs.length;i++) {
                var el = allInputs[i];
                var ph = (el.placeholder||'').trim();
                if (ph.indexOf(labels[L]) < 0) continue;
                var t = (el.type||'text').toLowerCase();
                if (types.indexOf(t) < 0) continue;
                if (visible(el)) return el;
              }
            }
            return null;
          }
          // 密码框可能被"显示密码"切成 text，故两种 type 都收
          var pwEl = byPlaceholder(PW_PH, ['password','text']);
          var idEl = byPlaceholder(ID_PH, ['text','tel','number','']);

          // 兜底一：传统页面的 id / name 选择器（覆盖学校改版回退到普通表单的情况）
          if (!pwEl) pwEl = firstVisible([
            document.querySelector('#password'), document.querySelector('input[name=password]')
          ]);
          if (!idEl) idEl = firstVisible([
            document.querySelector('#username'), document.querySelector('#account'), document.querySelector('#userName'),
            document.querySelector('#loginName'), document.querySelector('#loginId'),
            document.querySelector('input[name=username]'), document.querySelector('input[name=account]'),
            document.querySelector('input[name=userName]'), document.querySelector('input[name=loginName]'),
            document.querySelector('input[name=xgh]'), document.querySelector('input[name=userid]')
          ]);
          // 兜底二：第一个可见文本框（排除密码框），仅在没有任何标签可依时启用
          if (!idEl) {
            idEl = firstVisible(allInputs.filter(function(e){
              var t = (e.type||'text').toLowerCase();
              return (t === 'text' || t === 'tel' || t === 'number' || t === '') && e !== pwEl;
            }));
          }
          if (!idEl || !pwEl) return 'no-form:' + allInputs.length;
          function set(el, val){
            el.focus();
            var proto = el.tagName === 'TEXTAREA' ? window.HTMLTextAreaElement.prototype : window.HTMLInputElement.prototype;
            var desc = Object.getOwnPropertyDescriptor(proto, 'value');
            if (desc && desc.set) desc.set.call(el, val); else el.value = val;
            el.dispatchEvent(new Event('input', {bubbles:true}));
            el.dispatchEvent(new Event('change', {bubbles:true}));
            el.dispatchEvent(new KeyboardEvent('keydown', {bubbles:true, key:'a'}));
            el.dispatchEvent(new KeyboardEvent('keyup', {bubbles:true, key:'a'}));
            el.dispatchEvent(new Event('blur', {bubbles:true}));
          }
          set(idEl, ${id});
          set(pwEl, ${pwd});
          window.__ct_filled = true;
          return 'ok';
        })();
    """.trimIndent()
    view.evaluateJavascript(js) { raw -> onResult(raw.orEmpty().trim('"')) }
}

private fun jsString(s: String): String = buildString {
    append('"')
    for (c in s) {
        when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '<' -> append("\\u003c")
            '>' -> append("\\u003e")
            else -> append(c)
        }
    }
    append('"')
}