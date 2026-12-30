package dev.subt.trainingwidget

import org.json.JSONObject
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
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Battery and data: fast / slow refresh decisions, the splice that keeps the snapshot's lists whole, the Health Connect raw window,
 * steps backfill once, the SubT scan window, the gym closing checks. Made-up data. Robolectric for org.json.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RefreshSplitTest {
    private val today = LocalDate.of(2026, 3, 18)
    private val todayStr = today.toString()
    private val now = 1_800_000_000_000L
    private fun d(back: Long) = today.minusDays(back).toString()
    private fun act(id: String, date: String, load: Int = 50) = JSONObject().put("id", id).put("start_date_local", "${date}T07:00:00").put("icu_training_load", load)
    private val dateOf = { o: JSONObject -> RefreshSplit.startDate(o) }
    private val idOf = { o: JSONObject -> RefreshSplit.idOf(o) }

    // ---------------------------------------------------------------- when to skip, fast or full

    @Test fun backgroundRefreshSkipsTheNetworkWhenTheSnapshotIsFresh() {
        assertTrue(RefreshSplit.skipNetwork(false, now - 5 * 60_000L, todayStr, todayStr, now))
        assertFalse("16 min old: refresh", RefreshSplit.skipNetwork(false, now - 16 * 60_000L, todayStr, todayStr, now))
        assertFalse("a refresh you start always runs", RefreshSplit.skipNetwork(true, now - 60_000L, todayStr, todayStr, now))
        assertFalse("yesterday's snapshot", RefreshSplit.skipNetwork(false, now - 60_000L, d(1), todayStr, now))
        assertFalse("no snapshot", RefreshSplit.skipNetwork(false, null, null, todayStr, now))
        assertFalse("clock went back", RefreshSplit.skipNetwork(false, now + 60_000L, todayStr, todayStr, now))
    }

    @Test fun fastOnlyInTheBackgroundWithListsFromAFullRefreshToday() {
        assertTrue(RefreshSplit.wantFast(false, todayStr, now - 3 * 3600_000L, todayStr, now))
        assertTrue("after a change in the app, 5 min after a full one: fast", RefreshSplit.wantFast(true, todayStr, now - 5 * 60_000L, todayStr, now, light = true))
        assertFalse("16 min after: full", RefreshSplit.wantFast(true, todayStr, now - 16 * 60_000L, todayStr, now, light = true))
        assertFalse("you pulled down: full", RefreshSplit.wantFast(true, todayStr, now - 5 * 60_000L, todayStr, now, light = false))
        assertFalse("after a change, lists from yesterday: full", RefreshSplit.wantFast(true, d(1), now - 5 * 60_000L, todayStr, now, light = true))
        assertFalse("you asked: full", RefreshSplit.wantFast(true, todayStr, now - 3 * 3600_000L, todayStr, now))
        assertFalse("first refresh of the day: full", RefreshSplit.wantFast(false, d(1), now - 3 * 3600_000L, todayStr, now))
        assertFalse("nothing kept: full", RefreshSplit.wantFast(false, null, null, todayStr, now))
        assertFalse("over a day since the last full one", RefreshSplit.wantFast(false, todayStr, now - 25 * 3600_000L, todayStr, now))
    }

    @Test fun coverage() {
        assertTrue(RefreshSplit.covers(d(365), todayStr, d(300), todayStr))
        assertFalse("a longer history is needed", RefreshSplit.covers(d(120), todayStr, d(365), todayStr))
        assertFalse("a later A race moved the plan's end", RefreshSplit.covers(d(56), "2026-07-10", d(56), "2026-08-01"))
        assertFalse(RefreshSplit.covers("", "", d(1), todayStr))
    }

    // ---------------------------------------------------------------- the splice keeps the lists whole

    @Test fun spliceReplacesTheRecentDaysAndKeepsTheRest() {
        val cached = listOf(act("a1", d(60)), act("a2", d(20)), act("a3", d(10), 40), act("a4", d(3)))
        // since the morning: a3 was re-analysed (new load), a4 was deleted, a5 is new
        val fresh = listOf(act("a3", d(10), 45), act("a5", d(0)))
        val out = RefreshSplit.splice(cached, fresh, d(14), d(-1), d(89), d(-1), dateOf, idOf)
        assertEquals(listOf("a1", "a2", "a3", "a5"), out.map { it.optString("id") }.sorted())
        assertEquals(45, out.first { it.optString("id") == "a3" }.optInt("icu_training_load"))
    }

    @Test fun spliceClipsToTheWindowAndNeverDoubles() {
        val cached = listOf(act("old", d(120)), act("edge", d(15)), act("x", d(5)))
        // the fresh read starts a day before the replaced days: "edge" comes back once, not twice
        val fresh = listOf(act("edge", d(15)), act("x", d(5)))
        val out = RefreshSplit.splice(cached, fresh, d(14), todayStr, d(89), todayStr, dateOf, idOf)
        assertEquals(listOf("edge", "x"), out.map { it.optString("id") }.sorted())
    }

    @Test fun splicedListEqualsAFullReadOfTheServer() {
        // the server's list in the morning and now; only recent days changed (as in a fast refresh the same day)
        val morning = (0L..89L).map { act("i$it", d(it), it.toInt()) }
        val nowList = morning.filter { it.optString("id") != "i2" }.map { if (it.optString("id") == "i7") act("i7", d(7), 99) else it } + act("n1", todayStr)
        val fresh = nowList.filter { dateOf(it) >= d(15) }    // the fast read: 14 days, plus one at the edge
        val spliced = RefreshSplit.splice(morning, fresh, d(14), d(-1), d(89), d(-1), dateOf, idOf)
        fun key(l: List<JSONObject>) = l.map { it.optString("id") + "@" + it.optInt("icu_training_load") }.sorted()
        assertEquals(key(nowList), key(spliced))
    }

    @Test fun wellnessRowsSpliceByDate() {
        val wd = { o: JSONObject -> RefreshSplit.wellDate(o) }
        fun w(date: String, ctl: Double) = JSONObject().put("id", date).put("ctl", ctl)
        val cached = listOf(w(d(30), 40.0), w(d(1), 50.0), w(todayStr, 50.5))
        val out = RefreshSplit.splice(cached, listOf(w(d(1), 50.0), w(todayStr, 51.2)), d(14), todayStr, d(364), todayStr, wd, wd)
        assertEquals(3, out.size)
        assertEquals(51.2, out.first { it.optString("id") == todayStr }.optDouble("ctl"), 0.001)
    }

    @Test fun newActivityIsSpotted() {
        val cached = listOf(act("a1", d(3)), act("a2", d(1)))
        assertFalse(RefreshSplit.hasNew(cached, listOf(act("a2", d(1))), d(14), dateOf, idOf))
        assertTrue(RefreshSplit.hasNew(cached, listOf(act("a2", d(1)), act("a3", todayStr)), d(14), dateOf, idOf))
        assertFalse("only the recent days count", RefreshSplit.hasNew(cached, listOf(act("zz", d(40))), d(14), dateOf, idOf))
    }

    @Test fun sharedWindowIsNewestFirst() {
        val l = listOf(act("a", d(3)), act("b", d(1)), act("c", d(20)))
        assertEquals(listOf("b", "a"), RefreshSplit.window(l, d(7), todayStr, dateOf).map { it.optString("id") })
    }

    @Test fun rawListsRoundTrip() {
        val raw = RefreshSplit.Raw(todayStr, now - 1000, now, 365, d(364), todayStr, listOf(JSONObject().put("id", todayStr).put("ctl", 50.0)),
            d(56), "2026-07-10", listOf(JSONObject().put("id", 7).put("category", "WORKOUT").put("start_date_local", "${todayStr}T00:00:00")),
            d(89), d(-1), listOf(act("a1", d(2))), 301.5, athlete = "i0")
        val back = RefreshSplit.Raw.fromJson(raw.toJson())
        assertNotNull(back)
        assertEquals(todayStr, back!!.day)
        assertEquals(now - 1000, back.fullAt)
        assertEquals(1, back.wellness.size)
        assertEquals("7", RefreshSplit.idOf(back.events[0]))
        assertEquals("a1", back.activities[0].optString("id"))
        assertEquals(301.5, back.curveCp!!, 0.001)
        assertEquals("i0", back.athlete)
        assertNull("no power curve", RefreshSplit.Raw.fromJson(RefreshSplit.Raw(todayStr, 1, 2, 42, "", "", emptyList(), "", "", emptyList(), "", "", emptyList(), null).toJson())!!.curveCp)
        assertNull(RefreshSplit.Raw.fromJson("not json"))
    }

    // ---------------------------------------------------------------- Health Connect: raw records for the last days only

    private class Fake(val recs: List<RawSteps>, val agg: Map<LocalDate, Int>) : HcStepsSource {
        var rawAskedFrom: LocalDate? = null
        override fun status() = HcStepsSource.Status.OK
        override fun records(from: LocalDate, to: LocalDate): List<RawSteps> { rawAskedFrom = from; return recs }
        override fun aggregate(from: LocalDate, to: LocalDate) = agg
    }

    @Test fun rawWindow() {
        val first = today.minusDays(StepsCheck.DAYS.toLong() - 1)
        assertEquals("first read: the whole window", first, StepsCheck.rawFrom(today, today, fullDone = false))
        assertEquals("no read yet", first, StepsCheck.rawFrom(today, null, fullDone = true))
        assertEquals("then the last 8 days", today.minusDays(7), StepsCheck.rawFrom(today, today, fullDone = true))
        assertEquals("after a gap: back to the last read's day", today.minusDays(20), StepsCheck.rawFrom(today, today.minusDays(20), fullDone = true))
        assertEquals("never beyond the window", first, StepsCheck.rawFrom(today, today.minusDays(400), fullDone = true))
    }

    @Test fun olderDaysKeepTheirNumbersWithTheAggregateReadAgain() {
        val utc: ZoneId = ZoneOffset.UTC
        val oldDay = today.minusDays(30)
        val kept = StepsCheck.Day(oldDay, 9000, 9000, 9500, mapOf(StepsCheck.GARMIN_PKG to 9000), 0, 0, garmin = true, unsure = false, doubled = false)
        val yday = today.minusDays(1)
        val t0 = yday.atStartOfDay(utc).toEpochSecond()
        val recs = listOf(RawSteps(StepsCheck.GARMIN_PKG, t0 + 8 * 3600, t0 + 9 * 3600, 4000))
        val gapDay = today.minusDays(40)
        val src = Fake(recs, mapOf(oldDay to 8800, yday to 4100, gapDay to 3000))
        val r = StepsCheck.readSplit(src, today.minusDays(89), today.minusDays(7), today, mapOf(oldDay to kept), utc)
        assertEquals("raw records asked only for the last 8 days", today.minusDays(7), src.rawAskedFrom)
        val o = r.days.getValue(oldDay)
        assertEquals("lower of deduped and the new aggregate", 8800, o.count)
        assertTrue("origins kept from the raw read", o.garmin)
        assertEquals(4000, r.days.getValue(yday).count)
        assertEquals("a day never read raw: the aggregate alone", 3000, r.days.getValue(gapDay).count)
        assertFalse(r.days.getValue(gapDay).garmin)
        assertTrue("timelines only for raw days", r.timelines.keys.all { !it.isBefore(today.minusDays(7)) })
    }

    @Test fun aggregateMissingKeepsTheDay() {
        val kept = StepsCheck.Day(today.minusDays(30), 9000, 9000, null, emptyMap(), 0, 0, garmin = true, unsure = false, doubled = false)
        assertEquals(kept, StepsCheck.withAggregate(kept, null))
        assertEquals(kept, StepsCheck.withAggregate(kept, 0))
        assertEquals(9000, StepsCheck.withAggregate(kept, 12000).count)
        assertTrue("aggregate far above the deduped total", StepsCheck.withAggregate(kept, 16000).doubled)
    }

    // ---------------------------------------------------------------- steps: 6 years once, then 21 days

    @Test fun stepsBackfillOnce() {
        assertTrue("never read in full", StepsStore.backfillDue(false, false, 0L, 0L, now))
        assertFalse("done", StepsStore.backfillDue(false, true, now - 5 * 86_400_000L, 0L, now))
        assertFalse("a full read before the flag existed counts", StepsStore.backfillDue(false, false, now - 5 * 86_400_000L, 0L, now))
        assertFalse("a failing read waits a day", StepsStore.backfillDue(false, false, 0L, now - 3600_000L, now))
        assertTrue("asked", StepsStore.backfillDue(true, true, now, now, now))
    }

    @Test fun stepsRecentWindowReachesBackAfterAGap() {
        val zone = ZoneOffset.UTC
        fun at(day: LocalDate) = day.atStartOfDay(zone).toInstant().toEpochMilli() + 3600_000L
        assertEquals(today.minusDays(21), StepsStore.recentFrom(today, at(today), zone))
        assertEquals(today.minusDays(21), StepsStore.recentFrom(today, 0L, zone))
        assertEquals("off for 5 weeks", today.minusDays(36), StepsStore.recentFrom(today, at(today.minusDays(35)), zone))
        assertEquals("at most a year", today.minusDays(366), StepsStore.recentFrom(today, at(today.minusDays(900)), zone))
    }

    // ---------------------------------------------------------------- SubT reps: 30 days after a full scan

    private fun rep(id: String, date: String) = SubtRep(id, date, "6'x5 repeats", 1, 360, 4.1, 158.0, 165.0, 300.0)

    @Test fun subtFullScanWhenDue() {
        val day = 86_400_000L
        assertTrue("nothing cached", SubtWorkouts.fullScanDue(false, false, true, now, now))
        assertTrue("nothing scanned", SubtWorkouts.fullScanDue(false, true, false, now, now))
        assertFalse(SubtWorkouts.fullScanDue(false, true, true, now - 2 * day, now))
        assertTrue("weekly", SubtWorkouts.fullScanDue(false, true, true, now - 8 * day, now))
        assertTrue("forced, last full over a day ago", SubtWorkouts.fullScanDue(true, true, true, now - 2 * day, now))
        assertFalse("forced again the same day", SubtWorkouts.fullScanDue(true, true, true, now - 3600_000L, now))
    }

    @Test fun windowedScanKeepsOlderReps() {
        val cached = listOf(rep("old", d(200)), rep("tooOld", d(600)), rep("w1", d(10)), rep("gone", d(12)), rep("again", d(2)))
        val keep = SubtWorkouts.keepCached(cached, listed = setOf("w1", "again"), readAgain = setOf("again"), windowFrom = d(30), historyFrom = d(560))
        assertEquals(listOf("old", "w1"), keep.map { it.activityId }.sorted())
        // a full scan keeps only what is still listed
        val full = SubtWorkouts.keepCached(cached, listed = setOf("w1", "again"), readAgain = setOf("again"), windowFrom = null, historyFrom = d(560))
        assertEquals(listOf("w1"), full.map { it.activityId })
    }

    // ---------------------------------------------------------------- gym: hourly, with on-time closing checks

    @Test fun gymClosingTimes() {
        // open 06:00, close 21:00, 20 min there, session 15 min: heads-up at 20:10, last call (leave by) at 20:25
        val t = GymClosing.checkTimes(360, 21 * 60, 20, null)
        assertEquals(listOf(21 * 60 - 50, 21 * 60 - 35), t)
        assertEquals(21 * 60 - 50, GymClosing.nextAfter(t, 19 * 60))
        assertEquals(21 * 60 - 35, GymClosing.nextAfter(t, 21 * 60 - 50))
        assertNull(GymClosing.nextAfter(t, 21 * 60))
        // with a 60 min run still to do the run-then-gym heads-up comes first
        assertEquals(3, GymClosing.checkTimes(360, 21 * 60, 20, 60).size)
    }

    @Test fun hevyIsReadOftenOnlyOnAGymDay() {
        assertEquals(20L, GymDay.hevyMaxAgeMin(true))
        assertEquals(360L, GymDay.hevyMaxAgeMin(false))
    }
}
