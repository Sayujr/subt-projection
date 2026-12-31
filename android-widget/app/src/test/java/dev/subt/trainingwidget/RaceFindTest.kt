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
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime

/** The race search, a race's prices and usual weather, and what is kept for it. All races are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RaceFindTest {
    private val half = RaceFind.DISTS[2]
    private val now: LocalDateTime = LocalDateTime.of(2030, 1, 10, 12, 0)
    private val today = now.toLocalDate()
    private val race = LocalDate.of(2030, 5, 4)

    private fun period(from: String, to: String, fee: String, extra: String) = """{"registration_opens":"$from 00:00","registration_closes":"$to 23:59","race_fee":"$fee","processing_fee":"$extra"}"""
    private fun event(id: Int, name: String, type: String, dist: String?, periods: String, day: String = "5/4/2030 07:30") =
        """{"event_id":$id,"name":"$name","event_type":"$type","start_time":"$day","distance":${dist?.let { "\"$it\"" }},"registration_periods":[$periods]}"""
    private val steps = period("1/1/2030", "1/31/2030", "$60.00", "$4.50") + "," + period("2/1/2030", "4/30/2030", "$75.00", "$5.00")
    private val body = """{"races":[{"race":{"race_id":11,"name":"Riverside Half","is_draft_race":"F","is_private_race":"F","url":"https://example.org/riverside","address":{"street":"1 Example Park","city":"Sampletown","state":"IL","zipcode":"60000-1234"},"events":[""" +
        event(1, "Running Buddy Half", "running_race", "13.1 Miles", period("1/1/2030", "4/30/2030", "$0.00", "$0.00")) + "," +
        event(2, "Half Charity Team", "running_race", "13.1 Miles", period("1/1/2030", "4/30/2030", "$20.00", "$2.00")) + "," +
        event(3, "Half Marathon", "running_race", "13.1 Miles", steps) + "," + event(4, "Virtual Half", "virtual_race", "13.1 Miles", steps) + "," +
        event(5, "5K", "running_race", "5K", steps) + "," + event(6, "Fun day", "running_race", null, steps) + "," +
        event(7, "Half Marathon", "running_race", "13.1 Miles", steps, "5/5/2029 07:30") + """]}}]}"""

    private fun found() = RaceFind.parse(body, half, LocalDate.of(2030, 4, 1), LocalDate.of(2030, 6, 30), now).single()

    @Test fun oneOrdinaryEntryPerRaceWithItsPriceSteps() {
        val f = found()
        assertEquals(3L, f.eventId); assertEquals(race, f.date); assertEquals(450, f.startMin); assertFalse(f.charity)
        assertEquals(64.5, f.now(now)!!.total, 0.001); assertEquals(80.0, f.next(now)!!.total, 0.001)
        assertEquals("1 Example Park, Sampletown, IL 60000", f.where)
        assertEquals(f.toJson(), RaceFind.Found.fromJson(f.toJson())!!.toJson())
        assertNull(f.now(now.withYear(2031))); assertNull(f.next(now.withYear(2031)))
        assertEquals(3L, RaceFind.parseOne("""{"race":""" + body.substringAfter("\"race\":").dropLast(3) + "}", 3)!!.eventId)
    }

    @Test fun distancesInMilesKmAndMetres() {
        assertEquals(21082.4, RaceFind.metres("13.1 Miles")!!, 0.1); assertEquals(10000.0, RaceFind.metres("10K")!!, 0.0)
        assertEquals(50.0, RaceFind.metres("50m")!!, 0.0); assertNull(RaceFind.metres("Fun run"))
    }

    @Test fun priceAndDayFilters() {
        fun row(price: Double?, d: LocalDate, score: Int) = RaceFind.Row(RaceFind.Found(1, 1, "R", "Half", d, 480, 21097.5, "", "", "", "", "", false, emptyList()), RaceFind.Fit(score, "", ""), price)
        val l = listOf(row(120.0, race, 4), row(40.0, race.plusDays(1), 2), row(null, race, 3))
        assertEquals(listOf(40.0), RaceFind.shown(l, 50, null, RaceFind.Sort.FIT).map { it.price })
        assertEquals(listOf(120.0, null, 40.0), RaceFind.shown(l, 0, null, RaceFind.Sort.FIT).map { it.price })
        assertEquals(listOf(40.0, 120.0, null), RaceFind.shown(l, 0, null, RaceFind.Sort.PRICE).map { it.price })
        assertEquals(1, RaceFind.shown(l, 0, DayOfWeek.SUNDAY, RaceFind.Sort.DATE).size)
    }

    @Test fun howARaceFitsThePlan() {
        fun fit(d: LocalDate, races: List<XFactor.Aim> = emptyList()) = RaceFind.fit(d, 21097.5, races, emptyList(), today)
        assertEquals("Fits well", fit(race).title); assertEquals("Fits", fit(today.plusWeeks(9)).title)
        assertEquals("Tight", fit(today.plusWeeks(5)).title); assertEquals("Too soon to build for", fit(today.plusWeeks(2)).title)
        assertEquals("Clash", fit(race, listOf(XFactor.Aim(race, "Other", "A"))).title)
        assertEquals("As a tune-up", fit(race, listOf(XFactor.Aim(race.plusDays(14), "Other", "A"))).title)
    }

    @Test fun usualWeatherFromPastYears() {
        val days = RaceWeather.days(race, today)
        assertEquals(10, days.size); assertEquals(race.minusYears(1), days.first())
        fun year(base: Double, wet: Boolean): (LocalDate) -> RaceWeather.Year = { d ->
            val h = (0 until 72).map { d.minusDays(1).atStartOfDay().plusHours(it.toLong()) }
            RaceWeather.Year(h.associateWith { base + it.hour * 0.5 }, h.associateWith { 90.0 - it.hour }, h.associateWith { if (wet && it.hour == 8) 1.0 else 0.0 })
        }
        val u = RaceWeather.usual(days.mapIndexed { i, d -> d to year(i.toDouble(), i < 3)(d) }, 450, 545)!!
        assertEquals(3, u.rainYears); assertEquals(10, u.years); assertEquals(8.5, u.startC, 0.01); assertEquals(82, u.startHum); assertEquals(9.0, u.endC, 0.01)
        assertNull(RaceWeather.usual(days.take(4).map { it to year(1.0, false)(it) }, 450, 545))
        assertEquals("30 to 55°F (−1 to 13°C)", RaceWeather.range(-1.0, 13.0))
        val y = RaceWeather.parse("""{"hourly":{"time":["2029-05-04T07:00","2029-05-04T08:00"],"temperature_2m":[7.5,null],"relative_humidity_2m":[80,70],"precipitation":[0,0.2]}}""")
        assertEquals(1, y.temp.size); assertEquals(0.2, y.rain.values.sum(), 0.0)
    }

    @Test fun leavingInTimeForTheStart() {
        assertEquals(5 * 60 + 10, RaceInfo.leave(8 * 60, 110 * 60.0)); assertNull(RaceInfo.leave(7 * 60, 7 * 3600.0))
        assertEquals("1h50", RaceInfo.dur(6600.0)); assertEquals("45 min", RaceInfo.dur(2700.0))
        val d = RaceNet.parseDrive("""{"code":"Ok","routes":[{"distance":154000.5,"duration":6600.2}]}""")!!
        assertEquals(154000.5, d.m, 0.0); assertNull(RaceNet.parseDrive("""{"code":"NoRoute","routes":[]}"""))
    }

    @Test fun placesAndLinks() {
        assertEquals("Sampletown, IL", RaceInfo.town(found().where)); assertEquals("Sampletown", RaceInfo.town("Sampletown"))
        assertEquals(listOf("Lake Trail, Sampletown, IL 60000", "Sampletown, IL 60000"), RaceInfo.lookups("Lake Trail (map follows), Sampletown, IL 60000"))
        // only about 100 m precise, and only for the maps app you tap
        assertTrue(RaceInfo.mapsUrl(LL(41.123456, -87.654321), "Sampletown, IL", false).contains("41.123%2C-87.654"))
        assertTrue(RaceNet.driveUrl(LL(41.123456, -87.654321), LL(42.0, -88.0)).contains("-87.654,41.123;-88.000,42.000"))
    }

    @Test fun whatIsKeptInTheEvent() {
        val d = RaceInfoActivity.draft(found(), "B", now)
        val notes = RaceAdd.description(d)
        assertNull(RaceAdd.problem(d, today))
        assertEquals("1 Example Park, Sampletown, IL 60000", RaceAdd.place(notes)); assertEquals(11L to 3L, RaceAdd.listing(notes))
        assertEquals("$64.50 with fees on 10 Jan 2030", RaceAdd.entry(notes)); assertEquals("https://example.org/riverside", RaceAdd.link(notes))
        assertTrue(notes.length < 400)
        assertNull(RaceAdd.listing("Listing: something else")); assertNull(RaceAdd.place(null))
    }

    @Test fun taperAndPriceNotices() {
        val aim = XFactor.Aim(race, "Riverside Half", "A")
        assertEquals("14 days to Riverside Half. Planned load comes down from 400 to 280 a week.", RaceNotify.taperText(aim, 400 to 280))
        assertTrue(RaceNotify.taperText(aim, 400 to 410).contains("doesn't come down"))
        val f = found()
        assertEquals("$64.50 today, $80 from Fri 1 Feb, fees included.", RaceNotify.priceText(f.now(now)!!.total, f.next(now)!!))
        for (id in listOf(XFactorNotify.ID, RaceNotify.TAPER_ID, RaceNotify.PRICE_ID)) assertNotNull(NotifyChannels.channelOrNull(id))
    }
}
