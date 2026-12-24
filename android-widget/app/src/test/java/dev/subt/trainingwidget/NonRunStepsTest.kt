package dev.subt.trainingwidget

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Non-running steps: the maths, the cadence estimate, the 7k streak, the travel rule, the Health Connect "adds" line. Made-up numbers. Robolectric for org.json. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NonRunStepsTest {
    private val today = LocalDate.of(2026, 12, 17)
    private fun d(back: Long) = today.minusDays(back)

    // ---------------------------------------------------------------- maths

    @Test fun nonRunningIsStepsMinusRunSteps() {
        assertEquals(8000, NonRunSteps.nonRunning(20000, 12000))
        assertEquals(15000, NonRunSteps.nonRunning(15000, null))
    }

    @Test fun countBelowRunStepsShowsTheCountUpdating() {
        // the wellness steps lag the run: the count is shown as it is (marked updating), never clamped to 0
        assertEquals(9000, NonRunSteps.nonRunning(9000, 12500))
        assertTrue(NonRunSteps.updating(9000, 12500))
        assertFalse(NonRunSteps.updating(12500, 12500))
        assertFalse(NonRunSteps.updating(9000, null))
        assertEquals(0, NonRunSteps.nonRunning(12500, 12500))
        assertEquals("9,000 steps · updating (12,500 run steps not in the count yet)", NonRunSteps.breakdown(9000, NonRunSteps.Day(12500, false)))
        assertEquals(mapOf(today to 9000), NonRunSteps.nonRunningMap(mapOf(today to 9000), mapOf(today to NonRunSteps.Day(12500, false))))
    }

    @Test fun fieldWinsOverEstimate() {
        val r = NonRunSteps.ofRun(11500.0, 85.0, 3600)!!
        assertEquals(11500, r.steps)
        assertFalse(r.estimated)
    }

    @Test fun estimateFromCadenceWhenFieldMissing() {
        // 85 per foot × 2 × 3,600 s / 60 = 10,200
        val r = NonRunSteps.ofRun(null, 85.0, 3600)!!
        assertEquals(10200, r.steps)
        assertTrue(r.estimated)
        // a zero field counts as missing
        assertTrue(NonRunSteps.ofRun(0.0, 85.0, 3600)!!.estimated)
    }

    @Test fun noFieldNoCadenceIsUnknown() {
        assertNull(NonRunSteps.ofRun(null, null, 3600))
        assertNull(NonRunSteps.ofRun(null, 85.0, 0))
    }

    @Test fun fromActivityJson() {
        val withField = JSONObject().put("type", "Run").put("start_date_local", "2026-12-17T07:10:00").put("moving_time", 3000)
            .put("average_cadence", 84.0).put("RunSteps", 9876.0)
        assertEquals("2026-12-17" to NonRunSteps.Run(9876, false), NonRunSteps.fromActivity(withField))
        val noField = JSONObject().put("type", "TrailRun").put("start_date_local", "2026-12-16T07:10:00").put("moving_time", 1800).put("average_cadence", 80.0)
        assertEquals("2026-12-16" to NonRunSteps.Run(4800, true), NonRunSteps.fromActivity(noField))
        val walk = JSONObject().put("type", "Walk").put("start_date_local", "2026-12-16T12:00:00").put("moving_time", 1800).put("average_cadence", 55.0)
        assertNull(NonRunSteps.fromActivity(walk))
        val nullField = JSONObject().put("type", "Run").put("start_date_local", "2026-12-15T07:00:00").put("moving_time", 600).put("average_cadence", 90.0).put("RunSteps", JSONObject.NULL)
        assertEquals(NonRunSteps.Run(1800, true), NonRunSteps.fromActivity(nullField)!!.second)
    }

    @Test fun runsAddUpPerDayAndMarkEstimates() {
        val m = NonRunSteps.perDay(listOf("2026-12-17" to NonRunSteps.Run(6000, false), "2026-12-17" to NonRunSteps.Run(2000, true), "2026-12-16" to NonRunSteps.Run(5000, false)))
        assertEquals(NonRunSteps.Day(8000, true), m["2026-12-17"])
        assertEquals(NonRunSteps.Day(5000, false), m["2026-12-16"])
    }

    @Test fun mapSubtractsOnlyRunDays() {
        val steps = mapOf(d(1) to 18000, today to 9000)
        val runs = mapOf(d(1) to NonRunSteps.Day(10000, false))
        assertEquals(mapOf(d(1) to 8000, today to 9000), NonRunSteps.nonRunningMap(steps, runs))
    }

    @Test fun breakdownText() {
        assertEquals("14,200 steps − 6,100 run steps = 8,100 non-running", NonRunSteps.breakdown(14200, NonRunSteps.Day(6100, false)))
        assertEquals("14,200 steps − ≈ 6,100 run steps (estimated) = 8,100 non-running", NonRunSteps.breakdown(14200, NonRunSteps.Day(6100, true)))
        assertEquals("9,000 steps · no run", NonRunSteps.breakdown(9000, null))
    }

    @Test fun storageRoundTripAndRangeReplace() {
        val stored = NonRunSteps.fromJson(NonRunSteps.toJson(mapOf("2026-12-01" to NonRunSteps.Day(9000, false), "2026-12-16" to NonRunSteps.Day(7000, true))))
        assertEquals(NonRunSteps.Day(7000, true), stored[LocalDate.of(2026, 12, 16)])
        // 12-16's run was removed in intervals.icu: dropped; 12-01 is outside the range: kept
        val out = NonRunSteps.replaceRange(stored, LocalDate.of(2026, 12, 10), today, mapOf("2026-12-17" to NonRunSteps.Day(5000, false)))
        assertEquals(setOf("2026-12-01", "2026-12-17"), out.keys)
    }

    // ---------------------------------------------------------------- 7k streak

    @Test fun sevenKStreakCountsNonRunningSteps() {
        // all steps pass 10k every day, but day 1 back was mostly a run: its non-running steps miss 7k and break the 7k streak
        val steps = mapOf(d(4) to 12000, d(3) to 11000, d(2) to 13000, d(1) to 16000, today to 8000)
        val runs = mapOf(d(1) to NonRunSteps.Day(12000, false))
        val non = NonRunSteps.nonRunningMap(steps, runs)
        val s = NonRunSteps.streak(non, today)
        assertEquals(1, s.current)
        assertEquals(3, s.best)
        // the 10k day streak on all steps is untouched by runs
        assertEquals(4, Steps.dayStreak(steps, today, 10000).best)
    }

    @Test fun todayKeepsTheStreakAliveUntilItPasses() {
        val non = mapOf(d(2) to 7500, d(1) to 9000, today to 3000)
        assertEquals(2, NonRunSteps.streak(non, today).current)
    }

    // ---------------------------------------------------------------- travel rule

    @Test fun countRunningToggleHoldsForTodayOnly() {
        assertTrue(NonRunSteps.countRunningOn(today.toString(), today))
        assertFalse("resets the next day", NonRunSteps.countRunningOn(today.toString(), today.plusDays(1)))
        assertFalse(NonRunSteps.countRunningOn(null, today))
    }

    @Test fun travelDaysCountNonRunningUnlessToggled() {
        assertTrue(NonRunSteps.useNonRunning(today, today, travel = true, countRunningToday = false))
        assertFalse(NonRunSteps.useNonRunning(today, today, travel = true, countRunningToday = true))
        assertFalse("home: all steps", NonRunSteps.useNonRunning(today, today, travel = false, countRunningToday = false))
        assertTrue("the toggle is today's only", NonRunSteps.useNonRunning(d(1), today, travel = true, countRunningToday = true))
    }

    @Test fun forTargetsPerDay() {
        val steps = mapOf(d(2) to 15000, d(1) to 22000, today to 21000)
        val runs = mapOf(d(2) to NonRunSteps.Day(5000, false), d(1) to NonRunSteps.Day(9000, false), today to NonRunSteps.Day(8000, true))
        val travel = setOf(d(1), today)
        val off = NonRunSteps.forTargets(steps, runs, today, { it in travel }, countRunningToday = false)
        assertEquals("home day keeps all steps", 15000, off[d(2)])
        assertEquals(13000, off[d(1)])
        assertEquals(13000, off[today])
        val on = NonRunSteps.forTargets(steps, runs, today, { it in travel }, countRunningToday = true)
        assertEquals("toggled: today counts all", 21000, on[today])
        assertEquals("earlier travel days stay non-running", 13000, on[d(1)])
    }

    // ---------------------------------------------------------------- Health Connect names the app

    @Test fun addingOnTopNamesTheApps() {
        val label = { pkg: String -> if (pkg == "com.example.fit") "Google Fit" else "Other" }
        val origins = mapOf(StepsCheck.GARMIN_PKG to 17238, "com.example.fit" to 15805)
        assertEquals("Health Connect shows 33,043: Google Fit adds 15,805 on top", StepsCheck.addingOnTop(33043, origins, label))
        assertEquals("Health Connect shows 20,000: another app is adding on top", StepsCheck.addingOnTop(20000, mapOf(StepsCheck.GARMIN_PKG to 17238), label))
        assertFalse(StepsCheck.DOUBLE_HINT.contains("priority", ignoreCase = true))
    }
}
