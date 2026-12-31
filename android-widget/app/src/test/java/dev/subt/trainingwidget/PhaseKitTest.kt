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
        assertEquals("one a week", listOf(d("2026-12-17")), dbl)
        assertTrue(p.skips.any { it.text.contains("one a week") })
        assertTrue("none on a trip", BuildKit.buildPicks(items, today, d("2026-12-07"), d("2026-12-21"), 0.55, "61-65%", BuildKit.Tag.BUILD_IN) { true }.picks.none { it.act == BuildKit.Act.DOUBLE })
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
        assertEquals("shortening: the load taken off rounded up, so the load left is never overestimated", -20.0, BuildKit.cutLoad(77.0, 7200, 5400), 1e-9)
        assertEquals("exact shares stay exact", -20.0, BuildKit.cutLoad(80.0, 7200, 5400), 1e-9)
        assertTrue("left: 77 − 20 = 57 ≤ 57.75", 77.0 + BuildKit.cutLoad(77.0, 7200, 5400) <= 77.0 * 5400 / 7200)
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
        // build-out by priority when none is chosen: 7 days after a C race, 14 after A / B
        val c = ref("RACE_C")
        assertEquals(7, RacePhases.on(r.plusDays(7), c)!!.length)
        assertNull("C race: back to normal after 7 days", RacePhases.on(r.plusDays(8), c))
        assertEquals(14, RacePhases.on(r.plusDays(8), ref("RACE_B"))!!.length)
        assertEquals("a chosen length applies", RacePhases.Stage.REFILL, RacePhases.on(r.plusDays(10), c, 14)!!.stage)
        assertNull("no refill part in a 7-day build-out", RacePhases.refillWindow(c[0], null))
        assertEquals(r.minusDays(5) to r.plusDays(7), RacePhases.window(c[0], null))
    }

    // ---------------------------------------------------------------- notifications

    @Test fun notificationProfile() {
        val n = PhaseNotify
        for (id in listOf(1, 2, 7, 8, 20, 22, 60, 70, 71, 73, 111, 112, 113, 116)) assertTrue("normal: $id unchanged", n.allowed(id, PhaseNotify.Profile.NORMAL))
        for (id in listOf(22, 70, 71, 73, 111, 112, 116)) assertFalse("taper: no more-load push $id", n.allowed(id, PhaseNotify.Profile.TAPER))
        for (id in listOf(7, 8, 20, 21, 24, 25, 60, 4)) assertTrue("taper: run / window / workout $id stays", n.allowed(id, PhaseNotify.Profile.TAPER))
        assertTrue("race morning, when it's good news", n.allowed(PhaseNotify.RACE_MORNING_ID, PhaseNotify.Profile.RACE_DAY, positive = true))
        assertFalse("race morning, when it isn't", n.allowed(PhaseNotify.RACE_MORNING_ID, PhaseNotify.Profile.RACE_DAY))
        for (id in listOf(7, 8, 20, 71, 113)) assertFalse("race day: $id quiet", n.allowed(id, PhaseNotify.Profile.RACE_DAY))
        assertEquals(PhaseNotify.Profile.NORMAL, n.profile(null))
        assertEquals(415 to 435, n.warmUp(450))
        assertTrue(n.raceMorningDue(5 * 60, 7 * 60 + 30)); assertFalse(n.raceMorningDue(5 * 60, 9 * 60)); assertFalse(n.raceMorningDue(8 * 60, 7 * 60 + 30))
    }

    @Test fun morningCheckIsGatedOnlyBeforeARaceAndOnlyWhenNotPositive() {
        val n = PhaseNotify
        for (p in listOf(PhaseNotify.Profile.NORMAL, PhaseNotify.Profile.TAPER)) {
            assertTrue("morning check in $p, positive or not", n.allowed(1, p)); assertTrue(n.allowed(1, p, positive = true))
        }
        for (p in listOf(PhaseNotify.Profile.PRE_RACE, PhaseNotify.Profile.RACE_DAY)) {
            assertFalse("$p: not positive, skipped", n.allowed(1, p))
            assertTrue("$p: positive, sent", n.allowed(1, p, positive = true))
        }
        // positive: not Hold / Back off, and only good reasons
        val good = 0xFF3DD68C.toInt(); val warn = 0xFFFFC53D.toInt(); val bad = 0xFFFF7A7A.toInt()
        assertTrue(Verdict.positive(Verdict.Result(Verdict.Call.TAPER, listOf(good to "Form +12: fresh", good to "Resting HR normal"), "Taper")))
        assertTrue(Verdict.positive(Verdict.Result(Verdict.Call.PUSH, listOf(good to "HRV normal"), "Good day")))
        assertFalse(Verdict.positive(Verdict.Result(Verdict.Call.TAPER, listOf(good to "HRV normal", warn to "Short sleep (5.5 h)"), "Taper")))
        assertFalse(Verdict.positive(Verdict.Result(Verdict.Call.TAPER, listOf(bad to "Form −32: high risk"), "Taper")))
        assertFalse(Verdict.positive(Verdict.Result(Verdict.Call.HOLD, listOf(good to "HRV normal"), "Hold")))
        assertFalse(Verdict.positive(Verdict.Result(Verdict.Call.BACK_OFF, emptyList(), "Back off")))
        // on the device: a race today (race-day profile)
        val ctx: Context = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE).edit().clear().commit()
        val today = LocalDate.now()
        val days = (40 downTo 0).map { Day(today.minusDays(it.toLong()).toString(), 50.0, 52.0) }
        Prefs.saveSnapshot(ctx, Snapshot(System.currentTimeMillis(), today.toString(), days, emptyList(),
            races = listOf(Race(today.toString(), "Example race", "Run", "RACE_A"))), days.size)
        assertEquals(PhaseNotify.Profile.RACE_DAY, PhaseStore.profile(ctx))
        assertFalse(PhaseStore.notifyAllowed(ctx, 1))
        assertTrue(PhaseStore.notifyAllowed(ctx, 1, positive = true))
        assertFalse(PhaseStore.notifyAllowed(ctx, 71))
        // 4 days out: positive-only; 5 days out (A race): the taper, the morning check as always
        Prefs.saveSnapshot(ctx, Snapshot(System.currentTimeMillis(), today.toString(), days, emptyList(),
            races = listOf(Race(today.plusDays(4).toString(), "Example race", "Run", "RACE_A"))), days.size)
        assertFalse(PhaseStore.notifyAllowed(ctx, 1))
        Prefs.saveSnapshot(ctx, Snapshot(System.currentTimeMillis(), today.toString(), days, emptyList(),
            races = listOf(Race(today.plusDays(5).toString(), "Example race", "Run", "RACE_A"))), days.size)
        assertTrue(PhaseStore.notifyAllowed(ctx, 1))
    }

    @Test fun normalAndTravelModeNotificationsUnchanged() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE).edit().clear().commit()
        val today = LocalDate.now()
        val days = (40 downTo 0).map { Day(today.minusDays(it.toLong()).toString(), 50.0, 52.0) }
        Prefs.saveSnapshot(ctx, Snapshot(System.currentTimeMillis(), today.toString(), days, emptyList()), days.size)
        val ids = listOf(1, 2, 3, 4, 5, 6, 7, 8, 20, 21, 22, 23, 24, 25, 40, 60, 65, 66, 67, 68, 69, 70, 71, 72, 73, 74, 80, 88, 110, 111, 112, 113, 114, 115, 116, 117)
        assertEquals(PhaseNotify.Profile.NORMAL, PhaseStore.profile(ctx))
        for (id in ids) assertTrue("normal: $id", PhaseStore.notifyAllowed(ctx, id))
        // travelling (no race): the same
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(Travel.Stop(today.minusDays(1), today.plusDays(3), "Example City", Travel.Kind.HOTEL)), "paste", "placeholder"))
        assertEquals(PhaseNotify.Profile.NORMAL, PhaseStore.profile(ctx))
        for (id in ids) assertTrue("travel: $id", PhaseStore.notifyAllowed(ctx, id))
        TravelStore.saveTrip(ctx, null)
    }

    // ---------------------------------------------------------------- review fixes

    @Test fun writeNoticesAndTapResultsAreNeverGated() {
        val n = PhaseNotify
        for (p in PhaseNotify.Profile.entries) {
            for (id in listOf(40, 66, 67, 68, 69, PhaseNotify.LOAD_ADD_RESULT_ID, 115)) assertTrue("$p: write / tap notice $id goes out", n.allowed(id, p))
            assertTrue("$p: anything carrying Undo / Restore goes out", n.allowed(999, p, carriesUndo = true))
            assertTrue("$p: an unlisted id in normal or taper", p == PhaseNotify.Profile.PRE_RACE || p == PhaseNotify.Profile.RACE_DAY || n.allowed(999, p))
        }
        assertFalse("the load-gap push (71) is still held in a taper", n.allowed(71, PhaseNotify.Profile.TAPER))
        assertTrue("its tapped-Add result has its own id and goes out", n.allowed(PhaseNotify.LOAD_ADD_RESULT_ID, PhaseNotify.Profile.TAPER))
        assertTrue(71 !in n.WRITE_NOTICES && PhaseNotify.LOAD_ADD_RESULT_ID !in n.MORE_LOAD)
        assertTrue("the result goes out at once, as before", PhaseNotify.LOAD_ADD_RESULT_ID in NotifyQueue.URGENT)
        assertEquals(NotifySettings.G_LOAD, Notifier.groupOf(PhaseNotify.LOAD_ADD_RESULT_ID))
    }

    @Test fun positiveOnlyFromFourDaysBeforeTheRace() {
        val n = PhaseNotify
        val race = Streaks.RaceRef(d("2027-03-14"), "RACE_A", "Example race")
        fun at(daysOut: Int) = n.profile(RacePhases.on(race.date.minusDays(daysOut.toLong()), listOf(race)))
        assertEquals(PhaseNotify.Profile.TAPER, at(5))
        for (k in 1..4) assertEquals(PhaseNotify.Profile.PRE_RACE, at(k))
        assertEquals(PhaseNotify.Profile.RACE_DAY, at(0))
        // C race: 5-day taper, the last 4 days positive-only
        val c = Streaks.RaceRef(d("2027-03-14"), "RACE_C", "Example C")
        assertEquals(PhaseNotify.Profile.TAPER, n.profile(RacePhases.on(c.date.minusDays(5), listOf(c))))
        assertEquals(PhaseNotify.Profile.PRE_RACE, n.profile(RacePhases.on(c.date.minusDays(4), listOf(c))))
        // the classification
        assertFalse("a notice not marked positive is held", n.preRaceAllowed(4, positive = false))
        assertTrue(n.preRaceAllowed(PhaseNotify.RACE_MORNING_ID, positive = true))
        assertTrue("the app's own writes stay visible", n.preRaceAllowed(66, positive = false))
        assertTrue(n.preRaceAllowed(999, positive = false, carriesUndo = true))
        for (p in listOf(PhaseNotify.Profile.PRE_RACE, PhaseNotify.Profile.RACE_DAY))
            for (id in listOf(2, 3, 4, 5, 6, 7, 8, 20, 21, 22, 23, 24, 25, 60, 62, 70, 71, 72, 73, 80, 82, 110, 111, 112, 113, 114, 116, 117, PhaseNotify.RACE_MORNING_ID))
                assertFalse("$p: $id held unless positive", n.allowed(id, p))
        // the morning check follows it too: only when positive
        assertFalse(n.allowed(1, PhaseNotify.Profile.PRE_RACE)); assertTrue(n.allowed(1, PhaseNotify.Profile.PRE_RACE, positive = true))
        // positive weather only
        assertEquals("Cool and calm at the start, 48°F (9°C): great conditions", n.goodRaceWeather(9.0, 8.0, 10.0, 8.0))
        assertEquals("Mild at the start, 57°F (14°C): great conditions", n.goodRaceWeather(14.0, 14.0, 0.0, 18.0))
        assertNull("rain likely: no notice", n.goodRaceWeather(9.0, 8.0, 60.0, 8.0))
        assertNull("windy: no notice", n.goodRaceWeather(9.0, 8.0, 10.0, 30.0))
        assertNull("warm: no notice", n.goodRaceWeather(22.0, 22.0, 0.0, 5.0))
        assertNull("cold: no notice", n.goodRaceWeather(0.0, -3.0, 0.0, 5.0))
        assertNull("no forecast: no notice", n.goodRaceWeather(null, null, null, null))
    }

    @Test fun picksNeverChangeAWorkoutTwice() {
        val today = d("2026-12-16")
        val changedEasy = item("2026-12-17", "60m Easy", 60, 33.0, "- 60m 61-65%\n\n" + BuildKit.tagLine(BuildKit.Tag.BUILD_IN, "1h → 1h15 easy"))
        val loggedSubt = item("2026-12-18", "6'x6 SubT", 75, 70.0, subtDoc)
        val freshEasy = item("2026-12-19", "50m Easy", 50, 28.0, "- 50m 61-65%")
        val items = listOf(changedEasy, loggedSubt, freshEasy)
        val p = BuildKit.buildPicks(items, today, today, d("2026-12-21"), 0.55, "61-65%", BuildKit.Tag.BUILD_IN, changed = setOf(loggedSubt.id))
        assertTrue("text says it was changed: not extended again", p.picks.none { it.eventId == changedEasy.id })
        assertTrue("change log tags it: no second warm-up / cool-down", p.picks.none { it.eventId == loggedSubt.id })
        assertEquals(listOf(freshEasy.id), p.picks.filter { it.act == BuildKit.Act.EXTEND }.map { it.eventId })
        assertTrue(p.skips.any { it.text.contains("already changed") })
        // re-checked just before the write
        assertEquals("Already changed by the app", BuildKit.rewriteBlock(BuildKit.Act.EXTEND, changedEasy, emptySet()))
        assertEquals("Already changed by the app", BuildKit.rewriteBlock(BuildKit.Act.WUCD, loggedSubt, setOf(loggedSubt.id)))
        assertNull(BuildKit.rewriteBlock(BuildKit.Act.EXTEND, freshEasy, emptySet()))
        assertNotNull("70 min is outside 40–65", BuildKit.rewriteBlock(BuildKit.Act.EXTEND, item("2026-12-19", "Easy", 70, 38.0, "- 70m 61-65%"), emptySet()))
        assertNotNull("kind changed (now SubT)", BuildKit.rewriteBlock(BuildKit.Act.EXTEND, item("2026-12-19", "6'x6 SubT", 50, 50.0, subtDoc), emptySet()))
        assertNotNull("a double is never rewritten", BuildKit.rewriteBlock(BuildKit.Act.EXTEND, item("2026-12-19", BuildKit.DOUBLE_NAME, 40, 22.0, "- 40m 61-65%"), emptySet()))
        assertNull(BuildKit.rewriteBlock(BuildKit.Act.WUCD, item("2026-12-19", "6'x6 SubT", 75, 70.0, subtDoc), emptySet()))
        // taper: the long run and SubT reps are not cut twice
        val race = Streaks.RaceRef(d("2027-01-10"), "RACE_A", "Example Half")
        val long = item("2027-01-01", "Long run", 120, 80.0, "- 2h 61-65%")
        val subt = item("2027-01-06", "6'x6 SubT", 75, 70.0, subtDoc)
        val tp = BuildKit.taperPicks(listOf(long, subt), d("2026-12-28"), race, 0.55, setOf(long.id, subt.id))
        assertTrue(tp.picks.none { it.act == BuildKit.Act.LONG_CUT || it.act == BuildKit.Act.SUBT_REPS })
    }

    @Test fun doubleNeverOverlapsAnEveningRun() {
        val today = d("2026-12-16")
        fun run(date: String, start: Int?) = BuildKit.Item(nextId++, d(date), "45m Easy", "Run", 45, 25.0, "- 45m 61-65%", false, start)
        val items = listOf(run("2026-12-17", 7 * 60), run("2026-12-18", 17 * 60 + 45), run("2026-12-19", 17 * 60), run("2026-12-20", 18 * 60 + 10))
        val p = BuildKit.buildPicks(items, today, today, d("2026-12-21"), 0.55, "61-65%", BuildKit.Tag.BUILD_OUT)
        assertEquals("one a week, on a day with room", listOf(d("2026-12-17")), p.picks.filter { it.act == BuildKit.Act.DOUBLE }.map { it.date })
        assertEquals(2, p.skips.count { it.text.contains("slot") })
    }

    @Test fun travelPicksLeaveTaperAndRaceDaysAlone() {
        val today = d("2026-12-16")
        val race = Streaks.RaceRef(d("2026-12-27"), "RACE_C", "Example 10K")   // taper Dec 22–26
        val items = listOf(
            item("2026-12-20", "50m Easy", 50, 28.0, "- 50m 61-65%"),
            item("2026-12-23", "50m Easy", 50, 28.0, "- 50m 61-65%"),
            item("2026-12-27", "45m Easy", 45, 25.0, "- 45m 61-65%"),
            BuildKit.Item(nextId++, d("2026-12-27"), "Example 10K", "Other", 50, 60.0, null, race = true),
            BuildKit.Item(nextId++, d("2026-12-29"), "Parkrun-style event", "Other", 25, 30.0, null, race = true),
            item("2026-12-29", "50m Easy", 50, 28.0, "- 50m 61-65%"),
        )
        val p = BuildKit.buildPicks(items, today, today, d("2026-12-30"), 0.55, "61-65%", BuildKit.Tag.BUILD_IN, listOf(race))
        assertEquals("only the normal day", setOf(d("2026-12-20")), p.picks.map { it.date }.toSet())
        assertTrue("taper day skipped", p.skips.any { it.date == d("2026-12-23") && it.text.contains("taper") })
        assertTrue("race day skipped (race found by category, not type)", p.skips.any { it.date == d("2026-12-27") })
        assertTrue("a race event of another type still blocks its day", p.picks.none { it.date == d("2026-12-29") })
    }

    @Test fun streaksKeepTravelFirstAndHistoryUnchanged() {
        assertEquals("a travel day stays a travel day", TravelPhases.Phase.TRAVEL, RacePhases.dayPhase(TravelPhases.Phase.TRAVEL, TravelPhases.Phase.BUILD_OUT))
        assertEquals(TravelPhases.Phase.BUILD_OUT, RacePhases.dayPhase(TravelPhases.Phase.BUILD_IN, TravelPhases.Phase.BUILD_OUT))
        assertEquals(TravelPhases.Phase.BUILD_IN, RacePhases.dayPhase(TravelPhases.Phase.BUILD_IN, null))
        // a race before race mode started: no build-out leniency, whatever the 7 / 14 choice
        val old = listOf(Streaks.RaceRef(d("2026-10-04"), "RACE_A", "Old race"))
        for (out in RacePhases.OUT_LENGTHS) for (k in 1..14) assertNull(RacePhases.streakPhase(d("2026-10-04").plusDays(k.toLong()), old, out))
        val newer = listOf(Streaks.RaceRef(d("2026-12-20"), "RACE_A", "New race"))
        assertEquals(TravelPhases.Phase.BUILD_OUT, RacePhases.streakPhase(d("2026-12-25"), newer))
    }

    @Test fun restoredEventKeepsItsRecordsAndWindowsJoin() {
        val created = FixLog.Rec("a", 1L, "2026-12-20", FixLog.Why.BUILD_IN, FixLog.Kind.EVENT_CREATED, "111", "Build-in: double", null, null)
        val moved = FixLog.retargeted(created, "222")
        assertEquals("222", moved.target); assertEquals(created.id, moved.id); assertEquals(created.kind, moved.kind)
        val ctx: Context = ApplicationProvider.getApplicationContext()
        java.io.File(ctx.filesDir, "fixes.json").delete(); java.io.File(ctx.filesDir, "fixes.json.bak").delete()
        val dropped = FixLog.Rec("b", 2L, "2026-12-20", FixLog.Why.TAPER, FixLog.Kind.EVENT_DELETED, "111", "Taper: dropped double", null, null)
        FixLog.add(ctx, created, dropped)
        FixLog.retarget(ctx, "111", "222", except = "b")
        val all = FixLog.all(ctx).associateBy { it.id }
        assertEquals("the double's record follows it", "222", all["a"]!!.target)
        assertEquals("the drop record keeps the old id", "111", all["b"]!!.target)
        assertEquals(BuildKit.Tag.BUILD_IN, PhaseStore.tags(ctx)[222L])
        val trip = d("2026-12-01") to d("2026-12-31"); val race = d("2026-12-20") to d("2027-01-20")
        assertEquals(d("2026-12-01") to d("2027-01-20"), PhaseStore.union(trip, race))
        assertEquals(trip, PhaseStore.union(trip, null)); assertNull(PhaseStore.union(null, null))
    }
}
