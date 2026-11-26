package dev.chronotable.core

import dev.chronotable.core.parse.AhstuParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用**真实抓包**里的 TaskActivity 参数顺序做回归。
 *
 * 关键事实（2026-11-25 从 jwxt.ahstu.edu.cn 实际抓取）：
 * ```
 * TaskActivity(actTeacherId.join(','), actTeacherName.join(','),
 *              "16633(SJ28108（2021）.04)",              ← 课程编号
 *              "数据库原理及应用实训(SJ28108（2021）.04)", ← 课程全名
 *              "2523,2543",                              ← 课程 id 列表
 *              "实验室308-A,实验室308-B",                 ← 教室
 *              "00000000000000000100…",                  ← 周次位串
 *              null,null,assistantName,"","")
 * ```
 * 曾经的 bug：课程名被解析成 id 串或编号，界面上出现 "2523,2543"。
 */
class AhstuRealShapeTest {

    private val real = """
        var unitCount = 12;
        var teachers = [{id:5110,name:"李国基",lab:false}];
        activity = new TaskActivity(actTeacherId.join(','),actTeacherName.join(','),"16633(SJ28108（2021）.04)","数据库原理及应用实训(SJ28108（2021）.04)","2523,2543","实验室308-A,实验室308-B","0000000000000000010000000000",null,null,assistantName,"","");
        index =1*unitCount+0;
        index =1*unitCount+1;
        index =1*unitCount+2;
        index =1*unitCount+3;
    """.trimIndent()

    @Test
    fun courseNameComesFromFullNameNotIdList() {
        val t = AhstuParser.parse(real).timetable ?: error("parse failed")
        val c = t.courses.first()
        assertEquals("数据库原理及应用实训", c.name)
        assertTrue("名字不应是 id 串，实际=${c.name}", !c.name.contains("2523"))
        assertTrue("名字不应含课程编号，实际=${c.name}", !c.name.contains("SJ28108"))
    }

    @Test
    fun locationAndSlotCorrect() {
        val c = AhstuParser.parse(real).timetable!!.courses.first()
        assertEquals("实验室308-A", c.location)
        assertEquals(1, c.weekday) // index=1*unitCount -> 周二（0=周一）
        assertEquals(1, c.startSlot)
        assertEquals(4, c.endSlot)
    }

    @Test
    fun teacherFromTeachersBlock() {
        val c = AhstuParser.parse(real).timetable!!.courses.first()
        assertEquals("李国基", c.teacher)
    }

    @Test
    fun weekdayZeroIsMonday() {
        val js = """
            var unitCount = 12;
            index =0*unitCount+0;
            var activity = new TaskActivity(a,b,"101(X.01)","课程甲","11","A楼101","000000000000000001",null);
        """.trimIndent()
        val c = AhstuParser.parse(js).timetable!!.courses.first()
        assertEquals(0, c.weekday)
        assertEquals("课程甲", c.name)
    }

    @Test
    fun englishSuffixIsKept() {
        // "(2)" 这种是课程序号，不是编号，应保留
        val js = """
            var unitCount = 12;
            index =2*unitCount+4;
            var activity = new TaskActivity(a,b,"100(X.01)","大学英语(2)","12","B楼202","000000000000000001",null);
        """.trimIndent()
        val c = AhstuParser.parse(js).timetable!!.courses.first()
        assertEquals("大学英语", c.name)
    }
}