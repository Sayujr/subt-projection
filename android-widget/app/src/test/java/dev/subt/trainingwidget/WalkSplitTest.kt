package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** Walks from steps split by time: Health Connect records → stretches → walks under the daily cap; skips and walks already added. Made-up data. */
class WalkSplitTest {
    private val zone = ZoneOffset.UTC
    private val day = LocalDate.of(2026, 12, 14)
    private val t0 = day.atStartOfDay(zone).toEpochSecond()
    private val g = WalkSplit.GARMIN

    /** A record of [min] minutes from [h]:[m] at [spm] steps a minute. */
    private fun rec(h: Int, m: Int, min: Int, spm: Int, origin: String = g) =
        RawSteps(origin, t0 + (h * 60 + m) * 60L, t0 + (h * 60 + m + min) * 60L, (min * spm).toLong())

    /** One record a minute for [min] minutes from [h]:[m]. */
    private fun minutes(h: Int, m: Int, min: Int, spm: Int, origin: String = g) = (0 until min).map { rec(h, m + it, 1, spm, origin) }

    /** A morning walk 07:35–08:15 (110/min), a lunch walk 12:10–12:40 (105/min), an evening run 18:00–18:45 (170/min), and some pottering. */
    private val dayRecs = minutes(7, 35, 40, 110) + minutes(12, 10, 30, 105) + minutes(18, 0, 45, 170) + (0 until 20).map { rec(15, it * 3, 1, 30) }

    private fun steps(min: Int) = ProxyWalk.BASELINE + min * ProxyWalk.STEPS_PER_MIN

    // ---------------------------------------------------------------- records → stretches

    @Test fun timedStretches() {
        val tl = WalkSplit.timeline(day, dayRecs, zone)
        assertNotNull(tl); tl!!
        assertEquals("Garmin", tl.source)
        val st = WalkSplit.stretches(tl, listOf(18 * 60 - 5 to 18 * 60 + 50))
        assertEquals(listOf(7 * 60 + 35 to 8 * 60 + 15, 12 * 60 + 10 to 12 * 60 + 40), st.map { it.startMin to it.endMin })
        assertEquals(4400, st[0].steps); assertEquals(3150, st[1].steps)
    }

    @Test fun loggedRunsAreLeftOut() {
        val tl = WalkSplit.timeline(day, dayRecs, zone)!!
        assertEquals("without the run's time taken out it looks like walking", 3, WalkSplit.stretches(tl).size)
        // through PastWalks: the run's start (18:00) and moving time take it out
        val d = PastWalks.Day(day, steps(200), listOf(PastWalks.Act("Run", "Easy run", 45 * 60, 18 * 60)), timeline = tl)
        val w = PastWalks.walks(d)
        assertTrue("$w", w.none { it.startMin != null && it.startMin!! >= 17 * 60 })
        assertEquals(listOf(7 * 60 + 35, 12 * 60 + 10, null), w.map { it.startMin })
        // a run without a start time can't be taken out: one walk spread over the day
        val noStart = PastWalks.walks(d.copy(acts = listOf(PastWalks.Act("Run", "Easy run", 45 * 60))))
        assertEquals(1, noStart.size); assertTrue(noStart[0].spread)
    }

    @Test fun pausesAndLowCadenceSplitWalks() {
        // 20 min, a 10 min pause, 20 min: one walk; 20 min, a 20 min pause, 20 min: two
        val one = WalkSplit.stretches(WalkSplit.timeline(day, minutes(9, 0, 20, 110) + minutes(9, 30, 20, 110), zone)!!)
        assertEquals(listOf(9 * 60 to 9 * 60 + 50), one.map { it.startMin to it.endMin })
        val two = WalkSplit.stretches(WalkSplit.timeline(day, minutes(9, 0, 20, 110) + minutes(9, 40, 20, 110), zone)!!)
        assertEquals(2, two.size)
        // slow shuffling (40/min) is not a walk; under 10 min is not a walk
        assertTrue(WalkSplit.stretches(WalkSplit.timeline(day, minutes(9, 0, 60, 40), zone)!!).isEmpty())
        assertTrue(WalkSplit.stretches(WalkSplit.timeline(day, minutes(9, 0, 8, 120), zone)!!).isEmpty())
    }

    @Test fun shortBitsWithinThreeHoursJoin() {
        // a steady 25-min walk at 08:00; four bits of 5 min (110/min) between 13:00 and 15:30; two lone bits at 18:00 and 22:00
        val recs = minutes(8, 0, 25, 110) + minutes(13, 0, 5, 110) + minutes(13, 40, 5, 110) + minutes(14, 30, 5, 110) + minutes(15, 25, 5, 110) +
            minutes(18, 0, 4, 110) + minutes(22, 0, 4, 110)
        val st = WalkSplit.stretches(WalkSplit.timeline(day, recs, zone)!!)
        assertEquals(listOf(8 * 60 to 8 * 60 + 25, 13 * 60 to 15 * 60 + 30), st.map { it.startMin to it.endMin })
        assertEquals(listOf(1, 4), st.map { it.parts })
        assertEquals(20 * 110, st[1].steps)
        val w = WalkSplit.plan(day, 60, st, "Garmin")
        assertEquals(listOf(25, 20, 15), w.map { it.minutes })
        assertEquals("Short walks ~13:00–15:30", WalkSplit.title(w[1]))
        assertEquals("walk 20m · load 3 · Garmin, 4 short walks 13:00–15:30", WalkSplit.sub(w[1]))
        // a steady 12-min walk is its own; bits never join across it
        val across = WalkSplit.stretches(WalkSplit.timeline(day, minutes(9, 0, 6, 110) + minutes(9, 30, 12, 110) + minutes(10, 0, 6, 110), zone)!!)
        assertEquals(listOf(9 * 60 + 30 to 9 * 60 + 42), across.map { it.startMin to it.endMin })
        // bits more than 3 h apart stay apart (each under 10 min: spread)
        assertTrue(WalkSplit.stretches(WalkSplit.timeline(day, minutes(9, 0, 6, 110) + minutes(12, 30, 6, 110), zone)!!).isEmpty())
    }

    @Test fun quartersForTheDayGraph() {
        val tl = WalkSplit.timeline(day, minutes(7, 35, 40, 110), zone)!!
        val q = WalkSplit.quarters(tl)
        assertEquals(64, q.size)
        assertEquals("06:00–07:30 empty", 0, q.take(6).sum())
        assertEquals(4400, q.sum())
        assertEquals(15 * 110, q[(8 * 60 - 360) / 15])
    }

    @Test fun quarterHourBlocks() {
        val tl = WalkSplit.timeline(day, listOf(rec(7, 30, 15, 80), rec(7, 45, 15, 110), rec(8, 0, 15, 60), rec(9, 0, 15, 10)), zone)!!
        val st = WalkSplit.stretches(tl)
        assertEquals(listOf(7 * 60 + 30 to 8 * 60 + 15), st.map { it.startMin to it.endMin })
        assertEquals(15 * 80 + 15 * 110 + 15 * 60, st[0].steps)
    }

    @Test fun coarseHourlyRecordsGiveOnlyTheSpreadWalk() {
        val hourly = (6..20).map { rec(it, 0, 60, 45) }
        assertNull("an hour or longer has no useful timing", WalkSplit.timeline(day, hourly, zone))
        val w = PastWalks.walks(PastWalks.Day(day, steps(60), emptyList(), timeline = WalkSplit.timeline(day, hourly, zone)))
        assertEquals(listOf<Int?>(null), w.map { it.startMin }); assertEquals(60, w[0].minutes)
    }

    @Test fun oneDailyRecordGivesOnlyTheSpreadWalk() {
        val daily = listOf(RawSteps(g, t0, t0 + 86_400, 15_000))
        assertNull(WalkSplit.timeline(day, daily, zone))
        // timed minutes next to a daily block of the same origin: the timed ones still split
        assertNotNull(WalkSplit.timeline(day, daily + minutes(7, 35, 40, 110), zone))
    }

    @Test fun garminIsPreferredElseThePhone() {
        val both = minutes(7, 35, 40, 110) + minutes(12, 0, 40, 110, origin = "com.example.phone")
        val tl = WalkSplit.timeline(day, both, zone)!!
        assertEquals("Garmin", tl.source)
        assertEquals("only Garmin's records that day", 1, WalkSplit.stretches(tl).size)
        assertEquals("phone", WalkSplit.timeline(day, minutes(12, 0, 40, 110, origin = "android"), zone)!!.source)
        assertEquals("Health Connect", WalkSplit.timeline(day, minutes(12, 0, 40, 110, origin = "com.example.app"), zone)!!.source)
        // overlapping duplicates are merged, never summed
        val dup = minutes(7, 35, 40, 110) + rec(7, 35, 40, 110)
        assertEquals(4400, WalkSplit.stretches(WalkSplit.timeline(day, dup, zone)!!)[0].steps)
    }

    // ---------------------------------------------------------------- stretches → walks under the cap

    private val st = listOf(WalkSplit.Stretch(455, 495, 4400), WalkSplit.Stretch(730, 760, 3150))

    @Test fun walksPlusTheRestSpread() {
        val w = WalkSplit.plan(day, 90, st, "Garmin")
        assertEquals(listOf(40, 28, 22), w.map { it.minutes })
        assertEquals(listOf(455, 730, null), w.map { it.startMin })
        assertEquals(90, w.sumOf { it.minutes })
        assertEquals("rest from 10 min: a spread walk", listOf(40, 28, 12), WalkSplit.plan(day, 80, st, "Garmin").map { it.minutes })
        assertEquals("rest under 10 min: no spread walk", listOf(40, 28), WalkSplit.plan(day, 77, st, "Garmin").map { it.minutes })
        assertEquals("no stretch: one walk spread over the day", listOf<Int?>(null), WalkSplit.plan(day, 75, emptyList(), null).map { it.startMin })
        assertTrue("under 10 min: nothing", WalkSplit.plan(day, 9, st, "Garmin").isEmpty())
        assertTrue(WalkSplit.plan(day, null, st, "Garmin").isEmpty())
    }

    @Test fun capScalesWalksDown() {
        assertEquals(listOf(29, 20), WalkSplit.plan(day, 50, st, "Garmin").map { it.minutes })
        assertEquals(listOf(23, 16), WalkSplit.plan(day, 40, st, "Garmin").map { it.minutes })
        // one scaled under 10 min is left out; its minutes go to the spread walk
        assertEquals(listOf(14, 10), WalkSplit.plan(day, 24, st, "Garmin").map { it.minutes })
        assertEquals(listOf<Int?>(455, null), WalkSplit.plan(day, 24, st, "Garmin").map { it.startMin })
        for (cap in 0..200) assertTrue("cap $cap", WalkSplit.plan(day, cap, st, "Garmin").sumOf { it.minutes } <= cap)
    }

    @Test fun neverOverTheDailyRule() {
        val tl = WalkSplit.timeline(day, dayRecs, zone)!!
        for (s in listOf(3000, 6000, 9000, 12000, 20000)) {
            val d = PastWalks.Day(day, s, listOf(PastWalks.Act("Run", "Easy run", 45 * 60, 18 * 60)), timeline = tl)
            val cap = ProxyWalk.proposal(s, PastWalks.workouts(d)) ?: 0
            assertTrue("$s steps", PastWalks.walks(d).sumOf { it.minutes } <= cap)
        }
    }

    // ---------------------------------------------------------------- added and skipped walks

    @Test fun oneAddedWalkLeavesTheOthers() {
        val added = WalkSplit.offer(day, 90, st, "Garmin", listOf(WalkSplit.Mark(455, 40, inForce = true)), listOf(455 to 40), emptyList())
        assertEquals(listOf(730, null), added.map { it.startMin })
        assertEquals(listOf(28, 22), added.map { it.minutes })
        // the stretch moved a little since (more data): still the same walk
        assertEquals(listOf(730, null), WalkSplit.offer(day, 90, st, "Garmin", listOf(WalkSplit.Mark(452, 40, inForce = true)), emptyList(), emptyList()).map { it.startMin })
        // found only in intervals.icu (another phone): by its start
        assertEquals(listOf(730, null), WalkSplit.offer(day, 90, st, "Garmin", emptyList(), listOf(460 to 40), emptyList()).map { it.startMin })
        // undone: not offered again, and its minutes are free
        assertEquals(listOf(730, null), WalkSplit.offer(day, 90, st, "Garmin", listOf(WalkSplit.Mark(455, 0, inForce = false)), emptyList(), emptyList()).map { it.startMin })
    }

    @Test fun theOldOneWalkADayCoversTheDay() {
        // a whole-day walk added before walks were split (12:00, the day's minutes)
        assertTrue(WalkSplit.offer(day, 90, st, "Garmin", listOf(WalkSplit.Mark(null, 90, inForce = true)), listOf(720 to 90), emptyList()).isEmpty())
        // a pending write holds the whole day
        assertTrue(WalkSplit.offer(day, 90, st, "Garmin", listOf(WalkSplit.Mark(730, 0, inForce = true, pending = true)), emptyList(), emptyList()).isEmpty())
        // the app's walks already there use the cap first
        assertEquals(listOf(25), WalkSplit.offer(day, 90, st, "Garmin", emptyList(), listOf(455 to 40, null to 25), emptyList()).map { it.minutes })
    }

    @Test fun skipsAreLeftOut() {
        val all = WalkSplit.plan(day, 90, st, "Garmin")
        val skip = WalkSplit.Skip.of(all[1])
        assertEquals(skip, WalkSplit.Skip.decode(skip.encode()))
        assertEquals(WalkSplit.Skip.of(all[2]), WalkSplit.Skip.decode(WalkSplit.Skip.of(all[2]).encode()))
        assertNull(WalkSplit.Skip.decode("rubbish"))
        val left = WalkSplit.offer(day, 90, st, "Garmin", emptyList(), emptyList(), listOf(skip))
        assertEquals(listOf(455, null), left.map { it.startMin })
        assertEquals("the spread walk keeps its own minutes", 22, left[1].minutes)
        val spreadSkipped = WalkSplit.offer(day, 90, st, "Garmin", emptyList(), emptyList(), listOf(WalkSplit.Skip(day, null, null)))
        assertEquals(listOf(455, 730), spreadSkipped.map { it.startMin })
        assertEquals("another day's skip", 3, WalkSplit.offer(day, 90, st, "Garmin", emptyList(), emptyList(), listOf(skip.copy(date = day.minusDays(1)))).size)
    }

    // ---------------------------------------------------------------- texts

    @Test fun texts() {
        val w = WalkSplit.Walk(day, 7 * 60 + 37, 8 * 60 + 15, 35, "Garmin")
        assertEquals("Walk ~07:35", WalkSplit.title(w))
        assertEquals("Walk ~07:40", WalkSplit.title(w.copy(startMin = 7 * 60 + 38)))
        assertEquals("walk 35m · load 5 · Garmin, 07:37–08:15", WalkSplit.sub(w))
        val s = WalkSplit.Walk(day, null, null, 23)
        assertEquals("Spread over the day", WalkSplit.title(s))
        assertEquals("walk 23m · load 3 · no single walk", WalkSplit.sub(s))
        assertEquals("Walk ~12:15 · skipped", WalkSplit.skippedTitle(WalkSplit.Walk(day, 12 * 60 + 14, 12 * 60 + 50, 30)))
        val three = listOf(w, w.copy(startMin = 730, minutes = 26), s)
        assertEquals("3 walks · load 11 not in intervals.icu", WalkSplit.header(three))
        assertEquals("1 walk · load 3 not in intervals.icu", WalkSplit.header(listOf(s)))
        assertEquals("Add all 3 · load 11", WalkSplit.addAll(three))
        assertEquals("Walks found: 3 · load 11 ›", WalkSplit.pill(three))
        assertEquals("2026-12-14@457", w.key); assertEquals("2026-12-14@spread", s.key)
        assertEquals(7 * 60 + 35, WalkSplit.minuteOf("2026-12-14T07:35:00"))
        assertNull(WalkSplit.minuteOf("2026-12-14")); assertNull(WalkSplit.minuteOf(null))
    }
}
