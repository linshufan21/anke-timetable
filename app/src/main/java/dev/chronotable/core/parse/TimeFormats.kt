package dev.chronotable.core.parse

/**
 * 考试时间的文本归一化与匹配规则，供「网页解析」和「粘贴文本解析」共用。
 *
 * 教务页面（以及从网页复制出来的文本）里，区间分隔符经常写成全角：
 * `16:20～18:00`、`08：00－09：40`、`19:00—20:40` … 字形与半角几乎一样，
 * 但正则字符类只认 ASCII，直接匹配会**整列漏掉时间**，界面上就变成「时间待定」。
 * 因此所有时间文本一律先折叠成 `:` `-` `~` 再匹配。
 *
 * 注意：只做标点折叠，不改动任何数字或文字，不改变语义。
 */
internal object TimeFormats {

    private val TILDES = charArrayOf('～', '〜', '∼', '∽')
    private val DASHES = charArrayOf('－', '﹣', '−', '‐', '‑', '‒', '–', '—', '―')

    fun normalize(text: String): String = buildString(text.length) {
        for (c in text) {
            append(
                when {
                    c == '：' -> ':'
                    c in TILDES -> '~'
                    c in DASHES -> '-'
                    else -> c
                },
            )
        }
    }

    /** `HH:mm` 区间；分隔符兼容 - / ~ / 至 / 到（全角变体已由 [normalize] 折叠） */
    val RANGE = Regex("""(?<!\d)(\d{1,2}):(\d{2})\s*(?:-|~|至|到)\s*(\d{1,2}):(\d{2})(?!\d)""")

    /** 单个 `HH:mm`。只允许在明确标注的时间列里使用，避免把编号误判成开考时刻 */
    val SINGLE = Regex("""(?<!\d)(\d{1,2}):(\d{2})(?!\d)""")
}
