package dev.chronotable.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.chronotable.BuildConfig
import dev.chronotable.core.update.ManifestFetch
import dev.chronotable.core.update.UpdateManager
import dev.chronotable.core.update.UpdateManifest
import dev.chronotable.core.update.UpdatePolicy
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.GroupedCard
import dev.chronotable.ui.design.Space
import dev.chronotable.ui.design.TextAction
import kotlinx.coroutines.launch
import java.io.File

/**
 * 设置页「关于」下的版本与内置更新。
 *
 * 按 1.4.0 约定：
 *  - **更新源不可查看、不可编辑**：端点在构建期编码注入，界面只有「检查更新」一个入口；
 *  - **检查到就自动下载并拉起安装器**，不再有「发现新版本 → 点按钮」的中间步骤；
 *  - 进页面不自动发请求，仍只在用户点击时触发；
 *  - 清单先验 RSA 签名再解析，安装包再过 SHA-256 / 大小 / 包名 / 官方证书指纹。
 *
 * 客户端不含云 AK/SK、离线签名私钥，也不保存任何用户凭据于本模块。
 */
private sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data object UpToDate : UpdateUiState
    data class Downloading(val progress: Float) : UpdateUiState
    data object Installing : UpdateUiState
    data class NeedPermission(val file: File) : UpdateUiState
    data class Failed(val message: String) : UpdateUiState
}

@Composable
fun UpdateSection(modifier: Modifier = Modifier) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val manager = remember { UpdateManager(app) }
    var state by remember { mutableStateOf<UpdateUiState>(UpdateUiState.Idle) }

    fun install(file: File): Boolean {
        if (!manager.canInstall()) {
            manager.requestInstallPermission()
            return false
        }
        return runCatching { manager.install(file) }.isSuccess
    }

    fun downloadAndInstall(m: UpdateManifest) {
        state = UpdateUiState.Downloading(0f)
        scope.launch {
            val file = runCatching {
                manager.download(m) { p -> state = UpdateUiState.Downloading(p) }
            }.getOrElse {
                state = UpdateUiState.Failed(it.message ?: "下载失败")
                return@launch
            }
            state = UpdateUiState.Installing
            if (!install(file)) {
                state = UpdateUiState.NeedPermission(file)
            }
        }
    }

    fun check() {
        state = UpdateUiState.Checking
        scope.launch {
            val result = runCatching { manager.fetchVerifiedManifest() }
                .getOrElse { ManifestFetch(error = "检查失败") }
            val m = result.manifest
            state = when {
                result.error != null -> UpdateUiState.Failed(result.error!!)
                m == null -> UpdateUiState.Failed("检查失败")
                m.versionCode <= BuildConfig.VERSION_CODE -> UpdateUiState.UpToDate
                !UpdatePolicy.isValid(m, BuildConfig.VERSION_CODE) -> UpdateUiState.Failed("更新信息不完整")
                else -> {
                    downloadAndInstall(m)
                    return@launch
                }
            }
        }
    }

    Column(modifier.fillMaxWidth()) {
        GroupedCard {
            SectionRow("版本", "v${BuildConfig.VERSION_NAME}")
            SectionRow("检查更新", "›") { check() }
        }

        when (val s = state) {
            is UpdateUiState.Idle -> Unit
            is UpdateUiState.Checking -> Status("正在检查…")
            is UpdateUiState.UpToDate -> Status("已是最新版本")
            is UpdateUiState.Downloading -> {
                Status("下载中 ${(s.progress * 100).toInt()}%")
                Spacer(Modifier.height(Space.xs))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(AppColor.Divider),
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth(s.progress.coerceIn(0f, 1f))
                            .fillMaxHeight()
                            .background(AppColor.Primary),
                    )
                }
            }
            is UpdateUiState.Installing -> Status("正在安装…")
            is UpdateUiState.NeedPermission -> {
                Status("请允许安装未知应用")
                TextAction("继续安装", onClick = {
                    if (install(s.file)) state = UpdateUiState.Installing
                })
            }
            is UpdateUiState.Failed -> {
                Status(s.message, danger = true)
                TextAction("重试", onClick = { check() })
            }
        }
    }
}

@Composable
private fun SectionRow(title: String, value: String, onClick: (() -> Unit)? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(horizontal = Space.cardPadding, vertical = Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = AppType.Body, modifier = Modifier.weight(1f))
        Text(value, style = AppType.Body.copy(color = AppColor.TextSecondary), maxLines = 1)
    }
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = Space.cardPadding)
            .height(0.6.dp)
            .background(AppColor.DividerSoft),
    )
}

@Composable
private fun Status(text: String, danger: Boolean = false) {
    Spacer(Modifier.height(Space.s))
    Text(
        text,
        style = AppType.Sub.copy(color = if (danger) AppColor.Danger else AppColor.TextSecondary),
        modifier = Modifier.padding(horizontal = Space.s),
    )
}
