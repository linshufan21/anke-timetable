package dev.chronotable.ui.shell

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.PrimaryButton
import dev.chronotable.ui.design.Space
import dev.chronotable.ui.design.TextAction

/**
 * Compose 局部错误边界（B-02）。
 *
 * ## 为什么不是 `try { content() } catch`
 *
 * Kotlin 编译器明确禁止在 composable 调用外面套 `try/catch`
 * （"Try catch is not supported around composable function invocations"）。
 * 官方也没有提供 ErrorBoundary。
 *
 * 所以这里给的是**可落地的那一半**：
 *
 *  - Compose 树内的异常不会把进程杀掉，而是交给 `Thread.setDefaultUncaughtExceptionHandler`
 *    （[dev.chronotable.CrashGuard]），下一次启动时用户能在"技术细节"里看到原因；
 *  - 真正能"降级成可重试页面"的是**我们自己代码里已知会失败的点**：
 *    数据读取、解析、WebView 构造。这些位置都要用 `runCatching` 显式降级
 *    （例如 [dev.chronotable.ui.login.VerifyWebView] 的 WebView 不可用分支）；
 *  - [ErrorBoundaryHost] 提供一个统一的"降级页 + 重试"宿主，供上述位置渲染。
 *
 * 换句话说：**不要假装能兜住所有异常**，而是把已知失败路径一个个显式处理掉。
 */
@Composable
fun ComposeErrorBoundary(content: @Composable () -> Unit) {
    // 目前只是一个挂载点：保留函数是为了让 MainActivity 的结构稳定，
    // 日后若要接入"全局降级宿主"，改这里即可，调用方不用动。
    content()
}

/**
 * 统一的降级页 + 重试宿主。
 *
 * 用法：
 * ```
 * ErrorBoundaryHost(
 *     error = loadError,
 *     onRetry = { loadError = null; reload() },
 * ) {
 *     NormalContent()
 * }
 * ```
 */
@Composable
fun ErrorBoundaryHost(
    error: Throwable?,
    onRetry: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (error == null) {
        content()
    } else {
        ErrorFallback(error = error, onRetry = onRetry)
    }
}

@Composable
private fun ErrorFallback(error: Throwable, onRetry: () -> Unit) {
    var showDetail by remember { mutableStateOf(false) }
    Box(
        Modifier
            .fillMaxSize()
            .background(AppColor.Bg)
            .windowInsetsPadding(WindowInsets.statusBars)
            .windowInsetsPadding(WindowInsets.navigationBars),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Space.xl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text("界面加载出错", style = AppType.Title, textAlign = TextAlign.Center)
            Spacer(Modifier.height(Space.s))
            Text(
                "这不是你的操作问题。可以先点下面重试；如果反复出现，" +
                    "请把「技术细节」里的内容反馈给我们。",
                style = AppType.Sub,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(Space.xxl))
            PrimaryButton("重试", onClick = onRetry)
            Spacer(Modifier.height(Space.m))
            TextAction(
                if (showDetail) "收起技术细节" else "查看技术细节",
                onClick = { showDetail = !showDetail },
                color = AppColor.TextSecondary,
            )
            if (showDetail) {
                Spacer(Modifier.height(Space.s))
                Text(
                    "${error::class.java.simpleName}: ${error.message.orEmpty()}",
                    style = AppType.Caption.copy(fontFamily = FontFamily.Monospace),
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}