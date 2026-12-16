package dev.subt.trainingwidget

import android.content.Context
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlin.math.roundToInt

/**
 * Where to run, put together: the map data for the area (cached 14 days), the candidates ([RouteFinder]), shade with buildings and trees
 * for the top routes ([RouteShade]), Strava popularity and OpenRouteService access when set up, the ranking, and the summary that Today
 * and the travel widgets show. Blocking; run it off the main thread.
 */
object RouteEngine {
    /** Where you start, when, and for how long. [exact] = your saved stay or live location; else the stop's approximate place. */
    class Input(
        val key: String, val place: String, val from: String, val stay: LL, val exact: Boolean, val date: LocalDate,
        val runMin: Int, val runPlanned: Boolean, val runName: String,
        /** Planned start and end (epoch ms) from the run window; [windowKnown] false when it is the 07:00 stand-in. */
        val startMs: Long, val endMs: Long, val windowKnown: Boolean,
        /** Hour (epoch s of its start) → cloud cover %. */
        val cloud: Map<Long, Double>,
        /** null = day or night from the sun at the start; true / false = your switch. */
        val nightOverride: Boolean?,
    )

    class Output(
        val input: Input,
        val picks: List<RouteFinder.Pick>,
        val excluded: List<Pair<RouteFinder.Pick, String>>,
        /** The other ranking (night when it is day, and the reverse), for the dawn / night box. */
        val otherPicks: List<RouteFinder.Pick>,
        val otherExcluded: List<Pair<RouteFinder.Pick, String>>,
        val night: Boolean,
        val autoNight: Boolean,
        val cloudPct: Int?,
        val note: String?,
        val speed: Double?,
        val paceFrom: String?,
        val popularityKnown: Boolean,
        val orsUsed: Boolean,
        val radiusM: Double,
        val data: Osm.Data,
        val model: ShadeModel,
        val dayStartMs: Long,
        val sunrise: Int?,
        val sunset: Int?,
        val at: Long = System.currentTimeMillis(),
    ) {
        val heavyCloud get() = (cloudPct ?: 0) >= 80
        val startMin: Int get() = Instant.ofEpochMilli(input.startMs).atZone(ZoneId.systemDefault()).toLocalTime().let { it.hour * 60 + it.minute }
    }

    @Volatile var last: Output? = null

    private val zone: ZoneId get() = ZoneId.systemDefault()

    /** The area's map data: cached 14 days per stop (the box), else fetched from Overpass. */
    fun area(ctx: Context, stay: LL, limits: RouteFinder.Limits, speed: Double?, allowNet: Boolean): Pair<Osm.Data, Double>? {
        val radius = RouteFinder.radius(limits, speed)
        val reach = RouteFinder.reach(limits, speed)
        val innerR = minOf(3000.0, maxOf(reach[RouteFinder.Mode.RUN] ?: 0.0, reach[RouteFinder.Mode.WALK] ?: 0.0, 1500.0) + 500)
        // coarse boxes (2 decimals, about 1 km): the stay can't be read back from them, and nearby spots share one cache
        val outer = RGeo.BBox.around(stay.lat, stay.lon, radius).outward(2)
        val inner = RGeo.BBox.around(stay.lat, stay.lon, innerR).outward(2)
        val key = "osm|" + outer.key + "|" + inner.key
        val text = RouteStore.cacheGet(ctx, key) ?: run {
            if (!allowNet) return null
            RouteApis.overpass(RouteReq.overpassArea(inner, outer)).also { RouteStore.cachePut(ctx, key, it) }
        }
        return RouteApis.parse(text) to radius
    }

    fun run(ctx: Context, input: Input, allowNet: Boolean = true): Output {
        val pace = RoutePace.speed(ctx)
        val speed = pace?.first
        val limits = RouteStore.limits(ctx, input.date)
        val (data, radius) = area(ctx, input.stay, limits, speed, allowNet) ?: throw IllegalStateException("No map data cached for this place yet")
        val dayStart = input.date.atStartOfDay(zone).toInstant().toEpochMilli()
        val rs = SolarPos.riseSet(dayStart, input.stay.lat, input.stay.lon)
        val rise = rs?.let { ((it.first - dayStart) / 60_000L).toInt() }
        val set = rs?.let { ((it.second - dayStart) / 60_000L).toInt() }
        val startMin = ((input.startMs - dayStart) / 60_000L).toInt()
        val found = RouteFinder.find(data, RouteFinder.Params(input.stay, input.runMin, speed, limits), startMin, rise, set)
        val proj = RGeo.Proj(input.stay.lat, input.stay.lon)
        val model = baseModel(data, proj)
        val autoNight = RouteFinder.isNight(input.startMs, input.stay.lat, input.stay.lon)
        val night = input.nightOverride ?: autoNight
        val hour = input.startMs / 1000 / 3600 * 3600
        val cloud = input.cloud[hour] ?: input.cloud.entries.minByOrNull { kotlin.math.abs(it.key - hour) }?.takeIf { kotlin.math.abs(it.key - hour) <= 3600 }?.value
        val cloudy = (cloud ?: 0.0) >= 80
        fun visits(p: RouteFinder.Pick): List<RouteShade.Visit> {
            val sp = speed ?: RouteFinder.WALK_MS * 2
            val acc = if (p.access.mode == RouteFinder.Mode.RUN || p.access.mode == RouteFinder.Mode.DOOR) p.access.path.map { proj.x(it.lon) to proj.y(it.lat) } else emptyList()
            return RouteShade.visits(acc, p.trail.map { proj.x(it.lon) to proj.y(it.lat) }, sp, loop = p.kind == RouteFinder.Kind.LOOP)
        }
        // first pass: trees and woods only, at the planned start
        for (p in found.picks) p.shadeAt = RouteShade.fraction(model, visits(p), input.startMs, p.join.lat, p.join.lon).first
        val order = RouteStore.order(ctx, night)
        val pre = RouteFinder.rank(found.picks, { it.metrics() }, order, night, cloudy, false).picks.take(5)
        // buildings and trees in tight boxes around the top routes
        if (pre.isNotEmpty()) runCatching {
            val boxes = pre.map { it.bbox.pad(80.0).outward(3) }
            val key = "bld|" + boxes.joinToString(";") { it.key }
            val text = RouteStore.cacheGet(ctx, key) ?: if (allowNet) RouteApis.overpass(RouteReq.overpassBuildings(boxes)).also { RouteStore.cachePut(ctx, key, it) } else null
            if (text != null) addBuildings(model, RouteApis.parse(text), proj)
        }.onFailure { DebugLog.error("routes: buildings", it) }
        for (p in pre) {
            val v = visits(p)
            p.shade = RouteShade.compute(model, v, dayStart, p.join.lat, p.join.lon, (startMin / 60).coerceIn(6, 18))
            p.shadeAt = RouteShade.fraction(model, v, input.startMs, p.join.lat, p.join.lon).first
        }
        // Strava popularity (optional)
        var popKnown = false
        if (allowNet && RouteApis.stravaConnected(ctx)) runCatching {
            val area = found.picks.map { it.bbox }.reduceOrNull { a, b -> a.union(b) }
            if (area != null) RouteApis.stravaSegments(ctx, area, pre.map { it.join })?.let { segs -> RouteFinder.popularity(found.picks, segs); popKnown = true }
        }.onFailure { DebugLog.error("routes: strava", it) }
        val ranked = RouteFinder.rank(found.picks, { it.metrics() }, order, night, cloudy, popKnown)
        val other = RouteFinder.rank(found.picks, { it.metrics() }, RouteStore.order(ctx, !night), !night, cloudy, popKnown)
        // OpenRouteService for the top three (optional): green and quiet on foot, driving-car
        var orsUsed = false
        if (allowNet && RouteKeys.has(ctx, RouteKeys.ORS)) for (p in ranked.picks.take(3)) runCatching {
            if (p.access.mode == RouteFinder.Mode.DOOR) return@runCatching
            val foot = p.access.mode != RouteFinder.Mode.DRIVE
            val d = RouteApis.ors(ctx, input.stay, p.join, foot) ?: return@runCatching
            orsUsed = true
            val min = when (p.access.mode) {
                RouteFinder.Mode.RUN -> RouteFinder.minutes(RouteFinder.Mode.RUN, d.meters, speed)
                else -> (d.seconds / 60).roundToInt().coerceAtLeast(1)
            }
            p.access = RouteFinder.Access(p.access.mode, min, d.meters, listOf(input.stay) + d.path + p.join)
        }.onFailure { DebugLog.error("routes: openrouteservice", it) }
        val out = Output(input, ranked.picks, ranked.excluded, other.picks, other.excluded, night, autoNight, cloud?.roundToInt(), found.note,
            speed, pace?.second, popKnown, orsUsed, radius, data, model, dayStart, rise, set)
        last = out
        runCatching { RouteStore.saveSummary(ctx, summarize(out)) }
        return out
    }

    private fun baseModel(data: Osm.Data, proj: RGeo.Proj): ShadeModel {
        val m = ShadeModel(proj)
        for (a in data.areas) if (Osm.kind(a) == Osm.Kind.WOOD) for ((la, lo) in a.rings) m.addWood(DoubleArray(lo.size) { proj.x(lo[it]) }, DoubleArray(la.size) { proj.y(la[it]) })
        for (w in data.ways) if (w.tags["natural"] == "tree_row") m.addTreeRow(DoubleArray(w.lon.size) { proj.x(w.lon[it]) }, DoubleArray(w.lat.size) { proj.y(w.lat[it]) })
        for (n in data.nodes) if (n.tags["natural"] == "tree") m.addTree(proj.x(n.lon), proj.y(n.lat))
        return m
    }

    private fun addBuildings(m: ShadeModel, d: Osm.Data, proj: RGeo.Proj) {
        val trees = m.trees.map { (Math.round(it.first) shl 32) xor (Math.round(it.second) and 0xffffffffL) }.toHashSet()
        for (a in d.areas) if (Osm.kind(a) == Osm.Kind.BUILDING) for ((la, lo) in a.rings)
            m.addBuilding(DoubleArray(lo.size) { proj.x(lo[it]) }, DoubleArray(la.size) { proj.y(la[it]) }, Osm.buildingHeight(a.tags))
        for (n in d.nodes) if (n.tags["natural"] == "tree") {
            val x = proj.x(n.lon); val y = proj.y(n.lat)
            if (trees.add((Math.round(x) shl 32) xor (Math.round(y) and 0xffffffffL))) m.addTree(x, y)
        }
        for (w in d.ways) if (w.tags["natural"] == "tree_row") m.addTreeRow(DoubleArray(w.lon.size) { proj.x(w.lon[it]) }, DoubleArray(w.lat.size) { proj.y(w.lat[it]) })
    }

    // ---------------------------------------------------------------- words

    /** "Run in 8 min", "Walk 9 min", "Drive 9 min", "From the door". */
    fun accessText(a: RouteFinder.Access): String = when (a.mode) {
        RouteFinder.Mode.DOOR -> "From the door"
        RouteFinder.Mode.RUN -> "Run in ${a.minutes} min"
        RouteFinder.Mode.WALK -> "Walk ${a.minutes} min"
        RouteFinder.Mode.DRIVE -> "Drive ${a.minutes} min"
    }

    fun shadePct(p: RouteFinder.Pick): Int? = p.shadeAt?.let { (it * 100).roundToInt() }

    fun tags(p: RouteFinder.Pick, o: Output?): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        val hr = o?.let { (it.startMin / 60) }
        shadePct(p)?.let { s -> if (o?.night != true) out += ("shade $s%" + (hr?.let { " @" + RGeo.hourWord(it) } ?: "")) to tone(s / 100.0) }
        p.water?.let { out += it to RouteColors.WATER }
        if (p.water == null && p.greenFrac >= 0.5) out += "nature" to GymColors.GOOD
        out += when (p.kind) {
            RouteFinder.Kind.LOOP -> "loop ${RGeo.mi(p.availM)}" to RouteColors.LINK
            RouteFinder.Kind.DOOR -> "out & back" to RouteColors.LINK
            RouteFinder.Kind.OUT_BACK -> (if (p.availM >= p.outM * 0.95) "out & back" else "out & back · repeat") to RouteColors.LINK
        }
        val nc = p.crossings.size
        val sig = p.crossings.count { it.signal }
        out += ("$nc crossing${if (nc == 1) "" else "s"}" + (if (sig > 0) " ($sig signal${if (sig == 1) "" else "s"})" else "")) to when { nc <= 2 -> GymColors.GOOD; nc <= 4 -> GymColors.WARN; else -> GymColors.BAD }
        when {
            p.litFrac >= 0.8 -> out += "lit" to GymColors.GOOD
            p.litFrac >= 0.4 -> out += "partly lit" to GymColors.WARN
        }
        p.popularity?.let { a -> if (a >= 500) out += "very popular" to GymColors.GOOD else if (a >= 50) out += "popular" to GymColors.GOOD }
        p.gainM?.takeIf { it >= 15 }?.let { out += "hills ${RGeo.ftM(it)}" to GymColors.WARN }
        if (o != null && !o.night && o.otherPicks.any { it.id == p.id }) out += "night OK" to RouteColors.WATER
        return out
    }

    fun tone(f: Double) = when { f >= 0.6 -> GymColors.GOOD; f >= 0.35 -> GymColors.WARN; else -> GymColors.BAD }

    /** One line about the route. */
    fun describe(p: RouteFinder.Pick): String {
        val what = when {
            p.kind == RouteFinder.Kind.DOOR -> "Quiet streets from where you stay"
            p.water != null -> "Path along a ${p.water}"
            p.greenFrac >= 0.5 -> "Path through green"
            else -> "Path"
        }
        val surf = p.surface?.let { s -> when (s) { "asphalt", "paved", "concrete" -> "paved"; "gravel", "fine_gravel", "compacted", "dirt", "ground", "earth" -> "packed dirt / gravel"; else -> s.replace('_', ' ') } }
        val len = if (p.kind == RouteFinder.Kind.DOOR) null else "${RGeo.mi(p.corridorM)} of path"
        return listOfNotNull(what, surf, len, if (p.kind == RouteFinder.Kind.LOOP) "a loop" else null).joinToString(" · ")
    }

    /** "60m → turn 3.4 mi (5.5 km)" for [min] minutes, or null without a pace. */
    fun fitText(p: RouteFinder.Pick, min: Int, speed: Double?): String? {
        val sp = speed ?: return null
        if (p.kind == RouteFinder.Kind.LOOP) {
            val laps = (min * 60 * sp - if (p.access.mode == RouteFinder.Mode.RUN) 2 * p.access.meters else 0.0) / p.availM
            return "${PlanCalc.dur(min)} → ${String.format(java.util.Locale.US, "%.1f", laps.coerceAtLeast(0.0))} laps"
        }
        val runIn = if (p.access.mode == RouteFinder.Mode.RUN || p.access.mode == RouteFinder.Mode.DOOR) p.access.meters else 0.0
        val t = RouteFinder.turnDistance(min, sp, runIn)
        return "${PlanCalc.dur(min)} → turn ${RGeo.miKm(t)}" + if (t > p.availM * 1.02 && p.kind != RouteFinder.Kind.DOOR) " (path ends at ${RGeo.mi(p.availM)}: repeat)" else ""
    }

    fun window(o: Output): String = RGeo.hhmm(o.startMin) + "–" + RGeo.hhmm(o.startMin + ((o.input.endMs - o.input.startMs) / 60_000L).toInt())

    fun zoom(p: RouteFinder.Pick): Int {
        val b = p.bbox
        return RGeo.heatZoom(RGeo.dist(b.s, b.w, b.n, b.e))
    }

    fun center(p: RouteFinder.Pick): LL { val b = p.bbox; return LL(b.centerLat, b.centerLon) }

    /** "After 10:00 the Creek Trail loses shade (85% → 30%); Oak Park stays shaded until 12:00." */
    fun shadeTip(o: Output): String? {
        if (o.night || o.heavyCloud) return null
        val top = o.picks.firstOrNull() ?: return null
        val by = top.shade?.byHour ?: return null
        val h0 = (o.startMin / 60).coerceIn(6, 18)
        val s0 = by[h0] ?: return null
        if (s0 < 0.6) return null
        val drop = (h0 + 1..18).firstOrNull { (by[it] ?: 1.0) < 0.4 } ?: return null
        val other = o.picks.drop(1).firstOrNull { (it.shade?.byHour?.get(drop) ?: 0.0) >= 0.6 }
        val until = other?.shade?.byHour?.let { m -> (drop..18).takeWhile { (m[it] ?: 0.0) >= 0.6 }.lastOrNull()?.plus(1) }
        return "After ${RGeo.hhmm(drop * 60)} ${top.name} loses shade (${(s0 * 100).roundToInt()}% → ${((by[drop] ?: 0.0) * 100).roundToInt()}%)" +
            if (other != null && until != null) "; ${other.name} stays shaded until ${RGeo.hhmm(until * 60)}." else "."
    }

    fun summarize(o: Output): RouteStore.Summary {
        val briefs = o.picks.take(3).map { p ->
            val c = center(p)
            RouteStore.Brief(p.name, accessText(p.access), if (o.night) null else shadePct(p),
                tags(p, o).filter { !it.first.startsWith("shade") }.take(3).joinToString(" · ") { it.first }, c.lat, c.lon, zoom(p),
                (6..18).map { h -> p.shade?.byHour?.get(h)?.let { (it * 100).roundToInt() } ?: -1 }, o.night,
                if (p.kind == RouteFinder.Kind.LOOP) "loop" else if (p.kind == RouteFinder.Kind.DOOR) "from the door" else "out & back")
        }
        val nightLine = if (!o.night) o.otherPicks.take(2).joinToString(" or ") { it.name }.ifBlank { null }?.let { "Dawn / night: $it" } else null
        return RouteStore.Summary(o.input.key, o.input.date, o.at, if (o.input.windowKnown) window(o) else null, o.startMin, o.night, briefs, shadeTip(o), nightLine)
    }
}

/** Colours of the route screens (the app's palette plus water and the map's). */
object RouteColors {
    const val WATER = 0xFF5BC8F5.toInt()
    const val LINK = 0xFF4EA1FF.toInt()
    const val PURPLE = 0xFFB39DFF.toInt()
    const val PURPLE_BG = 0xFF262238.toInt()
    const val BLUE_BG = 0xFF1B2A44.toInt()
    const val GREEN_BG = 0xFF15241C.toInt()
    const val RED_BG = 0xFF3A1F22.toInt()
    const val MAP_BG = 0xFF19211D.toInt()
    const val TREE = 0xFF234A33.toInt()
    const val ROAD = 0xFF4A4F5C.toInt()
    const val TRAIL = 0xFF3DD68C.toInt()
    const val TURN = 0xFFF5C542.toInt()
}
