package dev.chronotable

import android.app.Application
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.chronotable.app.AppViewModel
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
    val vm: AppViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    // 局部错误边界：Compose 树内抛异常时降级为"可重试"页面，而不是整个进程崩掉
    ComposeErrorBoundary {
        AppRoot(vm, state)
    }
}