package dev.subt.trainingwidget

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** The bottom bar order and plain error text (pure). */
class UxNamesTest {

    @Test fun barOrderIsTodayWeekPlanWattsonCalendar() {
        assertEquals(listOf("HOME", "WEEK", "PLAN", "COACH", "CALENDAR"), TabBar.ORDER)
        assertEquals(0, TabBar.index("HOME"))
        assertEquals(3, TabBar.index("COACH"))
        assertEquals(4, TabBar.index(TabBar.CALENDAR))
    }

    @Test fun streaksAndOthersLiveInMore() {
        for (t in listOf("STREAKS", "SUBT", "POWER", "RACE", "RECOVERY")) {
            assertFalse(t, TabBar.inBar(t))
            assertEquals(-1, TabBar.index(t))
        }
        assertFalse(TabBar.inBar(null))
        assertEquals(-1, TabBar.index(null))
    }

    @Test fun onlyCalendarOpensItsOwnScreen() {
        assertTrue(TabBar.opensActivity("CALENDAR"))
        for (t in listOf("HOME", "WEEK", "PLAN", "COACH", "STREAKS", null)) assertFalse("$t", TabBar.opensActivity(t))
    }

    @Test fun networkFailuresSayNoConnection() {
        assertEquals(ErrText.NO_CONNECTION, ErrText.plain("SocketTimeoutException", "timeout"))
        assertEquals(ErrText.NO_CONNECTION, ErrText.plain("UnknownHostException", "Unable to resolve host \"intervals.icu\": No address associated with hostname"))
        assertEquals(ErrText.NO_CONNECTION, ErrText.plain("ConnectException", null))
        assertEquals(ErrText.NO_CONNECTION, ErrText.plain("IOException", "failed to connect to example.test/1.2.3.4 (port 443)"))
        assertEquals(ErrText.NO_CONNECTION, ErrText.plain(SocketTimeoutException()))
        assertEquals(ErrText.NO_CONNECTION, ErrText.plain(UnknownHostException("example.test")))
        // wrapped: the cause decides
        assertEquals(ErrText.NO_CONNECTION, ErrText.plain(IOException("Map data", SocketTimeoutException("Read timed out"))))
    }

    @Test fun serverAndRateLimitLines() {
        assertEquals(ErrText.SERVER, ErrText.plain("IOException", "intervals.icu returned HTTP 502"))
        assertEquals(ErrText.TOO_MANY, ErrText.plain("TooManyRequests", "intervals.icu returned HTTP 429 (too many requests)"))
    }

    @Test fun readableMessagesStayAsTheyAre() {
        assertEquals("intervals.icu rejected the athlete ID / API key", ErrText.plain("AuthException", "intervals.icu rejected the athlete ID / API key"))
        assertEquals("intervals.icu returned HTTP 404", ErrText.plain("IOException", "intervals.icu returned HTTP 404"))
        assertEquals("No Run sport settings found in intervals.icu", ErrText.plain(IOException("No Run sport settings found in intervals.icu")))
        assertEquals("This stop has no place yet", ErrText.plain(IllegalStateException("This stop has no place yet")))
    }

    @Test fun technicalErrorsGetThePlainFallback() {
        assertEquals(ErrText.GENERIC, ErrText.plain("NullPointerException", "Attempt to invoke virtual method 'int java.lang.String.length()' on a null object reference"))
        assertEquals(ErrText.GENERIC, ErrText.plain("JSONException", "No value for name"))
        assertEquals(ErrText.GENERIC, ErrText.plain("IOException", "No value for name"))
        assertEquals(ErrText.GENERIC, ErrText.plain("IOException", "Value <html> of type java.lang.String cannot be converted to JSONObject"))
        assertEquals(ErrText.GENERIC, ErrText.plain("RuntimeException", "java.lang.IllegalStateException: closed"))
        assertEquals(ErrText.GENERIC, ErrText.plain("IOException", null))
        assertEquals(ErrText.GENERIC, ErrText.plain("IOException", "   "))
        assertEquals("Couldn't draw", ErrText.plain("ClassCastException", "x cannot be cast to y", fallback = "Couldn't draw"))
    }

    @Test fun longMessagesAreCut() {
        val long = "a".repeat(300)
        val p = ErrText.plain("IOException", long)
        assertTrue(p.length <= 160)
        assertTrue(p.endsWith("…"))
    }
}
