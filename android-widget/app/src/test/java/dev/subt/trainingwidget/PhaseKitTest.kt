package dev.subt.trainingwidget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/**
 * Build-in / build-out toolkit, the taper picks, the Form guard, race phases and the race notification profile (pure parts).
 * Placeholder data only (made-up names, loads and dates).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhaseKitTest {
    private fun d(s: String) = LocalDate.parse(s)
    private var nextId = 1L
    private fun item(date: String, name: String, min: Int, load: Double? = null, desc: String? = null, race: Boolean = false) =
        BuildKit.Item(nextId++, d(date), name, "Run", min, load, desc, race)

    private val subtDoc = "Warmup\n- 15m 61-65%\n\nMain set 6x\n- 6m 90-95%\n- 1m 61-65%\n\nCooldown\n- 10m 61-65%"
    private val ranges = Regex("""\d+(?:\.\d+)?-\d+(?:\.\d+)?%""")

    // ---------------------------------------------------------------- build-in / build-out picks

    @Test fun buildPicksSkipTtLongAndDoubledDaysAndOnlyFutureDays() {
        val today = d("2026-12-16")   // a Wednesday
        val items = listOf(
            item("2026-12-15", "60m Easy", 60, 33.0, "- 60m 61-65%"),          // past: never
            item("2026-12-16", "60m Easy", 60, 33.0, "- 60m 61-65%"),          // today: never
            item("2026-12-17", "60m Easy", 60, 33.0, "- 60m 61-65%"),
            item("2026-12-18", "6'x6 SubT", 75, 70.0, subtDoc),
            item("2026-12-19", "5K TT", 40, 50.0, "- 40m 95-100%"),
            item("2026-12-20", "Long run", 120, 80.0, "- 2h 61-65%"),
            item("2026-12-21", "60m Easy", 60, 33.0, "- 60m 61-65%"),
            item("2026-12-21", "Easy run (double)", 40, 22.0, "- 40m 61-65%\n\nAdded by Training Today (double)"),
        )
        val p = BuildKit.buildPicks(items, today, d("2026-12-07"), d("2026-12-21"), 0.55, "61-65%", BuildKit.Tag.BUILD_IN)
        assertTrue("only future days", p.picks.all { it.date.isAfter(today) })
        assertTrue("TT day untouched", p.picks.none { it.date == d("2026-12-19") })
        assertTrue("long-run day untouched", p.picks.none { it.date == d("2026-12-20") })
        assertTrue(p.skips.any { it.text.contains("not touched") }); assertTrue(p.skips.any { it.text.contains("long run not extended") })
        assertTrue("no second double on a doubled day", p.picks.none { it.act == BuildKit.Act.DOUBLE && it.date == d("2026-12-21") })
        assertTrue("the planned double itself isn't extended", p.picks.none { it.act == BuildKit.Act.EXTEND && it.title.contains("double") })
        val dbl = p.picks.filter { it.act == BuildKit.Act.DOUBLE }.map { it.date }
        assertEquals(listOf(d("2026-12-17"), d("2026-12-18")), dbl)
        assertEquals("40 × 0.55 rounded down", 22.0, p.picks.first { it.act == BuildKit.Act.DOUBLE }.load, 1e-9)
        val ext = p.picks.filter { it.act == BuildKit.Act.EXTEND }
        assertEquals(listOf(d("2026-12-17"), d("2026-12-21")), ext.map { it.date })
        assertEquals("15 min at the lower of own (0.55) and the week's rate, floored", 8.0, ext.first().load, 1e-9)
        assertEquals(listOf(d("2026-12-18")), p.picks.filter { it.act == BuildKit.Act.WUCD }.map { it.date })
    }

    @Test fun loadsAreNeverOverestimated() {
        assertEquals(21.0, BuildKit.easyLoad(40, 0.549), 1e-9)
        val i = item("2026-12-17", "45m Easy", 45, 20.0, "- 45m 61-65%")   // own rate 0.444 < week 0.6
        assertEquals(6.0, BuildKit.extendLoad(i, 15, 0.6), 1e-9)
        assertEquals("shortening: rounded toward zero", -19.0, BuildKit.cutLoad(77.0, 7200, 5400), 1e-9)
        assertEquals(0.0, BuildKit.cutLoad(null, 7200, 5400), 1e-9)
    }

    // ---------------------------------------------------------------- workout text

    @Test fun warmUpCoolDownAddsEasyStepsOutsideTheRepeatsAndNoNewBands() {
        val out = BuildKit.addWuCd(subtDoc, 5, "61-65%")!!
        val before = PowerBars.parseDescription(subtDoc).map { it.seconds }
        val after = PowerBars.parseDescription(out).map { it.seconds }
        assertEquals("5' easy first, the steps as they were, 5' easy last", listOf(300) + before + listOf(300), after)
        assertEquals(before.sum() + 600, after.sum())
        assertTrue("6x is still 6x", out.contains("Main set 6x"))
        assertEquals("bands: only the ones the workout already had", ranges.findAll(subtDoc).map { it.value }.toSet(), ranges.findAll(out).map { it.value }.toSet())
        assertNull("no steps: nothing to extend", BuildKit.addWuCd("Just a note", 5, "61-65%"))
        assertEquals("- 75m 61-65%", BuildKit.extendText("- 60m 61-65%", 60, 75, "61-65%"))
    }

    @Test fun subtRepsCutByAThirdKeepStepLengthsAndBands() {
        val s = BuildKit.subtReps(subtDoc)!!
        assertEquals("6× → 4×", s.note)
        assertTrue(s.text.contains("Main set 4x"))
        assertEquals("every step keeps its length", PowerBars.parseDescription(subtDoc).map { it.seconds }.toSet(), PowerBars.parseDescription(s.text).map { it.seconds }.toSet())
        assertEquals(ranges.findAll(subtDoc).map { it.value }.toList(), ranges.findAll(s.text).map { it.value }.toList())
        assertNull("one rep: nothing to cut", BuildKit.subtReps("- 20m 90-95%"))
        val long = BuildKit.longCutText("- 2h 61-65%", 120, 90)!!
        assertEquals(5400, PowerBars.parseDescription(long).sumOf { it.seconds })
        assertTrue(long.contains("61-65%"))
    }

    @Test fun taperPicks() {
        val race = Streaks.RaceRef(d("2027-01-10"), "RACE_A", "Example Half")
        val today = d("2026-12-28")
        val items = listOf(
            item("2027-01-01", "Long run", 120, 80.0, "- 2h 61-65%"),
            item("2027-01-02", "60m Easy", 60, 33.0, "- 60m 61-65%"),
            item("2027-01-02", "Easy run (double)", 40, 22.0, "- 40m 61-65%\n\nAdded by Training Today (double)"),
            item("2027-01-05", "50m Easy", 50, 28.0, "- 50m 61-65%"),
            item("2027-01-05", "Easy 30", 30, 16.0, "- 30m 61-65%"),
            item("2027-01-06", "6'x6 SubT", 75, 70.0, subtDoc),
            item("2027-01-10", "Example Half", 100, 120.0, null, race = true),
        )
        val p = BuildKit.taperPicks(items, today, race, 0.55)
        val drops = p.picks.filter { it.act == BuildKit.Act.DROP_DOUBLE }
        assertEquals(2, drops.size)
        assertTrue("the app's double can be dropped", drops.first { it.date == d("2027-01-02") }.applicable)
        assertFalse("a double you planned is advice only (never deleted)", drops.first { it.date == d("2027-01-05") }.applicable)
        assertEquals(-22.0, drops.first().load, 1e-9)
        val long = p.picks.single { it.act == BuildKit.Act.LONG_CUT }
        assertEquals(d("2027-01-01"), long.date); assertEquals(90, long.minutes); assertEquals(-20.0, long.load, 1e-9)
        val reps = p.picks.single { it.act == BuildKit.Act.SUBT_REPS }
        assertTrue(reps.title.contains("6× → 4×")); assertTrue(reps.load < 0)
        assertTrue("the race itself is never a pick", p.picks.none { it.date == race.date })
    }

    // ---------------------------------------------------------------- guard and projection

    @Test fun formGuard() {
        FormCalc.percent = false
        val dates = (0..3).map { d("2026-12-16").plusDays(it.toLong()) }
        val base = WhatIf.Series(dates, listOf(50.0, 50.0, 50.0, 50.0), listOf(60.0, 62.0, 64.0, 66.0))
        val heavy = WhatIf.Series(dates, listOf(50.0, 50.0, 50.0, 50.0), listOf(60.0, 70.0, 84.0, 70.0))
        assertFalse(PhaseProj.overGuard(PhaseProj.Proj(base, base), dates.first(), dates.last(), -30))
        assertTrue("one day at −34 crosses −30", PhaseProj.overGuard(PhaseProj.Proj(base, heavy), dates.first(), dates.last(), -30))
        assertFalse("a day outside the window doesn't count", PhaseProj.overGuard(PhaseProj.Proj(base, heavy), dates[3], dates[3], -30))
        assertFalse("off", PhaseProj.overGuard(PhaseProj.Proj(base, heavy), dates.first(), dates.last(), 0))
        assertEquals(-30, PhaseProj.DEFAULT_GUARD)
        val line = PhaseProj.endLine(PhaseProj.Proj(base, heavy), dates[2])!!
        assertTrue(line, line.startsWith("Fri: Form −34 (−20) · Fitness 50.0 (0.0)"))
    }

    @Test fun projectionAddsLoadAndLowersForm() {
        FormCalc.percent = false
        val s = Fixture.snapshot()
        val today = LocalDate.parse(s.today)
        val p = PhaseProj.project(s, today, today.plusDays(6), listOf(LoadImpact.Change(today.plusDays(2), 60.0)))
        assertNotNull(p)
        val end = today.plusDays(6)
        assertTrue(p!!.alt.atlOn(end)!! > p.base.atlOn(end)!!)
        assertTrue(p.alt.ctlOn(end)!! > p.base.ctlOn(end)!!)
        assertTrue(p.alt.formShownOn(end)!! < p.base.formShownOn(end)!!)
    }

    @Test fun refillProgress() {
        assertEquals(0.5, PhaseProj.refillProgress(55.0, 58.0, 52.0), 1e-9)
        assertEquals(1.0, PhaseProj.refillProgress(59.0, 58.0, 52.0), 1e-9)
        assertEquals(0.0, PhaseProj.refillProgress(52.0, 58.0, 52.0), 1e-9)
        val dates = (0..4).map { d("2026-12-16").plusDays(it.toLong()) }
        assertEquals(dates[3], PhaseProj.backBy(WhatIf.Series(dates, listOf(55.0, 56.0, 57.5, 58.1, 59.0), List(5) { 50.0 }), 58.0))
    }

    // ---------------------------------------------------------------- race phases

    @Test fun racePhaseDatesByPriority() {
        val r = d("2027-03-14")
        fun ref(c: String) = listOf(Streaks.RaceRef(r, c, "Example race"))
        val a = ref("RACE_A")
        assertNull(RacePhases.on(r.minusDays(15), a))
        RacePhases.on(r.minusDays(14), a)!!.let { assertEquals(RacePhases.Stage.TAPER, it.stage); assertEquals(1, it.day); assertEquals(14, it.length); assertEquals(14, it.toRace) }
        assertEquals(10, RacePhases.on(r.minusDays(10), ref("RACE_B"))!!.length)
        assertNull(RacePhases.on(r.minusDays(11), ref("RACE_B")))
        assertNull(RacePhases.on(r.minusDays(6), ref("RACE_C")))
        assertEquals(RacePhases.Stage.TAPER, RacePhases.on(r.minusDays(5), ref("RACE_C"))!!.stage)
        assertEquals(RacePhases.Stage.RACE_DAY, RacePhases.on(r, a)!!.stage)
        assertEquals(RacePhases.Stage.RECOVERY, RacePhases.on(r.plusDays(3), a)!!.stage)
        assertEquals(RacePhases.Stage.NORMAL, RacePhases.on(r.plusDays(4), a)!!.stage)
        assertEquals(RacePhases.Stage.REFILL, RacePhases.on(r.plusDays(14), a)!!.stage)
        assertNull(RacePhases.on(r.plusDays(15), a))
        assertNull("7-day build-out", RacePhases.on(r.plusDays(8), a, 7))
        assertNull("not a race category", RacePhases.on(r, ref("WORKOUT")))
        // a taper wins over an earlier race's build-out
        val two = a + Streaks.RaceRef(r.plusDays(12), "RACE_C", "Later race")
        assertEquals("Later race", RacePhases.on(r.plusDays(9), two)!!.race.name)
        // streaks: build-out after recovery counts as build-out; taper, race and recovery stay with the existing exemptions
        assertEquals(TravelPhases.Phase.BUILD_OUT, RacePhases.streakPhase(r.plusDays(4), a))
        assertNull(RacePhases.streakPhase(r.plusDays(2), a)); assertNull(RacePhases.streakPhase(r.minusDays(3), a))
        assertEquals("🏁 Example race in 12 days · taper 3/14", RacePhases.ticker(RacePhases.on(r.minusDays(12), a)!!))
        assertEquals(r.minusDays(14) to r.plusDays(14), RacePhases.window(a[0], 14))
    }

    // ---------------------------------------------------------------- notifications

    @Test fun notificationProfile() {
        val n = PhaseNotify
        for (id in listOf(1, 2, 7, 8, 20, 22, 60, 70, 71, 73, 111, 112, 113, 116)) assertTrue("normal: $id unchanged", n.allowed(id, PhaseNotify.Profile.NORMAL))
        for (id in listOf(22, 70, 71, 73, 111, 112, 116)) assertFalse("taper: no more-load push $id", n.allowed(id, PhaseNotify.Profile.TAPER))
        for (id in listOf(7, 8, 20, 21, 24, 25, 60, 4)) assertTrue("taper: run / window / workout $id stays", n.allowed(id, PhaseNotify.Profile.TAPER))
        assertTrue(n.allowed(PhaseNotify.RACE_MORNING_ID, PhaseNotify.Profile.RACE_DAY))
        for (id in listOf(7, 8, 20, 71, 113)) assertFalse("race day: $id quiet", n.allowed(id, PhaseNotify.Profile.RACE_DAY))
        assertEquals(PhaseNotify.Profile.NORMAL, n.profile(null))
        assertEquals(415 to 435, n.warmUp(450))
        assertTrue(n.raceMorningDue(5 * 60, 7 * 60 + 30)); assertFalse(n.raceMorningDue(5 * 60, 9 * 60)); assertFalse(n.raceMorningDue(8 * 60, 7 * 60 + 30))
    }

    @Test fun morningCheckIsNeverGatedByAnyPhase() {
        for (p in PhaseNotify.Profile.entries) assertTrue("morning check in $p", PhaseNotify.allowed(1, p))
        assertTrue(1 in PhaseNotify.NEVER_GATED)
        // with a race today (race-day profile) the morning check still goes out; other pushes are held back
        val ctx: Context = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE).edit().clear().commit()
        val today = LocalDate.now()
        val days = (40 downTo 0).map { Day(today.minusDays(it.toLong()).toString(), 50.0, 52.0) }
        Prefs.saveSnapshot(ctx, Snapshot(System.currentTimeMillis(), today.toString(), days, emptyList(),
            races = listOf(Race(today.toString(), "Example race", "Run", "RACE_A"))), days.size)
        assertEquals(PhaseNotify.Profile.RACE_DAY, PhaseStore.profile(ctx))
        assertTrue(PhaseStore.notifyAllowed(ctx, 1))
        assertFalse(PhaseStore.notifyAllowed(ctx, 71))
        // no race phase: everything as before
        Prefs.saveSnapshot(ctx, Snapshot(System.currentTimeMillis(), today.toString(), days, emptyList()), days.size)
        assertEquals(PhaseNotify.Profile.NORMAL, PhaseStore.profile(ctx))
        for (id in listOf(1, 7, 8, 20, 71, 73, 116)) assertTrue(PhaseStore.notifyAllowed(ctx, id))
    }
}
