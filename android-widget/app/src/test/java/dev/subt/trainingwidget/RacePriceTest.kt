package dev.subt.trainingwidget

import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset

class RacePriceTest {
    private val now = LocalDateTime.of(2027, 5, 10, 9, 0)
    private fun p(from: LocalDateTime, to: LocalDateTime, v: Double) = RaceFind.Period(from, to, v, 5.0)
    private fun d(y: Int, m: Int, day: Int = 1) = LocalDateTime.of(y, m, day, 0, 0)
    private fun found(l: List<RaceFind.Period>, last: List<RaceFind.Period> = emptyList(), id: Long = 7) =
        RaceFind.Found(1, id, "Sample Half", "Half Marathon", LocalDate.of(2027, 10, 3), 480, 21097.5, "", "Sampletown", "IL", "60601", "https://runsignup.com/Race/IL/Sampletown/SampleHalf", false, l, last)
    private val steps = listOf(p(d(2027, 1), d(2027, 3), 80.0), p(d(2027, 3), d(2027, 6), 90.0), p(d(2027, 6), d(2027, 10), 100.0))

    @Test fun onceAWeekAndOnTheFirst() {
        val ms = 1_800_000_000_000L; val h = 3600_000L
        fun due(readH: Long, at: LocalDateTime, triedH: Long = readH) = RacePrice.due(ms - readH * h, ms - triedH * h, at, ms)
        assertFalse(due(24, now)); assertFalse(due(6 * 24, now)); assertTrue(due(7 * 24, now))
        val first = LocalDateTime.of(2027, 6, 1, 7, 0)
        assertTrue("read yesterday, but it is the 1st", due(24, first)); assertFalse("already read on the 1st", due(6, first)); assertFalse(due(30, LocalDateTime.of(2027, 6, 2, 7, 0)))
        assertFalse("a page that failed waits a day", due(10 * 24, now, 2)); assertTrue(due(10 * 24, now, 21))
    }

    @Test fun historyOfARunSignupRace() {
        val f = found(steps, listOf(p(d(2026, 1), d(2026, 5, 20), 70.0), p(d(2026, 5, 20), d(2026, 10), 85.0)))
        val l = RacePrice.steps(f, now)
        assertEquals(listOf(85.0, 95.0, 105.0), l.map { it.total }); assertEquals(listOf(false, false, true), l.map { it.ahead })
        assertEquals(75.0, RacePrice.lastYear(f, now)!!, 0.0); assertEquals(LocalDate.of(2026, 5, 20), RacePrice.lastYearNext(f, now)!!.from.toLocalDate())
        assertEquals("+$10", RacePrice.change(85.0, 95.0)); assertEquals("−$2.50", RacePrice.change(10.0, 7.5))
        val w = RacePrice.of(f, 5); val back = RacePrice.fromJson(RacePrice.toJson(listOf(w)))[0]
        assertEquals(95.0, back.now(now)!!, 0.0); assertEquals(85.0, back.was(now)!!, 0.0); assertEquals(2, back.found!!.lastYear.size); assertEquals(5L, back.readAt)
    }

    @Test fun pageHistoryKeepsOnlyChanges() {
        var l = listOf(RacePrice.Seen(LocalDate.of(2027, 5, 1), 84.0))
        l = RacePrice.put(l, RacePrice.Seen(LocalDate.of(2027, 5, 8), 84.0)); assertEquals(1, l.size); assertEquals(LocalDate.of(2027, 5, 1), l[0].date)
        l = RacePrice.put(l, RacePrice.Seen(LocalDate.of(2027, 6, 1), 99.0)); l = RacePrice.put(l, RacePrice.Seen(LocalDate.of(2027, 6, 8), 84.0)); assertEquals(listOf(84.0, 99.0, 84.0), l.map { it.total })
        l = RacePrice.put(l, RacePrice.Seen(LocalDate.of(2027, 5, 1), 70.0, before = true)); assertEquals(70.0, l[0].total, 0.0); assertTrue(l[0].before)
        val w = RacePrice.Watch("a", "B", null, "https://example.com", label = "Half", seen = l); val back = RacePrice.fromJson(RacePrice.toJson(listOf(w)))[0]
        assertEquals(l.map { it.total }, back.seen.map { it.total }); assertTrue(back.seen[0].before); assertEquals(99.0, back.was(now)!!, 0.0); assertNull(back.date)
    }

    @Test fun tellsAboutChangesBothWaysAndBeforeARise() {
        fun page(vararg v: Double) = RacePrice.Watch("a", "Sample 10K", null, "u", label = "x", seen = v.mapIndexed { i, x -> RacePrice.Seen(LocalDate.of(2027, 1, 1 + i), x) })
        assertEquals("Sample 10K: price went up" to "$60 now, $50 before, fees included.", RacePrice.tell(page(50.0), page(50.0, 60.0), now))
        assertEquals("Sample 10K: price went down", RacePrice.tell(page(50.0), page(50.0, 45.0), now)!!.first); assertNull(RacePrice.tell(page(50.0), page(50.0), now))
        val w = RacePrice.of(found(steps), 1)
        assertNull(RacePrice.tell(w, w, now)); assertNull(RacePrice.tell(w, w, d(2027, 5, 28)))
        val t = RacePrice.tell(w, w, d(2027, 5, 30))!!; assertTrue(t.first, t.first.startsWith("Sample Half: price goes up")); assertTrue(t.second, t.second.contains("$105"))
    }

    @Test fun orderAndNearby() {
        val a = RacePrice.of(found(steps), 1); val b = RacePrice.Watch("z", "Page", LocalDate.of(2027, 6, 1), "u", label = "x")
        assertEquals(listOf(a, b), RacePrice.sorted(listOf(b, a), now))
        val flat = found(listOf(p(d(2027, 1), d(2027, 10), 80.0)), id = 9); val drop = found(listOf(p(d(2027, 1), d(2027, 6), 80.0), p(d(2027, 6), d(2027, 10), 60.0)), id = 10)
        assertEquals(listOf(7L), RacePrice.rising(listOf(flat, drop, found(steps)), now).map { it.eventId })
    }

    @Test fun readsPricesOffAPage() {
        val today = LocalDate.of(2027, 5, 10)
        val cards = PricePage.parse("""<html><head><title>Sample Run - Register</title><style>.a{content:"$99"}</style></head><body><script>var x="$12";</script><h1>Saturday, November 6, 2027</h1>
            <div>5K Run</div><sup>$</sup><b>50</b><a>Register Now</a><div>10 Mile Run</div><sup>$</sup><b>70</b><div>Half Marathon</div><sup>$</sup><b>1,120</b></body></html>""", today)
        assertEquals("Sample Run", cards.title); assertEquals(LocalDate.of(2027, 11, 6), cards.date)
        assertEquals(listOf("5K Run" to 50.0, "10 Mile Run" to 70.0, "Half Marathon" to 1120.0), cards.items.map { it.label to it.price })
        assertEquals(70.0, PricePage.find(cards.items, "10 mile run")!!, 0.0); assertNull(PricePage.find(cards.items, "Marathon")); assertEquals("Sample Run · Half Marathon", PricePage.name(cards, cards.items[2]))
        val cart = PricePage.parse("<title>Sign up</title><p>Sampletown Half Marathon (Oct 3, 2027)</p><p>&#36;118.40</p><p>Total</p><p>$118.40</p><p>Processing Fee</p><p>$6.40</p>", today)
        assertEquals(1, cart.items.size); assertEquals("Sampletown Half Marathon", PricePage.name(cart, cart.items[0])); assertEquals(LocalDate.of(2027, 10, 3), PricePage.date(cart.items[0].label, today))
        val sale = PricePage.parse("<h1>FULL PRICE $130</h1><h1>NOW $75</h1>", today); assertEquals(75.0, PricePage.find(sale.items, "NOW")!!, 0.0); assertEquals(130.0, PricePage.find(sale.items, "full price")!!, 0.0)
        assertTrue(PricePage.parse("<p>No prices here", today).items.isEmpty())
    }

    @Test fun runSignupLinks() {
        assertEquals("IL" to "SampleCityHalf", PricePage.runSignup("https://runsignup.com/Race/Register/IL/Sampletown/SampleCityHalf?x=1")); assertEquals("IL" to "SampleCityHalf", PricePage.runSignup("https://runsignup.com/Race/IL/Sampletown/SampleCityHalf"))
        assertNull(PricePage.runSignup("https://example.com/Race/IL/a/b")); assertEquals("Sample City Half", PricePage.words("SampleCityHalf"))
    }
}
