package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "Also fix in intervals.icu" on made-up planned workouts: the lap → planned step → text line chain, and the rewritten text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StepFixTest {
    private fun pw(lo: Int, hi: Int) = JSONObject().put("start", lo).put("end", hi).put("units", "%ftp")

    /** The known bug as intervals.icu would have read it: the note line made the 5 km a warm-up. */
    private val bugText = "Proper warmup first, 10-15m easy\n- 5km 100-104%\n\n- 10m 60%"
    private fun bugEvent() = JSONObject().put("id", 101).put("name", "5K TT setting new baseline").put("type", "Run")
        .put("start_date_local", "2026-12-01T00:00:00").put("description", bugText)
        .put("workout_doc", JSONObject().put("steps", JSONArray()
            .put(JSONObject().put("distance", 5000).put("warmup", true).put("power", pw(100, 104)))
            .put(JSONObject().put("duration", 600).put("power", pw(60, 60)))))

    @Test fun fixesTheNoteBug() {
        val r = StepFix.fixedText(bugEvent(), 0, WorkoutDetail.Kind.WORK)
        assertTrue(r.toString(), r is StepSections.Result.Changed)
        val text = (r as StepSections.Result.Changed).text
        assertEquals("Proper easy start first, 10-15m easy\n- 5km 100-104%\n\n- 10m 60%", text)
    }

    @Test fun alreadyRightAndCannot() {
        assertEquals(StepSections.Result.Already, StepFix.fixedText(bugEvent(), 1, WorkoutDetail.Kind.RECOVERY))
        assertTrue(StepFix.fixedText(bugEvent(), -1, WorkoutDetail.Kind.WORK) is StepSections.Result.Cannot)
        assertTrue(StepFix.fixedText(null, 0, WorkoutDetail.Kind.WORK) is StepSections.Result.Cannot)
        assertTrue(StepFix.fixedText(bugEvent().put("description", JSONObject.NULL), 0, WorkoutDetail.Kind.WORK) is StepSections.Result.Cannot)
    }

    @Test fun lapsCarryTheirPlannedStep() {
        val text = "Warmup\n- 15m 60-70%\n- 5km 100-104%\n\nCooldown\n- 10m 60%"
        val event = JSONObject().put("id", 102).put("name", "5K TT").put("type", "Run").put("description", text)
            .put("workout_doc", JSONObject().put("steps", JSONArray()
                .put(JSONObject().put("duration", 900).put("warmup", true).put("power", pw(60, 70)))
                .put(JSONObject().put("distance", 5000).put("warmup", true).put("power", pw(100, 104)))
                .put(JSONObject().put("duration", 600).put("cooldown", true).put("power", pw(60, 60)))))
        val laps = JSONArray()
            .put(JSONObject().put("moving_time", 900).put("distance", 3000))
            .put(JSONObject().put("moving_time", 1199).put("distance", 5000))
            .put(JSONObject().put("moving_time", 600).put("distance", 1800))
        val raw = JSONObject().put("a", JSONObject().put("id", "i1").put("type", "Run").put("name", "5K TT").put("start_date_local", "2026-12-01T08:00:00"))
            .put("i", JSONObject().put("icu_intervals", laps)).put("e", event)
        val det = WorkoutDetail.fromRaw(raw, 370.0)
        assertEquals(listOf(0, 1, 2), det.steps.map { it.planIndex })
        assertEquals(WorkoutDetail.Kind.WARMUP, det.steps[1].kind)
        val r = StepFix.fixedText(event, det.steps[1].planIndex, WorkoutDetail.Kind.WORK)
        val out = (r as StepSections.Result.Changed).text
        assertEquals("Warmup\n- 15m 60-70%\n\nMain set\n- 5km 100-104%\n\nCooldown\n- 10m 60%", out)
    }

    @Test fun libraryCopyNameAndFolder() {
        assertEquals("5K TT (fixed)", StepFix.copyName("5K TT"))
        val items = listOf(
            Library.Item(1, 9, Library.TRASH, "5K TT", "Run", 0, null, null),
            Library.Item(2, 4, "Tests", "5k tt", "Run", 0, null, null),
        )
        assertEquals(4L, StepFix.sourceFolder(items, "5K TT"))
        assertNull(StepFix.sourceFolder(items, "Long run"))
    }
}
