package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IssuesTest {
    private val today = LocalDate.of(2026, 3, 10)

    private fun day(d: LocalDate, garmin: Boolean = true, doubled: Boolean = false, unsure: Boolean = false) =
        StepsCheck.Day(d, 10000, 10000, 10000, mapOf("x" to 10000), 0, 0, garmin, unsure, doubled)

    private fun row(id: String, start: String, secs: Int, type: String = "Run") =
        IcuApi.ActRow(id, type, "Run", start.take(10), 50, start, secs)

    @Test fun foodOnlyWhenRemoved() {
        assertNull(Issues.food(0, today))
        val i = Issues.food(3, today)!!
        assertTrue(i.done); assertTrue(i.text.contains("3 days"))
    }

    @Test fun stepsDoubledAndLostGarmin() {
        val ok = (1L..10L).associate { today.minusDays(it).let { d -> d to day(d) } }
        assertNull(Issues.steps(ok, today, false))
        val dbl = ok + (today.minusDays(2) to day(today.minusDays(2), doubled = true))
        assertTrue(Issues.steps(dbl, today, false)!!.text.contains("counted twice"))
        val lost = ok + (1L..3L).associate { today.minusDays(it).let { d -> d to day(d, garmin = false) } }
        assertTrue(Issues.steps(lost, today, false)!!.text.contains("Garmin"))
        assertNotNull(Issues.steps(ok, today, true))
    }

    @Test fun workoutTwice() {
        val rows = listOf(row("a", "2026-03-08T07:00:00", 3600), row("b", "2026-03-08T07:03:00", 3580), row("c", "2026-03-08T18:00:00", 1800))
        val w = Issues.workouts(rows)
        assertEquals(1, w.size); assertEquals("b", w[0].activityId)
        // a run and a walk at the same time, or very different lengths: not duplicates
        assertEquals(0, Issues.workouts(listOf(row("a", "2026-03-08T07:00:00", 3600), row("b", "2026-03-08T07:00:00", 3600, "Walk"))).size)
        assertEquals(0, Issues.workouts(listOf(row("a", "2026-03-08T07:00:00", 3600), row("b", "2026-03-08T07:00:00", 1200))).size)
    }

    @Test fun dismissComesBackIgnoreDoesNot() {
        val open = Issues.Issue("s", false, "x", Issues.Target.STEPS)
        val done = Issues.Issue("f", true, "y", Issues.Target.FOOD)
        val now = 10 * Issues.AGAIN_MS
        assertEquals(2, Issues.fresh(listOf(open, done), emptySet(), emptySet(), 0, now).size)
        // shown just now: nothing again yet
        assertEquals(0, Issues.fresh(listOf(open, done), setOf("s", "f"), emptySet(), now - 1000, now).size)
        // later: the open one comes back, the done one doesn't
        assertEquals(listOf(open), Issues.fresh(listOf(open, done), setOf("s", "f"), emptySet(), now - Issues.AGAIN_MS, now))
        // ignored: never
        assertEquals(0, Issues.fresh(listOf(open), setOf("s"), setOf("s"), 0, now).size)
    }
}
