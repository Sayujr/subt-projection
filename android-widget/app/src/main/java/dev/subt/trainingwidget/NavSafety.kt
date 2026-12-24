package dev.subt.trainingwidget

import kotlin.math.max

/**
 * Phone navigation's safety rules (pure, no Android; unit tested): when the GPS has to stop by itself ([NavStops]), what a cue that
 * couldn't be spoken is and how long it stays worth saying ([NavCues]), and when the "Not back yet?" reminder goes off ([NavCheckInTime]).
 */
object NavStops {
    /** Moving less than this from where you were... */
    const val STILL_RADIUS_M = 30.0
    /** ...for this long: navigation stops. */
    const val STILL_MS = 10 * 60_000L
    /** No GPS fix for this long: navigation stops. */
    const val NO_FIX_MS = 5 * 60_000L
    /** Navigation stops this long after the planned time. */
    const val PAST_PLAN_MS = 60 * 60_000L
    /** With no planned time: navigation stops after this long. */
    const val NO_PLAN_MAX_MS = 4 * 3_600_000L
    /** A fix older than this: "Weak GPS". */
    const val STALE_MS = 15_000L
    /** Fixes less accurate than this don't count as moving (GPS jitter). */
    const val MOVE_ACC_M = 50f

    enum class Reason(val text: String) {
        NO_FIX("no GPS fix for 5 min"),
        NOT_MOVING("not moving for 10 min"),
        PAST_PLAN("1h past your planned time"),
        MAX_TIME("4h with no planned time"),
    }

    /** How long navigation may run: the planned time + 1h, or 4h with no planned time. */
    fun limitMs(planMin: Int?): Long = if (planMin != null && planMin > 0) planMin * 60_000L + PAST_PLAN_MS else NO_PLAN_MAX_MS

    /**
     * Whether navigation must stop now, and why; null to carry on. [lastFixMs] is the last usable fix (null: none yet, counted from
     * [startMs]); [stillSinceMs] is when you were last more than 30 m from where you are now ([Still.sinceMs]).
     */
    fun decide(nowMs: Long, startMs: Long, planMin: Int?, lastFixMs: Long?, stillSinceMs: Long): Reason? = when {
        nowMs - (lastFixMs ?: startMs) >= NO_FIX_MS -> Reason.NO_FIX
        nowMs - stillSinceMs >= STILL_MS -> Reason.NOT_MOVING
        nowMs - startMs >= limitMs(planMin) -> if (planMin != null && planMin > 0) Reason.PAST_PLAN else Reason.MAX_TIME
        else -> null
    }

    enum class Gps { WAITING, OK, WEAK, OFF }

    /** The GPS state shown on screen: off (location switched off), waiting (no fix yet), weak (last fix over 15 s old) or fine. */
    fun gps(nowMs: Long, lastFixMs: Long?, providerOff: Boolean): Gps = when {
        providerOff -> Gps.OFF
        lastFixMs == null -> Gps.WAITING
        nowMs - lastFixMs > STALE_MS -> Gps.WEAK
        else -> Gps.OK
    }

    /** The screen's line for a GPS state; null when it's fine. */
    fun gpsLine(g: Gps, nowMs: Long, lastFixMs: Long?): String? = when (g) {
        Gps.OFF -> "GPS is off · turn on location to keep navigating"
        Gps.WEAK -> "Weak GPS · last fix ${max(0L, (nowMs - (lastFixMs ?: nowMs)) / 1000)} s ago"
        Gps.WAITING -> "Getting GPS…"
        Gps.OK -> null
    }

    /** "Not moving": the place you were last more than 30 m (or the fix's accuracy) from, and since when. */
    class Still(startMs: Long) {
        var sinceMs: Long = startMs
            private set
        private var lat = Double.NaN
        private var lon = Double.NaN

        fun feed(fLat: Double, fLon: Double, accM: Float, tMs: Long) {
            if (accM > MOVE_ACC_M) return
            if (lat.isNaN()) { lat = fLat; lon = fLon; sinceMs = tMs; return }
            if (RGeo.dist(lat, lon, fLat, fLon) > max(STILL_RADIUS_M, accM.toDouble())) { lat = fLat; lon = fLon; sinceMs = tMs }
        }
    }
}

object NavCues {
    /** Retry a cue that couldn't be spoken this often... */
    const val RETRY_MS = 3_000L
    /** ...while it is younger than this. */
    const val MAX_AGE_MS = 10_000L
    /** A turn is passed this far after it (as [NavTracker] moves on to the next turn). */
    const val PASSED_M = 8.0

    enum class Kind(val log: String) { TURN("turn"), OFF_ROUTE("off route"), BACK_ON("back on route"), TURNAROUND("turnaround"), OTHER("other") }

    /** A spoken line waiting to be said. [turnAlong]: for a turn, where the turn is (distance along the route). */
    class Cue(val kind: Kind, val text: String, val atMs: Long, val turnAlong: Double?) {
        /** The fallback (vibration and alert card) was given. */
        var alerted = false
    }

    private val TURN_AHEAD = Regex("(^|\\. )In \\d")
    private val TURN_NOW = Regex("\\bnow\\b")

    /** What a line from [NavTracker] is about (lines said together are joined; the most urgent part wins). */
    fun kind(text: String): Kind = when {
        text.startsWith("Off route") || text.contains(" Off route.") -> Kind.OFF_ROUTE
        text.contains("Turnaround.") || text.contains("Time to turn around") -> Kind.TURNAROUND
        TURN_AHEAD.containsMatchIn(text) || TURN_NOW.containsMatchIn(text) -> Kind.TURN
        text.startsWith("Back on route") -> Kind.BACK_ON
        else -> Kind.OTHER
    }

    /** Whether [c] is still worth saying: under 10 s old, the turn not yet passed, still off route (or still back on). */
    fun relevant(c: Cue, nowMs: Long, alongM: Double?, offRoute: Boolean): Boolean {
        if (nowMs - c.atMs > MAX_AGE_MS) return false
        return when (c.kind) {
            Kind.TURN -> c.turnAlong == null || alongM == null || alongM <= c.turnAlong + PASSED_M
            Kind.OFF_ROUTE -> offRoute
            Kind.BACK_ON -> !offRoute
            else -> true
        }
    }

    /** The vibration for a cue that couldn't be spoken (off / on ms, starting with a pause): one long for a turn, three short for off route, two long for the turnaround. */
    fun pattern(k: Kind): LongArray = when (k) {
        Kind.TURN -> longArrayOf(0, 500)
        Kind.OFF_ROUTE -> longArrayOf(0, 150, 120, 150, 120, 150)
        Kind.TURNAROUND -> longArrayOf(0, 400, 200, 400)
        Kind.BACK_ON, Kind.OTHER -> longArrayOf(0, 120)
    }

    /** The alert card's title. */
    fun title(k: Kind): String = when (k) {
        Kind.TURN -> "Turn ahead"
        Kind.OFF_ROUTE -> "Off route"
        Kind.BACK_ON -> "Back on route"
        Kind.TURNAROUND -> "Turnaround"
        Kind.OTHER -> "Navigation"
    }
}

object NavCheckInTime {
    /** The reminder: navigation's start + the planned time + 30 min. */
    fun dueAt(startMs: Long, planMin: Int): Long = startMs + (planMin.coerceAtLeast(0) + NavCheckIn.LATE_MIN) * 60_000L

    /** The finish shown in the reminder: start + the planned time. */
    fun finishAt(startMs: Long, planMin: Int): Long = startMs + planMin.coerceAtLeast(0) * 60_000L

    enum class Rearm { NONE, ALARM, POST_NOW }

    /** After a reboot (alarms are lost): set the alarm again, post it now if it fell due in the last 2 hours and hasn't gone off, or nothing. */
    fun rearm(dueMs: Long, fired: Boolean, nowMs: Long): Rearm = when {
        dueMs <= 0L -> Rearm.NONE
        dueMs > nowMs -> Rearm.ALARM
        !fired && nowMs - dueMs <= 2 * 3_600_000L -> Rearm.POST_NOW
        else -> Rearm.NONE
    }
}
