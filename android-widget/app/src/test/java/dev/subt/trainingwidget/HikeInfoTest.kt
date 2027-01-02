package dev.subt.trainingwidget

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The note's extra lines about a hike, the latest start, the share text, and the way to a tapped spot. Made-up places. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HikeInfoTest {
    private val note = """
        # Town A
        Lake Loop | 4.7 | 5400 reviews | 2.4 mi | 70 min | loop | kids | start 40.12,-105.0 | https://www.alltrails.com/trail/lake-loop
        start checked: County parks, 2030-01-02
        meet: Lake Cafe, by the gate
        parking: Free lot at Oak Rd; Street, permit only on weekends
        hours: 06:00-16:30
        about: A flat loop round the lake.
        why: Herons: up close; A view of the peaks
        careful: No shade
        Dry Ridge | 4.1 | 2 mi
        Food
        Curry House A, Old Town: Indian, 4.6 from about 1,200 reviews

        about: words that belong to no hike
    """.trimIndent()

    @Test fun readsTheLinesUnderAHike() {
        val n = Hikes.parse(note)
        assertEquals(2, n.hikes.size); assertEquals(0, n.unread); assertEquals("Curry House A", n.places.single().name)
        val i = n.hikes[0].info!!
        assertEquals("County parks, 2030-01-02", i.checked); assertEquals("Lake Cafe, by the gate", i.meet)
        assertEquals(listOf("Free lot at Oak Rd", "Street, permit only on weekends"), i.parking)
        assertEquals(listOf("Herons: up close", "A view of the peaks"), i.why); assertEquals(listOf("No shade"), i.careful); assertEquals("06:00-16:30", i.hours)
        assertNull(n.hikes[1].info)
        for (h in n.hikes) assertEquals(h, Hike.fromJson(JSONObject(h.toJson().toString())))
    }

    @Test fun latestStartIsBeforeSunsetOrClosing() {
        assertEquals(15 * 60 + 20 to "to finish before it closes (16:30)", HikeInfo.latest(17 * 60, "06:00-16:30", 70))
        assertEquals(15 * 60 + 40 to "to finish before sunset (16:52)", HikeInfo.latest(16 * 60 + 52, "sunrise to sunset", 70))
        assertEquals(15 * 60 + 40 to "to finish before sunset (16:52)", HikeInfo.latest(16 * 60 + 52, "00:00-24:00", 70))
        assertNull(HikeInfo.latest(null, null, 70))
        assertNull(HikeInfo.open("Mon 08:00-12:00, Tue 09:00-13:00")); assertNull(HikeInfo.open("22:00-06:00"))
        assertEquals(360 to 1350, HikeInfo.open("Gate 06:00–22:30"))
    }

    @Test fun shareSaysWhyAndWhere() {
        val h = Hikes.parse(note).hikes[0]
        val t = HikeInfo.shareText(h, h.info!!, h.start, "Photo near the start: A, CC BY 4.0, Wikimedia Commons")
        assertTrue(t, t.startsWith("Lake Loop ★ 4.7 (5,400 reviews)") && "• A view of the peaks" in t && "Meet: Lake Cafe, by the gate" in t && "destination=40.120000%2C-105.000000" in t)
        assertTrue(t, "Parking: Free lot at Oak Rd" in t && t.endsWith("Wikimedia Commons") && "origin=" !in t)
        // a start nobody gave: looked for by name, never sent as if it were exact
        assertTrue("destination=Lake+Loop" in HikeInfo.shareText(h, h.info!!, null, null))
    }

    private fun way(id: Long, hw: String, name: String?, vararg p: Pair<Long, LL>) =
        Osm.Way(id, p.map { it.first }.toLongArray(), p.map { it.second.lat }.toDoubleArray(), p.map { it.second.lon }.toDoubleArray(), listOfNotNull("highway" to hw, name?.let { "name" to it }).toMap())

    @Test fun wayToATappedSpot() {
        val a = LL(40.0, -105.0); val b = LL(40.002, -105.0); val c = LL(40.004, -105.0); val e = LL(40.004, -105.004); val far = LL(40.02, -105.03); val far2 = LL(40.021, -105.03)
        val d = Osm.Data(emptyList(), listOf(way(1, "residential", "Oak Road", 1L to a, 2L to b), way(2, "steps", null, 2L to b, 3L to c), way(3, "path", "Lake Trail", 3L to c, 4L to e), way(4, "path", "Island Path", 5L to far, 6L to far2)), emptyList())
        val g = HikeGround(d, a, "Lake Loop")
        assertEquals(1, g.stairs)
        val t = g.to(LL(40.0041, -105.0001))!!
        assertEquals("stairs", t.name); assertTrue(t.stairs); assertEquals(442.0, t.meters, 3.0); assertEquals(3, t.pts.size)
        assertFalse(g.to(LL(40.0021, -105.0))!!.stairs)
        // the hike's own trail, to its far end
        assertEquals("Lake Trail", g.own!!.name); assertEquals(4, g.own!!.pts.size)
        assertNull(g.to(far)); assertNull(HikeGround(d, a, "Some Other Walk").own)
        val m = HikeGround.model("x", t) { l -> l.indices.map { it * 2.0 } }
        assertTrue(HikeGround.scrub(m, m.pts.lastIndex), HikeGround.scrub(m, m.pts.lastIndex).let { it.startsWith("0.3 mi (") && it.contains(" from the start · ") && it.endsWith(" so far") })
    }

    @Test fun photosNearestFirstAndSpread() {
        fun raw(id: String, la: Double, w: Int = 1000) = PhotoRules.Raw(id, "t", "f", LL(la, -105.0), w, 700, "c", null, "A", "CC0")
        val l = PhotoRules.near(listOf(raw("far", 40.02), raw("b", 40.005), raw("a", 40.001), raw("same spot", 40.0011), raw("small", 40.003, 300), raw("hidden", 40.004)), LL(40.0, -105.0), setOf("hidden"))
        assertEquals(listOf("a", "b"), l.map { it.id }); assertEquals("0.3 mi (0.6 km) from start", HikeInfoUi.near(l[1]))
    }
}
