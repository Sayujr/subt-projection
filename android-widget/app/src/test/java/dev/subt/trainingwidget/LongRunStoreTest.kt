package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Reading intervals.icu's activity fields and streams for the long-run report (made-up numbers). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LongRunStoreTest {
    @Test fun rowTakesIntervalsOwnFields() {
        val a = JSONObject().put("id", "i1").put("start_date_local", "2026-11-29T08:00:00").put("name", "Sunday long").put("type", "Run")
            .put("moving_time", 7560).put("icu_rpe", 4).put("session_rpe", 504).put("carbs_ingested", 105).put("decoupling", 4.2)
            .put("icu_training_load", 150).put("icu_average_watts", 240).put("icu_ftp", 300)
        val r = LongRunStore.rowOf(a)
        assertEquals("2026-11-29", r.date); assertEquals(4, r.rpe); assertEquals(504.0, r.sessionRpe!!, 1e-9)
        assertEquals(4.2, r.decoupling!!, 1e-9); assertEquals(50.0, r.gph!!, 1e-9); assertEquals(0.8, r.pctCp!!, 1e-9)
        assertTrue(r.isLong); assertTrue(r.carbsPrompt)
        val empty = LongRunStore.rowOf(JSONObject().put("id", "i2").put("type", "Run").put("icu_rpe", JSONObject.NULL).put("moving_time", 1800))
        assertNull(empty.rpe); assertNull(empty.carbs); assertNull(empty.decoupling); assertFalse(empty.carbsPrompt)
        // round trip through the cache format
        assertEquals(r, LongRunStore.RunRow.fromJson(r.toJson()))
    }

    @Test fun emptyMeansNothingThere() {
        assertTrue(LongRunStore.isEmptyField(JSONObject(), "carbs_ingested"))
        assertTrue(LongRunStore.isEmptyField(JSONObject().put("carbs_ingested", JSONObject.NULL), "carbs_ingested"))
        assertFalse("0 g of carbs is an answer", LongRunStore.isEmptyField(JSONObject().put("carbs_ingested", 0), "carbs_ingested"))
        assertTrue("RPE runs 1–10, so 0 is empty", LongRunStore.isEmptyField(JSONObject().put("icu_rpe", 0), "icu_rpe"))
        assertFalse(LongRunStore.isEmptyField(JSONObject().put("icu_rpe", 5), "icu_rpe"))
    }

    @Test fun streamsAreParsed() {
        fun st(type: String, vararg v: Double?, name: String? = null) = JSONObject().put("type", type).putOpt("name", name)
            .put("data", JSONArray().apply { v.forEach { put(it ?: JSONObject.NULL) } })
        val arr = JSONArray().put(st("watts", 250.0, 251.0)).put(st("cadence", 90.0, 0.0)).put(st("StrydGroundTime", 0.24, 0.25))
            .put(st("x9", 60.0, 61.0, name = "Form Power")).put(st("heartrate", 140.0, null))
        val s = LongRunStore.parse(arr)
        assertEquals(listOf(250.0, 251.0), s.watts)
        assertEquals(180.0, s.spm[0]!!, 1e-9); assertNull(s.spm[1])
        assertEquals(240.0, s.gctMs[0]!!, 1e-9)
        assertEquals(60.0, s.formPower[0]!!, 1e-9)
        assertNull(s.hr[1])
        assertTrue(s.vel.isEmpty())
    }
}
