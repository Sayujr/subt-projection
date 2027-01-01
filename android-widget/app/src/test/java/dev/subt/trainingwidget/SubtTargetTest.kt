package dev.subt.trainingwidget

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SubtTargetTest {
    private fun lap(sec: Int, w: Double?, hr: Double? = null, type: String = "WORK") = SubtTarget.Lap(sec, 4.0, w, hr, type)
    private fun doc(unit: String, k: String, a: Int, b: Int, sec: Int = 360) = JSONObject("""{"steps":[{"duration":900,"power":{"start":50,"end":60,"units":"%ftp"}},
        {"reps":3,"steps":[{"duration":$sec,"$k":{"start":$a,"end":$b,"units":"$unit"}},{"duration":60,"power":{"start":40,"end":50,"units":"%ftp"}}]}]}""")

    @Test fun percentTargetsUseThatDaysCp() {
        val laps = listOf(lap(900, 150.0), lap(360, 275.0), lap(60, 120.0), lap(361, 280.0), lap(60, 120.0), lap(359, 290.0))
        val s = SubtTarget.score("6'x3 SubT", null, doc("%ftp", "power", 90, 95), laps, 300.0, 190.0, 170.0)!!
        assertEquals(270.0, s.lo, 0.01); assertEquals(285.0, s.hi, 0.01); assertEquals(3, s.reps); assertEquals(18.0, s.minutes, 0.01)
        assertEquals(359 / 60.0, s.over, 0.01); assertTrue(s.saved)
        // the same watts on a day with a higher CP are under target
        assertEquals(18.0, SubtTarget.score("6'x3 SubT", null, doc("%ftp", "power", 90, 95), laps, 330.0, 190.0, 170.0)!!.under, 0.01)
    }

    @Test fun anEasyLapOfTheSameLengthIsNotARep() {
        val l = listOf(lap(360, 150.0), lap(360, 280.0))
        assertEquals(setOf(1), SubtTarget.pick("6'x3 SubT", null, doc("%ftp", "power", 90, 95), l, 300.0, 190.0, 170.0)!!.first)
    }

    @Test fun heartRateTargets() {
        val s = SubtTarget.score("SubT", null, doc("%hr", "hr", 80, 85), listOf(lap(360, 260.0, 155.0), lap(360, 262.0, 150.0)), 300.0, 190.0, null)!!
        assertTrue(s.hr); assertEquals(6.0, s.inMin, 0.01); assertEquals(6.0, s.under, 0.01)
    }

    @Test fun noSavedTargetFallsBackToTheNameAndThatDaysCp() {
        val s = SubtTarget.score("3'x10 repeats", null, null, listOf(lap(180, 260.0), lap(180, 240.0), lap(600, 260.0)), 300.0, 190.0, null)!!
        assertFalse(s.saved); assertEquals(1, s.reps); assertEquals(3.0, s.minutes, 0.01)
        assertNull(SubtTarget.score("60m Easy", "60m Easy", null, listOf(lap(180, 290.0)), 300.0, 190.0, null))
    }

    @Test fun thePlansNameCountsWhenTheRunHasAnother() = assertNotNull(SubtTarget.score("Morning Run", "6'x3 SubT", null, listOf(lap(360, 280.0)), 300.0, null, null))

    @Test fun goalsRingUsesTheSameReps() {
        val st = org.json.JSONArray("""[{"type":"time","data":[${(0 until 800).joinToString(",")}]},{"type":"heartrate","data":[${(0 until 800).joinToString(",") { "150" }}]}]""")
        val iv = JSONObject("""{"icu_intervals":[{"start_index":0,"end_index":360,"moving_time":360,"average_watts":245,"type":"WORK"},{"start_index":400,"end_index":760,"moving_time":360,"average_watts":280,"type":"WORK"}]}""")
        // 245 W is under 84 % of CP, yet inside the reach of the workout's own 90–95 % target: it was one of the reps
        assertEquals(12.0, Goals.zone("2026-06-02", "6'x2 SubT", st, iv, 800, 150.0, 300.0, null, doc("%ftp", "power", 90, 95)).subt, 0.05)
        assertEquals(6.0, Goals.zone("2026-06-02", "6'x2 SubT", st, iv, 800, 150.0, 300.0).subt, 0.05)
    }
}
