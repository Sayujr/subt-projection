package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Hours with a walk, sitting, nights, last night, awards and the watch's messages (all numbers invented). */
class MovesTest {
    private val d = LocalDate.of(2025, 5, 15)
    private fun line(vararg p: Triple<Int, Int, Int>) = WalkSplit.Timeline(p.map { (a, b, n) -> WalkSplit.Piece(a * 60, b * 60, n.toDouble()) }, "x")
    /** 300 steps at the start of each of these hours. */
    private fun day(hours: List<Int>, start: Int = 7, busy: List<Pair<Int, Int>> = emptyList(), free: Set<Int> = emptySet(), quiet: Boolean = false) =
        Moves.Day(Moves.raw(line(*hours.map { Triple(it * 60, it * 60 + 5, 300) }.toTypedArray())), start, busy, free, quiet)

    @Test fun anHourCountsFromAHundredSteps() {
        val r = Moves.raw(line(Triple(480, 484, 99), Triple(540, 542, 100), Triple(718, 722, 200)))
        assertEquals(99, r.steps[8]); assertEquals(100, r.steps[9]); assertEquals("spread over the hour's edge", listOf(100, 100), listOf(r.steps[11], r.steps[12]))
        assertEquals(722, r.last); assertEquals(8, Moves.startOf(null, r)); assertEquals(9, Moves.startOf(null, r).coerceAtLeast(9))
        assertEquals(6, Moves.startOf(6 * 60 + 50, r)); assertEquals(4, Moves.startOf(150, r)); assertEquals(8, Moves.startOf(600, r))
    }

    @Test fun twelveOfSixteen() {
        val m = day((7..18).toList()); assertEquals(12, m.count()); assertEquals(12, m.aim); assertEquals(16, m.states().size)
        assertEquals(4, m.states().count { it == Moves.H.MISSED })
        assertEquals("a ride or gym session fills its hours", 14, day((7..18).toList(), busy = listOf(19 * 60 + 10 to 20 * 60 + 5)).count())
        val now = m.states(18 * 60 + 30); assertEquals(Moves.H.WALKED, now[11]); assertEquals(Moves.H.AHEAD, now[12])
        val fly = day(listOf(7, 8, 9), free = (10..17).toSet()); assertEquals(6, fly.aim); assertEquals(8, fly.states().count { it == Moves.H.FREE })
    }

    @Test fun hoursNotSyncedYetAreNotMissed() {
        val m = day(listOf(7, 8)); val s = m.states(13 * 60 + 20)
        assertEquals(listOf(Moves.H.WALKED, Moves.H.WALKED, Moves.H.AHEAD), s.take(3)); assertEquals(Moves.H.NOW, s[6])
        assertEquals("nothing is known after the last step", 8 * 60 + 5, m.sits(13 * 60 + 20).last().to.coerceAtLeast(8 * 60 + 5))
    }

    @Test fun sittingEndsWithAWalk() {
        val m = day(listOf(7, 8, 10, 11)); val s = m.sits().filter { it.min >= Moves.LONG }
        assertEquals(2, m.long()); assertEquals(8 * 60 + 5, s[0].from); assertEquals(10 * 60, s[0].to)
        assertEquals("08:05–10:00", Moves.span(s[0])); assertEquals("time in the air isn't sitting", 1, day(listOf(7, 8, 10, 11), free = (11..22).toSet()).long())
        assertEquals("3.0 a day, the 7 days before 2.0", Moves.compare(List(7) { 2 } + List(7) { 3 })); assertNull(Moves.compare(listOf(null, null)))
        assertEquals((18..22).toSet(), MoveStore.free(18 * 60 + 10, 23 * 60)); assertEquals(23, MoveStore.free(20 * 60, null).max())
    }

    @Test fun theRing() {
        val mon = Goals.monday(d)
        val c = Goals.Calc(Goals.Inputs(d, moves = mapOf(mon to day((7..18).toList()), mon.plusDays(1) to day((7..16).toList()), d.minusDays(1) to day(listOf(7), quiet = true), d to day(listOf(7, 8))), nowMin = 9 * 60))
        c.move(Goals.View.DAY, mon).let { assertTrue(it.closed); assertEquals("12 / 12 hours", it.text) }
        c.move(Goals.View.DAY, d).let { assertFalse(it.closed); assertEquals("10 to go", it.tag); assertEquals("Move 2 h", it.word) }
        assertTrue("the day before a race isn't judged", c.move(Goals.View.DAY, d.minusDays(1)).na)
        assertEquals("the morning doesn't pull the week down", "avg 11 / 12 hours", c.move(Goals.View.WEEK, d).text)
        assertTrue(c.move(Goals.View.DAY, d.minusDays(20)).na); assertEquals("1 of 3", c.moveSub(Goals.View.WEEK, d)[2].text)
    }

    @Test fun garminsNightFirst() {
        val g = SleepNights.Night(300, 760); val s = SleepNights.Night(280, 800, source = SleepNights.SLEEP_AS)
        assertEquals(g, SleepNights.choose(listOf(s, g))); assertEquals(s, SleepNights.choose(listOf(s))); assertNull(SleepNights.choose(emptyList()))
        assertEquals(400, g.wake); assertEquals(310, SleepNights.usual(listOf(g, g.copy(start = 310), g.copy(start = 500))))
        assertEquals("usual bedtime, 49 min after 22:45", SleepNights.against(334, 285)); assertEquals("usual bedtime, 1h10 before 22:45", SleepNights.against(215, 285)); assertEquals("usual bedtime", SleepNights.against(215, null))
    }

    private fun nights(last: Day) = (1L..20L).map { Day(d.minusDays(it).toString(), 50.0, 50.0, hrv = 60.0 + it % 3, rhr = 50.0 + it % 2, sleepSecs = 27000.0, breath = 14.0) } + last
    @Test fun lastNightAgainstYourUsual() {
        val n = LastNight.of(nights(Day(d.toString(), 50.0, 50.0, hrv = 48.0, rhr = 57.0, sleepSecs = 26000.0, breath = 14.1)), d)!!
        assertEquals("2 of 4 outside your usual", n.title); assertEquals("Resting HR is high and HRV is low.", n.line())
        val one = LastNight.of(nights(Day(d.toString(), 50.0, 50.0, rhr = 57.0, sleepSecs = 30000.0)), d)!!
        assertEquals("1 of 2 outside your usual", one.title); assertTrue(one.line(), one.line().endsWith("No HRV or breathing reading for last night."))
        val good = LastNight.of(nights(Day(d.toString(), 50.0, 50.0, hrv = 90.0, rhr = 40.0, sleepSecs = 34000.0)), d)!!
        assertEquals("the good side isn't outside", "All as usual", good.title); assertNull("nothing read today", LastNight.of(nights(Day(d.toString(), 1.0, 1.0)), d))
    }

    @Test fun awardsStay() {
        val mon = Goals.monday(d); val w = mon.minusWeeks(1)
        val c = Goals.Calc(Goals.Inputs(d, steps = Goals.span(w, w.plusDays(6)).associateWith { 11000 }, beds = Goals.span(w, w.plusDays(6)).associateWith { 280 }, bedGoal = 285,
            moves = (1L..5L).associate { d.minusDays(it) to day((7..18).toList()) }, order = listOf(Goals.G.STEPS)))
        val l = Awards.of(c, 300.0, 600).associateBy { it.a }
        assertTrue(l[Awards.A.STEPS]!!.earned); assertEquals("in one week", l[Awards.A.STEPS]!!.line); assertEquals("5 days in a row", l[Awards.A.HOURS]!!.line)
        assertTrue(l[Awards.A.BED]!!.earned); assertFalse(l[Awards.A.PACE]!!.earned); assertFalse("no week was read", l[Awards.A.FULL]!!.earned); assertEquals("60 min to go", l[Awards.A.SUBT]!!.line)
        val old = l[Awards.A.STEPS]!!.copy(times = 4); assertEquals("4 times", Awards.merge(old, old.copy(times = 0, last = null)).line)
    }

    @Test fun theWatchsMessages() {
        val l = WatchDay.list(WatchDay.In(run = "SubT 3x10", runMin = 60, windows = listOf(750 to 1000), gym = "gym", closes = 1320, gymLeave = 1250, bed = 1320))
        assertEquals(listOf("Run 12:30-16:40", "Run by 16:40", "Gym closes 22:00", "Bed by 22:00", "Today: SubT 3x10", "Today: gym"), l.map { it.text })
        assertEquals(690 to 910, l[0].let { it.from to it.to }); assertEquals("gone once the run no longer fits", 910 to 940, l[1].let { it.from to it.to }); assertEquals(910, l[1].glance)
        assertEquals(1290, l[3].from)
        assertEquals("a long run is called earlier", 1000 - 150, WatchDay.list(WatchDay.In(run = "Long", runMin = 120, windows = listOf(600 to 1000)))[1].from)
        assertEquals("the first to run out comes first", listOf("gym", "run"), WatchDay.list(WatchDay.In(run = "Easy", runMin = 30, windows = listOf(900 to 1200), gym = "gym", closes = 960, gymLeave = 900)).filter { it.rank == 2 }.map { it.topic }.distinct())
        assertEquals("Leave by 18:10", WatchDay.list(WatchDay.In(leaveBy = 1090)).single().text); assertEquals("00:15", WatchDay.hm(1455))
        assertEquals("Long steady", WatchDay.short("Long steady progression run")); assertEquals("SubT 3x10'", WatchDay.short("SubT 3x10′"))
    }
}
