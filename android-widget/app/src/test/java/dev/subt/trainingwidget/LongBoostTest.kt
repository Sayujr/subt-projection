package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import kotlin.math.exp

/** Long-run boost: which evening asks, the workout-text rewrite, the figures and the learning. Plain JUnit, made-up workouts. */
class LongBoostTest {
    private val steady = """
        Warmup
        - 10m 59-64% HR (61-65%FMP)

        - 50m 60-70% HR (64-67%FMP)
        - 50m 67-73% HR (67-70%FMP)

        Cooldown
        - 10m 59-66% HR (61-65%FMP) press lap
    """.trimIndent()

    // ---------------------------------------------------------------- which day asks

    @Test fun whichDayAsks() {
        val fri = LocalDate.of(2026, 12, 25)   // a Friday
        assertEquals(LocalDate.of(2026, 12, 27) to LongBoost.Kind.SUN, LongBoost.target(fri))
        assertEquals(LocalDate.of(2026, 12, 27) to LongBoost.Kind.SUN, LongBoost.target(fri.plusDays(1)))
        assertNull("Sunday asks nothing", LongBoost.target(fri.plusDays(2)))
        assertNull("Monday asks nothing", LongBoost.target(fri.plusDays(3)))
        assertEquals(LocalDate.of(2026, 12, 30) to LongBoost.Kind.WED, LongBoost.target(fri.plusDays(4)))
        assertNull("Wednesday asks nothing", LongBoost.target(fri.plusDays(5)))
        assertNull("Thursday asks nothing", LongBoost.target(fri.plusDays(6)))
    }

    @Test fun asksOnlyUntilAnswered() {
        val fri = LocalDate.of(2026, 12, 25); val sat = fri.plusDays(1); val tue = fri.plusDays(4)
        assertTrue(LongBoost.shouldAsk(fri, hasRun = true, answered = false))
        assertTrue("Saturday asks again when Friday wasn't answered", LongBoost.shouldAsk(sat, hasRun = true, answered = false))
        assertFalse("answered (a boost or Not this week): no more asking", LongBoost.shouldAsk(sat, hasRun = true, answered = true))
        assertFalse("no long run: no question", LongBoost.shouldAsk(tue, hasRun = false, answered = false))
        assertFalse("Thursday never asks", LongBoost.shouldAsk(fri.minusDays(1), hasRun = true, answered = false))
        assertEquals("Make Sunday longer?", LongBoost.question(LongBoost.Kind.SUN))
        assertEquals("Midweek long run tomorrow?", LongBoost.question(LongBoost.Kind.WED))
        assertEquals("Tomorrow", LongBoost.whenLabel(sat, sat.plusDays(1)))
        assertEquals("Sunday", LongBoost.whenLabel(fri, fri.plusDays(2)))
    }

    @Test fun longRunNames() {
        assertTrue(LongBoost.isLongRun("120m E-Steady", "Run"))
        assertTrue(LongBoost.isLongRun("60m E-Steady", "Run"))
        assertTrue(LongBoost.isLongRun("Long run 100m", "Run"))
        assertFalse(LongBoost.isLongRun("SubT 3x10", "Run"))
        assertFalse("rides don't count", LongBoost.isLongRun("120m E-Steady", "Ride"))
    }

    // ---------------------------------------------------------------- the text

    @Test fun parsesTwoWorkBlocks() {
        val p = LongBoost.parse(steady)!!
        assertEquals(listOf(50, 50), p.workMinutes)
        assertEquals(100, p.workTotal)
        assertEquals(120, p.totalMinutes)
        assertEquals("WU 10' · 50' @ 60-70% HR · 50' @ 67-73% HR · CD 10'", LongBoost.summary(p))
    }

    @Test fun rewriteChangesOnlyTheWorkMinutes() {
        val out = LongBoost.rewrite(steady, 20)!!
        val want = """
            Warmup
            - 10m 59-64% HR (61-65%FMP)

            - 60m 60-70% HR (64-67%FMP)
            - 60m 67-73% HR (67-70%FMP)

            Cooldown
            - 10m 59-66% HR (61-65%FMP) press lap
        """.trimIndent()
        assertEquals(want, out)
        assertEquals("+10 → +5 each", "55m", LongBoost.rewrite(steady, 10)!!.lines()[3].substring(2, 5))
        assertEquals("+30 → +15 each", listOf(65, 65), LongBoost.parse(LongBoost.rewrite(steady, 30)!!)!!.workMinutes)
    }

    @Test fun rewriteKeepsNotesAndOddFormats() {
        val txt = "Keep it relaxed, fuel every 30 min\n\nWarm up\n- 15m 55-62% HR\n\n- Steady 45m 62-70% HR (64-67%FMP) relax shoulders\n- 1h 66-72% HR (67-70%FMP)\n\nCool down\n- 10m 55-62% HR\n\nNotes: drink after"
        val out = LongBoost.rewrite(txt, 20)!!
        assertEquals(
            "Keep it relaxed, fuel every 30 min\n\nWarm up\n- 15m 55-62% HR\n\n- Steady 55m 62-70% HR (64-67%FMP) relax shoulders\n- 1h10m 66-72% HR (67-70%FMP)\n\nCool down\n- 10m 55-62% HR\n\nNotes: drink after",
            out,
        )
        // Windows line ends stay
        val crlf = steady.replace("\n", "\r\n")
        assertEquals(LongBoost.rewrite(steady, 10)!!.replace("\n", "\r\n"), LongBoost.rewrite(crlf, 10))
        // primes
        assertEquals("- 40' 60-70% HR", LongBoost.rewrite("- 30' 60-70% HR\n- 30' 65-72% HR", 20)!!.lines()[0])
    }

    @Test fun refusesWhatItCantSplit() {
        assertNull("odd minutes can't split equally", LongBoost.rewrite(steady, 15))
        assertNull("zero", LongBoost.rewrite(steady, 0))
        assertNull("one work block", LongBoost.rewrite("Warmup\n- 10m 60% HR\n\n- 90m 65-70% HR\n\nCooldown\n- 10m 60% HR", 10))
        assertNull("three work blocks", LongBoost.rewrite("- 30m 65% HR\n- 30m 70% HR\n- 30m 75% HR", 10))
        assertNull("repeats", LongBoost.parse("Warmup\n- 10m 60% HR\n\n3x\n- 10m 80% HR\n- 2m 60% HR\n\n- 20m 70% HR\n- 20m 70% HR"))
        assertNull("a block by distance", LongBoost.parse("- 5km 65% HR\n- 50m 70% HR"))
        assertNull("empty", LongBoost.parse(""))
    }

    @Test fun renames() {
        assertEquals("140m E-Steady", LongBoost.renamed("120m E-Steady", 20, 120, 100))
        assertEquals("work-time names move too", "70m E-Steady", LongBoost.renamed("60m E-Steady", 10, 80, 60))
        assertNull("a number that's neither time is left alone", LongBoost.renamed("45m E-Steady", 10, 120, 100))
        assertNull("no minutes in the name", LongBoost.renamed("Sunday E-Steady", 10, 120, 100))
        assertEquals("E-Steady 130min", LongBoost.renamed("E-Steady 120min", 10, 120, 100))
    }

    // ---------------------------------------------------------------- figures

    @Test fun loadAndFitness() {
        // planned load 90 over 100 min of work: 0.9 per minute
        assertEquals(9.0, LongBoost.rawLoad(90.0, 100, 10), 1e-9)
        assertEquals(18.0, LongBoost.rawLoad(90.0, 100, 20), 1e-9)
        assertEquals(0.0, LongBoost.rawLoad(0.0, 100, 20), 1e-9)
        assertEquals(0.0, LongBoost.rawLoad(90.0, 0, 20), 1e-9)
        assertEquals(18, LongBoost.shownLoad(18.0, 1.0))
        assertEquals(20, LongBoost.shownLoad(18.0, 1.1))
        // intervals.icu's model: Δload × (1 − e^(−1/42)) ≈ Δload / 42.5
        assertEquals(18 * (1 - exp(-1.0 / 42)), LongBoost.fitnessDelta(18.0), 1e-9)
        assertEquals(18 / 42.5, LongBoost.fitnessDelta(18.0), 0.005)
        assertEquals(9.0 * 0.5 * (1 - exp(-1.0 / 42)), LongBoost.fitnessDelta(9.0, 0.5), 1e-9)
        assertEquals("load +18 · fitness +0.4", LongBoost.figures(18, LongBoost.fitnessDelta(18.0)))
        assertEquals("load +9 · fitness +0.2", LongBoost.figures(9, LongBoost.fitnessDelta(9.0)))
        assertEquals("load +27 · fitness +0.6", LongBoost.figures(27, LongBoost.fitnessDelta(27.0)))
    }

    @Test fun choicesForTheCard() {
        val o = LongBoostRun.Offer(LocalDate.of(2026, 12, 27), LongBoost.Kind.SUN, 1L, "120m E-Steady", steady, 90.0, 58.0, 0L)
        val cs = LongBoostRun.choices(o, 1.0)
        assertEquals(listOf(10, 20, 30), cs.map { it.add })
        assertEquals(listOf(9, 18, 27), cs.map { it.load })
        assertEquals("50' → 55' each", LongBoostRun.blocksLine(cs[0]))
        assertEquals("50' → 65' each", LongBoostRun.blocksLine(cs[2]))
        val uneven = LongBoostRun.Offer(LocalDate.of(2026, 12, 30), LongBoost.Kind.WED, 2L, "60m E-Steady",
            "Warmup\n- 10m 60% HR\n\n- 25m 62-70% HR\n- 35m 66-72% HR\n\nCooldown\n- 10m 60% HR", 72.0, null, 0L)
        assertEquals("25' + 35' → 30' + 40'", LongBoostRun.blocksLine(LongBoostRun.choices(uneven, 1.0)[0]))
    }

    @Test fun learnLine() {
        assertEquals("Load +18 (real +20) · Fitness +0.4 (real +0.4)", LongBoost.learnLine(18, 20, 0.42, 0.44))
        assertEquals("Load +18 · Fitness +0.4", LongBoost.learnLine(18, null, 0.42, null))
        assertEquals("Load +18 (real −2) · Fitness +0.4", LongBoost.learnLine(18, -2, 0.42, null))
    }

    // ---------------------------------------------------------------- learning

    @Test fun runningAverage() {
        assertEquals(1.0, LongBoost.average(emptyList()), 1e-9)
        val r1 = LongBoost.ratio(18.0, 20.0)!!
        assertEquals(20.0 / 18.0, r1, 1e-9)
        var h = LongBoost.addRatio(emptyList(), r1)
        h = LongBoost.addRatio(h, LongBoost.ratio(9.0, 9.0)!!)
        assertEquals((20.0 / 18.0 + 1.0) / 2, LongBoost.average(h), 1e-9)
        // the next +20 figure is tuned by the average
        assertEquals(19, LongBoost.shownLoad(18.0, LongBoost.average(h)))
        // only the newest KEEP are kept
        var long = emptyList<Double>()
        repeat(12) { long = LongBoost.addRatio(long, if (it < 4) 2.0 else 1.0) }
        assertEquals(LongBoost.KEEP, long.size)
        assertEquals(1.0, LongBoost.average(long), 1e-9)
        // outliers are clamped, nothing judged from tiny figures
        assertEquals(2.0, LongBoost.ratio(10.0, 80.0)!!, 1e-9)
        assertNull(LongBoost.ratio(1.0, 5.0))
        assertNull(LongBoost.ratio(10.0, 0.0))
        // stored and read back
        val back = LongBoost.decode(LongBoost.encode(h))
        assertEquals(h.size, back.size)
        for (i in h.indices) assertEquals(h[i], back[i], 1e-4)
        assertEquals(emptyList<Double>(), LongBoost.decode(null))
    }

    @Test fun sundayAndWednesdayLearnApart() {
        assertNotNull(LongBoost.Kind.valueOf("SUN")); assertNotNull(LongBoost.Kind.valueOf("WED"))
        assertTrue(LongBoost.Kind.SUN != LongBoost.Kind.WED)
    }
}
