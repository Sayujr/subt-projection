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

/** My Strava routes, the pure parts. Made-up ids, tokens and routes only. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StravaRoutesTest {

    @Test fun authUrlIsReadOnlyWithPrivateRoutes() {
        val u = StravaCore.authUrl("12345", "abc")
        assertEquals("https://www.strava.com/oauth/mobile/authorize?client_id=12345" +
            "&redirect_uri=trainingtoday%3A%2F%2Flocalhost%2Fstrava-routes&response_type=code&approval_prompt=auto" +
            "&scope=read%2Cread_all&state=abc", u)
        assertFalse(u.contains("write"))
        assertFalse(u.contains("secret"))
    }

    @Test fun parsesTokenAnswers() {
        val t = StravaCore.parseToken("""{"token_type":"Bearer","expires_at":1800000000,"expires_in":21600,
            "refresh_token":"rrr111","access_token":"aaa222","athlete":{"id":987654,"username":"x"}}""")
        assertNotNull(t)
        assertEquals("aaa222", t!!.access)
        assertEquals("rrr111", t.refresh)
        assertEquals(1800000000L, t.expiresAt)
        assertEquals(987654L, t.athleteId)
        // a refresh answer has no athlete
        val r = StravaCore.parseToken("""{"token_type":"Bearer","access_token":"bbb","expires_at":1800000100,"expires_in":21600,"refresh_token":"ccc"}""")
        assertNull(r!!.athleteId)
        assertNull(StravaCore.parseToken("""{"message":"Bad Request","errors":[{"resource":"Application","field":"client_id","code":"invalid"}]}"""))
        assertNull(StravaCore.parseToken("not json"))
    }

    @Test fun expiryCheck() {
        val now = 1_800_000_000L
        assertTrue(StravaCore.fresh(now + 3600, now))
        assertFalse(StravaCore.fresh(now + 200, now))      // inside the 5-minute margin: refresh
        assertFalse(StravaCore.fresh(now - 10, now))
        assertFalse(StravaCore.fresh(0L, now))            // unknown
        assertTrue(StravaCore.fresh(now + 301, now))
    }

    @Test fun parsesRoutesList() {
        val body = """[
          {"id":3123456789012345678,"id_str":"3123456789012345678","name":"Park loop","distance":10000.0,"elevation_gain":100.0,"type":2,"sub_type":1,"private":false},
          {"id":42,"name":"  ","distance":5000,"elevation_gain":12.4,"type":1,"private":true},
          {"name":"no id"},
          {"id_str":"77","name":"Creek path"}
        ]"""
        val rs = StravaCore.parseRoutes(body)
        assertEquals(3, rs.size)
        assertEquals("3123456789012345678", rs[0].id)
        assertEquals("Park loop", rs[0].name)
        assertEquals(true, rs[0].run)
        assertFalse(rs[0].isPrivate)
        assertEquals("6.2 mi (10.0 km) · 328 ft (100 m) climb", StravaCore.line(rs[0]))
        assertEquals("42", rs[1].id)
        assertEquals("Route 42", rs[1].name)
        assertEquals(false, rs[1].run)
        assertTrue(rs[1].isPrivate)
        assertEquals("77", rs[2].id)
        assertNull(rs[2].run)
        assertEquals(0.0, rs[2].distanceM, 0.0)
        assertTrue(StravaCore.parseRoutes("{\"message\":\"Authorization Error\"}").isEmpty())
        assertTrue(StravaCore.parseRoutes("[]").isEmpty())
    }

    @Test fun pagingUrlsAndFiles() {
        assertTrue(StravaCore.morePages(50, 1))
        assertFalse(StravaCore.morePages(12, 1))
        assertFalse(StravaCore.morePages(50, StravaCore.MAX_PAGES))
        assertEquals("https://www.strava.com/api/v3/athletes/987654/routes?page=2&per_page=50", StravaCore.routesUrl(987654L, 2))
        assertEquals("https://www.strava.com/api/v3/routes/3123456789012345678/export_gpx", StravaCore.gpxUrl("3123456789012345678"))
        assertEquals("strava_77.gpx", StravaCore.gpxFileName("77"))
        assertEquals("strava_77.gpx", StravaCore.gpxFileName("../77"))
        assertEquals(987654L, StravaCore.parseAthleteId("""{"id":987654,"firstname":"A"}"""))
        assertTrue(StravaCore.looksLikeGpx("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<gpx creator=\"StravaGPX\" version=\"1.1\">"))
        assertFalse(StravaCore.looksLikeGpx("{\"message\":\"Record Not Found\"}"))
    }

    @Test fun errorMessages() {
        assertEquals("Reconnect Strava", StravaCore.errorText(401))
        assertEquals("Strava limit reached, try later", StravaCore.errorText(429))
        assertTrue(StravaCore.hasPrivate("read,read_all"))
        assertFalse(StravaCore.hasPrivate("read"))
        assertFalse(StravaCore.hasPrivate(null))
    }
}
