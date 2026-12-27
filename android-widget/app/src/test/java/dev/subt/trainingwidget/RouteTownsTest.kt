package dev.subt.trainingwidget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Which towns the Routes page lists, the day each is for, and routes worked out again when the stay changes. Made-up towns and dates. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RouteTownsTest {
    private val note = """
        2031-05-01 flight Town A, XY depart 09:00
        2031-05-01..2031-05-03 Town A, XY family @ 1 Example Street, Town A
        2031-05-05 road Town B, XY depart 12:00
        2031-05-05..2031-05-07 Town B, XY hotel @ 2 Example Street, Town B
        2031-05-08 road Town C, XY depart 17:00
        2031-05-08 Town C, XY hotel
        2031-05-09 road Town A, XY depart 12:00
        2031-05-09..2031-05-10 Town A, XY family @ 1 Example Street, Town A
    """.trimIndent()
    private val trip = Travel.Trip(Travel.parse(note).stops.mapIndexed { i, s -> val k = "ABC".indexOf(s.city[5]); s.copy(lat = 40.0 + k, lon = -100.0 - k) }, "note", note)
    private fun d(n: Int) = LocalDate.of(2031, 5, n)
    private fun key(day: Int, town: String) = "2031-05-0$day|town $town, xy"
    private fun list(today: Int, now: String?) = RouteInputs.towns(trip, d(today), now).map { (s, day) -> "${s.city.take(6)} ${day.dayOfMonth}" }

    @Test fun theTownYoureInIsListedAfterTheDriveThereIsOver() {
        // the road line of the 5th is over on the 7th; Town A comes again later
        assertEquals(listOf("Town B 7", "Town C 9", "Town A 10"), list(7, key(5, "b")))
        assertEquals("the stay, not the drive", Travel.Kind.HOTEL, RouteInputs.towns(trip, d(7), key(5, "b")).first().first.kind)
    }

    @Test fun onAMoveDayTheTownYouLeaveStaysUntilYouLeave() {
        assertEquals("before the drive", listOf("Town B 8", "Town C 9", "Town A 10"), list(8, key(5, "b")))
        assertEquals("after it", listOf("Town C 8", "Town A 10"), list(8, key(8, "c")))
    }

    @Test fun routesFromTheCityCentreGoWhenTheStayIsFound() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val today = LocalDate.now()
        val s = Travel.Stop(today.minusDays(1), today.plusDays(1), "Town B, XY", Travel.Kind.HOTEL, lat = 41.0, lon = -101.0)
        TravelStore.saveTrip(ctx, Travel.Trip(listOf(s), "note", ""))
        val k = RouteStore.stopKey(s)
        fun save() = RouteStore.saveSummary(ctx, RouteStore.Summary(k, today, 1L, null, 420, false, emptyList(), null, null, RouteInputs.startNow(ctx, k, today)))
        save(); assertNotNull(RouteStore.summary(ctx, k))
        RouteStore.saveStay(ctx, k, LL(41.01, -101.01), "A hotel")
        assertNull("worked out from the centre", RouteStore.summary(ctx, k))
        save(); assertNotNull(RouteStore.summary(ctx, k))
        RouteStore.useCentre(ctx, k)
        assertNull(RouteStore.summary(ctx, k))
    }

    @Test fun theLineSaysWhereItIsMeasuredFrom() {
        val hotel = FocusText.fromWord(Stay.Source.SAVED, Travel.Kind.HOTEL)
        assertEquals("📍 Creek Path · run there 1.8 mi from your hotel · 35% shaded at 07:00", FocusText.whereLine("Creek Path", "Run there 1.8 mi", 35, 420, false, hotel))
        assertEquals("📍 Creek Path · from the door", FocusText.whereLine("Creek Path", "From the door", null, 420, false, hotel))
        assertEquals("from your stay", FocusText.fromWord(Stay.Source.REUSED, Travel.Kind.FAMILY))
        assertEquals("from where you are", FocusText.fromWord(Stay.Source.LIVE, Travel.Kind.HOTEL))
        assertNull(FocusText.fromWord(null, Travel.Kind.HOTEL))
        assertEquals("from the city centre", FocusText.centreLine(true, false))
        assertEquals("from the city centre: your trip note has no address here yet", FocusText.centreLine(false, false))
    }
}
