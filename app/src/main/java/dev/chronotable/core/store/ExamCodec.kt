package dev.chronotable.core.store

import dev.chronotable.core.model.Exam
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 考试列表的 JSON 序列化（不依赖 Android，可单测）。
 *
 * ## v2
 *
 * 新增 `src`（来源：manual / EAMS），用于「教务刷新只替换教务记录、手工记录保留」。
 * v1 文件没有该字段，读取时按 `manual` 兜底 —— 老数据不会在升级后变成教务数据。
 * 仍然拒绝未来版本（沿用 TimetableCodec / H-12 的教训）。
 */
object ExamCodec {

    private val FMT: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE_TIME

    const val CURRENT_VERSION = 2

    fun encode(exams: List<Exam>): String = JSONObject().apply {
        put("v", CURRENT_VERSION)
        put("exams", JSONArray().apply {
            exams.forEach { e ->
                put(JSONObject().apply {
                    put("id", e.id)
                    put("name", e.name)
                    put("start", e.start.format(FMT))
                    e.end?.let { put("end", it.format(FMT)) }
                    put("loc", e.location)
                    put("seat", e.seat)
                    put("code", e.courseCode)
                    put("note", e.note)
                    put("src", normalizeSource(e.source))
                })
            }
        })
    }.toString()

    /** 拒绝未来版本（沿用 TimetableCodec 的教训），坏数据返回 null */
    fun decode(json: String): List<Exam>? = runCatching {
        val root = JSONObject(json)
        // 老文件没有 v：按 v1 处理
        if (root.optInt("v", 1) > CURRENT_VERSION) return null
        val out = mutableListOf<Exam>()
        root.optJSONArray("exams")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("name")
                val startRaw = o.optString("start")
                if (name.isBlank() || startRaw.isBlank()) continue
                val start = LocalDateTime.parse(startRaw, FMT)
                val end = o.optString("end").takeIf { it.isNotBlank() }?.let { LocalDateTime.parse(it, FMT) }
                out += Exam(
                    id = o.optLong("id", i.toLong()),
                    name = name,
                    start = start,
                    end = end,
                    location = o.optString("loc"),
                    seat = o.optString("seat"),
                    courseCode = o.optString("code"),
                    note = o.optString("note"),
                    // v1 没有 src → 手工；未知值一律按手工，避免误判成教务数据被刷新覆盖
                    source = normalizeSource(o.optString("src")),
                )
            }
        }
        out.sortedBy { it.start }
    }.getOrNull()

    private fun normalizeSource(raw: String): String =
        if (raw.equals(Exam.SOURCE_EAMS, ignoreCase = true)) Exam.SOURCE_EAMS else Exam.SOURCE_MANUAL
}
