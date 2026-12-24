package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

/**
 * Review fixes: the live location on move days, stays carried over when the itinerary shifts, "Use city centre" for a reused stay,
 * home's time zone, one Strava sign-in, and the map tile disk cache. Invented places, dates and numbers only.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TravelStravaFixesTest {
    private fun d(s: String) = LocalDate.parse(s)
    private val east = ZoneId.of("America/New_York")

    private val townA = Travel.Stop(d("2027-03-03"), d("2027-03-05"), "Town A, NY", Travel.Kind.FAMILY, lat = 40.0, lon = -75.0, zone = "America/New_York")
    private fun townB(depart: String?) =
        Travel.Stop(d("2027-03-06"), d("2027-03-09"), "Town B, CA", Travel.Kind.FLIGHT, depart, null, lat = 37.0, lon = -122.0, zone = "America/Los_Angeles")

    // ---------------------------------------------------------------- live location on a move day

    @Test fun liveLocationFollowsTheDestinationOnceYouLeave() {
        val b = townB("09:00")
        val trip = Travel.Trip(listOf(townA, b), "paste", "")
        val sp = MoveSplit.of(trip, d("2027-03-06"), east)!!
        // the stop run windows follow on a move day is the origin
        assertEquals(Stays.anchorOf(townA), Stays.liveAnchor(townA, sp, sp.departSec - 60))
        assertEquals(Stays.anchorOf(b), Stays.liveAnchor(townA, sp, sp.departSec))
        assertEquals(Stays.anchorOf(townA), Stays.liveAnchor(townA, null, sp.departSec))   // not a move day: the day's stop
        // both places are in effect that day, so a fix tied to the destination isn't dropped as expired
        val anchors = Stays.anchorsOn(townA, sp)
        assertEquals(setOf(Stays.anchorOf(townA), Stays.anchorOf(b)), anchors)
        val live = Stays.Live(1.0, 2.0, d("2027-03-06"), Stays.anchorOf(b))
        assertFalse(Stays.liveExpired(live, d("2027-03-06"), anchors))
        assertTrue(Stays.liveExpired(live, d("2027-03-06"), Stays.anchorOf(townA)))   // the old single-place check would drop it
        // the next day the destination is the day's stop: still on
        assertFalse(Stays.liveExpired(live, d("2027-03-07"), Stays.anchorsOn(b, null)))
    }

    @Test fun firstLegFromHomeTiesToTheDestinationAfterLeaving() {
        val b = townB("08:00")
        val sp = MoveSplit.of(Travel.Trip(listOf(b), "paste", ""), d("2027-03-06"), east)!!
        assertNull(sp.origin.stop)
        assertEquals(Stays.HOME, Stays.liveAnchor(null, sp, sp.departSec - 1))
        assertEquals(Stays.anchorOf(b), Stays.liveAnchor(null, sp, sp.departSec + 1))
        assertEquals(setOf(Stays.HOME, Stays.anchorOf(b)), Stays.anchorsOn(null, sp))
    }

    // ---------------------------------------------------------------- home's time zone

    @Test fun homeZoneIsRememberedWhileAtHome() {
        val phone = ZoneId.of("America/Los_Angeles")
        assertEquals(phone, MoveSplit.homeZone("America/New_York", atHome = true, system = phone))
        assertEquals(east, MoveSplit.homeZone("America/New_York", atHome = false, system = phone))
        assertEquals(phone, MoveSplit.homeZone(null, atHome = false, system = phone))
        assertEquals(phone, MoveSplit.homeZone("Not/AZone", atHome = false, system = phone))
    }

    // ---------------------------------------------------------------- stays carried over

    @Test fun shiftedStopKeepsItsStay() {
        val oldA = townA
        val oldB = townB(null)
        val newA = oldA.copy(from = d("2027-03-04"))                          // the start moved a day; same city, dates overlap
        val newB = oldB                                                     // unchanged
        val moves = StayCarry.moves(listOf(oldA, oldB), listOf(newA, newB))
        assertEquals(mapOf(RouteStore.stopKey(oldA) to RouteStore.stopKey(newA)), moves)
        // a stop in the same city that no longer overlaps, or another city, is never matched
        val later = oldA.copy(from = d("2027-03-20"), to = d("2027-03-22"))
        assertTrue(StayCarry.moves(listOf(oldA), listOf(later)).isEmpty())
        val other = oldA.copy(city = "Town C, NY", from = d("2027-03-04"))
        assertTrue(StayCarry.moves(listOf(oldA), listOf(other)).isEmpty())
        // "town a" and "Town A, NY" are the same city
        assertEquals(1, StayCarry.moves(listOf(oldA), listOf(newA.copy(city = "town a"))).size)
    }

    @Test fun carryPicksTheBestOverlapAndNeverTakesAStopTwice() {
        val old1 = Travel.Stop(d("2027-03-03"), d("2027-03-06"), "Town A", Travel.Kind.HOTEL)
        val near = Travel.Stop(d("2027-03-04"), d("2027-03-06"), "Town A", Travel.Kind.HOTEL)   // 3 days shared
        val edge = Travel.Stop(d("2027-03-06"), d("2027-03-08"), "Town A", Travel.Kind.HOTEL)   // 1 day shared
        assertEquals(RouteStore.stopKey(near), StayCarry.moves(listOf(old1), listOf(edge, near))[RouteStore.stopKey(old1)])
        assertEquals(3L, StayCarry.overlapDays(old1, near)); assertEquals(0L, StayCarry.overlapDays(old1, old1.copy(from = d("2027-04-01"), to = d("2027-04-02"))))
        // a new stop that already had its own key keeps it and isn't given another stop's stay
        val kept = Travel.Stop(d("2027-03-05"), d("2027-03-06"), "Town A", Travel.Kind.HOTEL)
        val gone = Travel.Stop(d("2027-03-04"), d("2027-03-05"), "Town A", Travel.Kind.HOTEL)
        assertTrue(StayCarry.moves(listOf(kept, gone), listOf(kept)).isEmpty())
    }

    @Test fun orphanedStaysAreDeleted() {
        val newA = townA
        val moves = mapOf("2027-03-02|town a, ny" to RouteStore.stopKey(newA))
        val saved = listOf(RouteStore.stopKey(newA), "2027-01-10|town z", "2027-03-02|town a, ny")
        assertEquals(setOf("2027-01-10|town z"), StayCarry.orphans(saved, listOf(newA), moves))
    }

    @Test fun liveOverrideFollowsItsStopToTheNewKey() {
        val live = Stays.Live(1.0, 2.0, d("2027-03-03"), "2027-03-03|town a, ny")
        assertEquals("2027-03-04|town a, ny", Stays.remapLive(live, mapOf("2027-03-03|town a, ny" to "2027-03-04|town a, ny")).anchor)
        assertEquals(live, Stays.remapLive(live, mapOf("x" to "y")))
    }

    // ---------------------------------------------------------------- a reused stay back to the city centre

    @Test fun cityCentreStopsReuse() {
        val first = Travel.Stop(d("2027-03-03"), d("2027-03-04"), "Town A", Travel.Kind.HOTEL, lat = 1.0, lon = 2.0)
        val again = Travel.Stop(d("2027-03-08"), d("2027-03-09"), "Town A", Travel.Kind.HOTEL, lat = 1.0, lon = 2.0)
        val trip = Travel.Trip(listOf(first, again), "paste", "")
        val saved = mapOf(RouteStore.stopKey(first) to (LL(1.5, 2.5) to "your stay (pin)"))
        assertEquals(Stay.Source.REUSED, Stays.resolve(trip, again) { saved[RouteStore.stopKey(it)] }?.source)
        val centre = setOf(RouteStore.stopKey(again))
        assertNull(Stays.resolve(trip, again, { RouteStore.stopKey(it) in centre }) { saved[RouteStore.stopKey(it)] })
        // the first stop keeps its own stay
        assertEquals(Stay.Source.SAVED, Stays.resolve(trip, first, { RouteStore.stopKey(it) in centre }) { saved[RouteStore.stopKey(it)] }?.source)
    }

    // ---------------------------------------------------------------- one Strava sign-in

    @Test fun stravaUsesOneScopeAndOneStatusLine() {
        assertEquals("Strava ✓ connected · manage ›", StravaCore.routesStatus(true))
        assertEquals("Strava: not connected · set up ›", StravaCore.routesStatus(false))
        assertEquals("private routes included", StravaCore.scopeStatus("read,read_all"))
        assertEquals("public routes only · reconnect to include private ones", StravaCore.scopeStatus("read"))
        assertEquals("reconnect to include private routes", StravaCore.scopeStatus(null))
        // both callback paths ask for the same read-only scope
        assertTrue(RGeo.stravaAuthUrl("1", "s").contains("scope=read%2Cread_all"))
        assertTrue(StravaCore.authUrl("1", "s").contains("scope=read%2Cread_all"))
        assertTrue(RGeo.stravaAuthUrl("1", "s").contains("redirect_uri=trainingtoday%3A%2F%2Flocalhost%2Fstrava&"))
    }

    // ---------------------------------------------------------------- map tiles on disk

    @Test fun tileCacheDropsExpiredThenOldest() {
        val now = 100L * 86_400_000L
        val mb = 1024L * 1024
        val files = listOf(
            OsmTileDisk.Entry("old.png", mb, now - 31L * 86_400_000L),     // expired
            OsmTileDisk.Entry("a.png", 15 * mb, now - 3 * 86_400_000L),
            OsmTileDisk.Entry("b.png", 10 * mb, now - 2 * 86_400_000L),
            OsmTileDisk.Entry("c.png", 10 * mb, now - 1 * 86_400_000L),
        )
        assertEquals(listOf("old.png", "a.png"), OsmTileDisk.toDelete(files, now))
        assertTrue(OsmTileDisk.toDelete(files.drop(2), now).isEmpty())
        assertTrue(OsmTileDisk.fresh(now - 29L * 86_400_000L, now)); assertFalse(OsmTileDisk.fresh(now - 30L * 86_400_000L, now))
        assertEquals("14-2620-6331.png", OsmTileDisk.fileName(14, 2620, 6331))
    }
}
