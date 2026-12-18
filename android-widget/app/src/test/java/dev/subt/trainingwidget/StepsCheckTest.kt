package dev.subt.trainingwidget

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

/** Check Steps: dedupe and overlap merge, the lower-of rule, mismatches, the walk's min(), the fix payload, the notice. Made-up counts. Robolectric for org.json. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StepsCheckTest {
    private val utc: ZoneId = ZoneOffset.UTC
    private val day = LocalDate.of(2026, 12, 16)
    private val today = LocalDate.of(2026, 12, 17)
    private val G = StepsCheck.GARMIN_PKG
    private val PHONE = "com.example.phone"
    private fun t(h: Int, m: Int = 0) = day.atStartOfDay(utc).toEpochSecond() + h * 3600L + m * 60L
    private fun rec(o: String, h1: Int, m1: Int, h2: Int, m2: Int, n: Long) = RawSteps(o, t(h1, m1), t(h2, m2), n)

    private class Fake(val st: HcStepsSource.Status, val recs: List<RawSteps>, val agg: Map<LocalDate, Int> = emptyMap()) : HcStepsSource {
        override fun status() = st
        override fun records(from: LocalDate, to: LocalDate) = recs
        override fun aggregate(from: LocalDate, to: LocalDate) = agg
    }

    // ---------------------------------------------------------------- merge and dedupe

    @Test fun exactDuplicatesAreDropped() {
        val a = rec(G, 8, 0, 9, 0, 6000)
        val d = StepsCheck.day(day, listOf(a, a.copy(), rec(G, 12, 0, 12, 30, 2000)), null, utc)!!
        assertEquals("the copy counts once", 8000, d.count)
        assertEquals(1, d.duplicates)
    }

    @Test fun overlappingRecordsTakeTheHighestRateNotTheSum() {
        // daily-steps chunk 20:00-21:00 (9,000) and the run's own record 20:00-20:50 (10,000) describe the same steps
        val chunk = rec(G, 20, 0, 21, 0, 9000)       // 150 a minute
        val run = rec(G, 20, 0, 20, 50, 10000)       // 200 a minute
        val (steps, overlapped) = StepsCheck.merged(listOf(chunk, run), t(0), t(24))
        // 50 min at 200 + 10 min at 150 = 11,500, never 19,000
        assertEquals(11500.0, steps, 0.5)
        assertEquals(2, overlapped)
        val d = StepsCheck.day(day, listOf(chunk, run, rec(G, 9, 0, 10, 0, 3000)), null, utc)!!
        assertEquals(14500, d.count)
        assertEquals(2, d.merged)
    }

    @Test fun recordsWithoutOverlapAdd() {
        val (steps, overlapped) = StepsCheck.merged(listOf(rec(G, 8, 0, 9, 0, 4000), rec(G, 9, 0, 10, 0, 5000)), t(0), t(24))
        assertEquals("touching, not overlapping", 9000.0, steps, 0.5)
        assertEquals(0, overlapped)
    }

    @Test fun aRecordOverMidnightCountsItsShare() {
        val r = RawSteps(G, t(23), t(23) + 7200, 2000)   // 23:00-01:00: half today
        assertEquals(1000, StepsCheck.day(day, listOf(r), null, utc)!!.count)
    }

    @Test fun garminIsPreferredElseEveryOrigin() {
        val withGarmin = StepsCheck.day(day, listOf(rec(G, 8, 0, 9, 0, 5000), rec(PHONE, 8, 0, 9, 0, 5200)), null, utc)!!
        assertTrue(withGarmin.garmin)
        assertEquals("Garmin's own records only", 5000, withGarmin.count)
        val noGarmin = StepsCheck.day(day, listOf(rec(PHONE, 8, 0, 9, 0, 5000), rec("com.example.other", 8, 30, 9, 30, 3000)), null, utc)!!
        assertFalse(noGarmin.garmin)
        // all origins merged: 8:00-8:30 phone (2,500) + 8:30-9:00 max(2,500, 1,500) + 9:00-9:30 other (1,500)
        assertEquals(6500, noGarmin.count)
        assertEquals("Health Connect", StepsCheck.sourceName(false))
        assertEquals("Garmin", StepsCheck.sourceName(true))
        // read(): status gate and per-day result through the fake
        val r = StepsCheck.read(Fake(HcStepsSource.Status.OK, listOf(rec(G, 8, 0, 9, 0, 5000))), day, day, utc)
        assertTrue(r.garmin); assertEquals(5000, r.days[day]!!.count)
        val none = StepsCheck.read(Fake(HcStepsSource.Status.NO_PERMISSION, listOf(rec(G, 8, 0, 9, 0, 5000))), day, day, utc)
        assertTrue(none.days.isEmpty()); assertEquals(HcStepsSource.Status.NO_PERMISSION, none.status)
    }

    // ---------------------------------------------------------------- lower-of, unsure, doubled

    @Test fun theLowerOfDedupedAndAggregateIsUsed() {
        assertEquals(17000, StepsCheck.lowerOf(17000, 30000))
        assertEquals(16000, StepsCheck.lowerOf(17000, 16000))
        assertEquals(17000, StepsCheck.lowerOf(17000, null))
        assertEquals(12000, StepsCheck.lowerOf(0, 12000))
        val d = StepsCheck.day(day, listOf(rec(G, 8, 0, 18, 0, 17000)), 30000, utc)!!
        assertEquals(17000, d.count); assertEquals(30000, d.aggregate)
        assertTrue("the aggregate is about twice the deduped total", d.doubled)
        val r = StepsCheck.read(Fake(HcStepsSource.Status.OK, listOf(rec(G, 8, 0, 18, 0, 17000)), mapOf(day to 16500)), day, day, utc)
        assertEquals(16500, r.days[day]!!.count)
    }

    @Test fun doubledWhenTheSourcesAddUpToTwice() {
        val recs = listOf(rec(G, 8, 0, 18, 0, 15000), rec(G, 8, 0, 18, 0, 14900))   // the same day written twice, almost equal
        val d = StepsCheck.day(day, recs, null, utc)!!
        assertEquals(15000, d.count)
        assertTrue(d.doubled)
        assertFalse(StepsCheck.day(day, listOf(rec(G, 8, 0, 18, 0, 15000)), 15100, utc)!!.doubled)
    }

    @Test fun unsureWhenOriginsDifferByMoreThanTwentyPercent() {
        assertTrue(StepsCheck.unsure(mapOf(G to 17000, PHONE to 13000)))
        assertFalse(StepsCheck.unsure(mapOf(G to 17000, PHONE to 15000)))
        assertFalse("one origin is never unsure", StepsCheck.unsure(mapOf(G to 17000)))
        val withGarmin = StepsCheck.day(day, listOf(rec(G, 8, 0, 18, 0, 17000), rec(PHONE, 8, 0, 18, 0, 12000)), null, utc)!!
        assertFalse("Garmin's own records decide; another app disagreeing doesn't make the day unsure", withGarmin.unsure)
        assertEquals(17000, withGarmin.count)
        assertTrue(StepsCheck.rows(mapOf(day to 30000), mapOf(day to withGarmin), today, 12).single().fixable)
        val d = StepsCheck.day(day, listOf(rec("com.other.app", 8, 0, 18, 0, 17000), rec(PHONE, 8, 0, 18, 0, 12000)), null, utc)!!
        assertTrue(d.unsure)
        assertEquals("prefilled with the lowest", 12000, d.lowest)
        val row = StepsCheck.rows(mapOf(day to 30000), mapOf(day to d), today, 12).single()
        assertEquals("other apps' counts are never used", StepsCheck.State.NO_GARMIN, row.state)
        assertTrue(row.noGarmin); assertTrue(row.typeable)
        assertFalse("no one-tap fix without Garmin", row.fixable)
        assertTrue(StepsCheck.typedOk(12000))
        assertTrue("you may raise it too", StepsCheck.typedOk(31000))
        assertFalse(StepsCheck.typedOk(null))
        assertFalse(StepsCheck.typedOk(0))
        assertFalse(StepsCheck.typedOk(StepsCheck.MAX_STEPS + 1))
    }

    @Test fun dayRoundTripsThroughJson() {
        val d = StepsCheck.day(day, listOf(rec(G, 8, 0, 18, 0, 17000), rec(PHONE, 8, 0, 18, 0, 12000)), 29000, utc)!!
        assertEquals(d, StepsCheck.Day.fromJson(d.toJson()))
    }

    // ---------------------------------------------------------------- mismatches

    private fun hc(d: LocalDate, n: Int) = StepsCheck.Day(d, n, n, null, mapOf(G to n), 0, 0, true, false, false)

    @Test fun mismatchNeedsAThousandStepsAndFivePercent() {
        assertTrue(StepsCheck.differs(30324, 17238))
        assertFalse("under 1,000", StepsCheck.differs(10900, 10000))
        assertTrue(StepsCheck.differs(11000, 10000))
        assertFalse("1,000 but under 5% of 30,000", StepsCheck.differs(31000, 30000))
        assertTrue(StepsCheck.differs(31600, 30000))
    }

    @Test fun todayIsCheckedOnlyFromNinePm() {
        val icu = mapOf(today to 30000, day to 30324, day.minusDays(1) to 18236)
        val h = mapOf(today to hc(today, 15000), day to hc(day, 17238), day.minusDays(1) to hc(day.minusDays(1), 18236))
        val before = StepsCheck.rows(icu, h, today, 20)
        assertEquals(StepsCheck.State.TODAY_PENDING, before.first().state)
        assertEquals(StepsCheck.State.MISMATCH, before[1].state)
        assertTrue(before[1].fixable)
        assertEquals(StepsCheck.State.MATCH, before[2].state)
        assertEquals(StepsCheck.State.MISMATCH, StepsCheck.rows(icu, h, today, 21).first().state)
        // Garmin higher: a mismatch you can fix either way, but not one to nag about
        val up = StepsCheck.rows(mapOf(day to 10000), mapOf(day to hc(day, 14000)), today, 12).single()
        assertEquals(StepsCheck.State.MISMATCH, up.state)
        assertTrue(up.fixable); assertFalse(up.icuHigh)
        // only the last 90 days
        val old = today.minusDays(120)
        assertTrue(StepsCheck.rows(mapOf(old to 30000), mapOf(old to hc(old, 10000)), today, 12).isEmpty())
    }

    // ---------------------------------------------------------------- the write

    @Test fun fixSendsOnlyStepsAndUndoPutsTheOldValueBack() {
        val body = StepsCheck.fixBody(17238)
        assertEquals(listOf("steps"), body.keys().asSequence().toList())
        assertEquals(17238, body.getInt("steps"))
        val rec = FixLog.Rec("x", 0L, day.toString(), FixLog.Why.STEPS_FIX, FixLog.Kind.WELLNESS, day.toString(), "Steps", StepsCheck.undoBody(30324), body)
        assertTrue(rec.undoable)
        val undo = FixLog.undoBody(rec)
        assertEquals(listOf("steps"), undo.keys().asSequence().toList())
        assertEquals(30324, undo.getInt("steps"))
        assertEquals("steps 30,324 → 17,238", FixLog.describe(rec))
        assertEquals(rec.toJson().toString(), FixLog.Rec.fromJson(rec.toJson()).toJson().toString())
    }

    // ---------------------------------------------------------------- walk from steps

    @Test fun walkUsesTheLowerNumberAndNeverRaises() {
        assertEquals(17238, StepsCheck.walkSteps(30324, 17238, true))
        assertEquals("Health Connect higher: intervals.icu's stays", 15000, StepsCheck.walkSteps(15000, 18000, true))
        assertEquals("switch off", 30324, StepsCheck.walkSteps(30324, 17238, false))
        assertEquals(30324, StepsCheck.walkSteps(30324, null, true))
        assertNull("no intervals.icu count: no walk", StepsCheck.walkSteps(null, 17238, true))
        // the minutes follow: (17,238 − 3,000) ÷ 110 = 129, not (30,324 − 3,000) ÷ 110 = 248
        assertEquals(129, ProxyWalk.minutes(StepsCheck.walkSteps(30324, 17238, true)!!, 0))
    }

    @Test fun healthConnectCountIsUsedOnlyWhenFresh() {
        val noon = today.atTime(12, 0).atZone(utc).toInstant().toEpochMilli()
        assertTrue(StepsCheck.hcUsable(today, today, noon, noon - 60_000, utc))
        assertFalse("read long before intervals.icu's count", StepsCheck.hcUsable(today, today, noon - 3 * 3600_000L, noon, utc))
        assertTrue("a past day read after it ended", StepsCheck.hcUsable(day, today, noon, noon, utc))
        assertFalse("a past day read during that day", StepsCheck.hcUsable(day, today, day.atTime(15, 0).atZone(utc).toInstant().toEpochMilli(), 0, utc))
        assertFalse(StepsCheck.hcUsable(today, today, 0, 0, utc))
    }

    // ---------------------------------------------------------------- the notice

    @Test fun noticeOncePerDayAndNotBeforeARace() {
        val icu = mapOf(day to 30324, day.minusDays(1) to 18236, today.minusDays(20) to 30000)
        val h = mapOf(day to hc(day, 17238), day.minusDays(1) to hc(day.minusDays(1), 18236), today.minusDays(20) to hc(today.minusDays(20), 15000))
        val rows = StepsCheck.rows(icu, h, today, 21)
        val n = StepsCheck.notice(rows, today, emptySet(), PhaseNotify.Profile.NORMAL)
        assertNotNull(n)
        assertEquals(day, n!!.date)
        assertEquals("Steps: intervals.icu has 30,324 for Wed, Garmin 17,238 · Fix ›", n.title())
        assertNull("not twice for the same day", StepsCheck.notice(rows, today, setOf(day.toString()), PhaseNotify.Profile.NORMAL))
        assertNull("skipped in the last days before a race", StepsCheck.notice(rows, today, emptySet(), PhaseNotify.Profile.PRE_RACE))
        assertNull("and on race day", StepsCheck.notice(rows, today, emptySet(), PhaseNotify.Profile.RACE_DAY))
        assertNotNull("a taper doesn't hold it", StepsCheck.notice(rows, today, emptySet(), PhaseNotify.Profile.TAPER))
        // 20 days ago is outside the last 7
        assertNull(StepsCheck.notice(StepsCheck.rows(icu.filterKeys { it != day }, h.filterKeys { it != day }, today, 21), today, emptySet(), PhaseNotify.Profile.NORMAL))
    }
}
