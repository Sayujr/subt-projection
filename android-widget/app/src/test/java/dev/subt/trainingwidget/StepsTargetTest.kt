package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** The Today steps pill: which line it shows, the average, % and the need per day. Made-up counts. Plain JUnit. */
class StepsTargetTest {
    private val monday = LocalDate.of(2026, 12, 14)
    private fun week(vararg perDay: Int?): Map<LocalDate, Int> =
        perDay.withIndex().mapNotNull { (i, n) -> n?.let { monday.plusDays(i.toLong()) to it } }.toMap()

    @Test fun ambitiousLineWhileReachable() {
        val thu = monday.plusDays(3)
        val t = Steps.weekTarget(week(12600, 12600, 12600, 12600), thu)
        assertEquals(20000, t.line)
        assertEquals(12600.0, t.avg, 0.0)
        assertEquals(63, t.pct)
        assertEquals("(140,000 − 50,400) ÷ 4 days left, today included", 22400, t.need)
        assertFalse(t.onPace); assertFalse(t.missed)
        assertEquals("20k wk 63% · need 22.4k/day", Steps.targetText(t))
        assertEquals("20k wk 63% · need 22.4k/day · 10k streak 37 wk", Steps.targetPill(t, 37))
    }

    @Test fun dropsToTheNextLineOnceOutOfReach() {
        val sat = monday.plusDays(5)
        val t = Steps.weekTarget(week(5000, 5000, 5000, 5000, 5000, 5000), sat)
        // 20k would need (140,000 − 30,000) ÷ 2 = 55,000 a day: over 40k, so 10k: (70,000 − 30,000) ÷ 2 = 20,000
        assertEquals(10000, t.line)
        assertEquals(50, t.pct)
        assertEquals(20000, t.need)
        assertEquals("10k wk 50% · need 20.0k/day", Steps.targetText(t))
    }

    @Test fun onPaceAndCapped() {
        val thu = monday.plusDays(3)
        val t = Steps.weekTarget(week(21000, 22000, 25000, 21000), thu)
        assertEquals(20000, t.line)
        assertTrue(t.onPace)
        assertEquals(100, t.pct)
        assertEquals("20k wk ✓ on pace", Steps.targetText(t))
    }

    @Test fun aDayWithoutACountIsZeroNeverOverstated() {
        val thu = monday.plusDays(3)
        val t = Steps.weekTarget(week(20000, null, 20000, 3000), thu)
        assertEquals("finished days Mon–Wed only: 40,000 ÷ 3", 13333.3, t.avg, 0.1)
        assertFalse(t.onPace)
        assertEquals(66, t.pct)
    }

    @Test fun todaysPartialCountLeavesTheAverageAlone() {
        val thu = monday.plusDays(3)
        val early = Steps.weekTarget(week(21000, 22000, 25000, 800), thu)
        assertTrue("today's 800 so far doesn't pull the average down", early.onPace)
        assertEquals("need still counts today's steps so far", (140000 - 68800) / 4 / 100 * 100, early.need)
    }

    @Test fun mondayHasNoAverageYet() {
        val t = Steps.weekTarget(week(4000), monday)
        assertFalse(t.hasAvg); assertFalse(t.onPace)
        assertEquals("20k wk · need 19.4k/day", Steps.targetText(t))
    }

    @Test fun missedText() {
        assertEquals("5k wk · missed this week", Steps.targetText(Steps.WeekTarget(5000, 100.0, 2, 39000, onPace = false, missed = true)))
    }

    @Test fun needPerDayRoundsDownToATenthOfAThousand() {
        assertEquals(22300, Steps.needPerDay(20000, 50450, 4))   // 22,387.5
        assertEquals(0, Steps.needPerDay(10000, 80000, 3))
        assertEquals("Sunday: today alone", 5000, Steps.needPerDay(10000, 65000, 1))
    }

    @Test fun lowerHealthConnectCountWhereFlagged() {
        val d = monday.plusDays(1)
        val icu = mapOf(monday to 12000, d to 20000)
        val out = Steps.lowered(icu, mapOf(d to 14000, monday to 15000))
        assertEquals("lower count used", 14000, out[d])
        assertEquals("never raised", 12000, out[monday])
    }

    @Test fun todayRingNeedPaceAndText() {
        val thu = monday.plusDays(3)
        val steps = week(12600, 12600, 12600, 8200)
        // need: (140,000 − 37,800 finished) ÷ 4 days left = 25,550 → 25,500; at 14:00 half the pace day has gone: 12,750 expected
        val p = Steps.todayPace(steps, thu, 20000, 14 * 60)
        assertEquals(25500, p.need)
        assertEquals(12750, p.expected)
        assertEquals("today 8.2k/25.5k · 4.5k behind", Steps.todayText(p))
        assertEquals("today 14.0k/25.5k · 1.2k ahead", Steps.todayText(p.copy(done = 14000)))
        assertEquals("today ✓ 26.1k", Steps.todayText(p.copy(done = 26100)))
        assertEquals("before 07:00 nothing is expected yet", "today 0.4k/25.5k · on pace", Steps.todayText(Steps.todayPace(week(12600, 12600, 12600, 400), thu, 20000, 6 * 60)))
    }

    @Test fun weekShortTexts() {
        val thu = monday.plusDays(3)
        assertEquals("20k wk 63%", Steps.weekShort(Steps.weekTarget(week(12600, 12600, 12600, 12600), thu)))
        assertEquals("20k wk ✓", Steps.weekShort(Steps.weekTarget(week(21000, 22000, 25000, 100), thu)))
        assertEquals("20k wk", Steps.weekShort(Steps.weekTarget(week(4000), monday)))
    }
}
