package dev.chronotable.ui.design

import androidx.compose.ui.unit.dp

/**
 * 间距系统。
 *
 * 原则：**宁松不紧**。手机屏只有 365dp 宽，元素之间没有呼吸感就会显得廉价；
 * 但留白也不能滥用 —— 只加在"分组之间"和"页面四边"，组内元素保持紧凑才连贯。
 */
object Space {
    val xxs = 2.dp
    val xs = 4.dp
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 20.dp
    val xxl = 28.dp
    val xxxl = 40.dp

    /** 页面左右边距：从 16 提到 18，让内容不贴边 */
    val pagePadding = 18.dp
    /** 卡片内边距 */
    val cardPadding = 16.dp
    /** 分组（卡片）之间的垂直间距 */
    val sectionGap = 24.dp
    /** 分组标题与其卡片之间的距离 */
    val sectionTitleGap = 10.dp
}

object Radius {
    val s = 8.dp
    val m = 12.dp
    val l = 16.dp
    val xl = 20.dp
    val sheet = 24.dp
    val pill = 999.dp
}

object Elevation {
    /** 卡片：极浅阴影，靠底色分层说话 */
    val card = 1.dp
    /** 悬浮按钮 / 底栏 */
    val float = 6.dp
    /** 弹层 */
    val sheet = 16.dp
}