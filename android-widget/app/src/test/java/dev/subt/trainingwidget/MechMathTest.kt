package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import dev.subt.trainingwidget.MechMath.M

/** Running mechanics maths: duty factor, drift at matched power, effectiveness, scoring, slip point and the extras (made-up numbers only). */
class MechMathTest {
    // ------------------------------------------------------------ helpers

    private fun agg(secs: Double, vararg vals: Pair<MechMath.M, Double>): MechMath.Agg {
        val a = MechMath.Agg()
        a.add(M.PWR, 252.5, secs)
        for ((m, v) in vals) a.add(m, v, secs)
        return a
    }

    private fun run(id: String, date: LocalDate, vararg vals: Pair<MechMath.M, Double>, treadmill: Boolean = false, early: MechMath.Agg? = null, late: MechMath.Agg? = null) =
        MechMath.Run(id, date.toString(), "Run $id", 3600, treadmill, bins = mapOf(50 to agg(600.0, *vals)), early = early, late = late, hasStryd = true)

    /** A steady hour at [watts]: 180 spm, 3.5 m/s; [gct] per sample index, [power] and [grade] overrides. */
    private fun hour(
        n: Int = 3600, watts: Double = 250.0, gct: (Int) -> Double = { 240.0 }, power: (Int) -> Double = { watts },
        grade: (Int) -> Double? = { 0.0 }, lss: (Int) -> Double? = { 10.0 },
    ): MechMath.Streams = MechMath.Streams(
        time = (0 until n).map { it.toDouble() }, watts = (0 until n).map { power(it) }, cad = List(n) { 180.0 }, speed = List(n) { 3.5 },
        grade = (0 until n).map { grade(it) }, gct = (0 until n).map { gct(it) }, vo = List(n) { 8.0 }, lss = (0 until n).map { lss(it) },
        fp = List(n) { 60.0 }, ilr = List(n) { 70.0 },
    )

    private val monday = LocalDate.of(2026, 12, 14)

    // ------------------------------------------------------------ duty factor, units, effectiveness

    @Test fun dutyFactorIsGroundTimeTimesCadenceOver60() {
        assertEquals(75.0, MechMath.dutyFactor(250.0, 180.0)!!, 1e-9)
        assertEquals(72.0, MechMath.dutyFactor(240.0, 180.0)!!, 1e-9)
        assertNull(MechMath.dutyFactor(null, 180.0))
        assertNull(MechMath.dutyFactor(240.0, 0.0))
    }

    @Test fun unitsAreFixedBySize() {
        val s = MechMath.normalize(listOf(0.0, 1.0), listOf(250.0, 250.0), listOf(90.0, 91.0), listOf(3.5, 3.5), listOf(null, null),
            listOf(0.24, 0.25), listOf(80.0, 82.0), listOf(10.0, 10.2), listOf(60.0, 61.0), listOf(70.0, 0.0))
        assertEquals(180.0, s.cad[0]!!, 1e-9)
        assertEquals(240.0, s.gct[0]!!, 1e-9)
        assertEquals(8.0, s.vo[0]!!, 1e-9)
        assertNull(s.ilr[1])
        assertTrue(s.hasStryd())
        // already in steps a minute and ms: left alone
        val t = MechMath.normalize(listOf(0.0), listOf(250.0), listOf(178.0), listOf(3.5), listOf(null), listOf(236.0), listOf(8.1), listOf(null), listOf(null), listOf(null))
        assertEquals(178.0, t.cad[0]!!, 1e-9); assertEquals(236.0, t.gct[0]!!, 1e-9); assertEquals(8.1, t.vo[0]!!, 1e-9)
    }

    @Test fun effectivenessIsSpeedOverWattsPerKg() {
        assertEquals(3.5 / (250.0 / 70.0), MechMath.effectiveness(3.5, 250.0, 70.0)!!, 1e-9)
        assertNull(MechMath.effectiveness(3.5, 250.0, null))
        assertNull(MechMath.effectiveness(3.5, 0.0, 70.0))
    }

    @Test fun runEffectivenessUsesThePowerBand() {
        val r = run("a", monday, M.SPD to 3.5)
        assertEquals(3.5 / (252.5 / 70.0), r.re(252.5, 70.0)!!, 1e-9)
        // the run's own weight wins over today's
        val withKg = MechMath.Run("b", monday.toString(), "b", 3600, false, kg = 60.0, bins = mapOf(50 to agg(600.0, M.SPD to 3.5)))
        assertEquals(3.5 / (252.5 / 60.0), withKg.re(252.5, 70.0)!!, 1e-9)
        // under 2 minutes in the band: no value
        val short = MechMath.Run("c", monday.toString(), "c", 3600, false, bins = mapOf(50 to agg(60.0, M.SPD to 3.5)))
        assertNull(short.re(252.5, 70.0))
    }

    // ------------------------------------------------------------ matching stretches and drift

    @Test fun matchPowerPicksThePowerWithMostTimeAtBothEnds() {
        val first = listOf(200.0 to 300.0, 250.0 to 100.0)
        val last = listOf(250.0 to 300.0, 200.0 to 50.0)
        assertEquals(250.0, MechMath.matchPower(first, last)!!, 1e-9)
        // no shared power: null
        assertNull(MechMath.matchPower(listOf(150.0 to 600.0), listOf(300.0 to 600.0)))
        // under 60 s shared: null
        assertNull(MechMath.matchPower(listOf(250.0 to 30.0), listOf(250.0 to 30.0)))
    }

    @Test fun dutyFactorDriftIsLastFifthMinusFirstFifthAtTheSamePower() {
        val s = hour(gct = { if (it >= 2880) 260.0 else 240.0 })
        val (e, l) = MechMath.ends(s)!!
        assertEquals(6.0, MechMath.drift(e, l, M.DF)!!, 1e-9)
        assertEquals(20.0, MechMath.drift(e, l, M.GCT)!!, 1e-9)
    }

    @Test fun driftLeavesOutOtherPowersAndHills() {
        val s = hour(
            gct = { i -> when { i >= 2880 && i % 10 == 0 -> 400.0; i >= 2880 && i % 7 == 0 -> 500.0; i >= 2880 -> 260.0; else -> 240.0 } },
            power = { i -> if (i >= 2880 && i % 10 == 0) 320.0 else 250.0 },
            grade = { i -> if (i >= 2880 && i % 7 == 0 && i % 10 != 0) 3.0 else 0.5 },
        )
        val (e, l) = MechMath.ends(s)!!
        assertEquals(20.0, MechMath.drift(e, l, M.GCT)!!, 1e-9)
        assertEquals(6.0, MechMath.drift(e, l, M.DF)!!, 1e-9)
    }

    @Test fun noDriftForShortRunsOrMissingGroundTime() {
        assertNull(MechMath.ends(hour(n = 1800)))
        val s = MechMath.summarize("x", "2026-12-01", "Easy", 3600, false, hour(gct = { -1.0 }).let {
            MechMath.normalize(it.time, it.watts, it.cad, it.speed, it.grade, it.gct, it.vo, it.lss, it.fp, it.ilr)
        })
        assertNull(s.dfDrift())
        assertNotNull(s.lssDriftPct())
    }

    @Test fun stiffnessDriftIsInPercent() {
        val s = hour(lss = { if (it >= 2880) 9.5 else 10.0 })
        val r = MechMath.summarize("x", "2026-12-01", "Long", 3600, false, s)
        assertEquals(-5.0, r.lssDriftPct()!!, 1e-9)
    }

    // ------------------------------------------------------------ per-power bins

    @Test fun summaryLeavesOutTheFirstTenMinutesAndWalking() {
        val n = 3600
        val s = MechMath.Streams(
            time = (0 until n).map { it.toDouble() }, watts = List(n) { 250.0 },
            cad = (0 until n).map { if (it in 2000 until 2100) 120.0 else 180.0 }, speed = List(n) { 3.5 }, grade = List(n) { 0.0 },
            gct = (0 until n).map { when { it < 600 -> 100.0; it in 2000 until 2100 -> 900.0; else -> 240.0 } },
            vo = List(n) { 8.0 }, lss = List(n) { 10.0 }, fp = List(n) { 60.0 }, ilr = List(n) { 70.0 },
        )
        val r = MechMath.summarize("x", "2026-12-01", "Easy", 3600, false, s)
        assertEquals(252.5, MechMath.refPower(listOf(r))!!, 1e-9)
        assertEquals(240.0, r.at(M.GCT, 252.5)!!, 1e-9)
        assertEquals(60.0 / 250.0 * 100, r.fpr(252.5)!!, 1e-9)
        assertNull(r.at(M.GCT, 400.0))
    }

    @Test fun refPowerIsTheTimeWeightedMedianAndSkipsTreadmill() {
        val a = MechMath.Run("a", "2026-12-01", "a", 3600, false, bins = mapOf(40 to agg(1000.0), 50 to agg(200.0)))
        val t = MechMath.Run("t", "2026-12-02", "t", 3600, true, bins = mapOf(60 to agg(5000.0)))
        assertEquals(MechMath.binMid(40), MechMath.refPower(listOf(a, t))!!, 1e-9)
        assertNull(MechMath.refPower(emptyList()))
    }

    // ------------------------------------------------------------ scores

    @Test fun percentileCountsWorseRunsAndHalfTies() {
        val all = listOf(1.0, 2.0, 3.0, 4.0)
        assertEquals(2.5 / 4, MechMath.percentile(3.0, all, true), 1e-9)
        assertEquals(1.5 / 4, MechMath.percentile(3.0, all, false), 1e-9)
        assertEquals(0.5, MechMath.percentile(3.0, emptyList(), true), 1e-9)
    }

    @Test fun scoreIsTheAverageRankOfTheLastTwoWeeksAgainstNinetyDays() {
        val base = (0 until 10).map { k -> run("b$k", monday.minusDays(80L - k * 5), M.LSS to 10.0 + k * 0.1) }
        val win = listOf(run("w1", monday.minusDays(3), M.LSS to 10.95), run("w2", monday.minusDays(10), M.LSS to 10.05))
        val runs = base + win
        val s = MechMath.score(MechMath.Attr.SPRING, runs, 252.5, 70.0, monday)!!
        assertEquals((11.5 / 12 + 1.5 / 12) / 2, s, 1e-9)
        // lower is better for impact: the same numbers rank the other way round
        val imp = base.map { run(it.id, it.day!!, M.ILR to it.at(M.LSS, 252.5)!!) } + win.map { run(it.id, it.day!!, M.ILR to it.at(M.LSS, 252.5)!!) }
        assertEquals((0.5 / 12 + 10.5 / 12) / 2, MechMath.score(MechMath.Attr.IMPACT, imp, 252.5, 70.0, monday)!!, 1e-9)
    }

    @Test fun scoreNeedsSixRunsAndLeavesOutTreadmill() {
        val five = (0 until 5).map { k -> run("b$k", monday.minusDays(2L + k), M.LSS to 10.0 + k) }
        assertNull(MechMath.score(MechMath.Attr.SPRING, five, 252.5, 70.0, monday))
        val tread = (0 until 3).map { k -> run("t$k", monday.minusDays(2L + k), M.LSS to 12.0, treadmill = true) }
        assertNull(MechMath.score(MechMath.Attr.SPRING, five + tread, 252.5, 70.0, monday))
        // nothing in the last 14 days: no score
        val old = (0 until 8).map { k -> run("o$k", monday.minusDays(30L + k), M.LSS to 10.0 + k) }
        assertNull(MechMath.score(MechMath.Attr.SPRING, old, 252.5, 70.0, monday))
    }

    @Test fun holdRanksTheThreeDriftsTogether() {
        fun ends(gct: Double, lss: Double): Pair<MechMath.Agg, MechMath.Agg> {
            val e = MechMath.Agg(); val l = MechMath.Agg()
            e.add(M.PWR, 250.0, 300.0); l.add(M.PWR, 250.0, 300.0)
            e.add(M.GCT, 240.0, 300.0); l.add(M.GCT, 240.0 + gct, 300.0)
            e.add(M.DF, MechMath.dutyFactor(240.0, 180.0), 300.0); l.add(M.DF, MechMath.dutyFactor(240.0 + gct, 180.0), 300.0)
            e.add(M.LSS, 10.0, 300.0); l.add(M.LSS, 10.0 * (1 + lss / 100), 300.0)
            return e to l
        }
        val runs = (0 until 8).map { k -> val (e, l) = ends(k.toDouble(), -k.toDouble()); run("h$k", monday.minusDays(2L + k * 5), early = e, late = l) }
        // the newest run (k = 0, 2 days ago) drifts least on all three: rank 7.5 of 8 on each
        val win = runs.filter { it.day!! >= monday.minusDays(14) }
        assertEquals(3, win.size)
        val expected = listOf(7.5, 6.5, 5.5).map { it / 8 }.average()
        assertEquals(expected, MechMath.score(MechMath.Attr.HOLD, runs, 252.5, 70.0, monday)!!, 1e-9)
    }

    @Test fun trendGivesLatestPreviousAndEightWeekRange() {
        val runs = (0 until 40).map { k -> run("r$k", monday.minusDays(k * 3L), M.LSS to 10.0 + (k % 7) * 0.2) }
        val tr = MechMath.trend(MechMath.Attr.SPRING, runs, 252.5, 70.0, monday.plusDays(3))
        assertEquals(8, tr.weekly.size)
        assertEquals(monday, tr.weekly.last().first)
        assertEquals(MechMath.score(MechMath.Attr.SPRING, runs, 252.5, 70.0, monday), tr.latest)
        assertEquals(MechMath.score(MechMath.Attr.SPRING, runs, 252.5, 70.0, monday.minusWeeks(1)), tr.previous)
        assertTrue(tr.lo!! <= tr.latest!! && tr.latest!! <= tr.hi!!)
    }

    @Test fun weeklyUpdateIsOnMondays() {
        assertEquals(monday, MechMath.updateDay(monday.plusDays(6)))
        assertEquals(1, MechMath.daysToUpdate(monday.plusDays(6)))
        assertEquals(7, MechMath.daysToUpdate(monday))
    }

    @Test fun gaugeAveragesWhatFeedsEachSide() {
        val (p, f) = MechMath.gauge(mapOf(MechMath.Attr.IMPACT to 0.4, MechMath.Attr.LANDING to 0.6, MechMath.Attr.HOLD to 0.8,
            MechMath.Attr.SPRING to 0.7, MechMath.Attr.BOUNCE to null, MechMath.Attr.EFFICIENCY to 0.5))
        assertEquals(0.6, p!!, 1e-9)
        assertEquals((0.8 + 0.7 + 0.5) / 3, f!!, 1e-9)
        assertEquals(null to null, MechMath.gauge(emptyMap()))
    }

    // ------------------------------------------------------------ set 1

    @Test fun slipPointIsWhereTenMinutesRunThreePercentAboveMinutesTenToTwenty() {
        val pm = (0 until 90).map { if (it < 50) 240.0 else 250.0 }
        assertEquals(49, MechMath.slipPoint(pm))
        assertNull(MechMath.slipPoint(List(90) { 240.0 }))
        assertNull(MechMath.slipPoint(List(50) { if (it < 30) 240.0 else 260.0 }))
    }

    @Test fun perMinuteGroundTimeComesFromFlatMovingTime() {
        val s = hour(n = 180, gct = { if (it < 60) 240.0 else 250.0 })
        val pm = MechMath.perMinute(s, MechMath.weights(s.time, s.size), s.gct)
        assertEquals(240.0, pm[0]!!, 1e-9)
        assertEquals(250.0, pm[2]!!, 1e-9)
    }

    @Test fun stridesComeOnlyFromMarkedSteps() {
        // power bursts no longer count: a run without marked steps has no strides
        val s = hour(n = 1200, power = { i -> if (i % 200 in 100 until 120) 400.0 else 250.0 })
        val r = MechMath.summarize("x", "2026-12-01", "Easy", 1200, false, s)
        assertEquals(0, r.strides)
        val m = MechMath.summarize("y", "2026-12-01", "Easy", 1200, false, s, marks = MechNext.Marks(6, 0, false))
        assertEquals(6, m.strides)
        assertTrue(MechMath.isStrides(m)); assertFalse(MechMath.isStrides(r))
    }

    @Test fun warningNeedsImpactUpAndStiffnessDownTogether() {
        val today = monday
        val older = (0 until 6).map { k -> run("o$k", today.minusDays(20L + k * 5), M.ILR to 64.0, M.LSS to 12.6) }
        val worse = (0 until 3).map { k -> run("n$k", today.minusDays(2L + k * 3), M.ILR to 71.0, M.LSS to 11.9) }
        val w = MechMath.warnings(older + worse, 252.5, today)
        assertEquals(1, w.size)
        assertTrue(w[0].title.startsWith("Impact up"))
        val onlyImpact = (0 until 3).map { k -> run("i$k", today.minusDays(2L + k * 3), M.ILR to 71.0, M.LSS to 12.6) }
        assertTrue(MechMath.warnings(older + onlyImpact, 252.5, today).isEmpty())
    }

    @Test fun shoesCompareFirstAndLastRuns() {
        fun shoeRun(k: Int, g: Double) = MechMath.Run("s$k", monday.minusDays(60L - k).toString(), "r", 3600, false, gearId = "g1", gearName = "Shoe A",
            bins = mapOf(50 to agg(600.0, M.GCT to g, M.ILR to 70.0)))
        val list = MechMath.shoes((0 until 10).map { shoeRun(it, 228.0 + it) }, 252.5)
        assertEquals(1, list.size)
        assertEquals(230.0, list[0].gctFirst!!, 1e-9)
        assertEquals(235.0, list[0].gctLast!!, 1e-9)
    }

    @Test fun cadenceVsStrideLevels() {
        val bins = mapOf(
            MechMath.binOf(220.0) to agg(600.0, M.CAD to 170.0, M.SPD to 3.0),
            MechMath.binOf(380.0) to agg(600.0, M.CAD to 186.0, M.SPD to 4.6),
        )
        val l = MechMath.levels(listOf(MechMath.Run("a", "2026-12-01", "a", 3600, false, bins = bins)), minSecs = 300.0)
        assertEquals(2, l.size)
        assertEquals(3.0 / (170.0 / 60.0), l[0].stepM, 1e-9)
        val t = MechMath.strideText(l)
        assertTrue(t[1].contains("striding longer"))
    }

    // ------------------------------------------------------------ set 2, form power, sets 3-4

    @Test fun raceReadinessOnlyInTheFourDaysBeforeAnAOrBRace() {
        val today = monday
        assertEquals(today.plusDays(3), MechMath.readinessRace(listOf(Triple(today.plusDays(3).toString(), "City 10K", "RACE_A")), today)!!.first)
        assertNull(MechMath.readinessRace(listOf(Triple(today.plusDays(5).toString(), "City 10K", "RACE_A")), today))
        assertNull(MechMath.readinessRace(listOf(Triple(today.plusDays(2).toString(), "Parkrun", "RACE_C")), today))
        assertNull(MechMath.readinessRace(listOf(Triple(today.minusDays(1).toString(), "Done", "RACE_B")), today))
        assertNotNull(MechMath.readinessRace(listOf(Triple(today.toString() + "T00:00:00", "Today", "RACE_B")), today))
    }

    @Test fun gymLinkComparesTheWeekAfter() {
        val today = monday
        val runs = (0 until 4).map { k -> run("g$k", today.minusWeeks(3L - k).plusDays(1), M.LSS to listOf(11.6, 12.0, 12.0, 12.5)[k]) }
        val gym = listOf(today.minusWeeks(3).plusDays(2), today.minusWeeks(3).plusDays(4), today.minusWeeks(1).plusDays(2), today.minusWeeks(1).plusDays(3))
        val g = MechMath.gymLink(runs, gym, 252.5, today, weeks = 4)
        assertEquals(2, g.gymWeeks.size)
        assertEquals(((12.0 - 11.6) + (12.5 - 12.0)) / 2, g.afterGym!!, 1e-9)
        assertEquals(0.0, g.afterNone!!, 1e-9)
    }

    @Test fun wattsLostUsesYourBestQuarter() {
        val all = listOf(23.0, 23.5, 24.0, 24.5, 25.0, 25.5, 26.0, 26.5, 27.0)
        val (best, w) = MechMath.wattsLost(25.0, all, 250.0)!!
        assertEquals(24.0, best, 1e-9)
        assertEquals(2.5, w, 1e-9)
        assertEquals(0.0, MechMath.wattsLost(23.0, all, 250.0)!!.second, 1e-9)
        assertNull(MechMath.wattsLost(25.0, all.take(3), 250.0))
    }

    @Test fun quadrantsFollowYourMedians() {
        assertEquals(MechMath.Quad.STIFF_LOW, MechMath.quad(12.5, 23.0, 12.0, 24.0))
        assertEquals(MechMath.Quad.SOFT_HIGH, MechMath.quad(11.5, 25.0, 12.0, 24.0))
        assertEquals(MechMath.Quad.STIFF_HIGH, MechMath.quad(12.5, 25.0, 12.0, 24.0))
        assertEquals(MechMath.Quad.SOFT_LOW, MechMath.quad(11.5, 23.0, 12.0, 24.0))
    }

    @Test fun goalProgressAndPace() {
        val g = MechMath.Goal("fpr", 25.2, 23.5, monday.minusWeeks(4), monday.plusWeeks(4))
        assertEquals(0.5, MechMath.goalProgress(g, 24.35), 1e-9)
        assertEquals(1.0, MechMath.goalProgress(g, 23.0), 1e-9)
        assertEquals(0.0, MechMath.goalProgress(g, 26.0), 1e-9)
        val pts = (0 until 5).map { monday.minusWeeks(4L - it) to 25.2 - it * 0.2 }
        assertEquals(-0.2, MechMath.slopePerWeek(pts)!!, 1e-9)
        val need = MechMath.neededPerWeek(g, 24.4, monday)!!
        assertEquals(-0.225, need, 1e-9)
        assertEquals(false, MechMath.onPace(-0.2, need))
        assertEquals(true, MechMath.onPace(-0.3, need))
        assertNull(MechMath.slopePerWeek(pts.take(2)))
    }

    @Test fun compareMarksTheBetterRun() {
        val a = run("a", monday.minusDays(300), M.LSS to 12.0, M.GCT to 221.0)
        val b = run("b", monday, M.LSS to 12.6, M.GCT to 214.0)
        val rows = MechMath.compare(a, b, 252.5, 70.0)
        assertEquals(1, rows.first { it.label == "Stiffness" }.better)
        assertEquals(1, rows.first { it.label == "Ground time" }.better)
        assertTrue(rows.none { it.label == "Impact" })
    }

    @Test fun treadmillAndOutdoorStayApart() {
        val runs = listOf(run("o1", monday, M.CAD to 178.0), run("o2", monday, M.CAD to 178.0),
            run("t1", monday, M.CAD to 183.0, treadmill = true), run("t2", monday, M.CAD to 183.0, treadmill = true))
        val rows = MechMath.treadVsOut(runs, 252.5)!!
        assertEquals("178", rows[0].a); assertEquals("183", rows[0].b)
        assertNull(MechMath.treadVsOut(runs.take(3), 252.5))
    }

    @Test fun textHelpers() {
        assertEquals("6 mi (10 km)", MechMath.miKm(10.0))
        assertEquals("+1.2", MechMath.signed1(1.2)); assertEquals("−0.8", MechMath.signed1(-0.8)); assertEquals("0.0", MechMath.signed1(0.01))
        assertEquals("62%", MechMath.pct(0.62)); assertEquals("–", MechMath.pct(null))
    }

    // ------------------------------------------------------------ stream names

    @Test fun strydStreamsAreMatchedLoosely() {
        assertEquals("gct", MechStreams.kindOf("GroundTime"))
        assertEquals("gct", MechStreams.kindOf("ground_contact_time"))
        assertEquals("vo", MechStreams.kindOf("VerticalOscillation"))
        assertEquals("lss", MechStreams.kindOf("LegSpringStiffness"))
        assertEquals("fp", MechStreams.kindOf("FormPower"))
        assertEquals("ilr", MechStreams.kindOf("ImpactLoadingRate"))
        assertNull(MechStreams.kindOf("VerticalRatio"))
        assertNull(MechStreams.kindOf("WattsonGCTChest"))
        assertNull(MechStreams.kindOf("StanceTimeBalance"))
        assertNull(MechStreams.kindOf("watts"))
        val m = MechStreams.match(listOf("watts", "GroundContactTime", "StrydGroundTime", "FormPower"))
        assertEquals("StrydGroundTime", m["gct"]); assertEquals("FormPower", m["fp"]); assertFalse(m.containsKey("vo"))
    }

    @Test fun gradeFromAltitudeAndDistance() {
        val alt = (0 until 30).map { it * 0.3 }; val dist = (0 until 30).map { it * 3.0 }
        assertEquals(10.0, MechStreams.gradeFrom(alt, dist)[15]!!, 1e-9)
        assertNull(MechStreams.gradeFrom(List(30) { 0.0 }, List(30) { 0.0 })[15])
    }
}
