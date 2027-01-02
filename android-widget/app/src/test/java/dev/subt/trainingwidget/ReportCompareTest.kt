package dev.subt.trainingwidget

import dev.subt.trainingwidget.Report.Kind
import dev.subt.trainingwidget.Report.M
import dev.subt.trainingwidget.Report.Span
import dev.subt.trainingwidget.ReportCompare.Cell
import dev.subt.trainingwidget.ReportCompare.Mode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

/** The one compare switch of the reports. Invented days only. */
class ReportCompareTest {
    private fun d(s: String) = LocalDate.parse(s)
    private fun act(id: String, date: String, mi: Double, min: Int, load: Int) = RunStore.Act(id, date, "Run", "Easy", mi * Fmt.M_PER_MI, min * 60, load, 0.0, 300.0, null, null, null, false, 190.0, 170.0, "${date}T07:00:00")
    private val acts = listOf(act("a", "2025-04-02", 5.0, 50, 45), act("b", "2025-04-04", 3.0, 30, 20), act("c", "2025-04-09", 6.0, 60, 90), act("m", "2025-03-05", 10.0, 100, 60))
    private val rows = (0L..61L).map { d("2025-03-01").plusDays(it) }.associate { it.toString() to RunStore.DayRow(it.toString(), if (it.monthValue == 3) 8000 else if (it.dayOfMonth <= 10) 12000 else 4000, if (it.dayOfMonth % 2 == 0) 420 * 60 else 400 * 60, 40.0, 40.0, 50, null) }
    private val book = Report.book(acts, rows, emptyMap(), emptyMap(), d("2025-05-10"))
    private fun p(date: String, load: Int, sec: Int = 3000, name: String = "Easy", type: String = "Run", m: Double = 0.0) = Report.Plan(1, d(date), name, type, load, sec, m)
    private val plan = listOf(p("2025-04-02", 50), p("2025-04-04", 40), p("2025-04-07", 60), p("2025-04-08", 80, name = "6'x6 SubT"), p("2025-04-08", 5, type = "WeightTraining"))
    private val s = Span(Kind.MONTH, d("2025-04-01"))

    @Test fun planAndGoal() {
        val c = ReportCompare(book, s, plan)
        assertEquals(10000.0, c.value(M.STEPS, Mode.PLAN)!!, 0.0); assertEquals(420.0, c.value(M.SLEEP, Mode.PLAN)!!, 0.0)
        assertEquals("every planned load", 235.0, c.value(M.LOAD, Mode.PLAN)!!, 0.0); assertEquals(1.0, c.value(M.GYM, Mode.PLAN)!!, 0.0); assertEquals(36.0, c.value(M.SUBT, Mode.PLAN)!!, 0.0)
        // no distance and no steps: your own speed of the month (14 mi in 140 min) over 200 planned minutes
        assertEquals(20.0, c.value(M.DIST, Mode.PLAN)!!, 1e-6)
        assertNull("no plan read: no made-up number", ReportCompare(book, s, null).value(M.LOAD, Mode.PLAN))
    }
    @Test fun bestAndBefore() {
        val c = ReportCompare(book, s, plan)
        assertEquals("best month", 14.0, c.value(M.DIST, Mode.BEST)!!, 1e-6); assertEquals("March", 10.0, c.value(M.DIST, Mode.BEFORE)!!, 1e-6); assertEquals(8000.0, c.value(M.STEPS, Mode.BEFORE)!!, 0.0)
    }
    @Test fun wheelCountsAgainstTheSwitch() {
        val c = ReportCompare(book, s, plan); val w = c.wheel(Mode.PLAN)
        assertEquals("45 of 50 is 90%: full. A run without a plan is full too", 2, w.count(Cell.FULL)); assertEquals(1, w.count(Cell.SHORT)); assertEquals(2, w.count(Cell.MISSED)); assertEquals(Cell.MISSED, w.cells[6])
        assertEquals(10, w.stepDays); assertEquals(15, w.sleepDays)
        val b = c.wheel(Mode.BEST); assertEquals(1, b.count(Cell.FULL)); assertEquals(0, b.count(Cell.MISSED)); assertEquals(90.0, b.run!!, 0.0)
        assertEquals("March's run was 60", 1, c.wheel(Mode.BEFORE).count(Cell.FULL))
    }
    @Test fun todayIsNotMissedYet() {
        val b = Report.book(acts, rows, emptyMap(), emptyMap(), d("2025-04-07")); assertEquals(Cell.NONE, ReportCompare(b, s, plan).wheel(Mode.PLAN).cells[6])
    }
}
