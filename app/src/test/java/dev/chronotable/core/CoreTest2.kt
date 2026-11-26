package dev.chronotable.core

import dev.chronotable.core.model.BellSlot
import dev.chronotable.core.model.Course
import dev.chronotable.core.model.Semester
import dev.chronotable.core.model.Timetable
import dev.chronotable.core.parse.AhstuParser
import dev.chronotable.core.store.Settings
import dev.chronotable.core.store.TimetableCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime

class AhstuParserTest {

    private val script = """
        var unitCount = 12;
        var teachers = [{id:101,name:"ZHANG",lab:false}];
        index =0*unitCount+0;
        index =0*unitCount+1;
        var activity = new TaskActivity(null,actTeacherName.join(','),"COURSE_A","教学楼A-101",2556.0,"0111111111111111110","",null,null,null,null,null);
        var teachers = [{id:102,name:"LI",lab:false},{id:103,name:"WANG",lab:false}];
        index =3*unitCount+4;
        var activity = new TaskActivity(null,actTeacherName.join(','),"COURSE_B","实验楼B-202",3311.0,"0101010101010101010","CAT_X",null,null,null,null,null);
    """.trimIndent()

    @Test
    fun parseWeekdaySlotTeachers() {
        val t = AhstuParser.parse(script).timetable!!
        assertEquals(2, t.courses.size)

        val a = t.courses.first { it.name == "COURSE_A" }
        assertEquals(0, a.weekday)
        assertEquals(1, a.startSlot)
        assertEquals(2, a.endSlot)
        assertEquals("ZHANG", a.teacher)
        assertEquals("教学楼A-101", a.location)
        // 位串 "0111111111111111110" 长 19，下标 0 是填充位，下标 1..17 为 1 → 1..17 周
        assertEquals((1..17).toList(), a.weeks)

        val b = t.courses.first { it.name == "COURSE_B" }
        assertEquals(3, b.weekday)
        assertEquals(5, b.startSlot)
        assertEquals(5, b.endSlot)
        assertEquals("LI/WANG", b.teacher)
        assertEquals(listOf(1, 3, 5, 7, 9, 11, 13, 15, 17), b.weeks)
        assertEquals("CAT_X", b.category)
    }

    @Test
    fun stripCourseNameSuffix() {
        assertEquals("高等数学", AhstuParser.cleanName("高等数学(1)"))
        assertEquals("数据结构", AhstuParser.cleanName("数据结构（A）"))
        assertEquals("体育", AhstuParser.cleanName("体育"))
        assertEquals("英语(听说)", AhstuParser.cleanName("英语(听说)(2)"))
    }

    @Test
    fun mergeContinuousSlots() {
        val js = """
            var unitCount = 12;
            var teachers = [{id:1,name:"A",lab:false}];
            index =2*unitCount+2;
            index =2*unitCount+3;
            index =2*unitCount+4;
            var activity = new TaskActivity(null,actTeacherName.join(','),"COURSE_C","教学楼C-303",1.0,"01111111111111111","",null,null);
        """.trimIndent()
        val t = AhstuParser.parse(js).timetable!!
        assertEquals(1, t.courses.size)
        assertEquals(3, t.courses[0].startSlot)
        assertEquals(5, t.courses[0].endSlot)
    }

    @Test
    fun parseSingleBlockWithoutTeachersDecl() {
        val js = """
            var unitCount = 12;
            index =5*unitCount+8;
            var activity = new TaskActivity(null,x,"COURSE_D","实验楼D-404",1.0,"0101010101","",null,null);
        """.trimIndent()
        val t = AhstuParser.parse(js).timetable!!
        assertEquals(1, t.courses.size)
        assertEquals(5, t.courses[0].weekday)
        assertEquals(9, t.courses[0].startSlot)
    }

    @Test
    fun emptyScriptGivesNull() {
        assertNull(AhstuParser.parse("").timetable)
        assertNull(AhstuParser.parse("var a = 1;").timetable)
    }

    @Test
    fun extractScriptFromExportDiv() {
        val html = "<html><body><div id=\"ExportA\"><script>var unitCount = 12; var teachers=[]; var activity = new TaskActivity();</script></div></body></html>"
        val s = AhstuParser.extractScript(html)
        assertNotNull(s)
        assertTrue(s!!.contains("unitCount"))
    }
}

class WeekMathTest {

    private val monday = LocalDate.of(2026, 9, 7)

    @Test
    fun currentWeekCalc() {
        assertEquals(1, WeekMath.currentWeek(monday, monday))
        assertEquals(1, WeekMath.currentWeek(monday.plusDays(6), monday))
        assertEquals(2, WeekMath.currentWeek(monday.plusDays(7), monday))
        assertEquals(3, WeekMath.currentWeek(monday.plusWeeks(2).plusDays(3), monday))
        assertNull(WeekMath.currentWeek(monday, null))
    }

    @Test
    fun beforeTermIsZeroOrNegative() {
        assertTrue(WeekMath.currentWeek(monday.minusDays(7), monday)!! <= 0)
    }

    @Test
    fun dateOfWeekAndDay() {
        assertEquals(LocalDate.of(2026, 9, 9), WeekMath.dateOf(monday, 1, 2))
        assertEquals(LocalDate.of(2026, 9, 16), WeekMath.dateOf(monday, 2, 2))
    }

    @Test
    fun weekdayIndexMondayIsZero() {
        assertEquals(0, WeekMath.weekdayIndex(LocalDate.of(2026, 9, 7)))
        assertEquals(6, WeekMath.weekdayIndex(LocalDate.of(2026, 9, 13)))
    }
}

class NowLineTest {

    private val t = Timetable(slots = BellSlot.DEFAULT_12, courses = emptyList())

    @Test
    fun insideFirstSlot() {
        // 正在上课时不画线（线会压在课程块上）：返回 null
        assertNull(NowLine.continuousPosition(t, LocalTime.of(8, 15)))
    }

    @Test
    fun breakBetweenSlots() {
        val p = NowLine.continuousPosition(t, LocalTime.of(8, 50))
        assertNotNull(p)
        assertTrue(p!! > 1f)
    }

    @Test
    fun lateNightHidden() {
        assertNull(NowLine.continuousPosition(t, LocalTime.of(23, 30)))
        assertNull(NowLine.continuousPosition(t, LocalTime.of(6, 0)))
    }
}

class TimetableCodecTest {

    private val sample = Timetable(
        semester = Semester("TERM", "2026-09-07", "42"),
        courses = listOf(
            Course(1, "A", "T1", "R1", 0, 1, 2, (1..16).toList(), category = "CAT"),
            Course(2, "B", "T2", "R2", 3, 5, 5, listOf(1, 3, 5)),
        ),
        importedAt = 1730000000000,
        source = "SRC",
    )

    @Test
    fun encodeDecodeRoundTrip() {
        val back = TimetableCodec.decode(TimetableCodec.encode(sample))!!
        assertEquals(sample.semester, back.semester)
        assertEquals(sample.courses, back.courses)
        assertEquals(sample.importedAt, back.importedAt)
        assertEquals(sample.source, back.source)
    }

    @Test
    fun badJsonGivesNull() {
        assertNull(TimetableCodec.decode("not json"))
        assertNull(TimetableCodec.decode("{\"courses\":[]}"))
    }

    @Test
    fun settingsRoundTrip() {
        val s = Settings("2026-09-07", followToday = false, showWeekend = false, lastStudentId = "2701240107")
        assertEquals(s, Settings.fromJson(s.toJson()))
        assertTrue(Settings.fromJson("garbage").followToday)
    }
}

class CourseTextTest {

    @Test
    fun compressWeeks() {
        assertEquals("1-8,10,12-16", CourseText.compressWeeks(listOf(1, 2, 3, 4, 5, 6, 7, 8, 10, 12, 13, 14, 15, 16)))
        assertEquals("1-16", CourseText.compressWeeks((1..16).toList()))
    }

    @Test
    fun oddEvenLabels() {
        // H-05：单双周必须带起止，不能再把区间抹掉。
        // 旧行为（[3,5,7,9] -> "单周"）会让用户误以为第 1 周也上课。
        assertEquals("单周 1-15", weekLabel(1..15 step 2))
        assertEquals("双周 2-16", weekLabel(2..16 step 2))
        assertEquals("1-16周", weekLabel(1..16))
    }

    @Test
    fun oddEvenLabelsKeepRangeWhenNotStartingAtFirstWeek() {
        // 起点不是第 1/2 周：保留真实周次 + 单双标注，用户能逐周核对
        assertEquals("3,5,7,9周(单)", weekLabel(3..9 step 2))
        assertEquals("4,6,8,10周(双)", weekLabel(4..10 step 2))
        // 非等步长的"全奇数"不能被叫做"单周"
        assertEquals("3,5,9周", weekLabel(listOf(3, 5, 9)))
        assertEquals("16周", weekLabel(listOf(16)))
        assertEquals("每周", weekLabel(emptyList()))
    }

    private fun weekLabel(weeks: Iterable<Int>) =
        Course(1, "x", weekday = 0, startSlot = 1, endSlot = 1, weeks = weeks.toList()).weeksLabel()

    @Test
    fun emptyWeeksMeansEveryWeek() {
        val c = Course(1, "x", weekday = 0, startSlot = 1, endSlot = 2, weeks = emptyList())
        assertTrue(c.activeOn(99))
        assertFalse(Course(2, "y", weekday = 0, startSlot = 1, endSlot = 2, weeks = listOf(1)).activeOn(2))
    }
}