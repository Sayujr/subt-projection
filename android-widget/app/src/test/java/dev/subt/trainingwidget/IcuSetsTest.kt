package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.time.LocalDate

/** Calendar changes and their Undo against a pretend intervals.icu calendar. All workouts are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class IcuSetsTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val creds = Credentials("i000000", "test-key")
    private val day = LocalDate.now().plusDays(3)

    /** The pretend calendar. [failOn]: a request that fails before it does anything; [loseAnswer]: a POST that works but whose answer is lost. */
    private val cal = LinkedHashMap<Long, JSONObject>()
    private var nextId = 100L
    private var failOn: (String, String) -> Boolean = { _, _ -> false }
    private var loseAnswer = false

    private fun server(method: String, path: String, body: String?): String {
        if (failOn(method, path)) throw IOException("intervals.icu returned HTTP 500")
        val id = path.substringAfterLast('/').toLongOrNull()
        return when (method) {
            "GET" -> if (id == null) JSONArray(cal.values.toList()).toString() else cal[id]?.toString() ?: ""
            "PUT" -> { val b = JSONObject(body!!); val e = cal.getValue(id!!); b.keys().forEach { k -> e.put(k, b.get(k)) }; e.toString() }
            "POST" -> { val e = JSONObject(body!!).put("id", ++nextId); cal[nextId] = e; if (loseAnswer) throw IOException("timeout"); e.toString() }
            "DELETE" -> { cal.remove(id); "" }
            else -> error(method)
        }
    }

    private fun event(id: Long, name: String, text: String?, sec: Int, d: LocalDate = day) = JSONObject().put("id", id).put("category", "WORKOUT").put("type", "Run").put("name", name)
        .put("description", text ?: JSONObject.NULL).put("moving_time", sec).put("start_date_local", "${d}T00:00:00").put("icu_training_load", 40)

    @Before fun start() {
        Prefs.saveCredentials(ctx, creds)
        cal[1] = event(1, "Easy A", "- 60m 61-65%", 3600); cal[2] = event(2, "Easy B", "- 50m 61-65%", 3000)
        IcuHttp.testServer = ::server
    }
    @After fun stop() { IcuHttp.testServer = null }

    private fun longer(set: String, id: Long, min: Int) =
        IcuSets.change(ctx, creds, set, "A plan", IcuSets.event(creds, id)!!, JSONObject().put("name", "${min}m Easy").put("description", "- ${min}m 61-65%").put("moving_time", min * 60))
    private fun add(set: String) = IcuSets.create(ctx, creds, set, "A plan", JSONObject().put("category", "WORKOUT").put("type", "Run").put("name", "Easy run (double)")
        .put("start_date_local", "${day}T18:00:00").put("moving_time", 1800).put("description", "- 30m 61-65%"))
    private fun plans() = IcuSets.groups(ctx, IcuSets.Owner.PLAN)

    @Test fun undoPutsEverythingBack() {
        val was = cal.getValue(1).toString()
        val set = IcuSets.newId(IcuSets.Owner.PLAN)
        longer(set, 1, 90); add(set)
        assertEquals("90m Easy", cal.getValue(1).getString("name")); assertEquals(3, cal.size)
        val g = plans().single()
        assertEquals(1, g.changed); assertEquals(1, g.created); assertEquals("A plan", g.label)
        val u = IcuSets.undo(ctx, g)
        assertEquals(2, u.back); assertEquals(0, u.failed); assertTrue(u.kept.isEmpty())
        assertEquals(JSONObject(was).toString(), cal.getValue(1).toString()); assertEquals(setOf(1L, 2L), cal.keys)
        assertTrue(plans().isEmpty())
    }

    @Test fun undoLeavesWhatYouEditedSince() {
        val set = IcuSets.newId(IcuSets.Owner.PLAN)
        longer(set, 1, 90); longer(set, 2, 80); val made = add(set)
        cal.getValue(1).put("description", "- 75m 61-65%")                          // you edited it
        cal.getValue(made.target.toLong()).put("paired_activity_id", "i7")          // you ran it
        val u = IcuSets.undo(ctx, plans().single())
        assertEquals(1, u.back); assertEquals(2, u.kept.size)
        assertEquals("- 75m 61-65%", cal.getValue(1).getString("description")); assertEquals("Easy B", cal.getValue(2).getString("name"))
        assertTrue("a run you did is never removed", made.target.toLong() in cal)
        assertTrue("nothing left to undo", plans().isEmpty())
    }

    @Test fun everySetKeepsItsOwnUndo() {
        val a = IcuSets.newId(IcuSets.Owner.SWAP); longer(a, 1, 90)
        val b = IcuSets.newId(IcuSets.Owner.SWAP); longer(b, 2, 80)
        val c = IcuSets.newId(IcuSets.Owner.SWAP); longer(c, 1, 95)
        fun g(id: String) = IcuSets.groups(ctx, IcuSets.Owner.SWAP).first { it.id == id }
        assertEquals(3, IcuSets.groups(ctx, IcuSets.Owner.SWAP).size)
        // the first one is under the third: that has to go back first
        try { IcuSets.undo(ctx, g(a)); fail("should wait for the newer change") } catch (e: IllegalStateException) { assertTrue(e.message!!.contains("newer")) }
        IcuSets.undo(ctx, g(b)); assertEquals("Easy B", cal.getValue(2).getString("name"))
        IcuSets.undo(ctx, g(c)); IcuSets.undo(ctx, g(a)); assertEquals("Easy A", cal.getValue(1).getString("name"))
    }

    @Test fun aLaterMoveDoesNotHoldUpUndoOfTheText() {
        val a = IcuSets.newId(IcuSets.Owner.PLAN); longer(a, 1, 90)
        val b = IcuSets.newId(IcuSets.Owner.SWAP)
        IcuSets.change(ctx, creds, b, "A swap", IcuSets.event(creds, 1)!!, JSONObject().put("start_date_local", "${day.plusDays(1)}T00:00:00"))
        assertEquals(1, IcuSets.undo(ctx, plans().single()).back)
        assertEquals("Easy A", cal.getValue(1).getString("name")); assertEquals("${day.plusDays(1)}T00:00:00", cal.getValue(1).getString("start_date_local"))
    }

    @Test fun aFailedUndoCanBeTriedAgain() {
        val set = IcuSets.newId(IcuSets.Owner.PLAN); longer(set, 1, 90); longer(set, 2, 80)
        failOn = { m, p -> m == "PUT" && p.endsWith("/1") }
        assertEquals(1, IcuSets.undo(ctx, plans().single()).failed)
        failOn = { _, _ -> false }
        assertEquals(1, IcuSets.undo(ctx, plans().single()).back); assertEquals("Easy A", cal.getValue(1).getString("name"))
    }

    @Test fun anAddWhoseAnswerIsLostIsStillFoundAndUndone() {
        loseAnswer = true
        val r = add(IcuSets.newId(IcuSets.Owner.PLAN))
        assertEquals("101", r.target); assertFalse(r.pending)
        IcuSets.undo(ctx, plans().single()); assertFalse(101L in cal)
    }

    @Test fun aHalfWrittenSetIsPutBackAndLeavesNoRecord() {
        val set = IcuSets.newId(IcuSets.Owner.PLAN); longer(set, 1, 90); add(set)
        assertEquals(0, IcuSets.rollback(ctx, set))
        assertEquals("Easy A", cal.getValue(1).getString("name")); assertEquals(2, cal.size)
        assertTrue(FixLog.all(ctx).none { it.batch == set })
    }

    @Test fun everyRemovalKeepsItsOwnUndo() {
        val a = DayRemove.remove(ctx, 1); val b = DayRemove.remove(ctx, 2)
        assertTrue(cal.isEmpty())
        assertEquals("Put back in intervals.icu", DayRemove.restore(ctx, a.id)); assertEquals(listOf("Easy A"), cal.values.map { it.getString("name") })
        assertEquals("Put back in intervals.icu", DayRemove.restore(ctx, b.id)); assertEquals(2, cal.size)
        DayRemove.restore(ctx, b.id); assertEquals("never twice", 2, cal.size)
    }

    @Test fun aFailedReadNeverLooksLikeAnEmptyWorkout() {
        failOn = { m, _ -> m == "GET" }
        try { IcuSets.event(creds, 1); fail("a failed read must throw") } catch (e: IOException) { }
        failOn = { _, _ -> false }; assertNull("gone is not a failure", IcuSets.event(creds, 77))
    }

    @Test fun planSkipsWhatChangedSince() {
        val today = LocalDate.now()
        val ev = PlannerFlow.event(cal.getValue(1))!!
        val ch = Planner.Change.Resize(Planner.Tool.EASY_LONG, ev, 90, "90m Easy", "- 90m 61-65%", 12.0)
        fun why(vararg now: JSONObject) = PlannerFlow.skip(ch, now.toList(), today)
        assertNull(why(event(1, "Easy A", "- 60m 61-65%\r\n", 3600)))
        assertEquals("you changed it", why(event(1, "Easy A", "- 45m 61-65%", 2700)))
        assertEquals("you moved it", why(event(1, "Easy A", "- 60m 61-65%", 3600, day.plusDays(1))))
        assertEquals("it is done", why(event(1, "Easy A", "- 60m 61-65%", 3600).put("paired_activity_id", "i7")))
        assertNotNull(why())
        val add = Planner.Change.Add(Planner.Tool.EASY_LONG, day, "Run", "Easy run (double)", 30, "- 30m", 13.0)
        assertNull(PlannerFlow.skip(add, cal.values.toList(), today))
        assertEquals("it is already there", PlannerFlow.skip(add, listOf(event(5, "Easy run (double)", null, 1800)), today))
        assertEquals("there is a race that day", PlannerFlow.skip(add, listOf(event(6, "Race", null, 0).put("category", "RACE_A")), today))
        assertEquals("the day has passed", PlannerFlow.skip(add, emptyList(), day.plusDays(1)))
    }

    @Test fun theNoticeAddsOneRunOnly() {
        assertNull(LoadAddReceiver.refuse(cal.values.toList()))
        assertNotNull(LoadAddReceiver.refuse(listOf(event(5, "Easy run", "- 30m\n\nAdded by Training Today (x)", 1800))))
        assertNotNull(LoadAddReceiver.refuse(listOf(event(6, "Race", null, 0).put("category", "RACE_B"))))
    }

    @Test fun hoursAndMinutesInSteps() {
        assertEquals("- 1h40m 61-65%", FitnessPlan.editSteps("- 1h30m 61-65%", 90, 100, "61-65%"))
        assertEquals("- 1h15m 61-65%", FitnessPlan.editSteps("- 1h30m 61-65%", 90, 75, "61-65%"))
        assertEquals("- 2h 61-65%", FitnessPlan.editSteps("- 1h30m 61-65%", 90, 120, "61-65%"))
        assertEquals("- 10m 61-65%\n- 1h20m 66-70%", FitnessPlan.editSteps("- 10m 61-65%\n- 1h30m 66-70%", 100, 90, "61-65%"))
        assertEquals("a repeat shares the change", "Main set 2x\n- 35m 61-65%", FitnessPlan.editSteps("Main set 2x\n- 30m 61-65%", 60, 70, "61-65%"))
        assertNull("a distance step can't be counted", FitnessPlan.editSteps("- 10m 61-65%\n- 5km 66-70%", 40, 50, "61-65%"))
        assertEquals("- 1h45m 61-65%", Planner.resizeSteps("- 1h30m 61-65%", 90, 105))
        assertEquals("Main set 2x\n- 45m 61-65%", Planner.resizeSteps("Main set 2x\n- 30m 61-65%", 60, 90))
        assertNull("the steps aren't the length the plan says", Planner.resizeSteps("- 10m 60%\n- 1h20m 65%", 60, 90))
    }

    @Test fun lighterWeekKeepsEverySet() {
        val leg = PEx("r0", "T1", "Leg Extension (Machine)", 60, "", listOf(PSet("warmup", 20.0, 10, null), PSet("normal", 50.0, 12, null), PSet("normal", 50.0, 12, null), PSet("normal", 40.0, 1, null)))
        val other = PEx("r1", "T2", "Something else", 60, "", listOf(PSet("normal", 9.0, 8, null)))
        val out = GymHevy.isoWeights(listOf(leg, other), listOf(100.0))
        val kg = Gym.lbToKg(100.0)
        assertEquals(listOf(20.0, kg, kg, 40.0), out[0].sets.map { it.kg }); assertEquals(listOf(10, 12, 12, 1), out[0].sets.map { it.reps })
        assertEquals(listOf(9.0), out[1].sets.map { it.kg })
    }

    @Test fun previewNeverWritesWithoutAYes() {
        PreviewStore.start(ctx, null, 10.0, 20.0)
        try {
            assertTrue(PreviewAsk.blocked(ctx))
            // no screen to ask on: refused, and nothing is written
            try { DayRemove.remove(ctx, 1); fail("must ask first") } catch (e: IllegalStateException) { assertEquals(PreviewAsk.NO, e.message) }
            assertEquals(2, cal.size)
            PreviewAsk.agree(); assertFalse(PreviewAsk.blocked(ctx))
            DayRemove.remove(ctx, 1); assertEquals(setOf(2L), cal.keys)
        } finally { PreviewStore.exit(ctx); PreviewAsk.cannotAsk() }
        PreviewAsk.check(ctx)   // preview off: never asks
    }
}
