package dev.chronotable.core

import dev.chronotable.core.parse.AhstuParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 用**真实抓到的**安徽科技学院课表脚本片段做回归。
 * 这些字符串来自 2026-11-25 实际抓取，字段值已替换为等价的假数据（长度与形态一致）。
 *
 * 曾经的 bug：课程名被解析成课程 id（"2523,2543"），因为 TaskActivity 的参数
 * 顺序与本项目早期参考的实现不同。这里锁死正确行为。
 */
class AhstuRealDataTest {

    /** 真实结构：位串前依次是 [null, actTeacherName.join, 课程id列表, 课程名, 教室] */
    private val realShape = """
        var unitCount = 12;
        var teachers = [{id:9001,name:"T1",lab:false}];
        index =1*unitCount+0;
        index =1*unitCount+1;
        index =1*unitCount+2;
        index =1*unitCount+3;
        var activity = new TaskActivity(null,actTeacherName.join(','),2523,2543,"COURSE_ONE","LAB_308-A","00000000000000001","null",null,null,null);
        var teachers = [{id:9002,name:"T2",lab:false}];
        index =2*unitCount+0;
        var activity = new TaskActivity(null,actTeacherName.join(','),500,501,"COURSE_TWO","ROOM_316-B","00000000000000001","",null,null);
    """.trimIndent()

    @Test
    fun courseNameIsNotTheIdList() {
        val t = AhstuParser.parse(realShape).timetable ?: error("parse failed")
        val names = t.courses.map { it.name }.distinct()
        assertTrue("课程名不应是 id 列表，实际=$names", names.none { it == "2523,2543" || it == "500,501" })
        assertEquals(listOf("COURSE_ONE", "COURSE_TWO"), names.sorted())
    }

    @Test
    fun locationIsParsed() {
        val t = AhstuParser.parse(realShape).timetable!!
        assertEquals("LAB_308-A", t.courses.first { it.name == "COURSE_ONE" }.location)
    }

    @Test
    fun weeksUseBitIndexFromOne() {
        val t = AhstuParser.parse(realShape).timetable!!
        assertEquals(listOf(16), t.courses.first { it.name == "COURSE_ONE" }.weeks)
    }

    @Test
    fun continuousSlotsMerged() {
        val t = AhstuParser.parse(realShape).timetable!!
        val one = t.courses.first { it.name == "COURSE_ONE" }
        assertEquals(1, one.weekday)
        assertEquals(1, one.startSlot)
        assertEquals(4, one.endSlot)
    }

    @Test
    fun chineseCourseNamesWithSuffix() {
        val js = """
            var unitCount = 12;
            index =0*unitCount+0;
            var activity = new TaskActivity(null,actTeacherName.join(','),1234,"计算机网络(2)","信息楼A302","00000000000000001","",null,null);
        """.trimIndent()
        val t = AhstuParser.parse(js).timetable!!
        assertEquals("计算机网络", t.courses[0].name)
        assertEquals("信息楼A302", t.courses[0].location)
    }

    @Test
    fun roomWithParentheses() {
        val js = """
            var unitCount = 12;
            index =3*unitCount+4;
            var activity = new TaskActivity(null,actTeacherName.join(','),77,"数据结构","专业实验室316-A（尚B-3楼）","00000000000000001","",null,null);
        """.trimIndent()
        val t = AhstuParser.parse(js).timetable!!
        assertEquals("数据结构", t.courses[0].name)
        assertNotNull(t.courses[0].location)
        assertTrue(t.courses[0].location.contains("316"))
    }

    @Test
    fun duplicateSchedulesAreMerged() {
        val js = """
            var unitCount = 12;
            index =1*unitCount+4;
            var activity = new TaskActivity(null,actTeacherName.join(','),11,"COURSE_X","A楼101","00000000000000001","",null);
            index =1*unitCount+4;
            var activity = new TaskActivity(null,actTeacherName.join(','),11,"COURSE_X","A楼101","00000000000000001","",null);
        """.trimIndent()
        val t = AhstuParser.parse(js).timetable!!
        assertEquals(1, t.courses.size)
    }

    @Test
    fun multiRoomKeepsFirst() {
        val js = """
            var unitCount = 12;
            index =2*unitCount+0;
            var activity = new TaskActivity(null,actTeacherName.join(','),55,"COURSE_Y","实验楼308-A,实验楼308-B","00000000000000001","null",null);
        """.trimIndent()
        val course = AhstuParser.parse(js).timetable!!.courses[0]
        assertEquals("实验楼308-A", course.location)
        assertEquals("", course.category)
    }
}
