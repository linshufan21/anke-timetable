package dev.chronotable.core

import dev.chronotable.core.parse.AhstuParser
import org.junit.Test
import java.io.File

/**
 * 用**本机真实抓包**（tools/last_script.js）跑一遍解析，把结果写到 build/parsed.txt，
 * 便于人工核对是否与教务网页一致。文件不存在时自动跳过。
 */
class RealScriptDumpTest {

    @Test
    fun dumpRealScript() {
        val candidates = listOf(
            File("../tools/last_script.js"),
            File("tools/last_script.js"),
            File("../../tools/last_script.js"),
        )
        val file = candidates.firstOrNull { it.exists() } ?: return
        val js = file.readText(Charsets.UTF_8)
        val tt = AhstuParser.parse(js).timetable ?: return

        val out = StringBuilder()
        out.append("courses=").append(tt.courses.size).append('\n')
        val names = tt.courses.map { it.name }.distinct().sorted()
        out.append("distinct names=").append(names.size).append('\n')
        names.forEach { out.append("  - ").append(it).append('\n') }

        out.append("\n=== week 13 ===\n")
        val dayNames = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
        for (d in 0..6) {
            val list = tt.coursesOn(d, 13)
            if (list.isEmpty()) continue
            out.append(dayNames[d]).append('\n')
            list.forEach {
                out.append("  ").append(it.startSlot).append('-').append(it.endSlot)
                    .append("  ").append(it.name)
                    .append("  @").append(it.location)
                    .append('\n')
            }
        }
        File("build").mkdirs()
        File("build/parsed_real.txt").writeText(out.toString(), Charsets.UTF_8)
    }
}