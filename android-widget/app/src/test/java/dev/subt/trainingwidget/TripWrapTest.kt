package dev.subt.trainingwidget

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** The trip wrap-up card. All numbers are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TripWrapTest {
    private val start = LocalDate.of(2025, 3, 10); private val end = LocalDate.of(2025, 3, 12)
    private fun d(day: Int, ctl: Double, load: Double?) = Day(LocalDate.of(2025, 3, day).toString(), ctl, 40.0, load = load)
    private fun ev(day: Int, name: String, load: Int, paired: String?, type: String = "Run") = JSONObject().put("category", "WORKOUT").put("type", type).put("name", name)
        .put("icu_training_load", load).put("start_date_local", "2025-03-${day}T00:00:00").put("paired_activity_id", paired ?: JSONObject.NULL)
    private fun act(day: Int, sec: Int, type: String = "Run") = JSONObject().put("type", type).put("moving_time", sec).put("start_date_local", "2025-03-${day}T07:00:00")

    @Test fun plannedAgainstDone() {
        val days = listOf(d(9, 40.0, 50.0), d(10, 39.6, 30.0), d(11, 39.2, 0.0), d(12, 39.4, 70.0), d(13, 39.9, 60.0))
        val events = listOf(ev(10, "Easy 40", 30, "i1"), ev(11, "3'x10 Repeats", 70, null), ev(12, "6'x6 Repeats", 70, "i2"), ev(12, "Gym", 5, null, "WeightTraining"), ev(13, "Easy 60", 40, null), ev(9, "Easy 30", 20, "i0"))
        val acts = listOf(act(10, 2400), act(12, 4320), act(12, 9000, "Walk"), act(13, 7200))
        val steps = mapOf(LocalDate.of(2025, 3, 10) to 12_000, LocalDate.of(2025, 3, 12) to 16_000, LocalDate.of(2025, 3, 13) to 30_000)
        val back = FitnessBack.Back(40.0, start.minusDays(1), LocalDate.of(2025, 3, 20), 41.0, LocalDate.of(2025, 4, 1))
        val c = TripWrap.of(start, end, days, events, acts, steps, 1, back)!!
        assertEquals(3, c.days)
        assertEquals(listOf(
            "Load" to "100 of 175 planned", "SubT minutes" to "36 of 66", "Planned runs" to "2 done · 1 not done · 1 moved", "Longest run" to "1h12",
            "Steps a day" to "14,000 non-running", "Fitness" to "40.0 → 39.4", "Back to your pre-trip 40.0" to "20 Mar",
        ), c.rows.map { it.label to it.value })
        assertEquals(TripWrap.WARN, c.rows.first { it.label == "Fitness" }.tone)
        assertEquals(c.rows.map { it.value }, TripWrap.Card.fromJson(c.toJson())!!.rows.map { it.value })
    }

    @Test fun aPlannedRunWithoutARunIsNamed() {
        val days = listOf(d(9, 40.0, 50.0), d(10, 39.6, 30.0), d(11, 39.2, 0.0), d(12, 39.4, 70.0))
        val c = TripWrap.of(start, end, days, listOf(ev(10, "Easy 40", 30, null), ev(11, "6'x6 Repeats", 70, null)), listOf(act(10, 2400)), emptyMap(), 0, null)!!
        assertEquals("the run on the 10th counts though it isn't paired", 1, c.missed.size); assertEquals(true, c.missed[0].startsWith("11 Mar: no run found for 6'x6"))
        assertEquals(c.missed, TripWrap.Card.fromJson(c.toJson())!!.missed)
    }

    @Test fun cardsSavedByAnOlderVersionStillRead() {
        val c = TripWrap.Card.fromJson("{\"d\":3,\"r\":[{\"l\":\"Load\",\"v\":\"1 of 2\",\"t\":0}]}")!!; assertEquals(3, c.days); assertEquals(emptyList<String>(), c.missed); assertEquals(false, c.estimate)
    }

    @Test fun coachNoteWords() {
        assertEquals("added to the day's Coach notes: rep results and 3 comments", CoachSync.said(false, true, 3)); assertEquals("new Coach notes note for the day: 1 comment", CoachSync.said(true, false, 1))
    }

    @Test fun nothingKnownNoCard() {
        assertNull(TripWrap.of(start, end, emptyList(), emptyList(), emptyList(), emptyMap(), 0, null))
        assertNull(TripWrap.Card.fromJson(null))
    }
}
