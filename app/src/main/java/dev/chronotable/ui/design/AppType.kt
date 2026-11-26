package dev.chronotable.ui.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp

/**
 * 字号阶梯。取值贴近 iOS / Telegram：
 * 大标题 28 / 标题 20 / 小标题 17 / 正文 15 / 辅助 13 / 说明 12 / 角标 11。
 */
object AppType {

    private val num = FontFamily.Monospace

    /** 页面大标题（「课表」） */
    val Large: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 28.sp, lineHeight = 32.sp, fontWeight = FontWeight.Bold, color = AppColor.Text)

    /** 分区标题 */
    val Title: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 20.sp, lineHeight = 24.sp, fontWeight = FontWeight.SemiBold, color = AppColor.Text)

    /** 行标题 */
    val Headline: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 17.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold, color = AppColor.Text)

    /** 正文 */
    val Body: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 15.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal, color = AppColor.Text)

    val BodyStrong: TextStyle
        @Composable @ReadOnlyComposable get() = Body.copy(fontWeight = FontWeight.Medium)

    /** 次要正文 */
    val Sub: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Normal, color = AppColor.TextSecondary)

    /** 说明 / 脚注 */
    val Caption: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.Normal, color = AppColor.TextTertiary)

    /** 按钮 */
    val Button: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, color = AppColor.OnPrimary)

    /** 角标 / 周次 */
    val Badge: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 11.sp, lineHeight = 14.sp, fontWeight = FontWeight.Medium, color = AppColor.TextSecondary)

    /** 网格里的课程块标题（比其他地方更需要压缩行高） */
    val CourseTitle: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 12.sp, lineHeight = 14.sp, fontWeight = FontWeight.SemiBold, color = AppColor.Text)

    val CourseMeta: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Normal, color = AppColor.TextSecondary)

    /**
     * 课表表头的星期字（一 二 三…）。
     * 14sp + 单字宽，是 45dp 日列里"一眼能读清"的合适大小；
     * 再大就会顶满列宽，和相邻那天的圆圈挤在一起。
     */
    val WeekdayHeader: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 14.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium, color = AppColor.Text)

    /**
     * 课表格子里的课程名。
     * 日列有 ~45dp 宽，13sp 正好放 3 个汉字一行，7 字长名两行半可完整显示。
     */
    val CourseChip: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 13.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold, color = AppColor.Text)

    /** 时间列 */
    val TimeMark: TextStyle
        @Composable @ReadOnlyComposable get() =
            TextStyle(fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.Medium, fontFamily = num, color = AppColor.TextSecondary)

    /** 单行省略的 Text 参数预设 */
    val oneLine: Int get() = 1
    val ellipsis: TextOverflow get() = TextOverflow.Ellipsis
}

/** 不做颜色绑定的"纯字号"版本，供非 @Composable 上下文（Canvas measure 缓存等）复用。 */
internal fun courseChipStyle(color: Color): TextStyle =
    TextStyle(fontSize = 13.sp, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold, color = color)