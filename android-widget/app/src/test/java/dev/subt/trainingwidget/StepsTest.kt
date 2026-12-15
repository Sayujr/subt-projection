package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** Steps: weekly-average and day streaks, this week's pace, the Today pill, walks from steps. Made-up counts. Plain JUnit. */
class StepsTest {
    private val today = LocalDate.of(2026, 12, 16)   // a Wednesday; the week started Monday 14 Dec
    private val monday = LocalDate.of(2026, 12, 14)

    private fun weeksOf(vararg perDay: Int?): MutableMap<LocalDate, Int> {
        // complete weeks ending the Sunday before [monday], oldest first; null = no counts that week
        val m = HashMap<LocalDate, Int>()
        perDay.forEachIndexed { i, n -> if (n != null) for (k in 0L..6L) m[monday.minusWeeks((perDay.size - i).toLong()).plusDays(k)] = n }
        return m
    }

    @Test fun weeklyAverageStreaks() {
        val s = weeksOf(12000, 12000, 12000, 12000)
        s[monday] = 15000; s[monday.plusDays(1)] = 9000; s[today] = 9000
        val w = Steps.weeks(s, today)
        assertEquals(5, w.size)
        assertEquals(11000.0, w.last().avg, 0.0)
        assertEquals("4 complete weeks + this week already over 10k", Steps.Streak(5, 5), Steps.weekStreak(w, 10000))
        assertEquals(Steps.Streak(5, 5), Steps.weekStreak(w, 5000))
        assertEquals(Steps.Streak(0, 0), Steps.weekStreak(w, 20000))
        val p = Steps.pace(s, today)
        assertEquals(33000, p.total); assertEquals(3, p.days); assertEquals(4, p.daysLeft)
        assertEquals(9250, p.need[10000]); assertEquals(500, p.need[5000]); assertEquals(26750, p.need[20000])
        assertEquals(Steps.Pill.ON_PACE, Steps.pill(w, p))
        assertEquals("👟 10k · 5 wk", Steps.pillText(Steps.Pill.ON_PACE, 5))
    }

    @Test fun atRiskAndEnded() {
        val s = weeksOf(12000, 12000)
        s[monday] = 5000; s[monday.plusDays(1)] = 6000
        val w = Steps.weeks(s, today)
        assertEquals("this week under 10k so far: kept alive, not added", Steps.Streak(2, 2), Steps.weekStreak(w, 10000))
        assertEquals(Steps.Pill.AT_RISK, Steps.pill(w, Steps.pace(s, today)))
        val e = weeksOf(12000, 8000)
        e[monday] = 15000
        val we = Steps.weeks(e, today)
        assertEquals(Steps.Pill.ENDED, Steps.pill(we, Steps.pace(e, today)))
        assertEquals("👟 10k · ended", Steps.pillText(Steps.Pill.ENDED, 0))
        assertEquals("the current week passing starts a new streak", Steps.Streak(1, 1), Steps.weekStreak(we, 10000))
    }

    @Test fun weeksWithoutCountsDontBreakTheStreak() {
        val w = Steps.weeks(weeksOf(12000, null, 12000), today)
        assertEquals(Steps.Streak(2, 2), Steps.weekStreak(w, 10000))
        // the average is over the days with a count
        val partial = HashMap<LocalDate, Int>().apply { put(monday.minusWeeks(1), 21000); put(monday.minusWeeks(1).plusDays(3), 19000) }
        assertEquals(20000.0, Steps.weeks(partial, today).first().avg, 0.0)
    }

    @Test fun dayStreaks() {
        val s = HashMap<LocalDate, Int>()
        for (k in 0L..6L) s[today.minusDays(k)] = 12000
        s[today.minusDays(4)] = 4000
        assertEquals(Steps.Streak(4, 4), Steps.dayStreak(s, today, 10000))
        assertEquals(Steps.Streak(7, 7), Steps.dayStreak(s.apply { put(today.minusDays(4), 5000) }, today, 5000))
        // today not there yet: yesterday's run still stands
        s[today] = 3000
        assertEquals(Steps.Streak(3, 3), Steps.dayStreak(s.apply { put(today.minusDays(4), 4000) }, today, 10000))
        assertEquals("12,447", Steps.fmt(12447)); assertEquals(10000, Steps.level(19999)); assertEquals(0, Steps.level(null))
    }

    private fun done(type: String, min: Int) = Workout("x", type, min * 60, 10, 0.0, WorkoutStatus.DONE, today.toString())

    @Test fun walkFromSteps() {
        assertEquals(100, ProxyWalk.minutes(14000, 0))
        assertEquals(15, ProxyWalk.load(100))
        // a logged 30-min run: 5,400 steps off first
        assertEquals(5400, ProxyWalk.loggedSteps(listOf(done("Run", 30))))
        assertEquals(50, ProxyWalk.minutes(14000, 5400)); assertEquals(7, ProxyWalk.load(50))
        assertEquals(6, ProxyWalk.load(40))
        assertNull("under 20 min: nothing", ProxyWalk.proposal(5000, emptyList()))
        assertEquals(40, ProxyWalk.proposal(14000, listOf(done("Walk", 60))))
        assertNull("a logged walk covers it", ProxyWalk.proposal(14000, listOf(done("Walk", 100))))
        assertNull(ProxyWalk.proposal(null, emptyList()))
        assertEquals("a planned walk doesn't count", 100, ProxyWalk.proposal(14000, listOf(done("Walk", 60).copy(status = WorkoutStatus.PLANNED))))
        assertEquals(0, ProxyWalk.minutes(2000, 0))
        assertEquals(ProxyWalk.MAX_MINUTES, ProxyWalk.minutes(200000, 0))
    }
}
