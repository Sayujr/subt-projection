package dev.subt.trainingwidget

import dev.subt.trainingwidget.Report.Kind
import dev.subt.trainingwidget.Report.M
import dev.subt.trainingwidget.Report.Span
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Invented days only. */
class ReportTest {
    private fun d(s: String) = LocalDate.parse(s)
    private fun act(id: String, date: String, name: String, mi: Double, min: Int, load: Int, type: String = "Run", event: Long? = null) =
        RunStore.Act(id, date, type, name, mi * Fmt.M_PER_MI, min * 60, load, 0.0, 300.0, null, event, null, false, 190.0, 170.0, "${date}T07:00:00")

    @Test fun periodsAndNames() {
        assertEquals("Q3 2025", Report.span(Kind.QUARTER, d("2025-08-20")).title); assertEquals(d("2025-09-30"), Report.span(Kind.QUARTER, d("2025-08-20")).to)
        assertEquals("Second half of 2025", Report.span(Kind.HALF, d("2025-08-20")).title); assertEquals("2024", Report.span(Kind.YEAR, d("2025-08-20")).move(-1).title)
        assertEquals("February 2024", Report.span(Kind.MONTH, d("2024-02-29")).title); assertEquals(29, Report.span(Kind.MONTH, d("2024-02-29")).days)
        // the month before until the 5th, then this month
        assertEquals("May 2025", Report.opensOn(d("2025-06-05")).title); assertEquals("June 2025", Report.opensOn(d("2025-06-06")).title)
    }

    private val acts = listOf(act("a", "2025-04-02", "Easy", 5.0, 45, 40), act("b", "2025-04-10", "6'x4 SubT Repeats", 8.0, 64, 80), act("c", "2025-04-20", "Long", 14.0, 120, 120), act("w", "2025-04-21", "Walk", 2.0, 40, 5, "Walk"),
        act("e", "2025-03-05", "Easy", 6.0, 54, 50), act("f", "2025-03-12", "6'x4 SubT Repeats", 6.0, 50, 60))
    private val rows = (0L..60L).map { d("2025-03-01").plusDays(it) }.associate { x -> x.toString() to RunStore.DayRow(x.toString(), if (x.monthValue == 3) 8000 else 11000, if (x.monthValue == 3) 7 * 3600 else 6 * 3600, 40.0 + minOf(x.dayOfYear, 110) / 10.0, null, 50, null) }
    private fun book(today: String = "2025-05-20", subt: Map<String, Double> = mapOf("b" to 24.0, "f" to 12.0)) = Report.book(acts, rows, subt, mapOf(d("2025-04-03") to 1, d("2025-04-04") to 2), d(today))

    @Test fun valuesOfAMonth() {
        val b = book(); val s = Span(Kind.MONTH, d("2025-04-01"))
        assertEquals(27.0, b.value(M.DIST, s)!!, 1e-6); assertEquals(3.0, b.value(M.RUNS, s)!!, 0.0); assertEquals(1.0, b.value(M.LONG, s)!!, 0.0); assertEquals(24.0, b.value(M.SUBT, s)!!, 0.0)
        assertEquals("walks count in the load, not in the runs", 245.0, b.value(M.LOAD, s)!!, 0.0); assertEquals(2.0, b.value(M.GYM, s)!!, 0.0); assertEquals(11000.0, b.value(M.STEPS, s)!!, 0.0); assertEquals(360.0, b.value(M.SLEEP, s)!!, 0.0)
        assertNull("before the first day on the phone", b.value(M.DIST, Span(Kind.MONTH, d("2025-02-01"))))
        assertNull("a SubT run not read yet leaves SubT open", book(subt = mapOf("b" to 24.0)).value(M.SUBT, Span(Kind.MONTH, d("2025-03-01"))))
    }

    @Test fun inShortSaysWhatMoved() {
        val b = book(); val l = Report.short(b, Span(Kind.MONTH, d("2025-04-01")))
        assertEquals(listOf(Report.Tone.WELL, Report.Tone.SLIPPED, Report.Tone.WHY), l.map { it.tone }); assertEquals(M.SLEEP, l[1].m)
        assertEquals("Sleep fell to 6h00 a night, from 7h00 in March.", l[1].bold + l[1].text); assertTrue(l[0].m in listOf(M.DIST, M.SUBT, M.GYM, M.LONG, M.LOAD))
        val c = Report.changes(b, Span(Kind.MONTH, d("2025-04-01"))).first { it.m == M.SUBT }; assertEquals("SubT time doubled to 24m, from 12m in March.", Report.sentence(c, Report.Against(d("2025-03-01"), d("2025-03-31"), "March")).let { it.first + it.second })
    }

    @Test fun aRunningMonthIsHeldAgainstTheSameDays() {
        val b = book("2025-04-10"); val a = Report.against(b, Span(Kind.MONTH, d("2025-04-01")))
        assertEquals(d("2025-03-10"), a.to); assertEquals("1 Mar to 10 Mar", a.name)
        assertEquals("March", Report.against(book(), Span(Kind.MONTH, d("2025-04-01"))).name)
        val jan = Report.book(acts, rows, emptyMap(), emptyMap(), d("2026-02-10")); assertEquals("December 2025", Report.against(jan, Span(Kind.MONTH, d("2026-01-01"))).name)
    }

    @Test fun fitnessPeakAndWhatFollowed() {
        val r = (1..30).associate { i -> "2025-06-%02d".format(i).let { it to RunStore.DayRow(it, null, null, if (i <= 20) 40.0 + i else 60.0 - (i - 20), null, null, null) } }
        val b = Report.book(listOf(act("x", "2025-06-23", "Easy", 5.0, 45, 40), act("y", "2025-06-27", "Easy", 5.0, 45, 40)), r, emptyMap(), emptyMap(), d("2025-07-10"))
        val b2 = Report.Book(b.days, d("2025-06-01"), b.today)
        val w = Report.why(b2, Span(Kind.MONTH, d("2025-06-01")))!!; assertEquals("Why Fitness dipped", w.head); assertEquals("Fitness peaked at 60 on 20 Jun, then 2 runs in 10 days took it to 50.", w.bold + w.text)
    }

    @Test fun plannedRunsCountOnlyWhenPaired() {
        val p = listOf(Report.Plan(1, d("2025-04-02"), "Easy", "Run", 40), Report.Plan(2, d("2025-04-05"), "Easy", "Run", 50), Report.Plan(3, d("2025-04-06"), "Gym", "WeightTraining", 30), Report.Plan(4, d("2025-04-28"), "Later", "Run", 50))
        val x = Report.done(p, acts.map { if (it.id == "a") it.copy(eventId = 1) else it }, Span(Kind.MONTH, d("2025-04-01")), d("2025-04-15"))
        assertEquals(1, x.runs); assertEquals(2, x.of); assertEquals(90, x.ofLoad); assertEquals(listOf(2L), x.missed.map { it.id })
    }

    @Test fun weeksAndStreaks() {
        val b = book(); val w = Report.weeks(b, Span(Kind.QUARTER, d("2025-04-01"))); assertTrue(w.all { it.first.dayOfWeek.value == 1 }); assertEquals(d("2025-03-31"), w.first().first)
        val s = Report.streaks(listOf(1, 2, 3, 5, 6).map { Report.Day(d("2025-04-0$it"), runs = 1) } .let { l -> (1..6).map { i -> l.firstOrNull { it.date.dayOfMonth == i } ?: Report.Day(d("2025-04-0$i")) } }) { it.runs > 0 }
        assertEquals(listOf(3, 2), s.map { it.n })
    }

    @Test fun noticeUntilTheFifthOrOpened() {
        val f = listOf(Report.Finding(Report.Tone.WELL, "Went well", M.DIST, "Distance", " rose."), Report.Finding(Report.Tone.SLIPPED, "Slipped", M.SLEEP, "Sleep", " fell."), Report.Finding(Report.Tone.WHY, "Why", M.CTL, "Fitness", " held."))
        fun due(day: String, min: Int, opened: String? = null) = ReportNotice.due(d(day), min, 570, opened, f)
        assertNull("before 20:00", due("2025-04-30", 1199)); assertEquals("Your April report is ready", due("2025-04-30", 1200)!!.title); assertEquals("Distance rose. Sleep fell.", due("2025-04-30", 1200)!!.text)
        assertNull("before the time set", due("2025-05-02", 569)); assertEquals("April: final numbers", due("2025-05-01", 570)!!.title)
        val texts = (2..5).map { due("2025-05-0$it", 600)!!.text }; assertEquals("each morning another finding", 3, texts.toSet().size); assertEquals("April: not opened yet", due("2025-05-03", 600)!!.title)
        assertNull("the 5th is the last day", due("2025-05-06", 600)); assertNull("opened", due("2025-05-03", 600, "2025-04")); assertNotNull("an older one opened", due("2025-05-03", 600, "2025-03"))
        assertEquals("Your June, Q2 and half-year reports are ready", due("2025-06-30", 1200)!!.title); assertEquals("December, Q4, half-year and 2025", ReportNotice.name(Span(Kind.MONTH, d("2025-12-01"))))
        assertEquals(5, (1..5).map { k -> due("2025-05-0$k", 600)!!.key }.distinct().count())
    }

    @Test fun sessionsAreHeldAgainstTheirOwnTarget() {
        fun s(rep: Int, lo: Double, hi: Double, w: Double, dev: Double) = RunStore.Laps(emptyList(), SubtTarget.Score(24.0, 4, true, false, lo, hi, w, rep, dev), 0)
        val a = mapOf("b" to acts[1], "f" to acts[5]); val l = Report.sessions(a, mapOf("b" to s(360, 270.0, 280.0, 266.0, -4.0), "f" to s(245, 250.0, 260.0, 255.0, 0.0)), d("2025-03-01"), d("2025-04-30"))
        assertEquals(listOf("f", "b"), l.map { it.act.id }); assertEquals(6, Report.rep(l[1])); assertNull("a cut-short rep has no panel", Report.rep(l[0])); assertEquals("4.0 W under", Report.off(l[1].dev)); assertEquals("inside", Report.off(0.2))
        assertFalse(l.any { it.lo == 300.0 })
    }
}
