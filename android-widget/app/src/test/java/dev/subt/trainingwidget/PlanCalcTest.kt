package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

/** Plan widgets: start-by, the after-18:00 switch, the risk from your own history (shrinkage, pre-race hiding) and the toggles. Made-up days. */
class PlanCalcTest {
    private val today = LocalDate.of(2026, 12, 17)   // a Thursday

    /** The last [n] past weekdays (or weekend days) before [today], newest first, skipping the first [skip]. */
    private fun days(n: Int, weekend: Boolean, skip: Int = 0): List<LocalDate> =
        generateSequence(today.minusDays(1)) { it.minusDays(1) }
            .filter { (it.dayOfWeek == DayOfWeek.SATURDAY || it.dayOfWeek == DayOfWeek.SUNDAY) == weekend }
            .drop(skip).take(n).toList()

    private fun rec(d: LocalDate, start: Int?) = PlanCalc.DayRec(d, true, start)

    @Test fun startBy() {
        val buf = PlanCalc.bufferMin(readyMin = 5, gymDay = false)
        assertEquals("ready time under 10 → 10", 10, buf)
        assertEquals(25, PlanCalc.bufferMin(5, gymDay = true))
        assertEquals(30, PlanCalc.bufferMin(15, gymDay = true))
        val sb = PlanCalc.startBy(60, buf)
        assertEquals("16:50", PlanCalc.hhmm(sb))
        assertEquals("16:35", PlanCalc.hhmm(PlanCalc.startBy(60, 25)))
        val left = PlanCalc.leftMin(sb, 15 * 60 + 10)
        assertEquals(100, left)
        assertEquals("1h40", PlanCalc.dur(left))
        assertTrue(PlanCalc.leftMin(sb, 17 * 60) < 0)
    }

    @Test fun after18Switch() {
        assertEquals(PlanCalc.Mode.COUNTDOWN, PlanCalc.mode(planned = true, done = false, nowMin = 17 * 60 + 59))
        assertEquals(PlanCalc.Mode.FALLBACK, PlanCalc.mode(true, false, 18 * 60))
        assertEquals(PlanCalc.Mode.FALLBACK, PlanCalc.mode(true, false, 20 * 60 + 30))
        assertEquals("done wins at any hour", PlanCalc.Mode.DONE, PlanCalc.mode(true, true, 19 * 60))
        assertEquals(PlanCalc.Mode.REST, PlanCalc.mode(false, false, 10 * 60))
    }

    @Test fun riskFromSameDayType() {
        val wd = days(17, weekend = false)
        val h = ArrayList<PlanCalc.DayRec>()
        wd.take(4).forEach { h += rec(it, null) }                  // missed
        wd.drop(4).take(8).forEach { h += rec(it, 18 * 60 + 30) }   // ran late
        wd.drop(12).forEach { h += rec(it, 7 * 60) }                // ran early: already done by now, not counted
        days(4, weekend = true).forEach { h += rec(it, null) }      // weekend misses: only in the plain average
        h += rec(today.minusDays(200), null)                       // too old
        h += PlanCalc.DayRec(today.minusDays(3), false, null)      // nothing planned: never counts
        val r = PlanCalc.risk(h, today, 17 * 60 + 40, onlyFallbackLeft = false)!!
        assertTrue(r.sameType)
        assertEquals(12, r.n); assertEquals(4, r.missed)
        val prior = 8.0 / 21
        assertEquals((4 + 4 * prior) / 16, r.p, 1e-9)
        assertEquals(PlanCalc.Level.MEDIUM, r.level)
        assertEquals(67, r.ranPct)
        assertEquals("on weekdays after 17:00 you've run 67% of the time", PlanCalc.reason(r))
        assertEquals("Weekdays after 17:00: you skip 4 of 12", PlanCalc.reasonShort(r))
        assertEquals("Risk of no run today: MEDIUM (35%) · on weekdays after 17:00 you've run 67% of the time · streak 12 d", PlanCalc.riskLine(r, true, 12))
        assertEquals("Risk of no run today: MEDIUM · on weekdays after 17:00 you've run 67% of the time", PlanCalc.riskLine(r, false, 0))
        // only the night run / treadmill left: a little higher
        val f = PlanCalc.risk(h, today, 17 * 60 + 40, onlyFallbackLeft = true)!!
        assertEquals(r.p + (1 - r.p) * PlanCalc.FALLBACK_ONLY_BUMP, f.p, 1e-9)
    }

    @Test fun smallDataUsesAllDaysAndShrinks() {
        val h = ArrayList<PlanCalc.DayRec>()
        days(3, weekend = false).forEach { h += rec(it, 19 * 60) }               // 3 weekdays: too few on their own
        days(4, weekend = false, skip = 3).forEach { h += rec(it, 7 * 60) }      // done early: plain average only
        val we = days(5, weekend = true)
        we.take(3).forEach { h += rec(it, null) }; we.drop(3).forEach { h += rec(it, 19 * 60) }
        val r = PlanCalc.risk(h, today, 18 * 60 + 5, onlyFallbackLeft = false)!!
        assertFalse("fewer than 8 weekdays: all days", r.sameType)
        assertEquals(8, r.n); assertEquals(3, r.missed)
        val raw = 3.0 / 8; val prior = 3.0 / 12
        assertEquals((3 + 4 * prior) / 12, r.p, 1e-9)
        assertTrue("shrunk toward the plain average", r.p < raw && r.p > prior)
        assertEquals("After 18:00: you skip 3 of 8", PlanCalc.reasonShort(r))
        // a single matching day can't say 100 %
        val one = PlanCalc.risk(listOf(rec(today.minusDays(1), null), rec(today.minusDays(2), 7 * 60), rec(today.minusDays(3), 7 * 60)), today, 12 * 60, false)!!
        assertEquals(1, one.n)
        assertEquals((1 + 4 * (1.0 / 3)) / 5, one.p, 1e-9)
        assertTrue(one.p < 0.55)
        // no history: no risk line (never invented)
        assertNull(PlanCalc.risk(emptyList(), today, 12 * 60, false))
        assertNull(PlanCalc.risk(listOf(PlanCalc.DayRec(today.minusDays(1), false, null)), today, 12 * 60, false))
    }

    @Test fun levels() {
        assertEquals(PlanCalc.Level.LOW, PlanCalc.level(0.18))
        assertEquals(PlanCalc.Level.MEDIUM, PlanCalc.level(0.25))
        assertEquals(PlanCalc.Level.MEDIUM, PlanCalc.level(0.55))
        assertEquals(PlanCalc.Level.HIGH, PlanCalc.level(0.56))
    }

    @Test fun preRaceHidesRisk() {
        assertTrue(PlanCalc.showRisk(PhaseNotify.Profile.NORMAL))
        assertTrue(PlanCalc.showRisk(PhaseNotify.Profile.TAPER))
        assertFalse(PlanCalc.showRisk(PhaseNotify.Profile.PRE_RACE))
        assertFalse(PlanCalc.showRisk(PhaseNotify.Profile.RACE_DAY))
        assertTrue(PlanCalc.showRisk(null as Int?))
        assertTrue(PlanCalc.showRisk(5))
        assertFalse(PlanCalc.showRisk(4))
        assertFalse(PlanCalc.showRisk(0))
        val t = PlanCalc.Toggles()
        val all = PlanCalc.Part.entries.toSet()
        assertFalse(PlanCalc.Part.RISK in PlanCalc.visible(t, all, riskAllowed = false))
        assertTrue(PlanCalc.Part.BAR in PlanCalc.visible(t, all, riskAllowed = false))
    }

    @Test fun toggles() {
        val all = PlanCalc.Part.entries.toSet()
        assertEquals("all on by default", all, PlanCalc.visible(PlanCalc.Toggles(), all, true))
        val off = PlanCalc.Toggles(risk = false, bar = false, weather = false, steps = false, heatmap = false, countdown = false, pct = false)
        assertTrue(PlanCalc.visible(off, all, true).isEmpty())
        assertEquals(setOf(PlanCalc.Part.BAR, PlanCalc.Part.COUNTDOWN), PlanCalc.visible(PlanCalc.Toggles(risk = false, weather = false, steps = false, heatmap = false), all, true))
        assertEquals("nothing to show: hidden even when on", setOf(PlanCalc.Part.BAR), PlanCalc.visible(PlanCalc.Toggles(), setOf(PlanCalc.Part.BAR), true))
        val r = PlanCalc.Risk(0.18, PlanCalc.Level.LOW, 10, 2, true, false, 15 * 60)
        assertEquals("LOW (18%)", PlanCalc.levelText(r, showPct = true))
        assertEquals("LOW", PlanCalc.levelText(r, showPct = false))
    }

    @Test fun unitsAndLinks() {
        assertEquals("52°F (11°C)", PlanCalc.temp(11.0))
        assertEquals("41°F (5°C)", PlanCalc.temp(5.0))
        assertEquals("6.1k", PlanCalc.kSteps(6120))
        assertEquals("https://www.strava.com/maps/global-heatmap?style=dark&sport=Run&gColor=hot&gOpacity=100#14/12.346/-1.235",
            PlanCalc.heatmapUrl(12.34567, -1.23456))
        assertEquals("build-out in 5 d", PlanCalc.tripPhaseText(today, today.plusDays(4)))
        assertEquals("last day", PlanCalc.tripPhaseText(today, today))
    }

    @Test fun daysFromIntervalsRows() {
        val d1 = LocalDate.of(2026, 12, 1); val d2 = LocalDate.of(2026, 12, 2)
        val list = PlanCalc.days(listOf(d1, d2, d1), listOf("2026-12-01T18:30:00", "2026-12-01T07:05:00", "2026-12-03T06:00:00"))
        assertEquals(2, list.size)
        assertEquals(7 * 60 + 5, list[0].firstRunMin)
        assertNull("planned, no run", list[1].firstRunMin)
        assertNotNull(list.firstOrNull { it.date == d1 })
    }
}
