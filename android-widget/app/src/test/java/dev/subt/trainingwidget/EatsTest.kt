package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Food and gyms in the Hikes note, food on the map, hikes you did and your ratings. Made-up places. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EatsTest {
    private val note = """
        updated: 2030-01-02
        # Town A
        Lake Loop | ★ 4.7 | 2.4 mi | loop | kids | eat: Curry House A Old Town (Indian 4.5) | start 10.0,20.0
        Far Hill | ★ 4.8 | 5 mi | eat: Unlisted Kitchen (South Indian 4.2)

        Food (ratings looked up 2030-01-02; check hours first)
        Curry House A, Old Town: Indian, vegetarian and vegan choices, 4.5 from about 1,200 reviews
        Mama's Table, downtown: modern Indian, pricier, 4.3 from about 450
        White Fox, North Side: 4.5 from about 335
        Bean Corner: coffee, 4.6 from about 90

        Gyms (prices not confirmed)
        Iron Hall, downtown: 16 squat racks, day pass about ${'$'}25
        City Gym: squat rack; ${'$'}11 for visitors

        This line is just a remark: nothing to read, 4.5 from about 10
        # Town B
        Creek Walk | ★ 4.6 | 1 mi
    """.trimIndent()

    @Test fun foodAndGymsAreReadFromTheNote() {
        val n = Hikes.parse(note)
        assertEquals(listOf("Lake Loop", "Far Hill", "Creek Walk"), n.hikes.map { it.name })
        assertEquals(0, n.unread)
        assertEquals(listOf("Curry House A", "Mama's Table", "White Fox", "Bean Corner", "Iron Hall", "City Gym"), n.places.map { it.name })
        val a = n.places[0]
        assertEquals("Old Town", a.area); assertEquals("Town A", a.base); assertEquals(4.5, a.rating!!, 0.0); assertEquals(1200, a.reviews)
        assertEquals(listOf("Indian", "vegetarian and vegan choices"), a.tags)
        assertEquals(emptyList<String>(), n.places[2].tags); assertEquals(335, n.places[2].reviews)
        val g = Eats.forTown(n.places, "Town A, XY", true)
        assertEquals(listOf("16 squat racks", "day pass about \$25"), g[0].tags); assertNull(g[0].rating)
        assertEquals(listOf("squat rack", "\$11 for visitors"), g[1].tags)
        assertTrue(Eats.named("Curry House", "Curry House Indian Restaurant, 1, Main Street")); assertTrue(!Eats.named("Curry's Restaurant", "Curry's Tandoori, Main Street"))
        assertEquals("Town A, ST", Eat("Gym A", "downtown", "Town A, ST").centreOf); assertNull(Eat("Gym A", "Old Town", "Town A, ST").centreOf)
        // a town next to the one it stands under is searched with the state, not with the wrong town
        val d = Eat("Dosa Place B", "Town D", "Town A, ST")
        assertEquals(listOf("Dosa Place B, Town D, ST", "Dosa Place B, Town A, ST"), d.searches)
        assertEquals(listOf("Gym A, Town A, ST"), Eat("Gym A", "downtown", "Town A, ST").searches)
        assertEquals("Gym A, Town A, ST", Eat("Gym A", "Town A", "Town A, ST").let { it.query })
        assertEquals("Curry House A, Old Town", Eat("Curry House A", "Old Town", "On the road").query)
        assertEquals("Curry House A, Old Town, Town A", a.query); assertEquals("Mama's Table, Town A", n.places[1].query)
    }

    @Test fun theHikesFoodComesFromTheListOrItsOwnWords() {
        val n = Hikes.parse(note)
        val h = n.hikes[0]
        assertEquals(listOf("kids"), h.features)   // not one of what the hike has
        assertEquals(1200, Eats.forHike(h, n.places)!!.reviews)
        val u = Eats.forHike(n.hikes[1], n.places)!!
        assertEquals("Unlisted Kitchen", u.name); assertEquals(4.2, u.rating!!, 0.0); assertEquals(listOf("South Indian"), u.tags)
        assertNull(Eats.forHike(n.hikes[2], n.places))
        // saved, and saved by a version that kept it among the features
        assertEquals(h, Hike.fromJson(h.toJson()))
        val old = h.copy(eat = null, features = listOf("kids", "eat: Curry House A Old Town (Indian 4.5)")).toJson()
        assertEquals(h, Hike.fromJson(old))
    }

    @Test fun kinds() {
        val p = Hikes.parse(note).places.filter { !it.gym }
        fun of(k: Eats.Kind) = p.filter { k.ok(it) }.map { it.name }
        assertEquals(listOf("Curry House A", "Mama's Table"), of(Eats.Kind.INDIAN))
        assertEquals(listOf("Curry House A"), of(Eats.Kind.VEG))
        assertEquals(listOf("Bean Corner"), of(Eats.Kind.COFFEE))
        assertEquals(3, of(Eats.Kind.ANY).size)
        for (k in Eats.Kind.entries) assertTrue(k.name, "around:${k.radiusM},10.123,20.988" in Eats.query(k, LL(10.12345, 20.98765)))
    }

    private val map = """{"elements":[
        {"type":"node","lat":10.03,"lon":20.0,"tags":{"name":"Spice B","amenity":"restaurant","cuisine":"south_indian;vegetarian","opening_hours":"Mo-Su 11:00-22:00","contact:phone":"+1 555 0100"}},
        {"type":"way","center":{"lat":10.01,"lon":20.0},"tags":{"name":"Curry House A Restaurant","amenity":"restaurant","cuisine":"indian","highchair":"yes"}},
        {"type":"node","lat":10.02,"lon":20.0,"tags":{"amenity":"cafe"}},
        {"type":"node","lat":10.02,"lon":20.0,"tags":{"name":"Cup C","amenity":"cafe"}}]}"""

    @Test fun foodOnTheMapNearestFirst() {
        val l = Eats.parse(map, LL(10.0, 20.0))
        assertEquals(listOf("Curry House A Restaurant", "Cup C", "Spice B"), l.map { it.name })
        assertEquals(listOf("Indian", "high chairs"), l[0].tags); assertEquals(listOf("South Indian", "vegetarian"), l[2].tags)
        assertEquals("+1 555 0100", l[2].phone); assertTrue(Eats.facts(l[2]).endsWith("hours on the map: Mo-Su 11:00-22:00"))
        assertTrue(Eats.same(Hikes.parse(note).places[0], l[0]))
        val near = Eats.near(l, LL(10.0, 20.0))
        assertEquals("Curry House A Restaurant", Eats.best(null, near, Eats.Kind.INDIAN)!!.eat.name)
        assertEquals("Cup C", Eats.best(null, near, Eats.Kind.COFFEE)!!.eat.name)
        assertEquals("Spice B", Eats.best(near[2], near, Eats.Kind.INDIAN)!!.eat.name)   // the note's pick wins
    }

    @Test fun orderPutsRatedFirstAndMindsTheDrive() {
        fun e(n: String, r: Double?, min: Int) = Eats.Near(Eat(n, rating = r), HikeDrive(min * 1000.0, min, true))
        val l = listOf(e("none", null, 1), e("far", 4.7, 40), e("close", 4.5, 5))
        assertEquals(listOf("close", "far", "none"), Eats.sort(l, Eats.Sort.RATED).map { it.eat.name })
        assertEquals(listOf("none", "close", "far"), Eats.sort(l, Eats.Sort.NEAR).map { it.eat.name })
        assertEquals("close ★ 4.5 · about 5 min", Eats.short(l[2]))
    }

    @Test fun recordedHikesMarkTheListedOneAndKeepYourRating() {
        val h = Hikes.parse(note).hikes[0]; val s = listOf(h to LL(10.0, 20.0))
        fun t(id: String, d: Int, la: Double) = Eats.Track(id, LocalDate.of(2030, 1, d), listOf(LL(la, 20.0), LL(la + 0.02, 20.0)))
        assertEquals(h, Eats.match(t("i1", 3, 10.004), s)); assertNull(Eats.match(t("i1", 3, 10.05), s))
        val first = Eats.merge(emptyList(), listOf(h to t("i1", 3, 10.0))).single()
        assertEquals("i1", first.act); assertEquals(LocalDate.of(2030, 1, 3), first.date)
        val rated = first.copy(stars = 4, kids = true)
        assertEquals(listOf(rated), Eats.merge(listOf(rated), listOf(h to t("i1", 3, 10.0))))
        val again = Eats.merge(listOf(rated), listOf(h to t("i2", 9, 10.0), h to t("i1", 3, 10.0))).single()
        assertEquals(4, again.stars); assertEquals("i2", again.act)
        // switched off stays off for that recording; a later one counts
        val off = first.copy(off = true)
        assertTrue(Eats.merge(listOf(off), listOf(h to t("i1", 3, 10.0))).single().off)
        assertTrue(!Eats.merge(listOf(off), listOf(h to t("i2", 9, 10.0))).single().off)
        // marked by hand the same day: the recording joins it
        assertEquals("i1", Eats.merge(listOf(first.copy(act = null)), listOf(h to t("i1", 3, 10.0))).single().act)
        assertEquals(rated, Eats.Did.fromJson(rated.toJson()))
    }

    @Test fun theRatingLineInADescription() {
        val d = Eats.Did("x", "Lake Loop", LocalDate.of(2030, 1, 3), "i1", 4, kids = true, again = true)
        val line = "Hike rating: ★★★★☆ · Kids liked it · Would do again"
        assertEquals(line, Eats.withRating(null, d))
        assertEquals("Nice day\n\n$line", Eats.withRating("Nice day\n", d))
        assertEquals("Nice day\n\n$line\nmore", Eats.withRating("Nice day\n\nHike rating: ★☆☆☆☆\nmore", d))
    }
}
