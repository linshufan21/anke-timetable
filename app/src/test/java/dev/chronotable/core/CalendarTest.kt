package dev.chronotable.core

import dev.chronotable.core.model.BellSlot
import dev.chronotable.core.model.Campus
import dev.chronotable.core.net.SchoolHttp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class CalendarTest {

    @Test
    fun firstMondayIsAug31() {
        val t = SchoolCalendar.byId("2026-2027-1")!!
        assertEquals(LocalDate.of(2026, 8, 31), t.firstMonday)
    }

    @Test
    fun nov25IsWeek13() {
        val t = SchoolCalendar.byId("2026-2027-1")!!
        assertEquals(13, WeekMath.currentWeek(LocalDate.of(2026, 11, 25), t.firstMonday))
    }

    @Test
    fun matchTermByName() {
        assertEquals("2026-2027-1", SchoolCalendar.matchByName("2026-2027学年第1学期")?.id)
        assertEquals("2026-2027-2", SchoolCalendar.matchByName("2026-2027 学年 第2学期")?.id)
        assertNull(SchoolCalendar.matchByName("nonsense"))
    }

    @Test
    fun termContainsDate() {
        val t = SchoolCalendar.byId("2026-2027-1")!!
        assertTrue(t.contains(LocalDate.of(2026, 9, 1)))
        assertFalse(t.contains(LocalDate.of(2027, 3, 1)))
    }
}

class CampusBellTest {

    @Test
    fun fengyangFirstSlot() {
        val s = BellSlot.forCampus(Campus.FENGYANG)
        assertEquals(12, s.size)
        assertEquals("08:00", s[0].startText)
        assertEquals("08:45", s[0].endText)
        assertEquals("14:00", s[4].startText)
        assertEquals("19:00", s[8].startText)
        assertEquals("21:35", s[10].endText)
    }

    @Test
    fun chuzhouFirstSlot() {
        val s = BellSlot.forCampus(Campus.CHUZHOU)
        assertEquals("08:20", s[0].startText)
        assertEquals("09:05", s[0].endText)
        // 滁州午休只有 90 分钟：第五节 13:30 开始（不是整体平移的 14:20）
        assertEquals("13:30", s[4].startText)
        assertEquals("18:30", s[8].startText)
        assertEquals("20:20", s[10].startText)
    }

    @Test
    fun twoCampusesAreNotSimpleShift() {
        val f = BellSlot.forCampus(Campus.FENGYANG)
        val c = BellSlot.forCampus(Campus.CHUZHOU)
        // 上午滁州晚 20 分钟
        assertEquals(20, c[0].start - f[0].start)
        // 下午滁州反而早 30 分钟（午休从 140 分钟缩到 90 分钟）
        // 若实现成"整体平移 20 分钟"，这里会等于 20 而不是 -30
        assertEquals(-30, c[4].start - f[4].start)
    }

    @Test
    fun unknownCampusFallsBack() {
        assertEquals(Campus.FENGYANG, Campus.of("XXX"))
        assertEquals(Campus.CHUZHOU, Campus.of("CHUZHOU"))
    }
}

class CookieScopeTest {

    @Test
    fun cookiesStayInTheirOwnDomain() {
        val http = SchoolHttp()
        http.importCookies(
            mapOf(
                "jwxt.ahstu.edu.cn" to mapOf("JSESSIONID" to "abc"),
                "sfzt.ahstu.edu.cn" to mapOf("MOD_AUTH_CAS" to "xyz"),
            ),
        )
        val e = http.exportCookies()
        assertEquals("abc", e["jwxt.ahstu.edu.cn"]?.get("JSESSIONID"))
        assertEquals("xyz", e["sfzt.ahstu.edu.cn"]?.get("MOD_AUTH_CAS"))
        assertNull(e["jwxt.ahstu.edu.cn"]?.get("MOD_AUTH_CAS"))
        assertNull(e["sfzt.ahstu.edu.cn"]?.get("JSESSIONID"))
    }

    @Test
    fun clearRemovesEverything() {
        val http = SchoolHttp()
        http.importCookies(mapOf("jwxt.ahstu.edu.cn" to mapOf("a" to "1")))
        http.clearCookies()
        assertTrue(http.exportCookies().isEmpty())
    }
}