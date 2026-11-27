package dev.chronotable.core

import dev.chronotable.core.domain.ExamDomain
import dev.chronotable.core.model.Exam
import dev.chronotable.core.parse.ExamTextParser
import dev.chronotable.core.store.ExamCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

/** 考试模块的回归测试：编解码、派生分组、文本解析。 */
class ExamModuleTest {

    private fun exam(id: Long, start: LocalDateTime, end: LocalDateTime? = null) = Exam(
        id = id,
        name = "科目$id",
        start = start,
        end = end,
        location = "教1-$id",
        seat = "$id",
    )

    @Test
    fun codecRoundTrip() {
        val exams = listOf(
            exam(1, LocalDateTime.of(2026, 12, 30, 9, 0), LocalDateTime.of(2026, 12, 30, 11, 0)),
            exam(2, LocalDateTime.of(2027, 1, 5, 14, 30)),
        )
        val decoded = ExamCodec.decode(ExamCodec.encode(exams))
        assertEquals(exams, decoded)
    }

    @Test
    fun codecRejectsFutureVersion() {
        val future = """{"v":99,"exams":[]}"""
        assertEquals(null, ExamCodec.decode(future))
    }

    @Test
    fun codecRejectsBrokenData() {
        assertEquals(null, ExamCodec.decode("not json"))
    }

    @Test
    fun domainSplitsUpcomingAndPast() {
        val now = LocalDateTime.of(2026, 12, 20, 12, 0)
        val past = exam(1, LocalDateTime.of(2026, 12, 1, 9, 0), LocalDateTime.of(2026, 12, 1, 11, 0))
        val upcoming1 = exam(2, LocalDateTime.of(2026, 12, 30, 9, 0))
        val upcoming2 = exam(3, LocalDateTime.of(2027, 1, 5, 14, 0))
        val view = ExamDomain.derive(listOf(past, upcoming2, upcoming1), now)
        assertEquals(listOf(upcoming1, upcoming2), view.upcoming)
        assertEquals(listOf(past), view.past)
        assertEquals(upcoming1, view.next)
        assertEquals(3, view.total)
    }

    @Test
    fun parserHandlesFullDateAndSeat() {
        val text = "2026-12-30 09:00 高等数学 教1-201 座位15"
        val r = ExamTextParser.parse(text, 2026)
        assertEquals(1, r.exams.size)
        val e = r.exams.first()
        assertEquals("高等数学", e.name)
        assertEquals(LocalDateTime.of(2026, 12, 30, 9, 0), e.start)
        assertEquals("15", e.seat)
        assertTrue(r.unparsed.isEmpty())
    }

    @Test
    fun parserHandlesShortDateAndRange() {
        val text = "高等数学 12月30日 09:00-11:00 教1-201 15号"
        val r = ExamTextParser.parse(text, 2026)
        assertEquals(1, r.exams.size)
        val e = r.exams.first()
        assertEquals(LocalDateTime.of(2026, 12, 30, 9, 0), e.start)
        assertEquals(LocalDateTime.of(2026, 12, 30, 11, 0), e.end)
    }

    @Test
    fun parserKeepsUnparsedLines() {
        val r = ExamTextParser.parse("这是一行说明\n2026-12-30 09:00 英语 A101", 2026)
        assertEquals(1, r.exams.size)
        assertEquals(listOf("这是一行说明"), r.unparsed)
    }
}
