package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek
import java.time.LocalDate

/**
 * The newer widget parts, pure rules on made-up days and placeholder places: "→ Y% if you start by", the 14-day dots and run hours, the
 * pre-race positive-only gating, the week strip, the trip strip, the steps pace and walk nudge, and the auto-swap choice.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlanMoreTest {
    private val today = LocalDate.of(2026, 12, 17)   // a Thursday

    private fun weekdays(n: Int): List<LocalDate> = generateSequence(today.minusDays(1)) { it.minusDays(1) }
        .filter { it.dayOfWeek != DayOfWeek.SATURDAY && it.dayOfWeek != DayOfWeek.SUNDAY }.take(n).toList()

    private fun rec(d: LocalDate, start: Int?) = PlanCalc.DayRec(d, true, start)

    /** 6 missed, 4 run at 17:00, 10 run at 15:30: not started by 16:00 → 6 of 10 missed; not started by 15:00 → 6 of 20. */
    private fun history(): List<PlanCalc.DayRec> {
        val wd = weekdays(20)
        return wd.take(6).map { rec(it, null) } + wd.drop(6).take(4).map { rec(it, 17 * 60) } + wd.drop(10).map { rec(it, 15 * 60 + 30) }
    }

    // ---------------------------------------------------------------- 1 · risk → Y%

    @Test fun earlierStartLowersTheRisk() {
        val h = history()
        val startBy = 16 * 60 + 50
        val e = PlanMore.earlierStart(h, today, 14 * 60 + 10, startBy)
        assertNotNull(e); e!!
        // X: the same rule at the start-by time; Y at 15:00
        assertEquals(PlanCalc.risk(h, today, startBy, false)!!.pct, e.x.pct)
        assertEquals(15 * 60, e.atMin)
        assertEquals(PlanCalc.risk(h, today, 15 * 60, false)!!.pct, e.y.pct)
        assertEquals(51, e.x.pct)   // (6 + 4 × 0.3) / (10 + 4)
        assertEquals(30, e.y.pct)   // (6 + 4 × 0.3) / (20 + 4)
        assertTrue(e.y.pct < e.x.pct)
        assertEquals("Risk 51% → 30% if you start by 15:00", PlanMore.earlierLine(e))
        assertEquals("Start by 15:00 → 30% · streak 12 d", PlanMore.startLine(e, startBy, 12))
        assertEquals("Start by 16:50", PlanMore.startLine(null, startBy, 0))
        assertNull(PlanMore.startLine(null, null, null))
    }

    @Test fun noArrowWhenNoEarlierHourHelps() {
        val h = history()
        assertNull("15:00 has passed, 16:00 is the start-by hour itself", PlanMore.earlierStart(h, today, 15 * 60 + 10, 16 * 60 + 50))
        assertNull("start-by passed", PlanMore.earlierStart(h, today, 17 * 60, 16 * 60 + 50))
        // every day ran early or was missed: an earlier hour doesn't lower it
        val flat = weekdays(12).mapIndexed { i, d -> rec(d, if (i % 2 == 0) null else 7 * 60) }
        assertNull(PlanMore.earlierStart(flat, today, 9 * 60, 16 * 60 + 50))
        assertNull("no history", PlanMore.earlierStart(emptyList(), today, 9 * 60, 16 * 60 + 50))
    }

    // ---------------------------------------------------------------- 2 · 14-day dots and run hours

    @Test fun lastFourteenDaysAsDots() {
        val h = listOf(
            rec(today.minusDays(1), null),                                    // planned, no run
            rec(today.minusDays(2), 7 * 60),                                  // ran
            PlanCalc.DayRec(today.minusDays(4), false, 18 * 60),              // ran, nothing planned
            rec(today.minusDays(20), 7 * 60),                                 // too old for the dots
        )
        val dots = PlanMore.lastDays(h, today)
        assertEquals(14, dots.size)
        assertEquals(today.minusDays(13), dots.first().first)
        assertEquals(today to PlanMore.Dot.TODAY, dots.last())
        assertEquals(PlanMore.Dot.MISSED, dots[12].second)
        assertEquals(PlanMore.Dot.RAN, dots[11].second)
        assertEquals(PlanMore.Dot.FREE, dots[10].second)
        assertEquals(PlanMore.Dot.RAN, dots[9].second)
        assertEquals(10, dots.count { it.second == PlanMore.Dot.FREE })
    }

    @Test fun runStartHours() {
        val starts = listOf(6 * 60 + 30, 7 * 60 + 10, 7 * 60 + 40, 17 * 60 + 20, 18 * 60 + 5, 18 * 60 + 40, 12 * 60)
        val h = starts.mapIndexed { i, m -> rec(today.minusDays(i + 1L), m) } + rec(today.minusDays(30), null)
        val hours = PlanMore.startHours(h)
        assertEquals(1, hours[6]); assertEquals(2, hours[7]); assertEquals(2, hours[18]); assertEquals(1, hours[12])
        assertEquals(7, hours.sum())
        assertEquals("mostly 06–08 · 17–19", PlanMore.peakText(hours))
        assertNull(PlanMore.peakText(IntArray(24)))
    }

    @Test fun allDaysKeepsRunsWithoutAPlanOutOfTheRisk() {
        val d1 = LocalDate.of(2026, 12, 1); val d3 = LocalDate.of(2026, 12, 3)
        val list = PlanCalc.allDays(listOf(d1), listOf("2026-12-01T18:30:00", "2026-12-03T06:00:00"))
        assertEquals(2, list.size)
        assertTrue(list.first { it.date == d1 }.planned)
        assertFalse(list.first { it.date == d3 }.planned)
        assertEquals(6 * 60, list.first { it.date == d3 }.firstRunMin)
        // the risk only counts planned days
        val h = history()
        val extra = weekdays(40).drop(20).map { PlanCalc.DayRec(it, false, 7 * 60) }
        assertEquals(PlanCalc.risk(h, today, 15 * 60, false), PlanCalc.risk(h + extra, today, 15 * 60, false))
    }

    // ---------------------------------------------------------------- 5 · pre-race positive-only

    @Test fun preRaceGating() {
        assertFalse(PlanMore.positiveOnly(null as Int?))
        assertFalse(PlanMore.positiveOnly(5))
        assertTrue(PlanMore.positiveOnly(4))
        assertTrue(PlanMore.positiveOnly(1))
        assertTrue("race day", PlanMore.positiveOnly(0))
        assertFalse("after the race", PlanMore.positiveOnly(-1))
        assertTrue(PlanMore.positiveOnly(PhaseNotify.Profile.PRE_RACE))
        assertTrue(PlanMore.positiveOnly(PhaseNotify.Profile.RACE_DAY))
        assertFalse(PlanMore.positiveOnly(PhaseNotify.Profile.TAPER))
        assertFalse(PlanMore.positiveOnly(PhaseNotify.Profile.NORMAL))
        // taper on track: only when it is (fatigue at or under the top of the range, Form grey or fresh)
        assertTrue(PlanMore.taperOnTrack(eveAtl = 50.0, fatHi = 55.0, formToday = 2.0))
        assertTrue(PlanMore.taperOnTrack(55.0, 55.0, 8.0))
        assertFalse("fatigue too high", PlanMore.taperOnTrack(60.0, 55.0, 2.0))
        assertFalse("still deep in training", PlanMore.taperOnTrack(50.0, 55.0, -15.0))
        assertFalse("too fresh", PlanMore.taperOnTrack(50.0, 55.0, 30.0))
        assertFalse("unknown", PlanMore.taperOnTrack(null, 55.0, 2.0))
        assertFalse("unknown", PlanMore.taperOnTrack(50.0, null, 2.0))
        assertFalse("unknown", PlanMore.taperOnTrack(50.0, 55.0, null))
        assertEquals("Race in 3 days", PlanMore.raceIn(3))
        assertEquals("Race tomorrow", PlanMore.raceIn(1))
        assertEquals("Race day", PlanMore.raceIn(0))
        assertEquals("B race", PlanMore.raceCat("RACE_B"))
        assertEquals("A race", PlanMore.raceCat("RACE_A"))
    }

    // ---------------------------------------------------------------- 4 · week strip

    private fun w(date: LocalDate, type: String, status: WorkoutStatus, sec: Int, plannedSec: Int) =
        Workout(name = "$type session", type = type, seconds = sec, load = 0, distanceM = 0.0, status = status, date = date.toString(), plannedSeconds = plannedSec)

    @Test fun weekStripMapping() {
        val mon = LocalDate.of(2026, 12, 14)
        val week = listOf(
            w(mon, "Run", WorkoutStatus.DONE, 3540, 3600),                    // done (paired)
            w(mon.plusDays(1), "Run", WorkoutStatus.DONE, 2700, 0),           // done, not planned
            w(mon.plusDays(2), "Run", WorkoutStatus.PLANNED, 2400, 2400),     // missed
            w(mon.plusDays(3), "Run", WorkoutStatus.PLANNED, 3600, 3600),     // today, to do
            w(mon.plusDays(4), "WeightTraining", WorkoutStatus.PLANNED, 3600, 3600),   // gym only: no run
            w(mon.plusDays(5), "Run", WorkoutStatus.PLANNED, 6000, 6000),     // long run ahead
            w(mon.plusDays(6), "Run", WorkoutStatus.RACE, 0, 0),              // race
        )
        val s = PlanMore.weekStrip(week, today)
        assertEquals(7, s.size)
        assertEquals(listOf("M", "T", "W", "T", "F", "S", "S"), s.map { PlanMore.letter(it.date) })
        assertEquals(listOf(PlanMore.WeekState.DONE, PlanMore.WeekState.DONE, PlanMore.WeekState.MISSED, PlanMore.WeekState.TODO,
            PlanMore.WeekState.REST, PlanMore.WeekState.AHEAD, PlanMore.WeekState.RACE), s.map { it.state })
        assertEquals(listOf("59", "45", "40", "60", "—", "LR", "Race"), s.map { it.label })
        assertEquals(listOf(false, false, false, true, false, false, false), s.map { it.today })
        // a long run that was done reads LR too; a done run wins over a missed plan the same day
        val done = PlanMore.weekStrip(listOf(w(mon, "Run", WorkoutStatus.DONE, 5800, 6000)), today)
        assertEquals("LR", done[0].label)
        assertEquals(PlanMore.WeekState.DONE, done[0].state)
        // nothing at all: every day rest, today still marked
        assertTrue(PlanMore.weekStrip(emptyList(), today).all { it.state == PlanMore.WeekState.REST })
        assertTrue(PlanMore.weekStrip(emptyList(), today)[3].today)
    }

    // ---------------------------------------------------------------- 8 · trip strip

    private val trip = Travel.Trip(listOf(
        Travel.Stop(LocalDate.of(2026, 12, 15), LocalDate.of(2026, 12, 17), "Example City, ST", Travel.Kind.FAMILY),
        Travel.Stop(LocalDate.of(2026, 12, 18), LocalDate.of(2026, 12, 20), "Other Town, ST", Travel.Kind.ROAD, depart = "10:00", arrive = "15:40"),
        Travel.Stop(LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 23), "Third Place, ST", Travel.Kind.FLIGHT),
    ), "paste", "placeholder")

    @Test fun tripStrip() {
        val s = PlanMore.tripStrip(trip, today)
        assertEquals(listOf("Example City", "Other Town", "Third Place"), s.stops.map { it.label })
        assertEquals(listOf(3, 3, 3), s.stops.map { it.days.size })
        assertEquals(listOf(PlanMore.TripDay.DONE, PlanMore.TripDay.DONE, PlanMore.TripDay.TODAY), s.stops[0].days.map { it.second })
        assertTrue(s.stops.drop(1).flatMap { it.days }.all { it.second == PlanMore.TripDay.AHEAD })
        assertEquals(3, s.day); assertEquals(9, s.total)
        assertEquals(LocalDate.of(2026, 12, 18), s.nextMove)
        assertEquals("today: day 3 of 9 · next move Fri (drive 5h40)", PlanMore.tripLine(s))
        // the last move has no times: no length
        val later = PlanMore.tripStrip(trip, LocalDate.of(2026, 12, 20))
        assertEquals("today: day 6 of 9 · next move Mon", PlanMore.tripLine(later))
        assertEquals("today: day 9 of 9 · no more moves", PlanMore.tripLine(PlanMore.tripStrip(trip, LocalDate.of(2026, 12, 23))))
        assertNull("after the trip", PlanMore.tripLine(PlanMore.tripStrip(trip, LocalDate.of(2026, 12, 24))))
        assertEquals("EXA", PlanMore.stopLabel("Example City", 5))
        assertEquals("Example City", PlanMore.stopLabel("Example City", 20))
    }

    // ---------------------------------------------------------------- 7 · steps pace and walk nudge

    @Test fun stepsPaceAndWalkNudge() {
        val p = PlanMore.stepsPace(7000, 20_000, 13 * 60)
        assertEquals(8571, p.expected)          // 6 of 14 waking hours
        assertEquals(1571, p.behind)
        assertEquals(20, p.walkMin)             // 1571 steps at 100 a minute, up to 5 min
        assertEquals("−1.6k", PlanMore.behindText(p))
        assertEquals("20 min walk now → back on pace", PlanMore.walkText(p))
        assertEquals("~1.6k/hour left", PlanMore.perHourText(p))
        // on pace: no behind figure, no nudge, still the pace left
        val ok = PlanMore.stepsPace(9000, 20_000, 13 * 60)
        assertEquals(0, ok.behind)
        assertNull(PlanMore.behindText(ok)); assertNull(PlanMore.walkText(ok))
        assertNotNull(PlanMore.perHourText(ok))
        // a little behind (under 300): no nudge
        assertNull(PlanMore.stepsPace(8400, 20_000, 13 * 60).walkMin)
        // before 07:00 nothing is expected yet; met: nothing left
        assertEquals(0, PlanMore.stepsPace(0, 20_000, 6 * 60).expected)
        val met = PlanMore.stepsPace(21_000, 20_000, 15 * 60)
        assertNull(met.walkMin); assertNull(met.perHour)
        // after 21:00 the line is the whole target and nothing per hour is left
        assertNull(PlanMore.stepsPace(15_000, 20_000, 21 * 60 + 30).perHour)
    }

    // ---------------------------------------------------------------- 9 · auto-swap

    @Test fun autoSwapMode() {
        assertEquals(PlanMore.AutoMode.NORMAL, PlanMore.autoMode(travelling = false, moveDay = false))
        assertEquals(PlanMore.AutoMode.TRAVEL, PlanMore.autoMode(travelling = true, moveDay = false))
        assertEquals(PlanMore.AutoMode.MOVE, PlanMore.autoMode(travelling = true, moveDay = true))
        assertEquals("switched off: always normal", PlanMore.AutoMode.NORMAL, PlanMore.autoMode(true, false, autoOn = false))
        assertEquals("no trip on: normal", PlanMore.AutoMode.NORMAL, PlanMore.autoMode(false, true))
    }

    // ---------------------------------------------------------------- route line

    @Test fun routeLineParts() {
        assertEquals("shaded til 10:00", PlanMore.shadeShort(listOf(80, 80, 80, 70, 30, 20, 20, 20, 20, 20, 20, 20, 20)))
        assertEquals("shaded all day", PlanMore.shadeShort(List(13) { 90 }))
        assertNull(PlanMore.shadeShort(List(13) { -1 }))
        assertNull("little shade", PlanMore.shadeShort(List(13) { 10 }))
        assertEquals("loop 0.6 mi (1.0 km)", PlanMore.routeDist(1000.0, "loop"))
        assertEquals("1.2 mi (2.0 km) out & back", PlanMore.routeDist(1000.0, "out & back"))
        assertNull(PlanMore.routeDist(null, "loop"))
    }
}
