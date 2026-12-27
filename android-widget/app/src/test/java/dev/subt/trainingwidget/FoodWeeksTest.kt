package dev.subt.trainingwidget

import dev.subt.trainingwidget.FoodWeeks.Weigh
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

/** Calories by day and week, the pace and the food alerts (all numbers invented). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FoodWeeksTest {
    private val mon = LocalDate.of(2025, 5, 12)
    private val thu = mon.plusDays(3)
    private fun fig(kcal: Double, target: Double?, bal: Double? = null, week: Double? = null, trend: Double? = null, weighed: Double? = null) = JSONObject()
        .put("sentAt", "2027-01-01T00:00:00Z").put("totals", JSONObject().put("kcal", kcal)).put("met", JSONObject().put("kcal", target != null && kcal <= target))
        .put("energy", JSONObject().apply { target?.let { put("target_kcal", it) }; bal?.let { put("balance_kcal", it) }; week?.let { put("week_balance_kcal", it) } })
        .put("body", JSONObject().apply { trend?.let { put("trend_kg", it) }; weighed?.let { put("weight_kg", it) } })

    @Test fun onlyClosedDaysCount() {
        val w = FoodWeeks.week(mapOf(mon to fig(2000.0, 2100.0), mon.plusDays(2) to fig(2500.0, 2200.0), mon.minusDays(1) to fig(9000.0, 1.0)), thu, thu)
        assertEquals(4500.0, w.eaten, 0.0); assertEquals(4300.0, w.target, 0.0); assertEquals(1, w.met)
        assertEquals("Tuesday is missing; today isn't yet", listOf(mon.plusDays(1)), w.missing.map { it.date })
        val noTarget = FoodWeeks.week(mapOf(mon to fig(2000.0, null), mon.plusDays(1) to fig(2100.0, 2000.0)), thu, thu)
        assertEquals("a day without a target isn't compared", 2100.0, noTarget.eaten, 0.0); assertEquals(2, noTarget.closed.size)
    }

    @Test fun weeksUseCadencesOwnBalance() {
        val f = mapOf(mon.minusDays(7) to fig(1.0, 1.0, -300.0, -300.0), mon.minusDays(5) to fig(1.0, 1.0, -200.0, -650.0), mon to fig(1.0, 1.0, 150.0))
        val r = FoodWeeks.rows(f, Goals.weightOf(f, null), thu)
        assertEquals(2, r.size); assertEquals(-650.0, r[0].balance!!, 0.0); assertEquals(150.0, r[1].balance!!, 0.0); assertEquals(2, r[0].closed); assertNull(r[0].change)
    }

    private fun weight(vararg kg: Double) = Goals.Weight(kg.withIndex().associate { (i, v) -> mon.minusWeeks(kg.size - i.toLong()).plusDays(6) to v }, setOf(mon.minusDays(1)),
        mon.minusWeeks(kg.size.toLong()), 80.0, 76.0, mon.plusWeeks(4))
    @Test fun paceAndWhenTheGoalIsReached() {
        val p = FoodWeeks.pace(weight(79.5, 79.0, 78.5, 78.0), thu)!!
        assertEquals(-0.5, p.perWeek, 0.001); assertEquals("2 kg at half a kilo a week from Sunday: the last day before the goal's date", 0, p.weeksLate)
        assertEquals(4, FoodWeeks.pace(weight(79.75, 79.5, 79.25, 79.0), thu)!!.let { it.weeksLate!! / 2 })
        assertNull("going up", FoodWeeks.pace(weight(80.5, 81.0), thu)!!.weeksLate)
        assertNull("one week says nothing", FoodWeeks.pace(weight(79.0), thu))
    }

    @Test fun whenToWeighIn() {
        assertFalse(FoodWeeks.weighDue(Weigh.DAILY, thu, thu)); assertTrue(FoodWeeks.weighDue(Weigh.DAILY, thu, thu.minusDays(1)))
        assertTrue(FoodWeeks.weighDue(Weigh.TWICE, thu, mon)); assertFalse(FoodWeeks.weighDue(Weigh.TWICE, thu.plusDays(1), mon))
        assertFalse(FoodWeeks.weighDue(Weigh.WEEK, thu, thu.minusDays(6))); assertTrue(FoodWeeks.weighDue(Weigh.WEEK, thu, thu.minusDays(7))); assertTrue(FoodWeeks.weighDue(Weigh.WEEK, thu, null))
        assertEquals("from day 3, every other day after a week", listOf(3, 4, 5, 6, 7, 9, 11), (1..12).filter { FoodWeeks.weighDue(Weigh.FROM3, thu, thu.minusDays(it.toLong())) })
        assertFalse(FoodWeeks.weighDue(Weigh.FROM3, thu, thu)); assertTrue(FoodWeeks.weighDue(Weigh.FROM3, thu, null))
        assertEquals("Last one 7 May, 8 days ago. Step on the scale before your run.", FoodWeeks.weighText(thu, thu.minusDays(8)).second)
        val g = FoodWeeks.Guess(thu.minusDays(1), 80.62, 1.2)
        assertEquals("Your weight is a best guess" to "80.6 kg, give or take 1.2. Step on the scale before your run and find out.", FoodWeeks.weighText(thu, thu.minusDays(8), g))
        assertEquals("an old guess isn't named", "Last one 7 May, 8 days ago. Close your days in Cadence too, so the best guess is up to date. Step on the scale before your run.",
            FoodWeeks.weighText(thu, thu.minusDays(8), g.copy(asOf = thu.minusDays(4))).second)
    }

    @Test fun theScaleNextToTheGuessFromBefore() {
        val before = fig(1.0, 1.0).put("goal", goal("2025-05-15T08:00:00Z", "trend_estimated" to true, "trend_pm_kg" to 1.2))
        val after = fig(1.0, 1.0, weighed = 80.0).put("goal", goal("2025-05-16T08:00:00Z", "trend_estimated" to true, "trend_kg" to 80.1, "last_weigh_in" to "2025-05-15"))
        val f = mapOf(thu.minusDays(1) to before, thu to after)
        val s = FoodWeeks.scale(f, FoodUi.currentGoal(FoodUi.Data(thu, emptyMap(), f, emptyMap())))!!
        assertEquals("the redrawn trend is not the guess", FoodWeeks.Scale(thu, 80.0, FoodWeeks.Guess(thu, 80.6, 1.2)), s)
        assertEquals("Scale says 80.0 kg" to "The guess was 80.6 kg, give or take 1.2. It held up. One reading also moves with water and salt.", FoodWeeks.scaleText(s))
        assertTrue(FoodWeeks.scaleText(s.copy(kg = 78.0)).second.contains("You are 2.6 kg lighter than it said."))
        assertTrue(FoodWeeks.scaleText(s.copy(date = thu.plusDays(4))).second.startsWith("The guess on 15 May was"))
        assertEquals("Your weight is measured again, no longer a guess.", FoodWeeks.scaleText(s.copy(guess = null)).second)
        assertNull(FoodWeeks.scale(mapOf(mon to fig(1.0, 1.0)), null))
    }

    @Test fun aWeekRunningOver() {
        val f = mapOf(mon to fig(3000.0, 2700.0, week = 900.0), mon.plusDays(1) to fig(3100.0, 2700.0, week = 1234.0))
        val wed = mon.plusDays(2)
        assertEquals("About 1,230 kcal over maintenance (to Tue). Eating to today's target stops it growing.", FoodWeeks.over(f, wed, false)!!.text)
        assertEquals("About 700 kcal over your day targets (to Tue). Eating to today's target stops it growing.", FoodWeeks.over(f, wed, true)!!.text)
        assertNull("too old to say", FoodWeeks.over(f, mon.plusDays(4), false)); assertNull("a new week", FoodWeeks.over(f, mon.plusDays(7), false))
        assertNull("small", FoodWeeks.over(mapOf(mon to fig(1.0, 1.0, week = 400.0)), wed, false))
        assertTrue(FoodWeeks.ownTargets(goal("x", "kcal_from" to "2025-05-20"), thu, false)); assertFalse(FoodWeeks.ownTargets(goal("x", "kcal_from" to "2025-05-15"), thu, false))
        val one = FoodWeeks.overTold(null, wed, 1234.0)
        assertFalse("not the next day", FoodWeeks.overAgain(one, thu, 2000.0)); assertFalse("not grown", FoodWeeks.overAgain(one, mon.plusDays(4), 1200.0)); assertTrue(FoodWeeks.overAgain(one, mon.plusDays(4), 1500.0))
        assertFalse("twice a week at most", FoodWeeks.overAgain(FoodWeeks.overTold(one, mon.plusDays(4), 1500.0), mon.plusDays(6), 3000.0)); assertTrue(FoodWeeks.overAgain(one, mon.plusDays(9), 600.0))
    }

    @Test fun aGoodWeekAndOneThing() {
        val (t, s, key) = FoodWeeks.good(weight(79.5, 79.0), thu)!!
        assertEquals("0.5 kg towards your goal", t); assertEquals("In the week to Sun 11 May. What you ate worked: do the same this week. 3.0 kg to go.", s); assertEquals("2025-05-11", key)
        assertNull("the wrong way", FoodWeeks.good(weight(79.5, 79.9), thu)); assertNull("too long ago", FoodWeeks.good(weight(79.5, 79.0), thu.plusDays(7)))
        fun w(n: Int, kcal: Double) = FoodWeeks.week((0L until n).associate { mon.plusDays(it) to fig(kcal, 2200.0) }, mon, mon.plusDays(7))
        val next = mon.plusDays(7)
        assertNull(FoodWeeks.oneThing(w(0, 1.0), null, next, false)); assertEquals("This week: close every day.", FoodWeeks.oneThing(w(5, 2000.0), null, next, false))
        assertEquals("This week: weigh in twice.", FoodWeeks.oneThing(w(7, 2000.0), mon, next, false)); assertEquals("not while travelling", "This week: the same again.", FoodWeeks.oneThing(w(7, 2000.0), mon, next, true))
        assertEquals("This week: one more day on target than last week.", FoodWeeks.oneThing(w(7, 2500.0), next, next, false))
    }

    @Test fun openDaysAndTheMondaySummary() {
        val sent = setOf(mon.minusDays(3), mon, mon.plusDays(1))
        assertEquals(listOf(mon.minusDays(2), mon.minusDays(1), mon.plusDays(2)), FoodWeeks.open(sent, thu))
        assertEquals("Wed is still open too.", FoodWeeks.closeText(listOf(mon.plusDays(2))))
        val w = FoodWeeks.week((0L..4L).associate { mon.plusDays(it) to fig(if (it < 4) 2000.0 else 2600.0, 2200.0) }, mon, mon.plusDays(7))
        val (t, s) = FoodWeeks.summary(w, -0.42, true)
        assertEquals("Last week: 4 of 5 closed days on target", t); assertEquals("Average 2,120 kcal, target 2,200. Weight −0.4 kg (best guess). 2 not closed.", s)
        assertEquals("Last week: no days closed", FoodWeeks.summary(FoodWeeks.week(emptyMap(), mon, thu), null, false).first)
    }

    // ---------------------------------------------------------------- Cadence's goal block and the days from Drive

    private fun goal(at: String, vararg more: Pair<String, Any>) = JSONObject("""{"start":"2025-05-05","start_weight_kg":80.0,"weight_kg":76.0,"by":"2025-07-01","trend_at":"$at",
        "as_of":"2025-05-15","trend_kg":80.6,"last_weigh_in":"2025-05-07","weigh_ins":[{"date":"2025-05-06","kg":80.3}],
        "weeks":[{"n":1,"from":"2025-05-05","to":"2025-05-11","trend_kg":80.4,"change_kg":0.4,"estimated":false},{"n":2,"from":"2025-05-12","to":"2025-05-15","trend_kg":80.6,"change_kg":0.2,"estimated":true}],
        "trend":[{"date":"2025-05-13","kg":80.5,"estimated":true}]}""").apply { more.forEach { put(it.first, it.second) } }

    @Test fun theNewestGoalBlockReplacesOlderTrends() {
        val old = fig(1.0, 1.0, trend = 70.0).put("sentAt", "2025-05-20T00:00:00Z").put("goal", goal("2025-05-10T00:00:00Z", "weight_kg" to 60.0))
        val new = fig(1.0, 1.0, trend = 71.0).put("sentAt", "2025-05-16T00:00:00Z").put("goal", goal("2025-05-16T00:00:00Z"))
        val f = mapOf(mon to new, mon.plusDays(1) to old, mon.minusDays(20) to fig(1.0, 1.0, trend = 79.0, weighed = 79.0))
        val g = FoodUi.currentGoal(FoodUi.Data(thu, emptyMap(), f, emptyMap()))!!
        assertEquals("by trend_at, not by when the day was sent", 76.0, g.getDouble("weight_kg"), 0.0)
        val w = Goals.weightOf(f, g)
        assertEquals(mapOf(mon.minusDays(20) to 79.0, mon.plusDays(1) to 80.5, thu to 80.6), w.trend.toSortedMap().toMap())
        assertEquals(LocalDate.of(2025, 5, 7), w.lastWeighIn)
        val b = Goals.Calc(Goals.Inputs(thu, weight = w)).bars()
        assertEquals(listOf(80.0 to 80.4, 80.4 to 80.6), b.map { it.a to it.b }); assertEquals(listOf(false, true), b.map { it.guess })
    }

    @Test fun theGoalAlertFollowsCadence() {
        assertNull(FoodWeeks.noFit(goal("2025-05-16T00:00:00Z"))); assertNull(FoodWeeks.noFit(null))
        val opts = org.json.JSONArray("""[{"by":"2025-07-20","weekday_kcal":1810,"weekend_kcal":2200}]""")
        assertNull("dates alone are no alarm", FoodWeeks.noFit(goal("x", "reachable" to true, "date_options" to opts)))
        val (t, s, key) = FoodWeeks.noFit(goal("x", "reachable" to false, "floor_kcal" to 1700, "date_options" to opts))!!
        assertEquals("76.0 kg by 1 Jul no longer fits", t); assertEquals("It would need days under 1,700 kcal. Dates that fit: 20 Jul (1,810 a day). Pick a new date in Cadence.", s)
        assertTrue(FoodWeeks.tellAgain(null, key, thu)); assertFalse(FoodWeeks.tellAgain("$key#$mon", key, thu))
        assertTrue(FoodWeeks.tellAgain("$key#$mon", key, mon.plusDays(14))); assertTrue("another goal", FoodWeeks.tellAgain("x#$mon", key, thu))
    }

    private fun file(d: String, v: Int) = """{"schema":"cadence.nutrition.v1","date":"$d","tz":"America/New_York","dayVersion":$v,"sentAt":"2025-05-16T00:00:0${v}Z","closedBy":"owner","totals":{"kcal":${2000 + v}},"entries":[]}"""

    @Test fun driveTakesEachDayOnceAndOnlyTheNewestVersion() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val asked = ArrayList<String>()
        var files = """{"id":"a","name":"cadence-2025-05-13-v1.json"},{"id":"b","name":"cadence-2025-05-13-v2.json"},{"id":"c","name":"cadence-2025-05-12-v1.json"},{"id":"z","name":"notes.txt"}"""
        val fetch = { u: String -> asked += u.substringAfter("files"); when {
            u.contains("mimeType") -> """{"files":[{"id":"dir","name":"${DriveFood.FOLDER}"}]}"""
            u.contains("parents") -> """{"files":[$files]}"""
            u.contains("/b?") -> file("2025-05-13", 2); u.contains("/c?") -> file("2025-05-12", 1); u.contains("/d?") -> file("2025-05-14", 1)
            else -> throw AssertionError("asked for $u")
        } }
        assertEquals(listOf("2025-05-12", "2025-05-13"), DriveFood.sync(ctx, fetch).map { it.dateText })
        assertEquals(2002.0, FoodData.total(FoodStore.get(ctx, LocalDate.of(2025, 5, 13))!!.figures, "kcal")!!, 0.0)
        files += """,{"id":"d","name":"cadence-2025-05-14-v1.json"}"""
        asked.clear(); assertEquals(listOf("2025-05-14"), DriveFood.sync(ctx, fetch).map { it.dateText })
        assertEquals("folder, list and the one new file", 3, asked.size)
        assertTrue("off until connected", DriveFood.syncIfDue(ctx, 0).isEmpty())
    }
}
