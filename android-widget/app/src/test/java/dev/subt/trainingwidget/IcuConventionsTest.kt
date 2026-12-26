package dev.subt.trainingwidget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** The app follows intervals.icu's numbers and conventions: Form as the athlete setting shows it, and Load / time as its calendar adds them up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IcuConventionsTest {
    private lateinit var ctx: Context

    @Before fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        Net.offline = true
        ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE).edit().clear().commit()
        FormCalc.percent = false
    }

    @After fun tearDown() { FormCalc.percent = false }

    // ---- Form as a percentage of Fitness (athlete setting icu_form_as_percent)

    @Test fun formPercentIsFitnessMinusFatigueOverFitness() {
        // invented numbers: Fitness 50, Fatigue 50.5 -> -1 % (-0.5 points)
        assertEquals(-1.0, FormCalc.of(50.0, 50.5, true), 1e-9)
        assertEquals(-0.5, FormCalc.of(50.0, 50.5, false), 1e-9)
        assertEquals(4.17, FormCalc.of(48.0, 46.0, true), 1e-2)
        assertEquals("no Fitness, no percentage", 0.0, FormCalc.of(0.0, 5.0, true), 0.0)
    }

    @Test fun formFormatsInTheSettingsUnit() {
        assertEquals("−7%", FormCalc.fmt(-7.2, true)); assertEquals("+5%", FormCalc.fmt(4.6, true)); assertEquals("0%", FormCalc.fmt(0.2, true))
        assertEquals("−7", FormCalc.fmt(-7.2, false)); assertEquals("+5", FormCalc.fmt(4.6, false)); assertEquals("0", FormCalc.fmt(0.2, false))
        assertEquals("−12%", FormCalc.plain(-11.6, true)); assertEquals("8", FormCalc.plain(8.2, false))
        FormCalc.percent = true
        assertEquals("%", FormCalc.unit); assertEquals("−2%", FormCalc.fmt(-2.0))
        FormCalc.percent = false
        assertEquals("", FormCalc.unit)
    }

    @Test fun atlForFormInvertsForm() {
        assertEquals(45.0, FormCalc.atlFor(50.0, 10.0, true), 1e-9)
        assertEquals(40.0, FormCalc.atlFor(50.0, 10.0, false), 1e-9)
        assertEquals(10.0, FormCalc.of(50.0, FormCalc.atlFor(50.0, 10.0, true), true), 1e-9)
    }

    @Test fun zonesAreClassifiedInTheSameUnitIntervalsUses() {
        // the same Fitness / Fatigue lands in different zones as points and as percent
        assertEquals(FormZone.GREY, FormZone.of(FormCalc.of(40.0, 50.0, false)))        // -10 points
        assertEquals(FormZone.OPTIMAL, FormZone.of(FormCalc.of(40.0, 50.0, true)))      // -25 %
        assertEquals(FormZone.HIGH_RISK, FormZone.of(FormCalc.of(50.0, 70.0, true)))    // -40 %
        assertEquals(FormZone.GREY, FormZone.of(FormCalc.of(50.0, 55.0, true)))         // exactly -10 % is Grey
        assertEquals(FormZone.FRESH, FormZone.of(FormCalc.of(50.0, 40.0, true)))        // +20 %
        assertEquals(FormZone.TRANSITION, FormZone.of(FormCalc.of(50.0, 30.0, true)))   // +40 %
        assertEquals(FormZone.TRANSITION, FormZone.of(25.0)); assertEquals(FormZone.FRESH, FormZone.of(24.9))
    }

    @Test fun dayFormFollowsTheSetting() {
        val d = Day("2026-12-07", 50.0, 60.0)
        assertEquals(-10.0, d.form, 1e-9)
        FormCalc.percent = true
        assertEquals(-20.0, d.form, 1e-9)
        assertEquals(-20.0, Race("2026-12-20", "r", "Run", "RACE_A", 50.0, 60.0).projForm!!, 1e-9)
        // the readout shows today the way intervals.icu's page does: whole numbers 58 and 60 give −3 %, not −4 %
        val today = Day("2027-03-08", 57.6, 60.1)
        assertEquals("−3%", FormCalc.fmt(today.shownForm))
        assertEquals("−4%", FormCalc.fmt(today.form))
        FormCalc.percent = false
    }

    @Test fun snapshotKeepsTheSettingTheWeekLoadsAndIntervalsRampAndEftp() {
        val t = LocalDate.now()
        val days = listOf(Day(t.minusDays(1).toString(), 56.0, 57.0), Day(t.toString(), 50.0, 48.0, load = 31.5, rampRate = 1.2244, runEftp = 341.789))
        val s = Snapshot(1L, t.toString(), days, emptyList(), formPercent = true, weekLoads = mapOf("2026-11-30" to 415))
        val back = Snapshot.fromJson(s.toJson())!!
        assertTrue(back.formPercent); assertEquals(mapOf("2026-11-30" to 415), back.weekLoads)
        assertTrue("reading a snapshot switches the unit", FormCalc.percent)
        assertEquals(1.2244, back.days.last().rampRate!!, 1e-9); assertEquals(341.789, back.days.last().runEftp!!, 1e-9)
        assertNull(back.days.first().rampRate)
        val old = Snapshot.fromJson(Snapshot(1L, t.toString(), days, emptyList()).toJson())!!
        assertFalse(old.formPercent); assertFalse("a snapshot without the setting is points", FormCalc.percent)
    }

    // ---- Streak rules are judged in the unit intervals.icu shows Form in

    private fun seed(days: List<Day>, percent: Boolean) {
        Prefs.saveSnapshot(ctx, Snapshot(System.currentTimeMillis(), LocalDate.now().toString(), days, emptyList(), formPercent = percent), days.size)
    }

    @Test fun streakWeeksUsePercentWhenIntervalsDoes() {
        val t = LocalDate.now()
        // Fitness 20, Fatigue 25: -5 points is in the Grey zone, but -25 % is not
        val series = (150 downTo 0).map { Day(t.minusDays(it.toLong()).toString(), 20.0, 25.0) }
        seed(series, percent = false)
        val pts = Streaks.compute(ctx)!!.weeks.filter { it.complete && it.passed != null }
        assertTrue(pts.size >= 8); assertTrue("points: all pass", pts.all { it.passed == true })
        seed(series, percent = true)
        val pct = Streaks.compute(ctx)!!.weeks.filter { it.complete && it.passed != null }
        assertTrue("percent: -25 % is outside Grey", pct.all { it.passed == false })
        assertTrue(pct.first().reasons.any { it.contains("%") && it.contains("Form") })
        // and steady -4 % weeks still pass
        seed((150 downTo 0).map { Day(t.minusDays(it.toLong()).toString(), 50.0, 52.0) }, percent = true)
        assertTrue(Streaks.compute(ctx)!!.weeks.filter { it.complete && it.passed != null }.all { it.passed == true })
    }

    @Test fun streakLoadIndexIsVersionedSoPastWeeksAreJudgedAgain() {
        ctx.getSharedPreferences("training_widget", Context.MODE_PRIVATE).edit().putString("load_index", """{"a":{"2026-11-30":1},"p":{}}""").commit()
        assertNull("the old activity-sum index is not read any more", Prefs.loadIndex(ctx))
        Prefs.saveLoadIndex(ctx, mapOf("2026-11-30" to 415), mapOf("2026-12-01" to 70))
        assertEquals(415, Prefs.loadIndex(ctx)!!.first["2026-11-30"])
    }

    @Test fun fitnessPlanWeekFormUsesTheUnit() {
        // seven rest days with intervals.icu's model ([LoadModel]): Fitness keeps exp(-7/42) of itself, Fatigue exp(-7/7) (the app used to
        // use the linear 41/42 and 6/7 here, which is not what intervals.icu does)
        val c = 50.0 * Math.exp(-7.0 / 42); val a = 50.0 * Math.exp(-7.0 / 7)
        assertEquals(c - a, FitnessPlan.formAfterWeek(50.0, 50.0, 0.0), 1e-9)
        FormCalc.percent = true
        assertEquals((c - a) / c * 100, FitnessPlan.formAfterWeek(50.0, 50.0, 0.0), 1e-9)
    }

    // ---- Load and time: intervals.icu's own totals (its week row 30 Nov - 6 Dec: Load 415, 10h48m)

    private fun w(d: String, name: String, secs: Int, load: Int, id: String?) =
        Workout(name, if (id != null && GymLink.isStravaId(id)) "" else "Run", secs, load, 0.0, WorkoutStatus.DONE, date = d, activityId = id)

    /** The week as the activity list gives it: Strava gym sessions are empty stubs. */
    private fun week() = listOf(
        w("2026-12-01", "SubT", 3707, 69, "i1"),
        w("2026-12-02", "Run", 3293, 33, "i2"), w("2026-12-02", "Walk", 1101, 5, "i3"), w("2026-12-02", "Gym copy", 974, 5, "i4"), w("2026-12-02", "Activity", 0, 0, "21209086804"),
        w("2026-12-03", "Walk", 164, 0, "i5"), w("2026-12-03", "Run", 4170, 73, "i6"), w("2026-12-03", "Gym copy", 1430, 5, "i7"), w("2026-12-03", "Walk", 352, 2, "i8"), w("2026-12-03", "Activity", 0, 0, "21221069724"),
        w("2026-12-04", "Run", 3843, 41, "i9"), w("2026-12-04", "Gym copy", 1282, 5, "i10"), w("2026-12-04", "Activity", 0, 0, "21231183216"),
        w("2026-12-05", "SubT", 4398, 78, "i11"), w("2026-12-05", "Gym copy", 2085, 5, "i12"), w("2026-12-05", "Walk", 367, 2, "i13"), w("2026-12-05", "Activity", 0, 0, "21244031138"),
        w("2026-12-06", "Long", 7095, 82, "i14"),
    )

    private val dayTotals = mapOf(
        "2026-11-30" to LoadTotals.Tot(0, 0), "2026-12-01" to LoadTotals.Tot(69, 3707), "2026-12-02" to LoadTotals.Tot(43, 6319),
        "2026-12-03" to LoadTotals.Tot(84, 7507), "2026-12-04" to LoadTotals.Tot(46, 5576), "2026-12-05" to LoadTotals.Tot(91, 8705),
        "2026-12-06" to LoadTotals.Tot(82, 7095),
    )

    @Test fun weekLoadAndTimeComeFromIntervalsDailyTotals() {
        val raw = week()
        assertEquals("summing the activity list misses the Strava sessions", 405, LoadTotals.doneLoad(raw))
        val fixed = LoadTotals.reconcile(raw, dayTotals)
        assertEquals(415, LoadTotals.doneLoad(fixed))
        assertEquals(38909, fixed.sumOf { it.seconds })
        // the shortfall sits on that day's Strava stub, so no extra row appears
        assertEquals(raw.size, fixed.size)
        assertEquals(4, fixed.single { it.activityId == "21221069724" }.load)
        assertEquals(6, fixed.single { it.activityId == "21244031138" }.load)
        assertEquals("no heart-rate load on that stub", 0, fixed.single { it.activityId == "21209086804" }.load)
        assertEquals(951, fixed.single { it.activityId == "21209086804" }.seconds)
        assertEquals("a day that already adds up is left alone", raw.filter { it.date == "2026-12-06" }, fixed.filter { it.date == "2026-12-06" })
    }

    @Test fun weekTotalsFromTheWeekRowGiveTheSameWeek() {
        val fixed = LoadTotals.reconcile(week(), mapOf("2026-11-30" to LoadTotals.Tot(415, 38909)), LoadTotals::mondayOf)
        assertEquals(415, LoadTotals.doneLoad(fixed)); assertEquals(38909, fixed.sumOf { it.seconds })
        assertEquals("2026-11-30", LoadTotals.mondayOf("2026-12-06")); assertEquals("2026-12-07", LoadTotals.mondayOf("2026-12-07"))
    }

    @Test fun loadWithNoStravaStubShowsAsOther() {
        val items = listOf(w("2026-12-03", "Run", 4170, 73, "i6"))
        val fixed = LoadTotals.reconcile(items, mapOf("2026-12-03" to LoadTotals.Tot(80, 5000)))
        assertEquals(2, fixed.size)
        val other = fixed.single { it.name == LoadTotals.OTHER_NAME }
        assertEquals(7, other.load); assertEquals(830, other.seconds); assertEquals("2026-12-03", other.date); assertNull(other.activityId)
        assertEquals(80, LoadTotals.doneLoad(fixed))
        // no totals (offline) or planned sessions: nothing changes
        assertEquals(items, LoadTotals.reconcile(items, emptyMap()))
        val planned = items + Workout("Plan", "Run", 3600, 40, 0.0, WorkoutStatus.PLANNED, date = "2026-12-03")
        assertEquals(40, LoadTotals.reconcile(planned, mapOf("2026-12-03" to LoadTotals.Tot(73, 4170))).single { it.status == WorkoutStatus.PLANNED }.load)
    }

    // ---- hidden (Strava) activities get their sport, time and load from intervals.icu's split per sport

    private val half = mapOf("WeightTraining" to LoadFactors.F(0.5, 0.3))
    private fun stub(d: String, id: String, start: String? = null) = Workout("Intervals.icu Activity", "", 0, 0, 0.0, WorkoutStatus.DONE, date = d, activityId = id, startLocal = start)
    private val cat = { n: String, c: Int, l: Int, s: Int -> LoadTotals.Cat(n, c, l, s) }

    @Test fun oneHiddenActivityGetsItsSportTimeAndExactLoad() {
        val d = "2026-11-10"
        val run = w(d, "Run", 3000, 40, "i1")
        // a bike ride
        val tot = LoadTotals.Tot(52, 4800, listOf(cat("Run", 1, 40, 3000), cat("Ride", 1, 12, 1800)))
        val ride = LoadTotals.reconcile(listOf(run, stub(d, "20000000001")), mapOf(d to tot), factors = half).single { it.activityId != "i1" }
        assertEquals("Ride", ride.name); assertEquals("Ride", ride.type); assertEquals(12, ride.load); assertEquals(1800, ride.seconds)
        // no load in intervals.icu: 0, never made up
        val none = LoadTotals.Tot(40, 3300, listOf(cat("Run", 1, 40, 3000), cat("Ride", 1, 0, 300)))
        val r0 = LoadTotals.reconcile(listOf(run, stub(d, "20000000001")), mapOf(d to none), factors = half).single { it.activityId != "i1" }
        assertEquals("Ride", r0.name); assertEquals(0, r0.load); assertEquals(300, r0.seconds)
        // gym counts half: 7 is 3.5 on the day, shown as 4; the unrounded day load gives the 7 back
        val gym = LoadTotals.Tot(44, 4500, listOf(cat("Run", 1, 40, 3000), cat("Workout", 1, 4, 1500)))
        val g = LoadTotals.reconcile(listOf(run, stub(d, "20000000001")), mapOf(d to gym), factors = half, dayFit = mapOf(d to 43.5)).single { it.activityId != "i1" }
        assertEquals("Gym", g.name); assertEquals("WeightTraining", g.type); assertEquals(7, g.load); assertEquals(1500, g.seconds)
    }

    @Test fun twoHiddenActivitiesAreToldApartByHevysStartElseEstimated() {
        val d = "2026-11-10"
        val items = listOf(w(d, "Run", 3000, 40, "i1"), stub(d, "20000000001", "2026-11-10T18:00:20"), stub(d, "20000000002", "2026-11-10T19:30:00"))
        val tot = mapOf(d to LoadTotals.Tot(55, 6000, listOf(cat("Run", 1, 40, 3000), cat("Workout", 1, 3, 1200), cat("Ride", 1, 12, 1800))))
        try {
            LoadTotals.hevyStarts = { listOf(java.time.Instant.parse("2026-11-10T23:00:20Z")) }
            val r = LoadTotals.reconcile(items, tot, factors = half).associateBy { it.activityId }
            assertEquals("Gym" to 6, r["20000000001"]!!.let { it.name to it.load })
            assertEquals("Ride" to 12, r["20000000002"]!!.let { it.name to it.load })
            LoadTotals.hevyStarts = null
            val e = LoadTotals.reconcile(items, tot, factors = half).filter { it.activityId != "i1" }
            assertTrue("can't be told apart: said so (${e.map { it.name }})", e.all { it.name.endsWith(LoadTotals.EST) })
            assertEquals(3000, e.sumOf { it.seconds })
        } finally { LoadTotals.hevyStarts = null }
    }

    @Test fun hiddenActivityIsMatchedToHevyByItsStartInAnyTimeZone() {
        val h = java.time.Instant.parse("2026-11-10T23:00:20Z")
        assertTrue(GymLink.sameStart(stub("2026-11-10", "2", "2026-11-10T18:00:20"), h))
        assertTrue(GymLink.sameStart(stub("2026-11-10", "2", "2026-11-10T15:00:21"), h))
        assertFalse(GymLink.sameStart(stub("2026-11-10", "2", "2026-11-10T18:04:20"), h))
        assertFalse(GymLink.sameStart(stub("2026-11-10", "2", null), h))
    }

    // ---- Gym: intervals.icu's load stands; the planned load goes on a copy only when the session has none (no heart rate)

    @Test fun copyTakesThePlannedLoadOnlyWhenIntervalsHasNoLoadForTheStravaSession() {
        // the Strava session has a heart-rate load: the copy must be 0, whatever it carries
        assertEquals(0, GymLink.copyLoadDecision(copyLoad = 5, plannedLoad = 5, stravaLoad = 4, synced = true))
        assertNull(GymLink.copyLoadDecision(copyLoad = 0, plannedLoad = 5, stravaLoad = 4, synced = true))
        // no heart rate (Strava session at 0): the planned load goes on the copy
        assertEquals(5, GymLink.copyLoadDecision(copyLoad = 0, plannedLoad = 5, stravaLoad = 0, synced = true))
        assertNull("nothing planned, nothing to copy", GymLink.copyLoadDecision(0, 0, 0, true))
        assertNull("not before the session has synced", GymLink.copyLoadDecision(0, 5, 0, false))
        // a planned load put there earlier is not undone while there is still no load on the Strava session
        assertNull(GymLink.copyLoadDecision(copyLoad = 5, plannedLoad = 5, stravaLoad = 0, synced = true))
        // ... but is taken off when the heart rate arrives later and the session would count twice
        assertEquals(0, GymLink.copyLoadDecision(copyLoad = 5, plannedLoad = 5, stravaLoad = 2, synced = true))
    }

    @Test fun stravaGymLoadAndSyncComeFromTheReconciledStubs() {
        val stub = Workout("Activity", "", 1391, 4, 0.0, WorkoutStatus.DONE, date = "2026-12-03", activityId = "21221069724")
        val run = Workout("Run", "Run", 4170, 73, 0.0, WorkoutStatus.DONE, date = "2026-12-03", activityId = "i6")
        assertEquals(4, GymLink.stravaGymLoad(listOf(stub, run), "2026-12-03"))
        assertEquals(0, GymLink.stravaGymLoad(listOf(stub, run), "2026-12-04"))
        assertTrue(GymLink.stravaGymSynced(listOf(stub, run), "2026-12-03", "2026-12-03"))              // time on it today: arrived
        assertFalse(GymLink.stravaGymSynced(listOf(stub.copy(seconds = 0), run), "2026-12-03", "2026-12-03"))
        assertTrue(GymLink.stravaGymSynced(emptyList(), "2026-12-02", "2026-12-03"))                    // a past day is final
    }
}
