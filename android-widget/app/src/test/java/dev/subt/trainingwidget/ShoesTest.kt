package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Shoe mileage rules on invented pairs. */
class ShoesTest {
    private val d0: LocalDate = LocalDate.of(2030, 3, 1)
    private val mi = Shoes.M_PER_MI

    private fun run(k: Int, gear: String, miles: Double = 10.0, treadmill: Boolean = false) =
        Shoes.RunShoe("$gear-$k", d0.plusDays(k.toLong()), "Run $k", gear, miles * mi, treadmill)
    private fun mech(k: Int, gear: String, gct: Double, lss: Double = 11.0): MechMath.Run {
        val a = MechMath.Agg(); a.add(MechMath.M.PWR, 252.5, 600.0); a.add(MechMath.M.GCT, gct, 600.0); a.add(MechMath.M.LSS, lss, 600.0)
        return MechMath.Run("$gear-$k", d0.plusDays(k.toLong()).toString(), "Run $k", 3600, false, bins = mapOf(50 to a))
    }

    @Test fun totalIsIntervalsOwnAndEarlierMilesCountBack() {
        val p = Shoes.pairs(listOf(Shoes.Gear("g1", "Daily Pair A", 100 * mi, false)), (0 until 4).map { run(it, "g1") }).single()
        assertEquals(100.0, p.miles!!, 1e-6)
        val o = p.odometer()!!
        assertEquals(70.0, o["g1-0"]!!, 1e-6)
        assertEquals(100.0, o["g1-3"]!!, 1e-6)
        // a total below the listed runs can't be counted back
        assertNull(Shoes.pairs(listOf(Shoes.Gear("g1", "Daily Pair A", 20 * mi, false)), (0 until 4).map { run(it, "g1") }).single().odometer())
    }

    @Test fun pairsAreGroupedAndNewestFirst() {
        val p = Shoes.pairs(listOf(Shoes.Gear("g1", "Daily Pair A", 100 * mi, false), Shoes.Gear("g2", "Old Pair", 500 * mi, true), Shoes.Gear("g3", null, 50 * mi, false)),
            listOf(run(1, "g1"), run(2, "g2"), run(5, "g9871234")))
        assertEquals(listOf("g9871234", "g1"), Shoes.inUse(p).map { it.id })
        assertEquals(listOf("g2"), Shoes.retired(p).map { it.id })
        assertEquals(listOf("Unnamed shoe …g3"), Shoes.idle(p).map { it.name })
        // runs in a pair intervals.icu's list doesn't have: shown, no total made up
        val missing = p.first()
        assertEquals("Unnamed shoe …1234", missing.name)
        assertTrue(!missing.listed && missing.meters == null && missing.odometer() == null)
    }

    @Test fun changeNeedsSixRunsAndAStep() {
        fun change(n: Int, total: Double, g: (Int) -> Double, m: Shoes.Metric = Shoes.Metric.GROUND, lss: (Int) -> Double = { 11.0 }): Shoes.Change {
            val p = Shoes.pairs(listOf(Shoes.Gear("g1", "Daily Pair A", total * mi, false)), (0 until n).map { run(it, "g1") }).single()
            return Shoes.change(p, Shoes.points(p, m, (0 until n).associate { "g1-$it" to mech(it, "g1", g(it), lss(it)) }, 252.5), m)
        }
        assertEquals("too few runs yet", change(5, 50.0, { 230.0 }).text)
        assertEquals("no change", change(10, 100.0, { 230.0 + it * 0.2 }).text)
        val up = change(10, 100.0, { 225.0 + it })
        assertEquals("+5 ms since new", up.text); assertEquals(Shoes.Change.Kind.WORSE, up.kind)
        assertEquals("+5 ms since 200 mi (322 km)", change(10, 300.0, { 225.0 + it }).text)
        val spring = change(10, 100.0, { 230.0 }, Shoes.Metric.SPRING, { if (it < 5) 11.0 else 9.9 })
        assertEquals("−10% since new", spring.text); assertEquals(Shoes.Change.Kind.WORSE, spring.kind)
    }

    @Test fun pointsLeaveOutTreadmillAndRunsWithoutData() {
        val p = Shoes.pairs(listOf(Shoes.Gear("g1", "Daily Pair A", 100 * mi, false)), listOf(run(0, "g1"), run(1, "g1", treadmill = true), run(2, "g1"))).single()
        val pts = Shoes.points(p, Shoes.Metric.GROUND, mapOf("g1-0" to mech(0, "g1", 230.0), "g1-1" to mech(1, "g1", 230.0)), 252.5)
        assertEquals(listOf("g1-0"), pts.map { it.run.id })
        assertTrue(Shoes.points(p, Shoes.Metric.GROUND, emptyMap(), null).isEmpty())
    }

    @Test fun runsLineSaysWhen() {
        val p = Shoes.pairs(emptyList(), (0 until 3).map { run(it, "g1") }).single()
        assertEquals("3 runs in 5 months · last today", Shoes.runsLine(p, d0.plusDays(2)))
        assertEquals("3 runs in 5 months · last Sun", Shoes.runsLine(p, d0.plusDays(4)))
        assertEquals("3 runs in 5 months · last 3 Mar", Shoes.runsLine(p, d0.plusDays(12)))
    }

    @Test fun toldOncePerNumberAndNeverForRetired() {
        val p = Shoes.pairs(listOf(Shoes.Gear("g1", "Daily Pair A", 402 * mi, false), Shoes.Gear("g2", "Old Pair", 900 * mi, true)), emptyList())
        assertEquals(listOf("g1"), Shoes.toTell(p, mapOf("g1" to 400, "g2" to 400), emptyMap()).map { it.id })
        assertTrue(Shoes.toTell(p, mapOf("g1" to 400), mapOf("g1" to 400)).isEmpty())
        assertTrue(Shoes.toTell(p, mapOf("g1" to 450), mapOf("g1" to 400)).isEmpty())
        assertEquals(1, Shoes.toTell(p, mapOf("g1" to 401), mapOf("g1" to 400)).size)
        assertTrue(Shoes.toTell(p, emptyMap(), emptyMap()).isEmpty())
    }
}
