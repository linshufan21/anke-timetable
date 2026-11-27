package dev.chronotable

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.chronotable.app.AppViewModel
import dev.chronotable.core.security.AppIntegrity
import dev.chronotable.ui.design.AppChrome
import dev.chronotable.ui.shell.AppRoot
import dev.chronotable.ui.shell.ComposeErrorBoundary

class ChronoTableApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // 全局兜底：任何未捕获异常先落盘再交回系统，避免"闪退且无痕迹"
        CrashGuard.install(this)
    }
}

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // 只在 API 29+ 可用（minSdk 26）；不加这个判断就是 lint 的 NewApi 错误，
        // 在 26–28 的机器上会直接崩溃
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        setContent {
            // 深色模式在这里统一接管：系统 uiMode 变化 → 整套颜色 + 系统栏图标一起换
            AppChrome {
                ChronoApp()
            }
        }
    }
}

@Composable
private fun ChronoApp() {
    // 签名自检：挡住「改包名 / 换钥匙重打包后分发」的低水平攻击。
    // 纯 Java 层判断可被 smali 绕过，价值在抬高自动化工具的成本，不是强防护。
    if (!AppIntegrity.isOfficial(LocalContext.current)) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("安装包校验失败，请从官方渠道安装")
        }
        return
    }
    val vm: AppViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    // 一次性事件通道：导入成功 / 失败 / 抓取提示都在这里转成轻提示。
    // 之前只有 Channel 没有收集者，用例层 notify 的消息其实从未显示过。
    LaunchedEffect(vm) {
        vm.events.collect { vm.toast(it) }
    }
    // 局部错误边界：Compose 树内抛异常时降级为"可重试"页面，而不是整个进程崩掉
    ComposeErrorBoundary {
        AppRoot(vm, state)
    }
}