package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Wattson's battery rules: hard stops, the Bluetooth scan schedule, the broadcast and recovery-save cadence, the upload backoff. */
class WattsonBatteryRulesTest {
    private val min = 60_000L
    private val t0 = 1_000_000_000L

    // ---------------------------------------------------------------- hard stops

    @Test fun gymStopsAfter20MinWithNoSetAndNoHeartRate() {
        val L = WattsonLimits
        assertNull(L.check("gym", false, t0 + 19 * min, t0, lastDataMs = t0, lastSetMs = 0))
        val s = L.check("gym", false, t0 + 20 * min, t0, lastDataMs = t0, lastSetMs = 0)
        assertNotNull(s); assertTrue(s!!.idle)
        // a set 5 min ago keeps it going, so does heart rate
        assertNull(L.check("gym", false, t0 + 40 * min, t0, lastDataMs = t0, lastSetMs = t0 + 35 * min))
        assertNull(L.check("gym", false, t0 + 40 * min, t0, lastDataMs = t0 + 39 * min, lastSetMs = 0))
    }

    @Test fun gymStopsAfter3HoursWhateverHappens() {
        val s = WattsonLimits.check("gym", false, t0 + 180 * min, t0, lastDataMs = t0 + 180 * min, lastSetMs = t0 + 179 * min)
        assertNotNull(s); assertFalse(s!!.idle)
        assertEquals("gym session passed 3h", s.reason)
        assertNull(WattsonLimits.check("gym", false, t0 + 179 * min, t0, t0 + 179 * min, t0 + 179 * min))
    }

    @Test fun watchWaitingStopsAfter30Min() {
        // sensors are on (data flowing) but running never starts
        assertNull(WattsonLimits.check("run", true, t0 + 29 * min, t0, lastDataMs = t0 + 29 * min))
        val s = WattsonLimits.check("run", true, t0 + 30 * min, t0, lastDataMs = t0 + 30 * min)
        assertEquals("running didn't start within 30m", s?.reason)
    }

    @Test fun runStopsAfter15MinWithNoDataOr5Hours() {
        assertNull(WattsonLimits.check("run", false, t0 + 14 * min, t0, lastDataMs = t0))
        val idle = WattsonLimits.check("run", false, t0 + 60 * min, t0, lastDataMs = t0 + 45 * min)
        assertEquals("no sensor data for 15m", idle?.reason); assertTrue(idle!!.idle)
        assertNull(WattsonLimits.check("run", false, t0 + 299 * min, t0, lastDataMs = t0 + 299 * min))
        val long = WattsonLimits.check("run", false, t0 + 300 * min, t0, lastDataMs = t0 + 300 * min)
        assertEquals("run passed 5h", long?.reason); assertFalse(long!!.idle)
    }

    @Test fun aRestartLongAfterTheLastDataIsStopped() {
        // the recovery file says data stopped 20 min ago: a sticky restart must not carry on
        assertNotNull(WattsonLimits.check("run", false, t0 + 50 * min, t0, lastDataMs = t0 + 30 * min))
        assertNotNull(WattsonLimits.check("gym", false, t0 + 50 * min, t0, lastDataMs = t0 + 25 * min, lastSetMs = t0 + 28 * min))
    }

    // ---------------------------------------------------------------- scan schedule

    @Test fun scanRuns90sThen15sEvery5Min() {
        val P = WattsonScanPlan
        assertEquals(t0 + 90_000L, P.windowEnd(t0, t0))
        assertEquals(t0 + 90_000L, P.windowEnd(t0, t0 + 89_999L))
        assertNull(P.windowEnd(t0, t0 + 90_000L))
        assertNull(P.windowEnd(t0, t0 + 4 * min))
        // first retry: 5 min after the first window ended, for 15 s
        val r1 = t0 + 90_000L + 5 * min
        assertEquals(r1 + 15_000L, P.windowEnd(t0, r1))
        assertEquals(r1 + 15_000L, P.windowEnd(t0, r1 + 14_999L))
        assertNull(P.windowEnd(t0, r1 + 15_000L))
        val r2 = r1 + 5 * min
        assertEquals(r2 + 15_000L, P.windowEnd(t0, r2 + 1_000L))
    }

    @Test fun nextScanStart() {
        val P = WattsonScanPlan
        val r1 = t0 + 90_000L + 5 * min
        assertEquals(t0 + 10L, P.nextStart(t0, t0 + 10L))          // inside the first window: now
        assertEquals(r1, P.nextStart(t0, t0 + 90_000L))
        assertEquals(r1, P.nextStart(t0, r1 - 1L))
        assertEquals(r1 + 5 * min, P.nextStart(t0, r1 + 15_000L))
        // total scanning in the first hour: 90 s + 11 retries of 15 s (under 5 min, against 60 min before)
        var on = 0L; var t = t0
        while (t < t0 + 60 * min) { if (P.windowEnd(t0, t) != null) on += 1000L; t += 1000L }
        assertEquals(90_000L + 11 * 15_000L, on)
    }

    @Test fun reconnectBackoffIsCapped() {
        val P = WattsonScanPlan
        assertEquals(2_000L, P.connectBackoffMs(1))
        assertEquals(14_000L, P.connectBackoffMs(7))
        assertEquals(30_000L, P.connectBackoffMs(8))
        assertEquals(60_000L, P.connectBackoffMs(16))
        assertEquals(60_000L, P.connectBackoffMs(10_000))
    }

    // ---------------------------------------------------------------- broadcasts, recovery file

    @Test fun mainProcessGetsChangesOrEvery30s() {
        val B = WattsonBroadcastPlan
        val k = B.key(true, "run", 2, false, false, "Nice")
        assertTrue(B.slowDue(k, null, t0, 0L))
        assertFalse(B.slowDue(k, k, t0 + 29_000L, t0))
        assertTrue(B.slowDue(k, k, t0 + 30_000L, t0))
        assertTrue(B.slowDue(B.key(true, "run", 3, false, false, "Nice"), k, t0 + 1_000L, t0))   // step change
        assertTrue(B.slowDue(B.key(true, "run", 2, true, false, "Nice"), k, t0 + 1_000L, t0))    // pause
        assertTrue(B.slowDue(B.key(false, "idle", 2, false, false, "Nice"), k, t0 + 1_000L, t0)) // run ended
    }

    @Test fun recoveryFileEvery45sOrOnChange() {
        val L = WattsonLivePlan
        assertTrue(L.due(t0, 0L, 0, -1, false, false))
        assertFalse(L.due(t0 + 44_000L, t0, 1, 1, false, false))
        assertTrue(L.due(t0 + 45_000L, t0, 1, 1, false, false))
        assertTrue(L.due(t0 + 1_000L, t0, 2, 1, false, false))
        assertTrue(L.due(t0 + 1_000L, t0, 1, 1, true, false))
    }

    // ---------------------------------------------------------------- upload backoff

    @Test fun uploadBacksOff15_15_30_60() {
        val U = WattsonUploadPlan
        assertEquals(listOf(15L, 15L, 30L, 60L, 60L, 60L), (1..6).map { U.waitMin(it) })
    }

    @Test fun uploadStopsAfter10TriesOr8Hours() {
        val U = WattsonUploadPlan
        assertEquals(15L, U.next(1, t0, t0))
        assertEquals(60L, U.next(9, t0, t0 + 6 * 60 * min))
        assertNull(U.next(10, t0, t0 + 7 * 60 * min))
        assertNull(U.next(5, t0, t0 + 8 * 60 * min))
        // following the schedule from the first try never passes 10 tries
        var tries = 0; var now = t0
        while (true) { tries++; val w = U.next(tries, t0, now) ?: break; now += w * min }
        assertTrue(tries <= U.MAX_TRIES)
        assertTrue(now - t0 < U.MAX_SPAN_MS)
    }
}
