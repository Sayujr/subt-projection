package dev.subt.trainingwidget

import kotlin.math.abs
import kotlin.math.max

/**
 * Phone navigation, the live logic (pure, no Android): each GPS fix in, the screen's state and the lines to say out. The service feeds it
 * fixes and hands the lines to Wattson's voice (which pauses the book first); the screen and the lock-screen card show the state.
 */
class NavTracker(
    val line: NavLine,
    turnsAll: List<NavTurn>,
    /** The route's turnaround (distance along), from the GPX, the user, or the farthest point of an out-and-back. */
    turnaround: Double?,
    val endAlong: Double,
    val stretches: List<NavStretch>,
    /** Time-based turnaround: the planned total time in seconds; null when off. */
    val planS: Int?,
    /** Flat-equivalent speed (m/s) to use before your own pace is known (your easy runs). */
    val fallbackSpeed: Double?,
    val startMs: Long,
) {
    companion object {
        const val OFF_M = 30.0
        const val BACK_ON_M = 20.0
        const val OFF_AFTER_MS = 10_000L
        const val OFF_REPEAT_MS = 60_000L
        const val CUE_AHEAD_M = 65.0
        const val CUE_AT_M = 15.0
        const val WARN_AHEAD_M = 150.0
    }

    val outAndBack = line.isOutAndBack()
    /** On a loop the start and the end are the same place: until half its length has been run, its last stretch is not looked at. */
    private val loop = line.isLoop()
    private fun until(): Double = if (loop && done < line.total * 0.5) line.total - minOf(400.0, line.total * 0.25) else line.total
    var turnaround: Double? = turnaround
        private set
    private val turns: List<NavTurn> = turnsAll.filter { t ->
        // the U-turn at the turnaround is the turnaround cue, not a turn
        !(t.uTurn && ((turnaround != null && abs(t.along - turnaround) < 60) || (outAndBack && abs(t.along - line.farthestAlong()) < 60)))
    }

    class State(
        val alongM: Double,
        val doneM: Double,
        val elapsedS: Double,
        val offM: Double,
        val offRoute: Boolean,
        val offTitle: String?,
        val offBody: String?,
        val turn: NavTurn?,
        val turnDistM: Double?,
        val banner: Triple<String, String, String?>,
        val glyph: String,
        val targetM: Double?,
        val targetLabel: String,
        val nextLine: String?,
        val nextEtaS: Double?,
        val warn: String?,
        val heading: Double?,
        val x: Double,
        val y: Double,
        val ended: Boolean,
        val timeTurnAt: Double?,
        val joined: Boolean,
    )

    private var hint: Double? = null
    private var maxAlong = 0.0
    private var mirrored = false
    private var joined = false
    private var done = 0.0
    private var prevLat = Double.NaN
    private var prevLon = Double.NaN
    private var heading: Double? = null
    private var offSince: Long? = null
    private var offRoute = false
    private var lastOffSaid = 0L
    private val aheadSaid = HashSet<Int>()
    private val atSaid = HashSet<Int>()
    private val warnSaid = HashSet<Int>()
    private var taSaid = false
    private var timeSaid = false
    private var endSaid = false
    private var timeTurnAt: Double? = null
    var last: State? = null
        private set

    /** The user marked the turnaround here (or anywhere along). */
    fun setTurnaround(along: Double) { turnaround = along.coerceIn(0.0, line.total); taSaid = false }

    fun currentAlong(): Double = hint ?: 0.0

    /** One GPS fix. Returns the new state and what to say (in order; usually nothing). */
    fun update(lat: Double, lon: Double, accM: Float, tMs: Long, gpsBearing: Double?): Pair<State, List<String>> {
        val say = ArrayList<String>()
        val elapsed = max(0.0, (tMs - startMs) / 1000.0)

        // odometer and heading
        if (!prevLat.isNaN()) {
            val d = RGeo.dist(prevLat, prevLon, lat, lon)
            if (accM <= 30f && d >= 2.0 && d < 60.0) {
                done += d
                if (gpsBearing == null && d >= 3.0) heading = NavAngles.bearing(line.proj.x(lon) - line.proj.x(prevLon), line.proj.y(lat) - line.proj.y(prevLat))
                prevLat = lat; prevLon = lon
            } else if (d >= 60.0) { prevLat = lat; prevLon = lon }
        } else { prevLat = lat; prevLon = lon }
        if (gpsBearing != null) heading = gpsBearing

        // where on the route
        var f = line.locate(lat, lon, hint, until = until())
        val taOrMid = turnaround ?: line.farthestAlong()
        if (outAndBack && !mirrored && maxAlong >= 200 && maxAlong - f.along > 40 && f.along < taOrMid - 20 && f.off < OFF_M) {
            // turned back before the turnaround (time-based, or by choice): carry on along the way back, which lies on the same path
            mirrored = true
            f = line.locate(lat, lon, line.total - f.along, ahead = 120.0, behind = 120.0)
            if (!taSaid) taSaid = true
        }
        if (f.off < 40 || hint == null) hint = f.along
        if (f.off < OFF_M) joined = true
        maxAlong = max(maxAlong, f.along)
        val along = f.along

        // off route: more than 30 m for 10 s; back on under 20 m
        val qx = line.proj.x(lon); val qy = line.proj.y(lat)
        val toPath = NavAngles.bearing(f.px - qx, f.py - qy)
        val rel = heading?.let { NavAngles.norm(toPath - it) }
        val (offTitle, offBody) = NavText.offRoute(f.off, rel, RGeo.compass(toPath))
        if (joined && f.off > OFF_M) {
            val since = offSince ?: tMs.also { offSince = it }
            if (tMs - since >= OFF_AFTER_MS) {
                if (!offRoute || tMs - lastOffSaid >= OFF_REPEAT_MS) { say += NavText.spokenOff(offBody); lastOffSaid = tMs }
                offRoute = true
            }
        } else if (f.off < BACK_ON_M) {
            if (offRoute) say += "Back on route."
            offRoute = false; offSince = null
        } else if (!offRoute) offSince = null

        // the next turn
        val idx = turns.indexOfFirst { it.along > along - 8 }
        val turn = turns.getOrNull(idx)
        val turnDist = turn?.let { it.along - along }
        if (turn != null && turnDist != null && !offRoute) {
            if (turnDist <= CUE_AHEAD_M && turnDist > CUE_AT_M + 10 && idx !in aheadSaid) {
                aheadSaid += idx
                say += NavText.spokenAhead(turnDist, turn, NavText.thenLine(line, turn, turns.getOrNull(idx + 1)))
            }
            if (turnDist <= CUE_AT_M && idx !in atSaid) { atSaid += idx; aheadSaid += idx; say += NavText.spokenAt(turn) }
        }

        // time-based turnaround
        if (planS != null && outAndBack && !taSaid && !timeSaid) {
            val speed = NavTime.flatSpeed(done, line.upAt(along), elapsed) ?: fallbackSpeed
            if (speed != null) {
                val p = NavTime.plan(line, along, elapsed, planS.toDouble(), speed, taOrMid)
                timeTurnAt = p.turnAt
                if (p.turnNow && along >= 100 && p.turnAt < taOrMid - 30) {
                    timeSaid = true
                    say += "Time to turn around, to be back on plan. Head back the way you came."
                }
            }
        }

        // the turnaround and the end
        val ta = turnaround
        if (!taSaid && ta != null && along >= ta - 15 && along <= ta + 100) { taSaid = true; say += "Turnaround. Head back the way you came." }
        val endReady = !outAndBack || taSaid || mirrored || ta == null
        if (!endSaid && endReady && (!loop || done >= endAlong * 0.5) && along >= endAlong - 20 && maxAlong >= endAlong * 0.5) { endSaid = true; say += "End of route. Nice run." }

        // no-sidewalk stretches ahead
        var warn: String? = null
        stretches.forEachIndexed { i, s ->
            val d = s.start - along
            if (d in 0.0..WARN_AHEAD_M && i !in warnSaid) { warnSaid += i; say += NavText.spokenNoSidewalk(s) }
            if (warn == null && d in 0.0..300.0) warn = "⚠ " + NavText.noSidewalk(s, d)
            if (warn == null && along >= s.start && along < s.end) warn = "⚠ No sidewalk for ${RGeo.mi(s.end - along)} · keep left, facing traffic"
        }

        // what's next and the target
        val timeTa = if (!taSaid && !timeSaid) timeTurnAt?.takeIf { planS != null && outAndBack } else null
        val effTa = listOfNotNull(ta, timeTa).minOrNull()?.takeIf { !taSaid && it > along - 15 }
        val target = effTa ?: endAlong
        val targetLabel = if (effTa != null) "to turnaround" else "to end"
        val targetM = max(0.0, target - along)
        val speedNow = if (elapsed > 60 && done > 100) done / elapsed else fallbackSpeed
        val eta = speedNow?.takeIf { it > 0.3 }?.let { targetM / it }
        val nextLine = if (effTa != null) "Next: ⟲ turnaround at ${RGeo.mi(effTa)}" + (if (timeTa != null && timeTa <= (ta ?: Double.MAX_VALUE)) " (by time)" else "")
            else if (!endSaid) "Next: end at ${RGeo.mi(endAlong)}" else null

        val banner: Triple<String, String, String?> = when {
            endSaid -> Triple("Route done", "Nice run", null)
            turn != null && turnDist != null && (effTa == null || turn.along < effTa) ->
                NavText.banner(turnDist, turn, NavText.thenLine(line, turn, turns.getOrNull(idx + 1)))
            effTa != null -> Triple("In ${NavText.short(targetM)}", "Turnaround", null)
            else -> Triple("In ${NavText.short(targetM)}", "End of route", null)
        }
        val glyph = when {
            endSaid -> "✓"
            banner.second == "Turnaround" -> "⟲"
            banner.second == "End of route" -> "↑"
            else -> NavText.glyph(turn)
        }

        val st = State(
            alongM = along, doneM = done, elapsedS = elapsed, offM = f.off, offRoute = offRoute,
            offTitle = if (offRoute) offTitle else null, offBody = if (offRoute) offBody else null,
            turn = turn, turnDistM = turnDist, banner = banner, glyph = glyph,
            targetM = targetM, targetLabel = targetLabel, nextLine = nextLine, nextEtaS = eta, warn = warn,
            heading = heading, x = qx, y = qy, ended = endSaid, timeTurnAt = timeTa, joined = joined,
        )
        last = st
        return st to say.take(3).let { l -> if (l.size > 1) listOf(l.joinToString(" ")) else l }.map { it.trim() }.filter { it.isNotEmpty() }
    }

    /** For the map: the route's turns (distance along) worth a marker. */
    fun turnMarks(): List<Double> = turns.map { it.along }
}
