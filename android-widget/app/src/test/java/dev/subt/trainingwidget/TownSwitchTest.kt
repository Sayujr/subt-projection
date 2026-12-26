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

/** Which town the app shows on a move day, and an address in the trip note. Invented towns, dates and streets. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TownSwitchTest {
    private fun d(s: String) = LocalDate.parse(s)
    private fun trip(text: String) = Travel.Trip(Travel.parse(text).stops, "paste", text)
    private fun Travel.Trip.city(day: String, h: Int, m: Int = 0) = stopAt(d(day), h * 60 + m)?.city

    @Test fun roadAndHotelOnTheSameDateSwitchAtTheTime() {
        val t = trip("2030-03-01..2030-03-02 Town A, ST hotel\n2030-03-03 road Town B, ST depart 15:00\n2030-03-03..2030-03-05 Town B, ST hotel")
        assertEquals("Town A, ST", t.city("2030-03-03", 14, 59))
        assertEquals("Town B, ST", t.city("2030-03-03", 15))
        assertEquals("Town B, ST", t.city("2030-03-04", 1))
        assertEquals(1, t.legsOn(d("2030-03-03")).size)
        assertFalse(t.isMoveDay(d("2030-03-04")))
    }

    @Test fun noTimeMeansNoon() {
        val t = trip("2030-03-01..2030-03-02 Town A, ST hotel\n2030-03-03 road Town B, ST")
        assertEquals("Town A, ST", t.city("2030-03-03", 11, 59))
        assertEquals("Town B, ST", t.city("2030-03-03", 12))
    }

    @Test fun morningTownThenTheNext() {
        val t = trip("2030-03-01..2030-03-02 Town A, ST hotel\n2030-03-03 road Town B, ST\n2030-03-03 Town B, ST hotel\n2030-03-03 road Town C, ST depart 12:00\n2030-03-03..2030-03-05 Town C, ST hotel")
        assertEquals("Town B, ST", t.city("2030-03-03", 0, 1))
        assertEquals("Town B, ST", t.city("2030-03-03", 11, 59))
        assertEquals("Town C, ST", t.city("2030-03-03", 12))
        val w = TownSwitch.words(t.townAt(d("2030-03-03"), 9 * 60), staying = false)
        assertEquals("Leaving at 12:00 for Town C" to "See Town C now ›", w)
        assertEquals("You left Town B at 12:00" to "Still in Town B? ›", TownSwitch.words(t.townAt(d("2030-03-03"), 13 * 60), staying = false))
    }

    @Test fun fromHomeThereIsNoTownYet() {
        val t = trip("2030-03-03 flight Town B, ST depart 09:00\n2030-03-03..2030-03-05 Town B, ST family")
        val before = t.townAt(d("2030-03-03"), 8 * 60)
        assertNull(before.stop)
        assertFalse(before.left)
        assertEquals("You left home at 09:00", TownSwitch.words(t.townAt(d("2030-03-03"), 10 * 60), false)?.first)
    }

    @Test fun yourOwnWordWins() {
        val t = trip("2030-03-01..2030-03-02 Town A, ST hotel\n2030-03-03 road Town B, ST depart 15:00")
        val early = t.copy(left = Travel.Left(d("2030-03-03"), 10 * 60))
        assertEquals("Town B, ST", early.city("2030-03-03", 10, 1))
        val late = t.copy(left = Travel.Left(d("2030-03-03"), Travel.STAY))
        assertEquals("Town A, ST", late.city("2030-03-03", 18))
        assertTrue(late.staying(d("2030-03-03")))
        // only for that day
        assertEquals("Town B, ST", late.city("2030-03-04", 1))
        assertEquals(Travel.Left(d("2030-03-03"), 600), Travel.Left.of("2030-03-03|600"))
        assertNull(Travel.Left.of("nonsense"))
    }

    // ---------------------------------------------------------------- "@ address"

    @Test fun addressInTheNote() {
        val p = Travel.parse("2030-03-03..2030-03-05 Town B, ST hotel arrive 16:00 @ 1 Depart Road, Town B, ST 00000\n2030-03-06 Town C, ST family")
        assertTrue(p.errors.isEmpty())
        val s = p.stops[0]
        assertEquals("Town B, ST", s.city); assertEquals(Travel.Kind.HOTEL, s.kind); assertEquals("16:00", s.arrive); assertNull(s.depart)
        assertEquals("1 Depart Road, Town B, ST 00000", s.address)
        assertNull(p.stops[1].address)
        assertEquals(s, Travel.Stop.fromJson(s.toJson()))
        assertEquals("1 Depart Road, Town B, ST 00000", Travel.carryLocations(listOf(s), listOf(s.copy(address = null, lat = 1.0, lon = 2.0)))[0].address)
    }

    /** A trip saved before the app knew addresses still has them in the note's text. */
    @Test fun anAddressIsFoundInTheTextOfAnOlderTrip() {
        val raw = "2030-03-03 road Town B, ST depart 12:00\n2030-03-03..2030-03-05 Town B, ST hotel @ 1 Example Street, Town B, ST 00000"
        val old = Travel.Trip(Travel.parse(raw).stops.map { it.copy(address = null) }, "note", raw)
        assertNull("the road line has none", NoteStay.addressOf(old, old.stops.first { it.kind == Travel.Kind.ROAD }))
        assertEquals("1 Example Street, Town B, ST 00000", NoteStay.addressOf(old, old.stops.first { it.kind == Travel.Kind.HOTEL }))
        assertEquals(listOf("1 Example Street, Town B, ST 00000", "1 Example Street, Town B, ST"), NoteStay.queries("1 Example Street, Town B, ST 00000", "Town B, ST"))
        assertEquals(listOf("1 Example Street, Town B, ST"), NoteStay.queries("1 Example Street", "Town B, ST"))
    }

    @Test fun theNoteIsReadOftenOnATrip() {
        val t = trip("2030-03-03..2030-03-05 Town B, ST hotel")
        assertEquals(600_000L, TravelStore.noteGapMs(t, d("2030-03-04")))
        assertEquals(600_000L, TravelStore.noteGapMs(t, d("2030-02-28")))
        assertEquals(10_800_000L, TravelStore.noteGapMs(t, d("2030-03-06")))
        assertEquals(10_800_000L, TravelStore.noteGapMs(null, d("2030-03-04")))
    }

    @Test fun theNewestAddressWins() {
        val ad = "1 Example Street, Town B"
        assertTrue(NoteStay.wanted(ad, null, null, centre = false))
        assertFalse("already used", NoteStay.wanted(ad, ad.hashCode(), NoteStay.LABEL, false))
        assertTrue("changed in the note", NoteStay.wanted("2 Example Street, Town B", ad.hashCode(), NoteStay.LABEL, false))
        assertTrue("new in the note", NoteStay.wanted(ad, null, "your stay (pin)", false))
        assertFalse("yours, set after the note's", NoteStay.wanted(ad, ad.hashCode(), "your stay (pin)", false))
        assertFalse("city centre chosen after it", NoteStay.wanted(ad, ad.hashCode(), null, true))
        assertFalse(NoteStay.wanted(null, null, null, false))
        val s = Travel.Stop(d("2030-03-03"), d("2030-03-05"), "Town B, ST", Travel.Kind.HOTEL, lat = 40.0, lon = -105.0)
        val far = LocPrompt.Place(10.0, 10.0, "same name elsewhere"); val near = LocPrompt.Place(40.1, -105.1, "right")
        assertEquals(near, NoteStay.choose(listOf(far, near), s))
        assertNull(NoteStay.choose(listOf(far), s))
    }
}
