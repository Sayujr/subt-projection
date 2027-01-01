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
        /** "All times" (the travel default): ranked on day and night together, each pick tagged with when it is best. */
        val allTimes: Boolean = false,
        /** On a day with reps: the session's expected distance from its steps, which sizes the route in place of the easy pace. */
        val expected: ExpDist.Result? = null,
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
        /** True until building shade, Strava and OpenRouteService are added: the picks are ranked on tree shade only so far. */
        val partial: Boolean,
        /** All times: when each pick is best (pick id → tags). */
        val whenTags: Map<String, List<String>>,
        val data: Osm.Data,
        val model: ShadeModel,
        val dayStartMs: Long,
        val sunrise: Int?,
        val sunset: Int?,
        /** Paths you'd have to repeat more than [RouteFinder.MAX_REPS] times for this run (never among the picks). */
        val short: List<RouteFinder.Pick> = emptyList(),
        /** The run is in the dark, at its start or its end: only lit main streets are suggested. */
        val dark: Boolean = false,
        val avoid: SafeAreas.Parsed = SafeAreas.Parsed(emptyList(), emptyList()),
        val at: Long = System.currentTimeMillis(),
    ) {
        val heavyCloud get() = (cloudPct ?: 0) >= 80
        val allTimes get() = input.allTimes
        val startMin: Int get() = Instant.ofEpochMilli(input.startMs).atZone(ZoneId.systemDefault()).toLocalTime().let { it.hour * 60 + it.minute }
    }

    @Volatile var last: Output? = null
    /** Now; tests set it. */
    @Volatile var clock: () -> Long = System::currentTimeMillis

    private val zone: ZoneId get() = ZoneId.systemDefault()

    private val locks = HashMap<String, Any>()
    private fun lockFor(key: String): Any = synchronized(locks) { locks.getOrPut(key) { Any() } }

    /**
     * The area's map data: cached 14 days per stop (the box), else fetched from Overpass. Small boxes matched to the getting-there limits
     * (walk 10 min: every street within ~1.1 km, paths and parks within ~2 km). One fetch per box at a time: a second caller (the Focus
     * view and this screen together, or a quick tap on another chip) waits for it and reads the cache instead of asking the server again.
     */
    fun area(ctx: Context, stay: LL, limits: RouteFinder.Limits, speed: Double?, allowNet: Boolean): Pair<Osm.Data, Double>? {
        val small = limits.copy(runInM = limits.runInM?.coerceAtMost(SMALL_RUN_M))
        if (small == limits || speed == null) return areaOf(ctx, stay, limits, speed, allowNet, 75_000L)
        // the wide area is a big question for a busy server: when it doesn't answer in time, the near one
        return try { areaOf(ctx, stay, limits, speed, allowNet, 45_000L) } catch (e: RouteApis.MapDataException) {
            DebugLog.log(null, "NET", "routes: the wide area didn't load, trying the near one")
            areaOf(ctx, stay, small, speed, allowNet, 38_000L)
        }
    }

    private const val SMALL_RUN_M = 1000.0

    internal fun areaKey(inner: RGeo.BBox, outer: RGeo.BBox) = "osm|" + outer.key + "|" + inner.key

    /** Coarse boxes (2 decimals, about 1 km): the stay can't be read back from them, and nearby spots share one cache. Streets, area, radius. */
    internal fun boxes(stay: LL, limits: RouteFinder.Limits, speed: Double?): Triple<RGeo.BBox, RGeo.BBox, Double> {
        val radius = RouteFinder.radius(limits, speed)
        val innerR = minOf(radius, RouteFinder.streetRadius(limits, speed))
        return Triple(RGeo.BBox.around(stay.lat, stay.lon, innerR).outward(2), RGeo.BBox.around(stay.lat, stay.lon, radius).outward(2), radius)
    }

    private fun areaOf(ctx: Context, stay: LL, limits: RouteFinder.Limits, speed: Double?, allowNet: Boolean, deadlineMs: Long): Pair<Osm.Data, Double>? {
        val (inner, outer, radius) = boxes(stay, limits, speed)
        val key = areaKey(inner, outer)
        val text = RouteStore.cacheGet(ctx, key) ?: synchronized(lockFor(key)) {
            RouteStore.cacheGet(ctx, key) ?: run {
                if (!allowNet) return null
                val t0 = System.currentTimeMillis()
                RouteApis.overpass(RouteReq.overpassArea(inner, outer), deadlineMs).also {
                    RouteStore.cachePut(ctx, key, it)
                    DebugLog.log(null, "NET", "routes: map data ${it.length / 1024} KB in ${(System.currentTimeMillis() - t0) / 1000}s (radius ${radius.roundToInt()} m)")
                }
            }
        }
        val data = try { RouteApis.parse(text) } catch (e: Exception) {
            RouteStore.cacheDrop(ctx, key)   // a broken answer must not stick for 14 days
            throw RouteApis.MapDataException("The map data couldn't be read · try again", e)
        }
        return data to radius
    }

    /**
     * Works the routes out. [onPicks] (on this thread) gets the first answer as soon as the candidates are ranked on tree shade, before
     * building shade, Strava and OpenRouteService are added; the returned [Output] is the full one. Blocking; run it off the main thread.
     */
    fun run(ctx: Context, input: Input, allowNet: Boolean = true, onPicks: ((Output) -> Unit)? = null): Output {
        val pace = RoutePace.speed(ctx)
        val speed = input.expected?.takeIf { input.runMin > 0 }?.let { it.metres / (input.runMin * 60.0) } ?: pace?.first
        val limits = RouteStore.limits(ctx, input.date)
        val (data, radius) = area(ctx, input.stay, limits, speed, allowNet) ?: throw IllegalStateException("No map data cached for this place yet")
        val dayStart = input.date.atStartOfDay(zone).toInstant().toEpochMilli()
        val rs = SolarPos.riseSet(dayStart, input.stay.lat, input.stay.lon)
        val rise = rs?.let { ((it.first - dayStart) / 60_000L).toInt() }
        val set = rs?.let { ((it.second - dayStart) / 60_000L).toInt() }
        val startMin = ((input.startMs - dayStart) / 60_000L).toInt()
        val avoid = SafeAreas.of(ctx)
        val found = RouteFinder.find(data, RouteFinder.Params(input.stay, input.runMin, speed, limits, avoid.areas), startMin, rise, set)
        // in the dark at the start or the end; when today's window has passed, a run from now
        val from = clock().takeIf { input.date == LocalDate.now() && it > input.endMs } ?: input.startMs
        val autoNight = RouteFinder.isNight(from, input.stay.lat, input.stay.lon) || RouteFinder.isNight(from + input.runMin * 60_000L, input.stay.lat, input.stay.lon)
        val dark = input.nightOverride ?: autoNight
        val (short, fits) = found.picks.partition { it.tooShort }
        val note = if (found.inside != null) found.note else if (short.isNotEmpty() && fits.none { it.kind != RouteFinder.Kind.DOOR }) RouteFinder.shortMessage(limits, input.runMin) else found.note
        val proj = RGeo.Proj(input.stay.lat, input.stay.lon)
        val model = baseModel(data, proj)
        val night = if (input.allTimes) false else input.nightOverride ?: autoNight
        val hour = input.startMs / 1000 / 3600 * 3600
        val cloud = input.cloud[hour] ?: input.cloud.entries.minByOrNull { kotlin.math.abs(it.key - hour) }?.takeIf { kotlin.math.abs(it.key - hour) <= 3600 }?.value
        val cloudy = (cloud ?: 0.0) >= 80
        fun visits(p: RouteFinder.Pick): List<RouteShade.Visit> {
            val sp = speed ?: RouteFinder.WALK_MS * 2
            val acc = if (p.access.mode == RouteFinder.Mode.RUN || p.access.mode == RouteFinder.Mode.DOOR) p.access.path.map { proj.x(it.lon) to proj.y(it.lat) } else emptyList()
            return RouteShade.visits(acc, p.trail.map { proj.x(it.lon) to proj.y(it.lat) }, sp, loop = p.kind == RouteFinder.Kind.LOOP, reps = p.reps.coerceAtMost(RouteFinder.MAX_REPS))
        }
        // the ranking: day, night, or all times (both, blended); the other list feeds the dawn / night box
        fun ranking(popKnown: Boolean): Triple<RouteFinder.Ranked<RouteFinder.Pick>, RouteFinder.Ranked<RouteFinder.Pick>, Map<String, List<String>>> {
            fun of(n: Boolean) = if (n) fits else fits.filter { !it.mainDoor }   // main streets from the door are for the dark
            val other = RouteFinder.rank(of(!night), { it.metrics() }, RouteStore.order(ctx, !night), !night, cloudy, popKnown)
            if (!input.allTimes) return Triple(RouteFinder.rank(of(night), { it.metrics() }, RouteStore.order(ctx, night), night, cloudy, popKnown), other, emptyMap())
            val b = RouteFinder.blend(of(dark), { it.metrics() }, RouteStore.order(ctx, false), RouteStore.order(ctx, true), cloudy, popKnown)
            val tags = b.associate { x -> x.item.id to RouteFinder.whenTags(x, x.item.litFrac, x.item.shade?.sunHours) }
            // a run in the dark: only what is good enough then, also in "All times"
            if (dark) return Triple(RouteFinder.Ranked(b.filter { it.nightWhy == null }.map { it.item }, b.filter { it.nightWhy != null }.map { it.item to it.nightWhy!! }), other, tags)
            return Triple(RouteFinder.Ranked(b.map { it.item }, emptyList()), other, tags)
        }
        fun output(r: Triple<RouteFinder.Ranked<RouteFinder.Pick>, RouteFinder.Ranked<RouteFinder.Pick>, Map<String, List<String>>>, popKnown: Boolean, orsUsed: Boolean, partial: Boolean) =
            Output(input, r.first.picks, r.first.excluded, r.second.picks, r.second.excluded, night, autoNight, cloud?.roundToInt(), note,
                speed, if (input.expected != null) "your speed at each step's target, last 6 weeks" else pace?.second, popKnown, orsUsed, radius, partial, r.third, data, model, dayStart, rise, set,
                short.filter { !dark || RouteFinder.nightWhy(it.metrics(), false) == null }.sortedByDescending { it.availM }, dark, avoid)

        // first pass: trees and woods only, at the planned start
        for (p in found.picks) p.shadeAt = RouteShade.fraction(model, visits(p), input.startMs, p.join.lat, p.join.lon).first
        val first = ranking(false)
        // progressive: the picks show now; building shade, Strava and OpenRouteService fill in after
        if (onPicks != null) runCatching { onPicks(output(first, false, false, partial = true)) }.onFailure { DebugLog.error("routes: first picks", it) }
        val pre = first.first.picks.take(5)
        // buildings and trees in tight boxes around the top routes
        if (pre.isNotEmpty()) runCatching {
            val boxes = pre.map { it.bbox.pad(80.0).outward(3) }
            val key = "bld|" + boxes.joinToString(";") { it.key }
            val text = RouteStore.cacheGet(ctx, key) ?: if (allowNet) RouteApis.overpass(RouteReq.overpassBuildings(boxes), deadlineMs = 45_000L).also { RouteStore.cachePut(ctx, key, it) } else null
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
            val area = fits.map { it.bbox }.reduceOrNull { a, b -> a.union(b) }
            if (area != null) RouteApis.stravaSegments(ctx, area, pre.map { it.join })?.let { segs -> RouteFinder.popularity(fits, segs); popKnown = true }
        }.onFailure { DebugLog.error("routes: strava", it) }
        val ranked = ranking(popKnown)
        // OpenRouteService for the top three (optional): green and quiet on foot, driving-car
        var orsUsed = false
        if (allowNet && RouteKeys.has(ctx, RouteKeys.ORS)) for (p in ranked.first.picks.take(3)) runCatching {
            if (p.access.mode == RouteFinder.Mode.DOOR) return@runCatching
            val foot = p.access.mode != RouteFinder.Mode.DRIVE
            val d = RouteApis.ors(ctx, input.stay, p.join, foot) ?: return@runCatching
            if (foot && SafeAreas.crosses(avoid.areas, listOf(input.stay) + d.path + p.join)) return@runCatching   // keep our own way round
            orsUsed = true
            val min = when (p.access.mode) {
                RouteFinder.Mode.RUN -> RouteFinder.minutes(RouteFinder.Mode.RUN, d.meters, speed)
                else -> (d.seconds / 60).roundToInt().coerceAtLeast(1)
            }
            p.access = RouteFinder.Access(p.access.mode, min, d.meters, listOf(input.stay) + d.path + p.join)
        }.onFailure { DebugLog.error("routes: openrouteservice", it) }
        val out = output(ranked, popKnown, orsUsed, partial = false)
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

    /** "Run there 0.5 mi", "Walk 9 min", "Drive 9 min", "From the door". */
    fun accessText(a: RouteFinder.Access): String = when (a.mode) {
        RouteFinder.Mode.DOOR -> "From the door"
        RouteFinder.Mode.RUN -> "Run there ${RGeo.mi(a.meters)}"
        RouteFinder.Mode.WALK -> "Walk ${a.minutes} min"
        RouteFinder.Mode.DRIVE -> "Drive ${a.minutes} min"
    }

    fun shadePct(p: RouteFinder.Pick): Int? = p.shadeAt?.let { (it * 100).roundToInt() }

    fun tags(p: RouteFinder.Pick, o: Output?): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        o?.whenTags?.get(p.id)?.forEach { t -> out += t to if (t.startsWith("day only")) GymColors.WARN else if (t.contains("night")) RouteColors.PURPLE else GymColors.GOOD }
        val hr = o?.let { (it.startMin / 60) }
        shadePct(p)?.let { s -> if (o?.night != true) out += ("shade $s%" + (hr?.let { " @" + RGeo.hourWord(it) } ?: "")) to tone(s / 100.0) }
        p.water?.let { out += it to RouteColors.WATER }
        if (p.water == null && p.greenFrac >= 0.5) out += "nature" to GymColors.GOOD
        out += when (p.kind) {
            RouteFinder.Kind.LOOP -> ((if (p.reps > 1) "${p.reps} laps of " else "loop ") + RGeo.mi(p.availM)) to RouteColors.LINK
            RouteFinder.Kind.DOOR -> "out & back" to RouteColors.LINK
            RouteFinder.Kind.OUT_BACK -> (if (p.reps > 1) "${p.reps} × out & back" else "out & back") to RouteColors.LINK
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
        if (o != null && !o.night && !o.allTimes && o.otherPicks.any { it.id == p.id }) out += "night OK" to RouteColors.WATER
        return out
    }

    fun tone(f: Double) = when { f >= 0.6 -> GymColors.GOOD; f >= 0.35 -> GymColors.WARN; else -> GymColors.BAD }

    /** One line about the route. */
    fun describe(p: RouteFinder.Pick): String {
        val what = when {
            p.mainDoor -> "Lit main streets from where you stay"
            p.kind == RouteFinder.Kind.DOOR -> "Quiet streets from where you stay"
            p.water != null -> "Path along a ${p.water}"
            p.greenFrac >= 0.5 -> "Path through green"
            else -> "Path"
        }
        val surf = p.surface?.let { s -> when (s) { "asphalt", "paved", "concrete" -> "paved"; "gravel", "fine_gravel", "compacted", "dirt", "ground", "earth" -> "packed dirt / gravel"; else -> s.replace('_', ' ') } }
        val len = if (p.kind == RouteFinder.Kind.DOOR) null else if (p.kind == RouteFinder.Kind.LOOP) "${RGeo.mi(p.availM)} round" else "goes on for ${RGeo.mi(p.availM)}"
        return listOfNotNull(what, surf, len, if (p.kind == RouteFinder.Kind.LOOP) "a loop" else null).joinToString(" · ")
    }

    /** "60m → turn 3.4 mi (5.5 km)" for [min] minutes, or null without a pace. */
    fun fitText(p: RouteFinder.Pick, min: Int, speed: Double?): String? {
        val sp = speed ?: return null
        val t = RouteFinder.turnDistance(min, sp, if (p.runThere) p.access.meters else 0.0)
        if (t <= 0) return "${PlanCalc.dur(min)} → too short to get there"
        val loop = p.kind == RouteFinder.Kind.LOOP
        val s = if (p.kind == RouteFinder.Kind.DOOR && p.reps == 1) RouteFinder.Shape(1, t) else RouteFinder.shape(loop, p.availM, t)
        return "${PlanCalc.dur(min)} → " + when {
            s.reps > RouteFinder.MAX_REPS -> "path too short"
            loop -> "${s.reps} lap${if (s.reps == 1) "" else "s"}"
            s.reps > 1 -> "${s.reps} × out & back, turn at ${RGeo.miKm(s.outM)}"
            else -> "turn at ${RGeo.miKm(s.outM)}"
        }
    }

    /** "Once out and back · turn at 2.3 mi (3.7 km)", "3 times out and back · turn at 0.7 mi (1.1 km)", "2 laps of 1.9 mi (3.1 km)". */
    fun howText(p: RouteFinder.Pick): String = when {
        p.kind == RouteFinder.Kind.LOOP -> "${p.reps} lap${if (p.reps == 1) "" else "s"} of ${RGeo.miKm(p.availM)}"
        p.reps == 1 -> "Once out and back · turn at ${RGeo.miKm(p.outM)}"
        else -> "${p.reps} times out and back · turn at ${RGeo.miKm(p.outM)}"
    }

    /** "Just after rep 3 of 6": where the turn falls in a session with reps, for a route that goes once out and back. */
    fun turnWhere(p: RouteFinder.Pick, input: Input): String? = if (p.kind == RouteFinder.Kind.LOOP || p.reps != 1 || p.tooShort) null else input.expected?.let { ExpDist.turnText(it) }

    fun nicePct(p: RouteFinder.Pick): Int = (p.niceFrac * 100).roundToInt()

    /** "82% nice part" and "18% getting there and back"; the second is null when none of the run is spent on it. */
    fun splitText(p: RouteFinder.Pick): Pair<String, String?> {
        val n = nicePct(p)
        return when {
            p.mainDoor -> "All on main streets from your door" to null
            p.kind == RouteFinder.Kind.DOOR -> "All on quiet streets from your door" to null
            n < 100 -> "$n% nice part" to "${100 - n}% getting there and back"
            p.runThere -> "All of it on the path" to null
            else -> "All of the run on the path" to null
        }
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

    private fun speed0(o: Output) = o.speed != null

    fun summarize(o: Output): RouteStore.Summary {
        val briefs = o.picks.take(3).map { p ->
            val c = center(p)
            RouteStore.Brief(p.name, accessText(p.access), if (o.night) null else shadePct(p),
                tags(p, o).filter { !it.first.startsWith("shade") }.take(3).joinToString(" · ") { it.first }, c.lat, c.lon, zoom(p),
                (6..18).map { h -> p.shade?.sunHours?.get(h)?.let { (it * 100).roundToInt() } ?: -1 }, o.night,
                if (p.kind == RouteFinder.Kind.LOOP) "loop" else if (p.kind == RouteFinder.Kind.DOOR) "from the door" else "out & back",
                RouteStore.thin(p.trail.map { it.lat to it.lon }),
                if (p.access.mode == RouteFinder.Mode.DRIVE) emptyList() else RouteStore.thin(p.access.path.map { it.lat to it.lon }, 20), p.outM, p.reps,
                if (speed0(o) && p.kind != RouteFinder.Kind.DOOR) nicePct(p) else null)
        }
        val nightLine = if (!o.night && !o.allTimes) o.otherPicks.take(2).joinToString(" or ") { it.name }.ifBlank { null }?.let { "Dawn / night: $it" } else null
        return RouteStore.Summary(o.input.key, o.input.date, o.at, if (o.input.windowKnown) window(o) else null, o.startMin, o.night, briefs, shadeTip(o), nightLine, RouteInputs.startWord(o.input.stay))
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
