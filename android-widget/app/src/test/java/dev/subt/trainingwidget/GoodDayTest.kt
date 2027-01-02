package dev.subt.trainingwidget

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.time.LocalDate

/** "Good day for a PB?". Invented tests, loads and dates. */
class GoodDayTest {
    private val today = LocalDate.of(2025, 3, 3); private val test = LocalDate.of(2025, 3, 15); private val next = LocalDate.of(2025, 4, 12)
    private var was = false
    @Before fun pct() { was = FormCalc.percent; FormCalc.percent = true }
    @After fun back() { FormCalc.percent = was }

    private fun p(form: Double, y: Double) = GoodDay.Past(today, form, y, "x$y")
    @Test fun verdict() {
        val l = listOf(p(9.0, 1300.0), p(2.0, 1320.0), p(5.0, 1330.0), p(-29.0, 1450.0)); val top = GoodDay.best(l, true)
        assertEquals("+2% to +9%", GoodDay.span(top)); assertEquals(0.0, GoodDay.freshFrom(top), 0.0)
        assertEquals(GoodDay.Say.TIRED, GoodDay.say(-10.0, 0.0)); assertEquals(GoodDay.Say.CLOSE, GoodDay.say(-4.0, 0.0)); assertEquals(GoodDay.Say.YES, GoodDay.say(0.0, 0.0))
        assertEquals("your own bests can lower the line, not under −5", -5.0, GoodDay.freshFrom(listOf(p(-12.0, 1.0), p(1.0, 2.0), p(3.0, 3.0))), 0.0)
        assertEquals("most watts first for a CP test", 1450.0, GoodDay.best(l, false)[0].y, 0.0)
    }
    @Test fun pastTestsUseTheEveningBefore() {
        val act = RunStore.Act("t", "2025-02-08", "Run", "5K TT", 5000.0, 1300, 70, 0.0, 300.0, null, null, null, false, 190.0, 170.0, "2025-02-08T07:00:00")
        val days = mapOf("2025-02-07" to RunStore.DayRow("2025-02-07", null, null, 50.0, 47.0, null, null), "2025-02-08" to RunStore.DayRow("2025-02-08", null, null, 51.0, 60.0, null, null))
        val r = Tests.results(listOf(act), mapOf("t" to RunStore.Laps(listOf(SubtTarget.Lap(1300, 5000.0 / 1300, 310.0, 175.0, "WORK")), null, 0L)), "2025-01-01", "2025-03-01")
        val l = GoodDay.past(TestData.plan("5K TT", test), r, days); assertEquals(1, l.size); assertEquals(6.0, l[0].form, 1e-9); assertEquals(1300.0, l[0].y, 1.0)
    }

    private var id = 1L
    private fun run(d: LocalDate, name: String, min: Int, load: Double, desc: String? = null) = BuildKit.Item(id++, d, name, "Run", min, load, desc)
    private val items = (1L..50L).map { today.plusDays(it) }.flatMap { d -> when { d == test || d == next -> listOf(run(d, "5K TT", 40, 60.0)); d.dayOfWeek.value in listOf(2, 4) -> listOf(run(d, "6'x6 SubT", 75, 85.0)); else -> listOf(run(d, "60m Easy", 60, 40.0)) } } +
        listOf(run(test.minusDays(5), "Easy run (double)", 40, 22.0, "Added by Training Today (build-out double)"), run(test.minusDays(4), "Easy run (double)", 40, 22.0, "mine"))
    private val snap: Snapshot get() { var c = 45.0; var a = 52.0; val by = items.groupBy { it.date }.mapValues { (_, l) -> l.sumOf { it.load!! } }
        return Snapshot(0L, today.toString(), listOf(Day(today.toString(), c, a, load = 40.0)), emptyList(), proj = (1L..50L).map { k -> val d = today.plusDays(k); val l = by[d] ?: 0.0; c += (l - c) * LoadModel.K_FITNESS; a += (l - a) * LoadModel.K_FATIGUE; Day(d.toString(), c, a) }) }

    @Test fun lighterWeekTouchesOnlyWhatItSays() {
        val l = GoodDay.lighter(items, test, today, 0.5); assertEquals(listOf(test.minusDays(5), test.minusDays(2)), l.map { it.item.date })
        assertTrue("the app's double goes, yours stays", l[0].drop && l[0].item.appAdded); assertEquals(-22.0, l[0].load, 0.0); assertEquals("SubT becomes 40m easy", 20.0 - 85.0, l[1].load, 0.0)
    }
    @Test fun optionsInWords() {
        val o = GoodDay.options(snap, TestData.plan("5K TT", test), items, today, 0.5, -5.0); val plan = o.first { it.date == test && it.cuts.isEmpty() }; val lite = o.first { it.date == test && it.cuts.isNotEmpty() }
        assertEquals("Nothing changes", plan.sub); assertTrue(lite.form > plan.form + 5); assertTrue(lite.fitness < plan.fitness)
        assertTrue("moving the test only", o.any { it.moved && it.date == test.plusDays(7) }); assertTrue("the next test like it", o.any { it.date == next }); assertEquals("the best is on top, once", 4, o.size); assertTrue(o.count { it.best } <= 1)
        assertTrue("no percentages of chance", o.none { "%" in it.sub })
    }
}
