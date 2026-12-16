package dev.subt.trainingwidget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

/** "Try travel mode" preview: expires at local midnight, never changes the real trip or the real travel rules, only the display. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TravelPreviewTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val today = LocalDate.now()
    private val stop = Travel.Stop(today.plusDays(30), today.plusDays(33), "Example City, ST", Travel.Kind.HOTEL, lat = 10.12, lon = 20.34)

    @Before fun clean() {
        for (n in listOf("travel", "travel_preview")) ctx.getSharedPreferences(n, Context.MODE_PRIVATE).edit().clear().commit()
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(stop), "paste", "placeholder"))
    }

    @Test fun expiresAtNextLocalMidnight() {
        val z = ZoneId.of("UTC")
        val now = today.atTime(15, 30).atZone(z).toInstant().toEpochMilli()
        val mid = PreviewLogic.nextMidnight(now, z)
        assertEquals(today.plusDays(1).atStartOfDay(z).toInstant().toEpochMilli(), mid)
        assertTrue(PreviewLogic.active(true, mid, mid - 1))
        assertFalse(PreviewLogic.active(true, mid, mid))
        assertFalse(PreviewLogic.active(false, mid, mid - 1))
        // the store switches itself off after the expiry
        PreviewStore.start(ctx, stop, nowMs = System.currentTimeMillis())
        assertTrue(PreviewStore.active(ctx))
        val until = ctx.getSharedPreferences("travel_preview", Context.MODE_PRIVATE).getLong("until", 0L)
        assertFalse(PreviewStore.active(ctx, until + 1))
        assertFalse("stays off", PreviewStore.active(ctx))
    }

    @Test fun realTravellingIsUnaffectedByThePreview() {
        assertFalse(TravelStore.isTravelling(ctx, today))
        PreviewStore.start(ctx, stop)
        assertFalse(TravelStore.isTravelling(ctx, today))
        assertFalse(TravelStore.isTravelDay(ctx, today))
        assertNull(TravelStore.activeStop(ctx))
        assertEquals(TravelPhases.Phase.NONE, TravelStore.phase(ctx, today).phase)
        assertFalse(TravelStore.focusOn(ctx))
    }

    @Test fun displayFollowsThePreview() {
        assertFalse(TravelStore.isTravellingForUi(ctx, today))
        PreviewStore.start(ctx, stop)
        assertTrue(TravelStore.isTravellingForUi(ctx, today))
        assertFalse("only today", TravelStore.isTravellingForUi(ctx, today.plusDays(1)))
        assertEquals("Example City, ST", TravelStore.uiStop(ctx)?.city)
        assertEquals(TravelPhases.Phase.TRAVEL, TravelStore.uiPhase(ctx, today).phase)
        assertTrue(TravelStore.focusOnForUi(ctx))
        PreviewStore.exit(ctx)
        assertFalse(TravelStore.isTravellingForUi(ctx, today))
        assertNull(TravelStore.uiStop(ctx))
    }

    @Test fun liveUsesApproximatePlaceAndSavedTripIsUnchanged() {
        val before = TravelStore.trip(ctx)
        val raw = ctx.getSharedPreferences("travel", Context.MODE_PRIVATE).getString("trip", null)
        PreviewStore.start(ctx, null, 33.123456, -117.987654)
        val s = PreviewStore.stop(ctx)
        assertNotNull(s)
        assertEquals(33.12, s!!.lat!!, 0.0001)
        assertEquals(-117.99, s.lon!!, 0.0001)
        assertTrue(PreviewStore.isLive(ctx))
        PreviewStore.start(ctx, stop)
        PreviewStore.exit(ctx)
        assertEquals(before, TravelStore.trip(ctx))
        assertEquals(raw, ctx.getSharedPreferences("travel", Context.MODE_PRIVATE).getString("trip", null))
    }

    @Test fun realTravelDayStaysRealWhenPreviewIsOff() {
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(Travel.Stop(today.minusDays(1), today.plusDays(2), "Example Town, ST", Travel.Kind.HOTEL, lat = 1.0, lon = 2.0)), "paste", "placeholder"))
        assertTrue(TravelStore.isTravelling(ctx, today))
        assertTrue(TravelStore.isTravellingForUi(ctx, today))
        PreviewStore.start(ctx, stop)
        assertTrue(TravelStore.isTravelling(ctx, today))
        assertEquals("real stop for rules", "Example Town, ST", TravelStore.activeStop(ctx)?.city)
        assertEquals("preview stop for display", "Example City, ST", TravelStore.uiStop(ctx)?.city)
    }
}
