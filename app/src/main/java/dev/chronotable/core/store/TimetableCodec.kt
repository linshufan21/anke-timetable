package dev.chronotable.core.store

import dev.chronotable.core.model.BellSlot
import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Semester
import dev.chronotable.core.model.Timetable
import org.json.JSONArray
import org.json.JSONObject

/** 课表的 JSON 序列化（不依赖 Android，可单测） */
object TimetableCodec {

    fun encode(t: Timetable): String {
        val root = JSONObject().apply {
            put("v", CURRENT_VERSION)
            put("importedAt", t.importedAt)
            put("source", t.source)
            put("semester", JSONObject().apply {
                put("name", t.semester.name)
                put("firstMonday", t.semester.firstMonday)
                put("id", t.semester.id)
            })
            put("slots", JSONArray().apply {
                t.slots.forEach { s ->
                    put(JSONObject().apply { put("s", s.start); put("e", s.end) })
                }
            })
            put("courses", JSONArray().apply {
                t.courses.forEach { c ->
                    put(JSONObject().apply {
                        put("id", c.id)
                        put("name", c.name)
                        put("teacher", c.teacher)
                        put("location", c.location)
                        put("day", c.weekday)
                        put("from", c.startSlot)
                        put("to", c.endSlot)
                        put("weeks", JSONArray(c.weeks))
                        put("cat", c.category)
                        put("code", c.courseCode)
                        c.credit?.let { put("credit", it) }
                    })
                }
            })
        }
        return root.toString()
    }

    /** 当前磁盘格式版本。新增字段时 +1，并同步迁移逻辑。 */
    const val CURRENT_VERSION = 2

    fun decode(json: String): Timetable? = runCatching {
        val root = JSONObject(json)
        // H-12：旧实现只读不校验 `v`，未来 v3 的结构会被 v2 解码器**静默读错字段**
        // （缺的字段变默认值、多出来的字段被忽略），用户看到的是"课表莫名其妙少了几节"。
        // 这里显式拒绝未知版本：调用方按"读不出"处理（回退到空课表 + 让用户重新导入），
        // 比读一半错数据要好。
        val version = root.optInt("v", 1)
        if (version > CURRENT_VERSION) return null
        val sem = root.optJSONObject("semester")
        val slots = root.optJSONArray("slots")?.let { arr ->
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                BellSlot(o.optInt("s"), o.optInt("e"))
            }
        }?.takeIf { it.isNotEmpty() } ?: BellSlot.DEFAULT_12

        val courses = mutableListOf<Course>()
        root.optJSONArray("courses")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val weeks = mutableListOf<Int>()
                o.optJSONArray("weeks")?.let { w -> for (j in 0 until w.length()) weeks += w.getInt(j) }
                courses += Course(
                    id = o.optLong("id", i.toLong()),
                    name = o.optString("name"),
                    teacher = o.optString("teacher"),
                    location = o.optString("location"),
                    weekday = o.optInt("day"),
                    startSlot = o.optInt("from", 1),
                    endSlot = o.optInt("to", 1),
                    weeks = weeks.distinct().sorted(),
                    credit = if (o.has("credit")) o.optDouble("credit") else null,
                    courseCode = o.optString("code"),
                    category = o.optString("cat"),
                )
            }
        }
        if (courses.isEmpty()) return null
        Timetable(
            semester = Semester(
                name = sem?.optString("name").orEmpty(),
                firstMonday = sem?.optString("firstMonday").orEmpty(),
                id = sem?.optString("id").orEmpty(),
            ),
            courses = courses,
            slots = slots,
            importedAt = root.optLong("importedAt"),
            source = root.optString("source"),
        )
    }.getOrNull()
}