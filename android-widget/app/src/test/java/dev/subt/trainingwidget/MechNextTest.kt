package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import dev.subt.trainingwidget.MechMath.M
import dev.subt.trainingwidget.MechNext.Step

/** Mechanics extras: power-adjusted ground time, marked strides and hill sprints, the long-run filter, shoe names, quadrants by month (made-up numbers only). */
class MechNextTest {
    private fun streams(n: Int, power: (Int) -> Double, gct: (Int) -> Double?, grade: (Int) -> Double? = { 0.0 }) = MechMath.Streams(
        time = (0 until n).map { it.toDouble() }, watts = (0 until n).map { power(it) }, cad = List(n) { 180.0 }, speed = List(n) { 3.5 },
        grade = (0 until n).map { grade(it) }, gct = (0 until n).map { gct(it) }, vo = List(n) { 8.0 }, lss = List(n) { 10.0 },
        fp = List(n) { 60.0 }, ilr = List(n) { 70.0 },
    )

    // ------------------------------------------------------------ power-adjusted ground time

    @Test fun fitFindsTheSlope() {
        val x = listOf(230.0, 240.0, 250.0, 260.0, 270.0); val y = x.map { 400 - 0.6 * it }
        val (b, a) = MechNext.fit(x, y, List(5) { 1.0 })!!
        assertEquals(-0.6, b, 1e-9); assertEquals(400.0, a, 1e-9)
        assertNull("no spread in power: no slope", MechNext.fit(listOf(250.0, 251.0), listOf(240.0, 239.0), listOf(1.0, 1.0)))
    }

    @Test fun groundTimeIsAdjustedForPowerSoTheLineHasNoGaps() {
        // power swings 230/270 W every 30 s; ground time follows it at −0.5 ms per W around 240 ms at 250 W
        val n = 3600
        val p: (Int) -> Double = { i -> if ((i / 30) % 2 == 0) 230.0 else 270.0 }
        val s = streams(n, p, { i -> 240.0 - 0.5 * (p(i) - 250.0) })
        val (mins, ref, slope) = MechNext.adjustedMinutes(s)
        assertEquals(-0.5, slope, 1e-6)
        assertNotNull(ref)
        // every minute is there and flat once adjusted to the reference power
        val full = mins.take(60)
        assertTrue(full.all { it != null })
        val r = ref!!
        full.forEach { assertEquals(240.0 - 0.5 * (r - 250.0), it!!, 1e-6) }
    }

    @Test fun shortGapsAreFilledLongOnesStay() {
        val v = listOf(1.0, null, null, 4.0, null, null, null, null, null, null, 11.0, null)
        val f = MechNext.fillGaps(v, 5)
        assertEquals(2.0, f[1]!!, 1e-9); assertEquals(3.0, f[2]!!, 1e-9)
        assertNull("6 missing minutes stay missing", f[5])
        assertNull("trailing gap stays", f[11])
    }

    @Test fun hillsAreLeftOutWhereTheSlopeIsKnownAndFilledIn() {
        val n = 1800
        // minute 20 is uphill: its ground time is ignored and the minute filled in from its neighbours
        val s = streams(n, { 250.0 }, { i -> if (i / 60 == 20) 400.0 else 240.0 }, grade = { i -> if (i / 60 == 20) 6.0 else 0.0 })
        val mins = MechNext.adjustedMinutes(s).first
        assertEquals(240.0, mins[20]!!, 1e-9)
    }

    // ------------------------------------------------------------ strides, hill sprints, interval sessions

    @Test fun stridesAreMarkedStepsOfThirtySecondsOrLess() {
        val doc = listOf(Step(900, "Warm up", warm = true), Step(20, "Stride", inRepeat = true, reps = 6), Step(40, "easy", inRepeat = true, reps = 6), Step(600, "Cool down", cool = true))
        assertEquals(6, MechNext.marks(doc, emptyList(), false).strides)
        // intervals: only those marked WORK count
        val laps = listOf(Step(25, "", work = true, fromLaps = true), Step(25, "", work = null, fromLaps = true), Step(30, "", work = true, fromLaps = true), Step(45, "", work = true, fromLaps = true))
        assertEquals(2, MechNext.marks(emptyList(), laps, false).strides)
        // a warm-up of 20 s, or a 20 s recovery, is not a stride
        assertFalse(MechNext.isStrideStep(Step(20, "", warm = true)))
        assertFalse(MechNext.isStrideStep(Step(20, "recovery jog")))
    }

    @Test fun hillSprintsAreStepsOfAboutAMinuteNamedHill() {
        val doc = listOf(Step(60, "Hill sprint", inRepeat = true, reps = 8), Step(90, "walk down", inRepeat = true, reps = 8))
        val m = MechNext.marks(doc, emptyList(), false)
        assertEquals(8, m.hills)
        assertTrue("a repeat of 1-min work steps is an interval session", m.structured)
        // laps of 60 s in a run named "Hills": counted from the name
        val laps = listOf(Step(60, "", work = true, fromLaps = true), Step(62, "", work = true, fromLaps = true), Step(120, "", work = false, fromLaps = true))
        assertEquals(2, MechNext.marks(emptyList(), laps, true).hills)
        assertEquals(0, MechNext.marks(emptyList(), laps, false).hills)
        assertFalse(MechNext.isHillStep(Step(150, "Hill"), true))
    }

    @Test fun longRunsAreSteadyAndSeventyFiveMinutesOrMore() {
        assertTrue(MechNext.isSteadyLong(5400, "Sunday long", false))
        assertFalse(MechNext.isSteadyLong(4400, "Sunday long", false))
        assertFalse("interval session", MechNext.isSteadyLong(5400, "Sunday long", true))
        for (n in listOf("3'x10 SubT", "6'x6", "5x1k", "Hill repeats", "TT 5k", "Turkey Trot race", "CP test")) assertFalse(n, MechNext.isSteadyLong(6000, n, false))
        assertTrue(MechNext.isSteadyLong(6000, "Long run + 6 strides", false))
        // strides at the end of a long run don't make it an interval session
        assertFalse(MechNext.structuredPlan(listOf(Step(5400, "Long"), Step(20, "Stride", inRepeat = true, reps = 6), Step(40, "easy", inRepeat = true, reps = 6))))
        // three 10-min work intervals with recoveries do
        val laps = listOf(600, 120, 600, 120, 600).mapIndexed { i, s -> Step(s, "", work = i % 2 == 0, fromLaps = true) }
        assertTrue(MechNext.structuredLaps(laps))
    }

    @Test fun lastLongTakesTheLastSixSteadyLongRuns() {
        val gm = List(100) { 240.0 }
        val runs = (1..9).map { k -> MechMath.Run("r$k", LocalDate.of(2026, 11, k).toString(), if (k == 9) "3'x10" else "Long", 6000, false, gctMin = gm) } +
            MechMath.Run("short", "2026-11-20", "Easy", 3000, false, gctMin = gm) +
            MechMath.Run("int", "2026-11-21", "Long", 6000, false, gctMin = gm, structured = true)
        val l = MechNext.lastLong(runs)
        assertEquals(listOf("r3", "r4", "r5", "r6", "r7", "r8"), l.map { it.id })
    }

    // ------------------------------------------------------------ shoes

    @Test fun shoeNamesComeFromTheGearList() {
        val gear = listOf(MechNext.Gear("g1", "Trail shoe A", "Shoes", 523000.0, false), MechNext.Gear("g2", null, "Shoes", null, false), MechNext.Gear("g3", "null", null, 0.0, true))
        val names = MechNext.gearNames(gear)
        assertEquals(mapOf("g1" to "Trail shoe A"), names)
        assertEquals(523.0, MechNext.gearKm(gear)["g1"]!!, 1e-9)
        assertEquals("Trail shoe A", MechNext.shoeName("g1", "null", names))
        assertEquals("Road shoe", MechNext.shoeName("g1", "Road shoe", names))
        assertEquals(MechNext.UNNAMED_SHOE, MechNext.shoeName("g2", null, names))
        assertEquals(MechNext.UNNAMED_SHOE, MechNext.shoeName("g3", " ", names))
        val runs = (1..3).map { MechMath.Run("r$it", "2026-11-0$it", "Easy", 3600, false, gearId = "g1", gearName = null) }
        assertEquals("Trail shoe A", MechMath.shoes(runs, 250.0, names).single().name)
    }

    // ------------------------------------------------------------ quadrants, texts

    @Test fun quadrantsSplitByMonth() {
        val today = LocalDate.of(2026, 12, 20)
        val pts = listOf(LocalDate.of(2026, 10, 3) to MechMath.Quad.STIFF_LOW, LocalDate.of(2026, 10, 9) to MechMath.Quad.SOFT_HIGH,
            LocalDate.of(2026, 10, 12) to MechMath.Quad.SOFT_HIGH, LocalDate.of(2026, 10, 30) to MechMath.Quad.SOFT_LOW,
            LocalDate.of(2026, 12, 1) to MechMath.Quad.STIFF_LOW, LocalDate.of(2026, 12, 5) to MechMath.Quad.SOFT_HIGH,
            LocalDate.of(2026, 9, 30) to MechMath.Quad.STIFF_LOW)
        val m = MechNext.quadMonths(pts, today)
        assertEquals(listOf(YearMonth.of(2026, 10), YearMonth.of(2026, 11), YearMonth.of(2026, 12)), m.map { it.first })
        assertEquals(2, m[0].second[MechMath.Quad.SOFT_HIGH]); assertEquals(0, m[1].second.values.sum()); assertEquals(1, m[2].second[MechMath.Quad.STIFF_LOW])
        assertEquals("Springy, smooth: 25% → 50% since October", MechNext.quadTakeaway(m))
        assertNull(MechNext.quadTakeaway(m.take(2)))
    }

    @Test fun trailIsWeeklyAverages() {
        val mon = LocalDate.of(2026, 12, 14)
        fun r(id: String, d: LocalDate, lss: Double, fp: Double): MechMath.Run {
            val a = MechMath.Agg(); a.add(M.PWR, 252.5, 600.0); a.add(M.LSS, lss, 600.0); a.add(M.FPR, fp, 600.0)
            return MechMath.Run(id, d.toString(), id, 3600, false, bins = mapOf(50 to a), hasStryd = true)
        }
        val runs = listOf(r("a", mon, 10.0, 30.0), r("b", mon.plusDays(2), 12.0, 32.0), r("c", mon.minusDays(7), 11.0, 31.0))
        val t = MechNext.trail(runs, 252.5, mon.plusDays(3))
        assertEquals(2, t.size)
        assertEquals(mon, t.last().first); assertEquals(11.0, t.last().second, 1e-9); assertEquals(31.0, t.last().third, 1e-9)
    }

    @Test fun formPowerRatioReadsIntervalsIcusStreamFirst() {
        val a = MechMath.Agg(); a.add(M.PWR, 252.5, 600.0); a.add(M.FP, 60.0, 600.0); a.add(M.FPR, 31.0, 600.0); a.add(M.AIR, 2.5, 600.0)
        val r = MechMath.Run("x", "2026-12-01", "x", 3600, false, bins = mapOf(50 to a))
        assertEquals(31.0, r.fpr(252.5)!!, 1e-9)
        assertEquals(2.5, r.air(252.5)!!, 1e-9)
        val b = MechMath.Agg(); b.add(M.PWR, 250.0, 600.0); b.add(M.FP, 60.0, 600.0)
        assertEquals(24.0, MechMath.Run("y", "2026-12-01", "y", 3600, false, bins = mapOf(50 to b)).fpr(252.5)!!, 1e-9)
        // the ratio stream comes as 0.31: kept in %
        val s = MechMath.normalize(listOf(0.0), listOf(250.0), listOf(180.0), listOf(3.5), listOf(null), listOf(240.0), listOf(8.0), listOf(null), listOf(null), listOf(null),
            fpr = listOf(0.31), air = listOf(2.5), temp = listOf(12.0), hum = listOf(80.0))
        assertEquals(31.0, s.fpr[0]!!, 1e-9); assertEquals(12.0, s.temp[0]!!, 1e-9)
    }

    @Test fun newStreamNamesAreKnownAndStrydWins() {
        assertEquals("fpr", MechStreams.kindOf("StrydFormPowerRatio"))
        assertEquals("air", MechStreams.kindOf("StrydAirPowerPct"))
        assertEquals("temp", MechStreams.kindOf("StrydTemperature"))
        assertEquals("hum", MechStreams.kindOf("StrydHumidity"))
        assertEquals("fp", MechStreams.kindOf("StrydFormPower"))
        assertEquals("gct", MechStreams.kindOf("GarminGCT")); assertEquals("vo", MechStreams.kindOf("GarminVO"))
        val m = MechStreams.match(listOf("stance_time", "GarminGCT", "GroundContactTime", "vertical_oscillation", "VerticalOscillation", "GarminVO"))
        assertEquals("GroundContactTime", m["gct"]); assertEquals("VerticalOscillation", m["vo"])
        assertEquals("formratio", LongRunMath.streamKind("StrydFormPowerRatio", null))
        assertEquals("airpct", LongRunMath.streamKind("StrydAirPowerPct", null))
        assertEquals("gct", LongRunMath.streamKind("GarminGCT", null))
        assertTrue(LongRunMath.streamRank("StrydGroundTime") < LongRunMath.streamRank("stance_time"))
    }

    @Test fun texts() {
        val oct = LocalDate.of(2026, 10, 26)
        assertEquals("Your best yet: 3 W less into form than in October", MechNext.formWattsText(30.0, 30.5, 250.0, oct to 31.2))
        assertEquals("Your best yet: right at your best runs' form power ratio", MechNext.formWattsText(30.0, 30.5, 250.0, oct to 30.1))
        assertEquals("4 W more into form than your best runs", MechNext.formWattsText(31.6, 30.0, 250.0, oct to 31.2))
        assertEquals("Within 1 W of your best runs", MechNext.formWattsText(30.1, 30.0, 250.0, null))
        assertEquals("Impact loading recording since 19 Dec · 1 of 6 runs needed", MechNext.impactText(LocalDate.of(2026, 12, 19), 1))
        assertTrue(MechNext.impactText(null, 0).contains("StrydImpactLoading"))
        assertEquals("54°F (12°C)", MechNext.fC(12.0))
        assertEquals("1:51", MechNext.hm(111))
    }

    @Test fun plyoNoteIsAddedOnce() {
        val note = MechNext.plyoNote(listOf("Pogo hops 3×20"), 27)
        val d = MechNext.withPlyoNote("Squat 3x5", note)
        assertTrue(d.startsWith("Squat 3x5\n\n"))
        assertTrue(MechNext.hasPlyoNote(d)); assertFalse(MechNext.hasPlyoNote("Squat 3x5")); assertFalse(MechNext.hasPlyoNote(null))
        assertEquals(note, MechNext.withPlyoNote(null, note))
        assertTrue(MechNext.isGymEvent("WORKOUT", "WeightTraining", "Lower"))
        assertTrue(MechNext.isGymEvent("WORKOUT", "Workout", "Gym A"))
        assertFalse(MechNext.isGymEvent("NOTE", "WeightTraining", "Gym"))
        assertFalse(MechNext.isGymEvent("WORKOUT", "Run", "Easy"))
    }

    @Test fun monthlyReportText() {
        val (t, b) = MechReport.text(listOf("Protect / Perform" to "60% / 55%", "Warnings" to "none this month"), LocalDate.of(2026, 12, 1))
        assertEquals("November form report", t)
        assertEquals("Protect / Perform: 60% / 55%\nWarnings: none this month", b)
    }
}
