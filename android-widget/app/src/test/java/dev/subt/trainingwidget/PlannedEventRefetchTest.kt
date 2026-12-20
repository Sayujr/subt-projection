package dev.subt.trainingwidget

import androidx.work.NetworkType
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The workout page reads its planned event again when the cached copy is old; Wi‑Fi only background sync (made-up data). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlannedEventRefetchTest {
    private val now = 50_000_000_000L
    private fun event(desc: String, updated: String? = null) = JSONObject().put("id", 77L).put("name", "Easy").put("description", desc)
        .put("moving_time", 3600).apply { if (updated != null) put("updated", updated) }
    private fun raw(ts: Long, e: JSONObject?, eTs: Long? = null) = JSONObject().put("a", JSONObject().put("id", "i1")).put("ts", ts)
        .apply { if (e != null) put("e", e); if (eTs != null) put("e_ts", eTs) }

    @Test fun staleAfterSixHours() {
        assertFalse("read an hour ago", WorkoutDetail.eventStale(raw(now - 3600_000L, event("- 30m 60%")), now))
        assertTrue("read 7 h ago", WorkoutDetail.eventStale(raw(now - 7 * 3600_000L, event("- 30m 60%")), now))
        assertTrue("unknown age", WorkoutDetail.eventStale(raw(0L, event("- 30m 60%")), now))
        assertFalse("no event: the old rule (needsEventRefetch) handles it", WorkoutDetail.eventStale(raw(0L, null), now))
        assertFalse("event read again on its own just now", WorkoutDetail.eventStale(raw(now - 9 * 3600_000L, event("x"), eTs = now - 60_000L), now))
    }

    @Test fun changedByUpdatedTimeOrContent() {
        assertTrue(WorkoutDetail.eventChanged(event("a", "2026-12-01T10:00:00Z"), event("a", "2026-12-02T10:00:00Z")))
        assertFalse(WorkoutDetail.eventChanged(event("a", "2026-12-01T10:00:00Z"), event("a", "2026-12-01T10:00:00Z")))
        assertTrue("no updated time: the steps changed", WorkoutDetail.eventChanged(event("- 30m 60%"), event("- 40m 60%")))
        assertFalse(WorkoutDetail.eventChanged(event("- 30m 60%"), event("- 30m 60%")))
        assertTrue("nothing cached", WorkoutDetail.eventChanged(null, event("x")))
    }

    @Test fun withEventKeepsTheRestOfTheCache() {
        val old = raw(now - 9 * 3600_000L, event("- 30m 60%"))
        val fresh = WorkoutDetail.withEvent(old, event("- 40m 60%"), now)
        assertEquals("- 40m 60%", fresh.getJSONObject("e").getString("description"))
        assertEquals(now, fresh.getLong("e_ts"))
        assertEquals("i1", fresh.getJSONObject("a").getString("id"))
        assertEquals("the original is untouched", "- 30m 60%", old.getJSONObject("e").getString("description"))
        assertEquals(77L, WorkoutDetail.eventId(fresh))
        assertFalse(WorkoutDetail.eventStale(fresh, now + 1000))
    }

    @Test fun wifiOnlyRule() {
        assertFalse("setting off: always runs", WifiOnly.mustWait(false, false))
        assertTrue("on, mobile data: waits", WifiOnly.mustWait(true, false))
        assertFalse("on, Wi-Fi: runs", WifiOnly.mustWait(true, true))
        assertEquals(NetworkType.UNMETERED, WifiOnly.networkTypeFor(true))
        assertEquals(NetworkType.CONNECTED, WifiOnly.networkTypeFor(false))
    }
}
