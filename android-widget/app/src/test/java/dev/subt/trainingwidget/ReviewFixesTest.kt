package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.LocalTime

/** Review fixes: Hevy re-send keeps weights, merged lap type, which Tuesday, the monthly report's window, the data question. Made-up data. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReviewFixesTest {
    private fun set(w: Double?) = JSONObject().put("type", "normal").put("weight_kg", w ?: JSONObject.NULL).put("reps", 10)
    private fun ex(t: String, vararg w: Double?) = JSONObject().put("exercise_template_id", t).put("sets", JSONArray().apply { w.forEach { put(set(it)) } })
    private fun routine(vararg e: JSONObject) = JSONObject().put("title", "Core A").put("exercises", JSONArray().apply { e.forEach { put(it) } })
    private fun weights(r: JSONObject, i: Int): List<Double?> {
        val s = r.getJSONArray("exercises").getJSONObject(i).getJSONArray("sets")
        return (0 until s.length()).map { j -> s.getJSONObject(j).let { if (it.isNull("weight_kg")) null else it.getDouble("weight_kg") } }
    }

    @Test fun hevyResendKeepsWeights() {
        val current = routine(ex("SQ", 20.0, 22.5, 25.0), ex("PL", null, null), ex("SQ", 10.0))
        val after = routine(ex("SQ", null, null, null, null), ex("BR", null), ex("PL", null, null), ex("SQ", null, null))
        val out = HevySend.keepWeights(after, current)
        // 1st squat takes the 1st squat's weights by set position; the extra 4th set stays empty
        assertEquals(listOf(20.0, 22.5, 25.0, null), weights(out, 0))
        // a new exercise and one without weights stay empty
        assertEquals(listOf<Double?>(null), weights(out, 1))
        assertEquals(listOf<Double?>(null, null), weights(out, 2))
        // the 2nd squat matches the 2nd squat in Hevy
        assertEquals(listOf(10.0, null), weights(out, 3))
        // the input is not changed
        assertEquals(listOf<Double?>(null, null, null, null), weights(after, 0))
    }

    @Test fun hevyMatchesOnlyRoutinesThisAppMade() {
        assertTrue(HevySend.madeByApp(JSONObject().put("notes", "From intervals.icu › Strength")))
        assertFalse(HevySend.madeByApp(JSONObject().put("notes", "my own routine")))
        assertFalse(HevySend.madeByApp(JSONObject().put("notes", JSONObject.NULL)))
        assertFalse(HevySend.madeByApp(JSONObject()))
    }

    @Test fun mergedLapType() {
        assertEquals("WORK", LapJoin.mergedType("WORK", "WORK"))
        assertEquals("RECOVERY", LapJoin.mergedType("RECOVERY", "RECOVERY"))
        assertEquals("RECOVERY", LapJoin.mergedType("RECOVERY", "WORK"))
        assertEquals("WORK", LapJoin.mergedType("WORK", "RECOVERY"))
        assertEquals("RECOVERY", LapJoin.mergedType(null, "RECOVERY"))
        assertEquals("WORK", LapJoin.mergedType(null, null))
        val laps = JSONArray().put(JSONObject().put("type", "RECOVERY").put("start_index", 0).put("end_index", 100))
            .put(JSONObject().put("type", "RECOVERY").put("start_index", 100).put("end_index", 160))
        assertEquals("RECOVERY", LapJoin.mergeBody(laps, 0)!!.getJSONObject(0).getString("type"))
    }

    @Test fun whichTuesday() {
        val mon = LocalDate.of(2027, 3, 1)   // a Monday
        val tue = mon.plusDays(1)
        val nextTue = tue.plusWeeks(1)
        assertEquals(tue, MechTuesday.target(mon, LocalTime.of(20, 0), null))
        assertEquals(nextTue, MechTuesday.target(mon.plusDays(2), LocalTime.of(8, 0), false))
        // Tuesday: not done yet → today; done → next week
        assertEquals(tue, MechTuesday.target(tue, LocalTime.of(18, 0), false))
        assertEquals(nextTue, MechTuesday.target(tue, LocalTime.of(7, 0), true))
        // Tuesday, can't tell: 14:00 decides
        assertEquals(tue, MechTuesday.target(tue, LocalTime.of(13, 59), null))
        assertEquals(nextTue, MechTuesday.target(tue, LocalTime.of(14, 0), null))
    }

    @Test fun monthlyReportCatchesUpToThe5th() {
        val at = 9 * 60 + 10
        val t = LocalTime.of(10, 0)
        for (d in 1..5) assertTrue("day $d", MechMonthlyNotify.due(LocalDate.of(2027, 2, d), t, at, "2027-01"))
        assertFalse(MechMonthlyNotify.due(LocalDate.of(2027, 2, 6), t, at, "2027-01"))
        assertFalse("already sent on the 1st", MechMonthlyNotify.due(LocalDate.of(2027, 2, 3), t, at, "2027-02"))
        assertTrue("never sent before", MechMonthlyNotify.due(LocalDate.of(2027, 2, 4), t, at, null))
        assertFalse("before the set time on the 2nd", MechMonthlyNotify.due(LocalDate.of(2027, 2, 2), LocalTime.of(9, 0), at, null))
    }

    @Test fun firstDownloadQuestion() {
        assertEquals(MechDataWarn.Step.GO, MechDataWarn.step(firstLoad = true, mobile = false, choice = null, tapped = false))
        assertEquals(MechDataWarn.Step.GO, MechDataWarn.step(firstLoad = false, mobile = true, choice = null, tapped = false))
        assertEquals(MechDataWarn.Step.ASK, MechDataWarn.step(firstLoad = true, mobile = true, choice = null, tapped = false))
        assertEquals(MechDataWarn.Step.GO, MechDataWarn.step(firstLoad = true, mobile = true, choice = true, tapped = false))
        assertEquals(MechDataWarn.Step.WAIT, MechDataWarn.step(firstLoad = true, mobile = true, choice = false, tapped = false))
        assertEquals("Refresh asks again", MechDataWarn.Step.ASK, MechDataWarn.step(firstLoad = true, mobile = true, choice = false, tapped = true))
    }
}
