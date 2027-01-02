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
import kotlin.math.cos
import kotlin.math.sin

/** Open in…, Google Maps parts, the KML file and route photos. A made-up line beside a public park in Denver; invented photos. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RouteOutTest {
    private fun at(dx: Double, dy: Double) = LL(39.7475 + dy / 110_540.0, -104.9506 + dx / (111_320.0 * cos(Math.toRadians(39.7475))))
    /** 6 km of bends. */
    private val line = (0..300).map { at(it * 20.0, 200 * sin(it / 12.0)) }

    @Test fun outAndBackThatCurlsHomeIsNotALoop() {
        // the furthest point comes well before the turn
        val out = (0..40).map { at(it * 50.0, 0.0) } + (1..12).map { at(2000.0 - it * 50.0, 300.0 * minOf(1.0, it / 3.0)) }
        val course = out + out.dropLast(1).reversed()
        val i = RouteProfile.turnaround(course)
        assertNotNull(i)
        assertTrue("$i", kotlin.math.abs(i!! - out.lastIndex) <= 1)
        assertEquals("out & back", RouteProfile.kindWord(course))
    }

    @Test fun mapsPartsKeepToTheLimit() {
        val parts = MapsParts.parts(line)
        assertTrue(parts.size in 3..MapsParts.MAX_PARTS)
        for (p in parts) assertTrue("${p.pts.size}", p.pts.size in 2..11)
        // each part starts where the last one ended
        for ((a, b) in parts.zipWithNext()) assertTrue(RGeo.dist(a.pts.last().lat, a.pts.last().lon, b.pts.first().lat, b.pts.first().lon) < 25)
        assertEquals(line.first(), parts.first().pts.first()); assertEquals(line.last(), parts.last().pts.last())
        val u = MapsParts.url(parts[0].pts)
        assertTrue(u, u.startsWith("https://www.google.com/maps/dir/?api=1&origin=39.747500,-104.950600&destination="))
        assertEquals(8, Regex("%7C").findAll(u).count())
        assertTrue(u.endsWith("&travelmode=walking"))
        assertEquals("Part 1 of 3 · 0.0–1.5 mi (0.0–2.4 km)", MapsParts.label(0, 3, MapsParts.Part(0.0, 2414.0, emptyList())))
        assertEquals(1, MapsParts.parts(line.take(30)).size)
        assertTrue(MapsParts.parts(emptyList()).isEmpty())
    }

    @Test fun kmlHoldsEveryPoint() {
        val k = RouteKml.write("Hill & <Lake>", line, line.map { 1600.0 })
        assertTrue("Hill &amp; &lt;Lake&gt;" in k)
        assertEquals(line.size, Regex("(?m)^-104\\.\\d{6},39\\.\\d{6},1600\\.0$").findAll(k).count())
        assertNotNull(javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(k.byteInputStream()))
    }

    @Test fun onlyAppsYouHave() {
        val l = RouteOut.list({ it == RouteOut.MAPS || it == "com.strava" }, null)
        assertEquals(listOf(RouteOut.To.MY_MAPS, RouteOut.To.MAPS_DIR, RouteOut.To.STRAVA, RouteOut.To.OTHER), l)
        assertEquals(RouteOut.To.STRAVA, RouteOut.list({ it == RouteOut.MAPS || it == "com.strava" }, "STRAVA").first())
        assertEquals(listOf(RouteOut.To.OTHER), RouteOut.list({ false }, null))
    }

    // ---------------------------------------------------------------- photos

    @Test fun onlyRoughAreasAreAsked() {
        val a = PhotoRules.areas(line)
        assertTrue(a.size in 2..PhotoRules.MAX_AREAS)
        for ((la, lo) in a) assertTrue(Regex("-?\\d+\\.\\d{2}").matches(la) && Regex("-?\\d+\\.\\d{2}").matches(lo))
        val u = PhotoRules.url(a[0])
        assertTrue(u, "ggscoord=39.75%7C-104.95" in u)
    }

    @Test fun readsWikimediaAnswer() {
        val l = PhotoRules.parse(PhotoFixture.body(listOf(PhotoFixture.P("Bridge one.jpg", at(100.0, 10.0), "A <b>stone</b> bridge &amp; pond"),
            PhotoFixture.P("Park map 1920.jpg", at(100.0, 10.0), "x"), PhotoFixture.P("Tiny.jpg", at(500.0, 0.0), "", w = 900))))
        assertEquals(listOf("Bridge one.jpg", "Tiny.jpg"), l.map { it.id })
        assertEquals("A stone bridge & pond", l[0].caption)
        assertEquals("June 2019", l[0].taken)
        assertEquals("Photographer A", l[0].by)
        assertTrue(l[0].full, "/1280px-" in l[0].full)
        assertFalse("smaller than that: the original", "/1280px-" in l[1].full)
        assertEquals("Tiny", l[1].caption)
        assertTrue(PhotoRules.parse("{\"batchcomplete\":true}").isEmpty())
    }

    @Test fun photosNearTheRouteInOrder() {
        fun r(id: String, p: LL, w: Int = 4000, h: Int = 3000) = PhotoRules.Raw(id, "t$id", "f$id", p, w, h, id, null, "A", "CC0")
        val straight = (0..200).map { at(it * 20.0, 0.0) }
        val raw = listOf(r("end", at(3900.0, 20.0)), r("start", at(30.0, 20.0)), r("far", at(1000.0, 400.0)), r("mid", at(2000.0, 30.0)), r("midCloser", at(2050.0, 5.0)), r("pano", at(3000.0, 0.0), 9000, 1000))
        val l = PhotoRules.pick(raw, straight)
        assertEquals(listOf("start", "midCloser", "end"), l.map { it.id })
        assertEquals(listOf("start", "end"), PhotoRules.pick(raw, straight, hidden = setOf("mid", "midCloser")).map { it.id })
        assertEquals("0.0 mi (0.0 km) · start", PhotoRules.where(l[0], null))
        assertEquals("1.3 mi (2.1 km) · top", PhotoRules.where(l[1], 2100.0))
        assertEquals("Taken about 70 ft (20 m) from the route, in June 2019", PhotoRules.distanceLine(l[2].copy(taken = "June 2019")))
        assertEquals(l, RoutePhotos.fromJson(RoutePhotos.toJson(l)))
        assertTrue(PhotoRules.pick(raw, listOf(at(0.0, 0.0))).isEmpty())
        assertNull(PhotoRules.taken("unknown date"))
    }
}

/** A Wikimedia Commons answer with invented photos. */
object PhotoFixture {
    class P(val file: String, val at: LL, val caption: String, val w: Int = 4000, val h: Int = 3000)
    fun thumb(p: P) = "https://upload.wikimedia.org/wikipedia/commons/thumb/0/00/${p.file.replace(' ', '_')}/500px-${p.file.replace(' ', '_')}"
    fun body(l: List<P>): String {
        fun v(s: String) = org.json.JSONObject().put("value", s)
        val pages = org.json.JSONArray()
        l.forEachIndexed { i, p ->
            pages.put(org.json.JSONObject().put("pageid", i + 1).put("ns", 6).put("title", "File:${p.file}")
                .put("coordinates", org.json.JSONArray().put(org.json.JSONObject().put("lat", p.at.lat).put("lon", p.at.lon)))
                .put("imageinfo", org.json.JSONArray().put(org.json.JSONObject().put("mime", "image/jpeg").put("width", p.w).put("height", p.h).put("thumburl", thumb(p))
                    .put("url", "https://upload.wikimedia.org/wikipedia/commons/0/00/${p.file.replace(' ', '_')}")
                    .put("extmetadata", org.json.JSONObject().put("ImageDescription", v(p.caption)).put("Artist", v("<a href=\"x\">Photographer A</a>"))
                        .put("LicenseShortName", v("CC BY-SA 4.0")).put("DateTimeOriginal", v("2019-06-12 10:11:12"))))))
        }
        return org.json.JSONObject().put("batchcomplete", true).put("query", org.json.JSONObject().put("pages", pages)).toString()
    }
}
