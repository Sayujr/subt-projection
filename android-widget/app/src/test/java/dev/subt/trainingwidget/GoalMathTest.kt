package dev.subt.trainingwidget

import dev.subt.trainingwidget.GoalMath.State
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class GoalMathTest {
    private val d = LocalDate.of(2030, 1, 1)

    @Test fun aSignalIsOnPaceBehindStalledOrThere() {
        val s = GoalMath.Signal("SubT pace", 4.80, 4.50, true, 0.05)
        assertEquals(State.ON, s.state(8.0)); assertEquals(State.BEHIND, s.state(4.0)); assertEquals(6.0, s.arrives()!!, 1e-6); assertEquals(0.03, s.needed(10.0), 1e-9)
        assertEquals(State.STALLED, GoalMath.Signal("CP", 300.0, 330.0, false, 9.0, d).state(10.0)); assertNull(GoalMath.Signal("CP", 300.0, 330.0, false, 9.0, d).arrives())
        assertEquals(State.UNKNOWN, GoalMath.Signal("5K", 1300.0, 1128.0, true, null).state(10.0))
        assertEquals(State.THERE, GoalMath.Signal("CP", 331.0, 330.0, false, null).state(1.0))
        assertNull("getting slower never arrives", GoalMath.Signal("5K", 1300.0, 1128.0, true, -4.0).arrives())
        assertEquals("2 of 4 on pace", GoalMath.score(listOf(State.ON, State.THERE, State.BEHIND, State.STALLED)))
    }

    @Test fun slopeNeedsFourWeeksAndTwoResults() {
        assertNull(GoalMath.slope(listOf(d to 1.0))); assertNull(GoalMath.slope(listOf(d to 1.0, d.plusDays(20) to 2.0)))
        assertEquals(3.044, GoalMath.slope(listOf(d to 300.0, d.plusDays(30) to 303.0, d.plusDays(60) to 306.0))!!, 0.01)
    }

    @Test fun cpIsStalledEightWeeksAfterItsLastHigh() {
        val up = listOf(d to 300.0, d.plusDays(10) to 305.0, d.plusDays(40) to 305.0)
        assertNull(GoalMath.stalled(up, d.plusDays(65))); assertEquals(d.plusDays(10), GoalMath.stalled(up, d.plusDays(66)))
        assertNull(GoalMath.stalled(up + (d.plusDays(60) to 308.0), d.plusDays(70)))
    }

    @Test fun theLineIsStraightAndStaysInsideItsEnds() {
        val l = GoalMath.Line(d, 5.0, d.plusDays(100), 4.5)
        assertEquals(5.0, l.at(d), 1e-9); assertEquals(4.75, l.at(d.plusDays(50)), 1e-9); assertEquals(4.5, l.at(d.plusDays(300)), 1e-9); assertEquals(5.0, l.at(d.minusDays(5)), 1e-9)
        assertEquals("already faster", 4.5, GoalMath.Line(d, 4.4, d.plusDays(100), 4.5).at(d), 1e-9)
    }

    private fun rep(id: String, on: LocalDate, sec: Int, pace: Double, hr: Double = 160.0, w: Double = 285.0) = SubtRep(id, on.toString(), "${sec / 60}'x3", 0, sec, pace, hr, hr + 5, w)

    @Test fun aSessionIsComparedWithTheSameLengthAndItsOwnDaysCp() {
        val day = d.plusDays(40)
        val reps = List(3) { rep("now", day, 360, 4.70, 158.0, 288.0) } + List(3) { rep("old", day.minusDays(7), 360, 4.80, 160.0, 285.0) } + List(3) { rep("short", day.minusDays(3), 180, 4.50) } + List(3) { rep("ages", day.minusDays(60), 360, 5.2) }
        val s = GoalMath.session(reps, "now") { if (it == "now") 320.0 else 300.0 }!!
        assertEquals(6, s.minutes); assertEquals(4.70, s.run.pace, 1e-9); assertEquals(0.90, s.run.share!!, 1e-9); assertEquals(0.95, s.before!!.share!!, 1e-9); assertEquals(4.80, s.before!!.pace, 1e-9)
        assertEquals("Faster at the same effort, heart rate no higher: real progress.", GoalMath.verdict(s))
        assertNull(GoalMath.session(reps, "nothing") { null })
        assertNull("no CP that day: no share", GoalMath.session(reps, "now") { null }!!.run.share)
    }

    @Test fun aheadOrBehindReadsPlainly() {
        val to = LocalDate.of(2030, 11, 3)
        assertEquals("2 s/mi ahead of the Nov 2030 line", GoalMath.aheadText(2 / Fmt.KM_PER_MI, to)); assertEquals("5 s/mi behind the Nov 2030 line", GoalMath.aheadText(-5 / Fmt.KM_PER_MI, to)); assertEquals("On the Nov 2030 line", GoalMath.aheadText(0.1, to))
        val s = GoalMath.Session(d.plusDays(50), 6, GoalMath.Side(4.70, null, null), null, 0.0)
        assertEquals(3.0, s.ahead(GoalMath.Line(d, 5.0, d.plusDays(100), 4.5)), 1e-6)
        val (t, b) = GoalNotify.subtText(s, listOf(GoalMath.Line(d, 5.0, to, 4.5)), 46)
        assertTrue(t, t.startsWith("SubT done: ") && t.endsWith("the Nov 2030 line")); assertEquals("6' reps at 7:34 /mi. 46 min of SubT left this week.", b)
    }

    @Test fun aFiveKIsToldAgainstTheLastOneAndTheSubThreeLevel() {
        assertEquals("5K 24:30: 23 s faster than last time" to "Sub-3 level is 18:48. Likely sub-3: Nov 2030.", GoalNotify.testText(1470.0, 1493.0, 1128.0, LocalDate.of(2030, 11, 1)))
        assertEquals("5K 24:30: 1:30 slower than last time", GoalNotify.testText(1470.0, 1380.0, 1128.0, null).first); assertEquals("5K 24:30", GoalNotify.testText(1470.0, null, 1128.0, null).first)
    }

    @Test fun weeksAreTheLastFourFullOnes() {
        val mon = LocalDate.of(2030, 1, 7)   // a Monday
        val days = (0L until 40L).associate { mon.minusDays(it) to 10.0 }
        assertEquals(70.0, GoalMath.weekly(days, mon.plusDays(2)), 1e-9)
    }
}
