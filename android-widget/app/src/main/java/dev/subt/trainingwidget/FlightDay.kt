package dev.subt.trainingwidget

/**
 * A day you fly, the pure part: the run has to be done early enough to get ready, drive to the airport and be there ahead of the flight.
 * The airport is the trip note's "from XXX" on the flight's line (its three-letter code); without it the drive is a round guess.
 */
object FlightDay {
    /** At the airport this long before the flight. */
    const val AIRPORT_MIN = 120
    /** From the end of the run to leaving for the airport: shower, pack, check out. */
    const val READY_MIN = 90
    /** The drive when the airport isn't known. */
    const val DRIVE_DEFAULT = 45

    /** [code]: the airport as the note has it, null = not in the note. [driveMin] to it; [driveAbout]: not from a road map. */
    data class Pre(val code: String?, val driveMin: Int, val driveAbout: Boolean) {
        /** Minutes before the flight by which the run is done; the drive rounded up to 5 minutes. */
        val total: Int get() = AIRPORT_MIN + (driveMin + 4) / 5 * 5 + READY_MIN
    }

    class Times(val atAirport: Int, val leave: Int, val doneBy: Int)

    fun times(departMin: Int, pre: Pre): Times {
        val at = departMin - AIRPORT_MIN
        val leave = at - (pre.driveMin + 4) / 5 * 5
        return Times(at, leave, leave - READY_MIN)
    }

    private fun hm(m: Int) = BusyTimes.hhmm(m.coerceAtLeast(0))

    /**
     * "✈ 21:00 from SFO · be there 19:00 · leave by 18:10 (50 min drive) · run done by 16:40 · start your 1h12 by 15:28".
     * [runMin]: the planned run still to do, or null.
     */
    fun line(departMin: Int, pre: Pre, runMin: Int?): String {
        val t = times(departMin, pre)
        val drive = (if (pre.driveAbout) "about " else "") + Fmt.dur(pre.driveMin) + " drive" + if (pre.code == null) ", airport not in your trip note" else ""
        return listOfNotNull(
            "✈ ${hm(departMin)}" + (pre.code?.let { " from $it" } ?: ""), "be there ${hm(t.atAirport)}", "leave by ${hm(t.leave)} ($drive)",
            "run done by ${hm(t.doneBy)}", runMin?.takeIf { it > 0 && t.doneBy - it >= 0 }?.let { "start your ${Fmt.dur(it)} by ${hm(t.doneBy - it)}" },
        ).joinToString(" · ")
    }
}

/** Where the big airports are (public places), by code: for the drive to one on a flight day. */
object Airports {
    private val AT = mapOf(
        "SFO" to LL(37.6213, -122.3790), "SJC" to LL(37.3639, -121.9289), "OAK" to LL(37.7126, -122.2197), "LAX" to LL(33.9416, -118.4085),
        "BUR" to LL(34.2007, -118.3585), "SNA" to LL(33.6762, -117.8675), "SAN" to LL(32.7338, -117.1933), "SBA" to LL(34.4262, -119.8415),
        "SMF" to LL(38.6954, -121.5908), "PHL" to LL(39.8744, -75.2424), "EWR" to LL(40.6895, -74.1745), "JFK" to LL(40.6413, -73.7781),
        "LGA" to LL(40.7769, -73.8740), "BOS" to LL(42.3656, -71.0096), "DCA" to LL(38.8512, -77.0402), "IAD" to LL(38.9531, -77.4565),
        "BWI" to LL(39.1774, -76.6684), "ORD" to LL(41.9742, -87.9073), "MDW" to LL(41.7868, -87.7522), "ATL" to LL(33.6407, -84.4277),
        "DFW" to LL(32.8998, -97.0403), "IAH" to LL(29.9902, -95.3368), "DEN" to LL(39.8561, -104.6737), "SEA" to LL(47.4502, -122.3088),
        "PDX" to LL(45.5898, -122.5951), "LAS" to LL(36.0840, -115.1537), "PHX" to LL(33.4352, -112.0101), "SLC" to LL(40.7899, -111.9791),
        "MSP" to LL(44.8848, -93.2223), "DTW" to LL(42.2162, -83.3554), "MIA" to LL(25.7959, -80.2870), "MCO" to LL(28.4312, -81.3081),
        "CLT" to LL(35.2144, -80.9473), "AUS" to LL(30.1975, -97.6664), "HNL" to LL(21.3245, -157.9251),
    )
    fun of(code: String?): LL? = code?.let { AT[it.uppercase()] }
}
