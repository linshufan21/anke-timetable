package dev.chronotable

import android.content.Context
import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Semester
import dev.chronotable.core.model.Timetable
import dev.chronotable.core.store.Repo
import dev.chronotable.data.KeystoreCrypto
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

/**
 * 仅调试构建注册的自动化钩子（release 里不存在）：
 *
 *   adb shell am broadcast -a dev.chronotable.DEBUG_DEMO \
 *       -n dev.chronotable/dev.chronotable.DebugReceiver --es mode store|clear|weeks
 *
 * 用途：在没有真实账号的情况下，把一套 9 门课的样例课表写进本地，
 * 用来在真机上验证网格布局、配色、周切换等界面。
 */
class DebugReceiver : android.content.BroadcastReceiver() {

    override fun onReceive(context: Context, intent: android.content.Intent) {
        if (intent.action != ACTION) return
        val repo = Repo(context.filesDir, KeystoreCrypto, dev.chronotable.core.async.AppScope.scope)
        when (intent.getStringExtra("mode")) {
            "clear" -> dev.chronotable.core.async.AppScope.launch { repo.clearAll() }
            "store" -> repo.saveTimetable(demo(intent.getStringExtra("source")))
        }
    }

    private fun demo(tag: String?): Timetable {
        val monday = LocalDate.now()
            .with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
            .minusWeeks(3)
        val courses = listOf(
            Course(1, "高等数学", "张明", "教1-201", 0, 1, 2, (1..16).toList(), 4.0, "MATH101", "必修"),
            Course(2, "大学英语", "李红", "外语楼B305", 1, 3, 4, (1..16).toList(), 3.0, "ENG101", "必修"),
            Course(3, "程序设计基础", "王强", "实验楼A404", 2, 1, 2, (1..16).toList(), 4.0, "CS201", "必修"),
            Course(4, "大学物理", "赵敏", "教2-105", 3, 5, 6, (1..16).toList(), 3.0, "PHY102", "必修"),
            Course(5, "数据结构", "陈晨", "教3-302", 4, 3, 4, (1..16).toList(), 4.0, "CS301", "必修"),
            Course(6, "体育（篮球）", "刘洋", "体育馆", 1, 7, 8, (1..16).toList(), 1.0, "PE101", "公共"),
            Course(7, "线性代数", "周杰", "教1-105", 2, 5, 6, (2..16).toList(), 3.0, "MATH201", "必修"),
            Course(8, "大学英语", "李红", "外语楼B305", 4, 7, 8, (1..16).toList(), 3.0, "ENG101", "必修"),
            Course(9, "计算机组成原理", "孙伟", "实验楼B201", 0, 9, 10, (5..16 step 2).toList(), 4.0, "CS401", "必修"),
        )
        return Timetable(
            semester = Semester(name = "2026-2027 学年第 1 学期" + (tag?.let { " · $it" } ?: ""), firstMonday = monday.toString()),
            courses = courses,
            importedAt = System.currentTimeMillis(),
            source = "DEMO",
        )
    }

    companion object {
        const val ACTION = "dev.chronotable.DEBUG_DEMO"
    }
}