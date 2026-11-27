package dev.chronotable.ui.design

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * 设计系统 —— 参考 Telegram 的克制风格：
 * 白/黑底、近乎无色的分层、单一主色、少量彩色只用于「区分课程」。
 *
 * 原则：
 *  1. 大面积只用 Bg / Surface / Grouped 三档底色；
 *  2. 文字只有 Text / TextSecondary / TextTertiary 三档；
 *  3. 主色 Primary 只出现在一个主按钮、一个选中态、一个进度条上；
 *  4. 彩色方块（[CoursePalette]）是唯一的「多色」区域，且都是浅底深字。
 *
 * ## 深色模式
 *
 * 原先这里是 `object AppColor` 的常量，**不随系统 uiMode 变化** ——
 * 系统切到深色后 App 仍是纯白、状态栏图标仍是浅色，白底白字。
 *
 * 现在改成 [ChronoColors] 不可变值 + [LocalChronoColors] 提供者：
 *  - [AppChrome] 在应用根部按 `isSystemInDarkTheme()` 选一套；
 *  - 对外仍然暴露 `object AppColor`（`val` 属性走 `@Composable` 读 CompositionLocal），
 *    这样全工程几百处 `AppColor.Xxx` 调用点一行都不用改；
 *  - 新增颜色必须同时给浅色与深色两套值，编译器会强制 —— 不会再漏配。
 */
@Immutable
data class ChronoColors(
    val dark: Boolean,
    // —— 底色分层 ——
    val bg: Color,
    val grouped: Color,
    val surface: Color,
    val surfacePressed: Color,
    val divider: Color,
    val dividerSoft: Color,
    // —— 文字 ——
    val text: Color,
    val textSecondary: Color,
    val textTertiary: Color,
    val onPrimary: Color,
    // —— 主色 ——
    val primary: Color,
    val primaryPressed: Color,
    val primarySoft: Color,
    // —— 语义色 ——
    val danger: Color,
    val dangerSoft: Color,
    val success: Color,
    val warning: Color,
    /** 考试来源标记：手工/粘贴导入的淡黄发光点（蓝点用 primary） */
    val examManualDot: Color,
    // —— 骨架屏 ——
    val skeleton: Color,
    /** 课程块："今天这一列"的淡色罩 */
    val todayColumn: Color,
    /** Toast 胶囊底色 */
    val toastBg: Color,
) {
    val coursePalette: CoursePalette get() = if (dark) CoursePalette.DARK else CoursePalette.LIGHT
}

val LightColors: ChronoColors = ChronoColors(
    dark = false,
    bg = Color(0xFFFFFFFF),
    grouped = Color(0xFFF2F2F7),
    surface = Color(0xFFFFFFFF),
    surfacePressed = Color(0xFFEFEFF4),
    divider = Color(0xFFE5E5EA),
    dividerSoft = Color(0xFFF0F0F4),
    text = Color(0xFF0A0A0B),
    textSecondary = Color(0xFF8A8A8F),
    textTertiary = Color(0xFFB5B5BA),
    onPrimary = Color(0xFFFFFFFF),
    primary = Color(0xFF007AFF),
    primaryPressed = Color(0xFF0067D6),
    primarySoft = Color(0xFFEAF3FF),
    danger = Color(0xFFE5484D),
    dangerSoft = Color(0xFFFFECEC),
    success = Color(0xFF34C759),
    warning = Color(0xFFF5A524),
    examManualDot = Color(0xFFF2C94C), // 淡黄：白底上柔和但不刺眼
    skeleton = Color(0xFFEDEDF1),
    todayColumn = Color(0x0D007AFF),
    toastBg = Color(0xF20A0A0B),
)

/**
 * 深色不是浅色的简单反相：底色用近黑（#0A0A0B 家族），
 * 分层靠"越靠前越亮"而不是阴影 —— 深色下阴影几乎不可见。
 */
val DarkColors: ChronoColors = ChronoColors(
    dark = true,
    bg = Color(0xFF0A0A0B),
    grouped = Color(0xFF1C1C1E),
    surface = Color(0xFF141416),
    surfacePressed = Color(0xFF26262A),
    divider = Color(0xFF2C2C2E),
    dividerSoft = Color(0xFF1F1F22),
    text = Color(0xFFF5F5F7),
    textSecondary = Color(0xFF9A9AA0),
    textTertiary = Color(0xFF6E6E75),
    onPrimary = Color(0xFFFFFFFF),
    primary = Color(0xFF0A84FF),
    primaryPressed = Color(0xFF3D9BFF),
    primarySoft = Color(0xFF102A47),
    danger = Color(0xFFFF6B6F),
    dangerSoft = Color(0xFF3A1A1C),
    success = Color(0xFF30D158),
    warning = Color(0xFFF5A524),
    examManualDot = Color(0xFFE8C03A), // 深色下略提亮，保证可见
    skeleton = Color(0xFF1F1F22),
    todayColumn = Color(0x1A0A84FF),
    toastBg = Color(0xF22C2C2E),
)

internal val LocalChronoColors = staticCompositionLocalOf { LightColors }

/** 用一套配色包裹子树。应用根部调用一次即可。 */
@Composable
fun AppChrome(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalChronoColors provides if (dark) DarkColors else LightColors) {
        content()
    }
}

/** 当前生效的整套配色（需要成组取用时用这个） */
val currentColors: ChronoColors
    @Composable @ReadOnlyComposable get() = LocalChronoColors.current

/**
 * 兼容层：全工程数百处 `AppColor.Xxx` 保持不变。
 *
 * 每个属性都是 `@Composable @ReadOnlyComposable`，读取当前 CompositionLocal ——
 * 系统切换深浅色时整棵树重组，颜色自动跟着变。
 */
object AppColor {
    // —— 底色分层（L0 最深到 L3 最浅）——
    val Bg: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.bg
    val Grouped: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.grouped
    val Surface: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.surface
    val SurfacePressed: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.surfacePressed
    val Divider: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.divider
    val DividerSoft: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.dividerSoft

    // —— 文字 ——
    val Text: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.text
    val TextSecondary: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.textSecondary
    val TextTertiary: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.textTertiary
    val OnPrimary: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.onPrimary

    // —— 主色（Telegram 蓝） ——
    val Primary: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.primary
    val PrimaryPressed: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.primaryPressed
    val PrimarySoft: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.primarySoft

    // —— 语义色 ——
    val Danger: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.danger
    val DangerSoft: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.dangerSoft
    val Success: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.success
    val Warning: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.warning

    /** 考试来源：淡黄发光点（手工/粘贴导入）；教务来源用 [Primary] 蓝点 */
    val ExamManualDot: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.examManualDot

    /** 骨架屏 / 图片占位 */
    val Skeleton: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.skeleton

    /** 「今天」这一列的淡色罩 */
    val TodayColumn: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.todayColumn

    /** Toast 胶囊 */
    val ToastBg: Color @Composable @ReadOnlyComposable get() = LocalChronoColors.current.toastBg
}

/** 当前生效的课程配色（浅色 / 深色两套，随系统切换） */
val courseToneOf: CoursePalette
    @Composable @ReadOnlyComposable get() = LocalChronoColors.current.coursePalette

/**
 * 课程配色：浅底 + 深字 + 中等饱和度的左侧条。
 * 12 组，按课程名哈希稳定分配 —— 同一门课永远是同一个颜色。
 *
 * 深色模式下必须换一套：浅底深字放在近黑背景上会"发光刺眼"，
 * 且深色字压在深色底上完全不可读。
 */
class CoursePalette private constructor(private val tones: List<Tone>) {

    data class Tone(val bg: Color, val bar: Color, val text: Color)

    fun toneOf(key: String): Tone = tones[Math.floorMod(key.hashCode(), tones.size)]

    fun toneOf(seed: Int): Tone = tones[Math.floorMod(seed, tones.size)]

    companion object {
        val LIGHT = CoursePalette(
            listOf(
                Tone(Color(0xFFEAF1FF), Color(0xFF3B82F6), Color(0xFF14396B)), // 蓝
                Tone(Color(0xFFE9F7EF), Color(0xFF22A06B), Color(0xFF11442C)), // 绿
                Tone(Color(0xFFFFF1E4), Color(0xFFF08B32), Color(0xFF6B3A0C)), // 橙
                Tone(Color(0xFFF3EDFF), Color(0xFF8B5CF6), Color(0xFF3A2465)), // 紫
                Tone(Color(0xFFFFECEF), Color(0xFFE5484D), Color(0xFF661C1F)), // 红
                Tone(Color(0xFFE6F7F9), Color(0xFF14A3B8), Color(0xFF0B4651)), // 青
                Tone(Color(0xFFFFF6DE), Color(0xFFD9A400), Color(0xFF5C4702)), // 黄
                Tone(Color(0xFFFDEDF7), Color(0xFFD946A0), Color(0xFF631139)), // 粉
                Tone(Color(0xFFEFF3E9), Color(0xFF6B8E23), Color(0xFF33420F)), // 橄榄
                Tone(Color(0xFFE9EEF5), Color(0xFF5A6B85), Color(0xFF26303D)), // 石板
                Tone(Color(0xFFFFF0EC), Color(0xFFEF6B47), Color(0xFF5E2716)), // 珊瑚
                Tone(Color(0xFFE8F5F2), Color(0xFF2FA98C), Color(0xFF0E4438)), // 松绿
            ),
        )

        /** 深色：低明度底色 + 高对比左侧条 + 浅色文字 */
        val DARK = CoursePalette(
            listOf(
                Tone(Color(0xFF16233A), Color(0xFF5B9BFF), Color(0xFFD7E6FF)), // 蓝
                Tone(Color(0xFF12291D), Color(0xFF3BC584), Color(0xFFCFF3E1)), // 绿
                Tone(Color(0xFF2C1F12), Color(0xFFF0A24E), Color(0xFFFFE6CB)), // 橙
                Tone(Color(0xFF20182F), Color(0xFFA98BFF), Color(0xFFEAE1FF)), // 紫
                Tone(Color(0xFF2C1618), Color(0xFFFF7A7E), Color(0xFFFFDBDC)), // 红
                Tone(Color(0xFF10262A), Color(0xFF3EC4D6), Color(0xFFD3F4F8)), // 青
                Tone(Color(0xFF2A230F), Color(0xFFE8C03A), Color(0xFFFAF0C8)), // 黄
                Tone(Color(0xFF2B1522), Color(0xFFF06CB6), Color(0xFFFFDCEE)), // 粉
                Tone(Color(0xFF1F2415), Color(0xFF9BBE4A), Color(0xFFE9F3D2)), // 橄榄
                Tone(Color(0xFF1B2028), Color(0xFF8FA3C0), Color(0xFFE0E7F0)), // 石板
                Tone(Color(0xFF2B1A15), Color(0xFFFF8F6A), Color(0xFFFFE1D7)), // 珊瑚
                Tone(Color(0xFF11251F), Color(0xFF4CC7A8), Color(0xFFD2F3EA)), // 松绿
            ),
        )
    }
}