package dev.chronotable.ui.login

import android.annotation.SuppressLint
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.chronotable.core.net.WebCookies
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.PrimaryButton
import dev.chronotable.ui.design.Radius
import dev.chronotable.ui.design.Space
import dev.chronotable.ui.design.TextAction
import kotlinx.coroutines.delay

/**
 * 登录第二步：内嵌网页。
 *
 * 设计取舍（务实且合规）：
 *  - 学号密码由本应用的表单收集，**注入到学校页面的输入框**里，由学校页面自己加密并提交；
 *  - 滑块验证码必须由用户本人拖动 —— 这是服务端的行为验证，没有任何"接口化"的合法办法；
 *  - 登录成功后应用读取 WebView 的 Cookie，走与浏览器完全相同的路径去取课表。
 *
 * ## 本次修复
 *
 *  - **B-01**：SSL 错误不再无条件放行，策略集中在 [SchoolWebSecurity]；
 *  - **B-02**：`WebView(ctx)` 在缺少 WebView 组件的 ROM 上会抛
 *    `MissingWebViewPackageException`（表现是"一进登录页就闪退"）。
 *    现在构造包 `runCatching`，失败时渲染可读的错误页；
 *  - **B-03**：任何回调都切回主线程提交状态；注入表单失败会明确提示，
 *    不再静默"以为填好了其实没填"；交付会话做了幂等，三处触发只导入一次；
 *  - **M-15**：覆盖 `onJsAlert` / `onJsConfirm`（默认实现会让 WebView 失去焦点，
 *    表现为"页面卡住"），关闭 `javaScriptCanOpenWindowsAutomatically`，UA 处理加保护。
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
    // 读取 WebView Cookie 要访问它的 SQLite，属于磁盘 IO，统一走这个后台线程
    val executor = remember { java.util.concurrent.Executors.newSingleThreadExecutor() }
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    DisposableEffect(Unit) { onDispose { runCatching { executor.shutdown() } } }

    var progress by remember { mutableStateOf(0f) }
    var currentUrl by remember { mutableStateOf(startUrl) }
    var triedAutoFill by remember { mutableStateOf(false) }
    /** 非 null 表示 WebView 不可用，直接显示错误页 */
    var fatal by remember { mutableStateOf<String?>(null) }
    /** 会话只交付一次（页面完成 / 轮询 / 按钮三处都可能触发） */
    var delivered by remember { mutableStateOf(false) }
    // 轨迹攒在本地（普通 list，不触发重组），一次性交给上层
    val trace = remember { ArrayList<String>() }

    // 回调可能晚于重组，保证拿到最新的 lambda
    val latestLoggedIn by rememberUpdatedState(onLoggedIn)
    val latestHint by rememberUpdatedState(onHint)
    val latestTrace by rememberUpdatedState(onTrace)

    fun addTrace(line: String) {
        if (trace.size >= 40) trace.removeAt(0)
        trace += line
        latestTrace(trace.toList())
    }

    /** 唯一的"交付会话"入口：幂等 + 主线程提交 */
    fun deliver() {
        if (delivered) return
        delivered = true
        executor.execute {
            val snap = runCatching { WebCookies.snapshot(context) }.getOrDefault(emptyList())
            val source = WebCookies.lastSource
            mainHandler.post {
                addTrace("Cookie: " + WebCookies.describe(snap) + " ← " + source)
                latestLoggedIn(snap)
            }
        }
    }

    // CookieManager 必须先开启接受 Cookie，否则 setCookie 会被丢弃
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
        // —— 顶部：进度 + 提示
        Row(
            Modifier.fillMaxWidth().padding(start = Space.l, end = Space.l, top = Space.s, bottom = Space.s),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextAction("返回", onClick = onBack, color = AppColor.Primary)
            Spacer(Modifier.width(Space.xs))
            Column(Modifier.weight(1f)) {
                Text(hint.ifBlank { "正在加载学校登录页…" }, style = AppType.Sub, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            if (fatalMessage != null) {
                WebViewUnavailable(message = fatalMessage, onBack = onBack)
            } else {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        runCatching {
                            WebView(ctx).apply {
                                configureSchoolWebView(
                                    studentId = studentId,
                                    password = password,
                                    onUrl = { currentUrl = it },
                                    onProgress = { progress = it },
                                    onTrace = ::addTrace,
                                    onHint = latestHint,
                                    onAutoFillAttempted = { triedAutoFill = true },
                                    autoFillDone = { triedAutoFill },
                                    onLoggedInDetected = { deliver() },
                                )
                            }
                        }.getOrElse { t ->
                            // 没有可用 WebView（鸿蒙 / 被禁用的 ROM）：
                            // 旧实现会在这里直接闪退，用户完全不知道发生了什么
                            android.util.Log.e("VerifyWebView", "WebView 不可用", t)
                            fatal = "${t.javaClass.simpleName}: ${t.message.orEmpty()}"
                            // AndroidView 需要一个 View 返回，这里给一个透明占位；
                            // 下一帧 fatal 生效后会被整块替换成错误页
                            android.view.View(ctx)
                        }
                    },
                    update = { },
                )
            }
        }

        Column(Modifier.padding(horizontal = Space.l, vertical = Space.m)) {
            Text(
                "滑块验证需要你本人拖动 —— 这是学校的风控校验，只能由人来完成。",
                style = AppType.Caption,
            )
            Spacer(Modifier.height(Space.s))
            PrimaryButton(
                text = "我已完成验证，抓取课表",
                enabled = fatal == null,
                onClick = { deliver() },
            )
        }
    }

    // 兜底轮询：有些学校登录成功后不跳转，只改 DOM，靠定时检查 Cookie 收尾
    LaunchedEffect(startUrl, fatal) {
        if (fatal != null) return@LaunchedEffect
        while (true) {
            delay(1200)
            // 旧实现在这里用 `webView!!.url`：WebView 销毁后再取 url 在部分 ROM
            // 会抛 IllegalStateException。现在整套包起来，拿不到就跳过本轮。
            val url = runCatching { currentUrl }.getOrNull()
            if (url != null && looksLoggedIn(url)) {
                deliver()
                break
            }
        }
    }
}

/** 只有真的落到教务系统域名，才算登录完成（仅凭 Cookie 存在无法判断） */
private fun looksLoggedIn(url: String): Boolean {
    val u = url.lowercase()
    return u.contains("jwxt.ahstu.edu.cn/eams") && !u.contains("login.action")
}

/**
 * 一次性把 WebView 的各项设置装好。
 *
 * 抽出来是为了让 `factory` 保持"构造 → 装配置"两步，读代码时不用在一百行 lambda 里找。
 */
@SuppressLint("SetJavaScriptEnabled")
private fun WebView.configureSchoolWebView(
    studentId: String,
    password: String,
    onUrl: (String) -> Unit,
    onProgress: (Float) -> Unit,
    onTrace: (String) -> Unit,
    onHint: (String) -> Unit,
    autoFillDone: () -> Boolean,
    onAutoFillAttempted: () -> Unit,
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
        // B-01：原来开成 true 又 setSupportMultipleWindows(false)，语义自相矛盾
        javaScriptCanOpenWindowsAutomatically = false
        setSupportMultipleWindows(false)
        builtInZoomControls = false
        displayZoomControls = false
        mediaPlaybackRequiresUserGesture = true
        // 学校页面若混用 http 资源，NEVER_ALLOW 会直接白屏（M-15）；
        // COMPATIBILITY_MODE 只放行"被动混合内容"（图片等），主动脚本仍被拦截
        mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        // B-01：启用安全浏览（API 26+）
        runCatching { setSafeBrowsingEnabled(true) }
        // 去掉 "wv" 标记，减少个别学校页面用 UA 判断"非法浏览器"；
        // 部分定制内核没有这个子串，替换不到也无所谓（M-15）
        userAgentString = userAgentString?.replace("; wv)", ")")
    }

    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

    webViewClient = webViewClient(
        onUrl = onUrl,
        onFinished = { w, url ->
            onProgress(1f)
            onHint(if (url.orEmpty().contains("jwxt")) "正在返回教务系统…" else "请完成下方的滑块验证")
            onTrace("页面完成: ${url.orEmpty().take(110)}")
            if (looksLoggedIn(url.orEmpty())) {
                onLoggedInDetected()
                return@webViewClient
            }
            // 登录页是前端渲染的单页应用：DOM 常在 onPageFinished 之后才出现，
            // 因此隔一小段时间再补一次注入（脚本内部有 __ct_filled 幂等保护）。
            val target = url.orEmpty()
            if (!autoFillDone() && isLoginForm(target)) {
                onAutoFillAttempted()
                fun runInject() {
                    injectCredentials(w, studentId, password) { result ->
                        when {
                            result == "ok" -> onHint("已自动填写学号与密码，请完成滑块验证")
                            result == "skip" -> Unit
                            result.startsWith("no-form") ->
                                onHint("没能自动填写（页面结构可能变了），请手动输入学号与密码")
                            result == "no-input" -> onHint("请手动输入学号与密码")
                            else -> Unit
                        }
                    }
                }
                runInject()
                w.postDelayed({ runInject() }, 1200)
            }
        },
        onSsl = onHint,
    )

    webChromeClient = object : WebChromeClient() {
        override fun onProgressChanged(view: WebView?, newProgress: Int) {
            onProgress(newProgress / 100f)
        }

        // M-15：默认实现会让 WebView 失去窗口焦点，用户看到的是"页面卡住不动"。
        // 这里直接接管：单按钮对话框点掉即可，双按钮默认选"取消"（不替用户做危险确认）。
        override fun onJsAlert(
            view: WebView?,
            url: String?,
            message: String?,
            result: android.webkit.JsResult?,
        ): Boolean {
            onHint(message.orEmpty().take(80))
            result?.confirm()
            return true
        }

        override fun onJsConfirm(
            view: WebView?,
            url: String?,
            message: String?,
            result: android.webkit.JsResult?,
        ): Boolean {
            onHint(message.orEmpty().take(80))
            result?.cancel()
            return true
        }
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

private fun isLoginForm(url: String): Boolean {
    val u = url.lowercase()
    return u.contains("sfzt.ahstu.edu.cn") || u.contains("login") || u.contains("auth")
}

private fun hostOf(url: String): String =
    runCatching { java.net.URL(url).host }.getOrDefault("")
        .removePrefix("www.")

/**
 * 把学号密码填进学校页面的输入框并触发 input 事件（框架靠事件同步内部状态）。
 * 只做「填表」，不做任何提交或验证码处理。
 *
 * @param onResult `ok` = 两栏都填上了；`skip` = 之前已填过；`no-form:N` = 没找到输入框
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
    // 不依赖具体 id/name：先按常见选择器找，再退回「页面上第一个可见的文本输入框 + 密码框」。
    // 只负责填值并派发事件，不点击、不提交、不碰滑块。
    val js = """
        (function(){
          if (window.__ct_filled) return 'skip';
          function visible(el){
            if (!el) return false;
            var r = el.getBoundingClientRect();
            var st = window.getComputedStyle(el);
            return r.width > 8 && r.height > 8 && st.visibility !== 'hidden' && st.display !== 'none' && !el.disabled && !el.readOnly;
          }
          function firstVisible(list){
            for (var i=0;i<list.length;i++){ var el=list[i]; if (visible(el)) return el; }
            return null;
          }
          var allInputs = Array.prototype.slice.call(document.querySelectorAll('input'));
          var pwEl = firstVisible(allInputs.filter(function(e){ return (e.type||'').toLowerCase()==='password'; }));
          if (!pwEl) pwEl = firstVisible([document.querySelector('#password'), document.querySelector('input[name=password]')]);
          var idCandidates = [
            document.querySelector('#username'), document.querySelector('#account'), document.querySelector('#userName'),
            document.querySelector('#loginName'), document.querySelector('#loginId'),
            document.querySelector('input[name=username]'), document.querySelector('input[name=account]'),
            document.querySelector('input[name=userName]'), document.querySelector('input[name=loginName]'),
            document.querySelector('input[name=xgh]'), document.querySelector('input[name=userid]')
          ];
          var idEl = firstVisible(idCandidates.filter(Boolean));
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
    view.evaluateJavascript(js) { raw ->
        // 旧实现传的是 null：找不到输入框时**没有任何分支处理**，
        // 用户以为"密码已自动填好"，实际表单是空的（B-03 的静默失败）
        onResult(raw.orEmpty().trim('"'))
    }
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