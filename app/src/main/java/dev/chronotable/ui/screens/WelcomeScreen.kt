package dev.chronotable.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import dev.chronotable.ui.design.AppColor
import dev.chronotable.ui.design.AppType
import dev.chronotable.ui.design.courseToneOf
import dev.chronotable.ui.design.PrimaryButton
import dev.chronotable.ui.design.Radius
import dev.chronotable.ui.design.Space

/**
 * 首次启动页。一屏说清三件事：这是什么、数据去哪、按哪个按钮。
 * 不做教程式引导 —— 一个主按钮足矣。
 */
@Composable
fun WelcomeScreen(
    onLogin: () -> Unit,
    busy: Boolean = false,
) {
    val tone = courseToneOf
    Column(
        Modifier
            .fillMaxSize()
            .background(AppColor.Bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = Space.xl),
    ) {
        Spacer(Modifier.height(96.dp))

        // 极简图形：用 4 个色块拼一个"课表"意象，不依赖图片资源
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            MiniCell(tone.toneOf(0).bar, 44.dp)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MiniCell(tone.toneOf(1).bar, 18.dp)
                MiniCell(tone.toneOf(2).bar, 20.dp)
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                MiniCell(tone.toneOf(3).bar, 26.dp)
                MiniCell(tone.toneOf(4).bar, 12.dp)
            }
        }

        Spacer(Modifier.height(Space.xxl))
        Text("你的课表，\n只属于你。", style = AppType.Large.copy(fontSize = AppType.Large.fontSize * 1.15f))
        Spacer(Modifier.height(Space.m))
        Text(
            "登录学校教务系统，一键把整学期课程导入成清爽的周课表。\n没有广告，没有登录墙，不上传任何数据。",
            style = AppType.Body.copy(color = AppColor.TextSecondary),
        )

        Spacer(Modifier.height(Space.xxl))
        Feature("一次登录，自动读取", "课表来自你自己的教务账号，只读不写。")
        Feature("离线可用", "导入后完全在本机运行，没网也能看。")
        Feature("绝不外传", "没有服务器、没有统计，登录凭证加密存储在本机。")

        Spacer(Modifier.height(Space.xxl))
        PrimaryButton("从教务系统导入课表", onClick = onLogin, enabled = !busy, loading = busy)
        Spacer(Modifier.height(Space.xxxl))
    }
}

@Composable
private fun MiniCell(color: androidx.compose.ui.graphics.Color, height: androidx.compose.ui.unit.Dp) {
    Box(
        Modifier
            .width(30.dp)
            .height(height)
            .clip(RoundedCornerShape(Radius.s))
            .background(color.copy(alpha = 0.22f)),
    ) {
        Box(
            Modifier
                .width(30.dp)
                .height(4.dp)
                .background(color),
        )
    }
}

@Composable
private fun Feature(title: String, subtitle: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = Space.m)) {
        Box(
            Modifier
                .padding(top = 7.dp)
                .size(6.dp)
                .clip(RoundedCornerShape(Radius.pill))
                .background(AppColor.Primary),
        )
        Spacer(Modifier.width(Space.m))
        Column {
            Text(title, style = AppType.BodyStrong)
            Spacer(Modifier.height(2.dp))
            Text(subtitle, style = AppType.Sub)
        }
    }
}