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
        assertEquals("4 complete weeks; this week (already over 10k) never adds mid-week", Steps.Streak(4, 4), Steps.weekStreak(w, 10000))
        assertEquals(Steps.Streak(4, 4), Steps.weekStreak(w, 5000))
        assertEquals(Steps.Streak(0, 0), Steps.weekStreak(w, 20000))
        val p = Steps.pace(s, today)
        assertEquals(33000, p.total); assertEquals(3, p.days); assertEquals(4, p.daysLeft)
        assertEquals(9250, p.need[10000]); assertEquals(500, p.need[5000]); assertEquals(26750, p.need[20000])
        assertEquals(Steps.Pill.ON_PACE, Steps.pill(w, p))
        assertEquals("👟 10k · 4 wk", Steps.pillText(Steps.Pill.ON_PACE, 4))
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
        assertEquals("the current week passing doesn't count until it's complete", Steps.Streak(0, 1), Steps.weekStreak(we, 10000))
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

    @Test fun paceJudgesCompletedDaysOnly() {
        val s = weeksOf(12000)
        s[monday] = 12000; s[monday.plusDays(1)] = 12000; s[today] = 3000
        val w = Steps.weeks(s, today)
        // mid-afternoon: today's partial 3,000 isn't a full day, so the week is on pace (12,000 over the completed days)
        val noon = Steps.pace(s, today, nowHour = 14)
        assertEquals(12000.0, noon.avg, 0.0)
        assertEquals(Steps.Pill.ON_PACE, Steps.pill(w, noon))
        assertEquals("today is still a day to walk: 43,000 over 5 days", 8600, noon.need[10000])
        // from 21:00 today is the day's total
        val late = Steps.pace(s, today, nowHour = 21)
        assertEquals(9000.0, late.avg, 0.0)
        assertEquals(Steps.Pill.AT_RISK, Steps.pill(w, late))
        // a day already over the line counts at once
        s[today] = 11000
        assertEquals(Steps.Pill.ON_PACE, Steps.pill(w, Steps.pace(s, today, nowHour = 10)))
        assertEquals(3, Steps.pace(s, today, nowHour = 10).daysFor(10000))
        assertEquals("not over 20k: still 2 completed days", 2, Steps.pace(s, today, nowHour = 10).daysFor(20000))
        // Monday morning: no complete day yet, last week passed: not "at risk"
        val m = weeksOf(12000); m[monday] = 2000
        assertEquals(Steps.Pill.ON_PACE, Steps.pill(Steps.weeks(m, monday), Steps.pace(m, monday, nowHour = 9)))
        assertEquals("mid-week the streak stays at the completed weeks", Steps.Streak(1, 1), Steps.weekStreak(w, 10000))
    }

    @Test fun walkFromStepsOnItsOwnOnlyFromFreshData() {
        val now = 1_800_000_000_000L
        val run = Workout("Easy 60", "Run", 3600, 50, 0.0, WorkoutStatus.PLANNED, today.toString())
        val ok = { snapAt: Long, day: String, stepsAt: Long, items: List<Workout>, min: Int -> ProxyWalk.autoOk(now, snapAt, day, today, stepsAt, items, min) }
        assertEquals(true, ok(now - 60_000, today.toString(), now - 120_000, emptyList(), 60))
        assertEquals("yesterday's week", false, ok(now - 60_000, today.minusDays(1).toString(), now - 120_000, emptyList(), 60))
        assertEquals("week over 30 min old", false, ok(now - 31 * 60_000, today.toString(), now - 120_000, emptyList(), 60))
        assertEquals("steps never synced", false, ok(now - 60_000, today.toString(), 0L, emptyList(), 60))
        assertEquals("not the same refresh", false, ok(now - 60_000, today.toString(), now - 25 * 60_000, emptyList(), 60))
        assertEquals("today's run not done yet: wait for a tap", false, ok(now - 60_000, today.toString(), now - 120_000, listOf(run), 60))
        assertEquals("a done run is fine", true, ok(now - 60_000, today.toString(), now - 120_000, listOf(run.copy(status = WorkoutStatus.DONE)), 60))
        assertEquals("over 4 hours: doubtful", false, ok(now - 60_000, today.toString(), now - 120_000, emptyList(), 241))
        assertEquals(true, ok(now - 60_000, today.toString(), now - 120_000, emptyList(), 240))
        // never twice: the walk the app added is found again by its name
        assertEquals(true, ProxyWalk.alreadyAdded(listOf("Run" to "Easy", "Walk" to "Walk (from steps)")))
        assertEquals(false, ProxyWalk.alreadyAdded(listOf("Walk" to "Evening walk")))
        // a write whose answer never came is checked again after 10 minutes
        assertEquals(false, ProxyWalk.pendingDue("pending:${now - 60_000}", now))
        assertEquals(true, ProxyWalk.pendingDue("pending:${now - 11 * 60_000}", now))
        assertEquals("an old bare mark", true, ProxyWalk.pendingDue("pending", now))
        assertEquals(false, ProxyWalk.pendingDue("rec-123", now)); assertEquals(false, ProxyWalk.pendingDue(null, now))
    }

    private fun done(type: String, min: Int) = Workout("x", type, min * 60, 10, 0.0, WorkoutStatus.DONE, today.toString())

    @Test fun walkFromSteps() {
        assertEquals(100, ProxyWalk.minutes(14000, 0))
        assertEquals(15, ProxyWalk.load(100))
        // a logged 30-min run: 5,400 steps off first
        assertEquals(5400, ProxyWalk.loggedSteps(listOf(done("Run", 30))))
        assertEquals(50, ProxyWalk.minutes(14000, 5400)); assertEquals(7, ProxyWalk.load(50))
        assertEquals(6, ProxyWalk.load(40))
        assertNull("under 10 min: nothing", ProxyWalk.proposal(4000, emptyList()))
        assertEquals("10 min or more is offered", 18, ProxyWalk.proposal(5000, emptyList()))
        assertEquals(40, ProxyWalk.proposal(14000, listOf(done("Walk", 60))))
        assertNull("a logged walk covers it", ProxyWalk.proposal(14000, listOf(done("Walk", 100))))
        assertNull(ProxyWalk.proposal(null, emptyList()))
        assertEquals("a planned walk doesn't count", 100, ProxyWalk.proposal(14000, listOf(done("Walk", 60).copy(status = WorkoutStatus.PLANNED))))
        assertEquals(0, ProxyWalk.minutes(2000, 0))
        assertEquals(ProxyWalk.MAX_MINUTES, ProxyWalk.minutes(200000, 0))
    }
}
