package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

/** Your hikes on this phone: the last "Hikes" note, saved hikes and plans, the rule for a long drive, filters, and when Today shows them. */
object HikeStore {
    private fun sp(ctx: Context) = ctx.getSharedPreferences("hikes", Context.MODE_PRIVATE)
    private const val K_NOTE = "note_text"
    private const val K_AT = "note_at"

    // ---------------------------------------------------------------- the note (read-only on intervals.icu)

    /** Every "Hikes" note, newest first, kept apart by [SEP]; a hike in a newer note replaces the same one in an older note. */
    private const val SEP = "\n\u0001\n"

    fun note(ctx: Context): Hikes.Note {
        val n = (sp(ctx).getString(K_NOTE, null) ?: return Hikes.Note(emptyList(), emptyList(), null, 0)).split(SEP).map { Hikes.parse(it) }
        return Hikes.Note(n.flatMap { it.hikes }.distinctBy { it.id }, n.flatMap { it.today }, n.mapNotNull { it.updated }.maxOrNull(), n.sumOf { it.unread }, n.flatMap { it.places }.distinctBy { it.id })
    }

    /** Changes when the note or the rule does, so lists kept in memory are made again. */
    fun version(ctx: Context): Int = listOf(sp(ctx).getString(K_NOTE, null), sp(ctx).getString("tiers", null)).hashCode()

    fun saveNotes(ctx: Context, newestFirst: List<String>) = sp(ctx).edit().putString(K_NOTE, newestFirst.joinToString(SEP)).apply()

    /** Reads the notes named "Hikes" at most every 3 hours (10 minutes on a trip), as the trip note is. A failed read keeps the last one. */
    fun sync(ctx: Context, creds: Credentials, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val gap = if (TravelStore.isTravelling(ctx)) 10 * 60_000L else 3 * 3600_000L
        if (!force && now - sp(ctx).getLong(K_AT, 0L) in 0 until gap) return
        val today = LocalDate.now()
        val notes = IcuApi(creds).fetchItineraryNotes(today.minusDays(60), today.plusDays(365), Hikes.NOTE_NAME)
        saveNotes(ctx, notes.reversed().map { it.text })
        sp(ctx).edit().putLong(K_AT, now).apply()
        DebugLog.decision(ctx, "hikes: ${notes.size} note(s) read, ${note(ctx).hikes.size} hikes")
    }

    // ---------------------------------------------------------------- saved hikes and plans

    private fun <T> read(ctx: Context, k: String, f: (JSONObject) -> T?): List<T> = runCatching {
        val a = JSONArray(sp(ctx).getString(k, "[]")); (0 until a.length()).mapNotNull { f(a.getJSONObject(it)) }
    }.getOrDefault(emptyList())
    private fun write(ctx: Context, k: String, l: List<JSONObject>) = sp(ctx).edit().putString(k, JSONArray(l).toString()).apply()

    fun saved(ctx: Context): List<Hike> = read(ctx, "saved") { Hike.fromJson(it) }
    fun isSaved(ctx: Context, h: Hike) = saved(ctx).any { it.id == h.id }
    fun setSaved(ctx: Context, h: Hike, on: Boolean) = write(ctx, "saved", (saved(ctx).filter { it.id != h.id } + (if (on) listOf(h) else emptyList())).map { it.toJson() })

    fun plans(ctx: Context): List<Hikes.Plan> = read(ctx, "plans") { Hikes.Plan.fromJson(it) }.sortedWith(compareBy({ it.date }, { it.start }))
    /** One plan per hike and day: saving it again replaces it. */
    fun savePlan(ctx: Context, p: Hikes.Plan) = write(ctx, "plans", (plans(ctx).filter { !(it.hikeId == p.hikeId && it.date == p.date) } + p).map { it.toJson() })
    fun removePlan(ctx: Context, p: Hikes.Plan) = write(ctx, "plans", plans(ctx).filter { !(it.hikeId == p.hikeId && it.date == p.date) }.map { it.toJson() })

    // ---------------------------------------------------------------- settings

    fun tiers(ctx: Context): List<Hikes.Tier> = Hikes.tiersFrom(sp(ctx).getString("tiers", null))
    fun setTiers(ctx: Context, t: List<Hikes.Tier>) = sp(ctx).edit().putString("tiers", Hikes.tiersToText(t)).apply()

    fun filters(ctx: Context): Set<Hikes.Filter> = sp(ctx).getString("filters", "")!!.split(',').mapNotNull { n -> Hikes.Filter.entries.firstOrNull { it.name == n } }.toSet()
    fun setFilters(ctx: Context, f: Set<Hikes.Filter>) = sp(ctx).edit().putString("filters", f.joinToString(",") { it.name }).apply()
    fun sort(ctx: Context): Hikes.Sort = Hikes.Sort.entries.firstOrNull { it.name == sp(ctx).getString("sort", null) } ?: Hikes.Sort.WORTH
    fun setSort(ctx: Context, s: Hikes.Sort) = sp(ctx).edit().putString("sort", s.name).apply()

    /** The extra time with kids you last chose, minutes. */
    fun extra(ctx: Context): Int = sp(ctx).getInt("extra", 30)
    fun setExtra(ctx: Context, m: Int) = sp(ctx).edit().putInt("extra", m).apply()

    /** What you usually eat: a hike's food shows this kind first. */
    fun food(ctx: Context): Eats.Kind = Eats.Kind.entries.firstOrNull { it.name == sp(ctx).getString("food", null) } ?: Eats.Kind.INDIAN
    fun setFood(ctx: Context, k: Eats.Kind) = sp(ctx).edit().putString("food", k.name).apply()
    fun foodSort(ctx: Context): Eats.Sort = Eats.Sort.entries.firstOrNull { it.name == sp(ctx).getString("food_sort", null) } ?: Eats.Sort.RATED
    fun setFoodSort(ctx: Context, s: Eats.Sort) = sp(ctx).edit().putString("food_sort", s.name).apply()

    fun todayRule(ctx: Context): Hikes.TodayRule = Hikes.TodayRule(sp(ctx).getBoolean("today_trip", true), sp(ctx).getBoolean("today_every", false),
        sp(ctx).getString("today_once", "")!!.split(',').mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.toSet(), note(ctx).today)
    fun setTrip(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("today_trip", on).apply()
    fun setEvery(ctx: Context, on: Boolean) = sp(ctx).edit().putBoolean("today_every", on).apply()
    fun setOnce(ctx: Context, saturday: LocalDate, on: Boolean) {
        val now = todayRule(ctx).once.filter { it.isAfter(LocalDate.now().minusDays(8)) }.toSet()
        sp(ctx).edit().putString("today_once", (if (on) now + saturday else now - saturday).joinToString(",")).apply()
    }

    fun onToday(ctx: Context, today: LocalDate = LocalDate.now()): Boolean = runCatching { Hikes.onToday(todayRule(ctx), today, TravelStore.isTravellingForUi(ctx, today)) }.getOrDefault(false)
}

/** Where hikes are looked for: home, a trip stop, where you are, or another place. [exact] false: only about there. */
class HikeBase(val name: String, val at: LL, val exact: Boolean, val from: LocalDate? = null, val to: LocalDate? = null, val home: Boolean = false,
               /** The town's own time zone from the trip, when known; its sunset, shade and weather hours use it. */
               val zoneId: String? = null) {
    val zone: ZoneId get() = zoneId?.let { runCatching { ZoneId.of(it) }.getOrNull() } ?: ZoneId.systemDefault()
    val word: String get() = if (home) "home" else name
}

/**
 * Finds where each hike starts, how far it is by car, the weather, places for kids and shade. Read-only everywhere. The map servers get a
 * hike's name and town (public places) or coordinates rounded to 3 decimals; nothing here is logged.
 */
object HikeFinder {
    /** A place found by name counts only this near the town. */
    private const val MAX_FIND_M = 260_000.0
    private const val OSM_RADIUS_M = 40_000
    private const val ORS_MAX = 20
    private const val WX_MS = 3 * 3600_000L

    class Found(val items: List<Hikes.Item>, val updated: LocalDate?, val rated: Boolean, val error: String?)

    fun home(ctx: Context): HikeBase? {
        val s = RwStore.loadHome(ctx)
        val la = s.lat ?: return null; val lo = s.lon ?: return null
        return HikeBase(Hikes.HOME, LL(la, lo), false, home = true)
    }

    fun stop(ctx: Context, s: Travel.Stop): HikeBase? {
        val town = Travel.splitCity(s.city).first
        runCatching { Stays.forStop(ctx, s, s.from) }.getOrNull()?.let { return HikeBase(town, it.ll, true, s.from, s.to, zoneId = s.zone) }
        val la = s.lat ?: return null; val lo = s.lon ?: return null
        return HikeBase(town, LL(la, lo), false, s.from, s.to, zoneId = s.zone)
    }

    /** The trip's stops from today on, in order. */
    fun stops(ctx: Context): List<HikeBase> = runCatching { TravelStore.trip(ctx) }.getOrNull()?.stops.orEmpty().filter { !it.to.isBefore(LocalDate.now()) }.mapNotNull { stop(ctx, it) }

    /** Where you are on [d]: the trip's stop that day, else home. */
    fun baseOn(ctx: Context, d: LocalDate): HikeBase? = runCatching { TravelStore.stopFor(ctx, d) }.getOrNull()?.let { stop(ctx, it) } ?: home(ctx)

    // ---------------------------------------------------------------- where it starts, and the drive

    /** The start on the map: given in the note, else found by the hike's name and town. The second is true when it was only found by its town's or park's name. */
    fun locate(ctx: Context, h: Hike, near: LL?, net: Boolean): Pair<LL, Boolean>? {
        h.start?.let { return it to false }
        val area = h.where ?: h.base.takeIf { it != Hikes.HOME } ?: return null
        val key = "hikeloc|${h.name}|$area".lowercase()
        RouteStore.cacheGet(ctx, key)?.let { t ->
            val p = t.split(',')
            val la = p.getOrNull(0)?.toDoubleOrNull(); val lo = p.getOrNull(1)?.toDoubleOrNull()
            return if (la != null && lo != null) LL(la, lo) to (p.getOrNull(2) == "1") else null
        }
        if (!net || Net.offline) return null
        fun ok(l: List<LocPrompt.Place>) = l.firstOrNull { near == null || RGeo.dist(near.lat, near.lon, it.lat, it.lon) <= MAX_FIND_M }
        val byName = "${h.name}, $area"
        val a = ok(StaySearch.osm(byName)) ?: ok(StaySearch.phone(ctx, byName))
        val b = if (a == null) ok(StaySearch.phone(ctx, area)) ?: ok(StaySearch.osm(area)) else null
        val p = a ?: b
        // "not found" is remembered too, so a refresh doesn't ask again
        RouteStore.cachePut(ctx, key, if (p == null) "-" else "${p.lat},${p.lon},${if (a == null) 1 else 0}")
        return p?.let { LL(it.lat, it.lon) to (a == null) }
    }

    /** By road with your OpenRouteService key, else about, from the straight line. */
    fun drive(ctx: Context, from: LL, to: LL, net: Boolean): HikeDrive {
        val d = runCatching { RouteApis.ors(ctx, from, to, false, net && !Net.offline) }.getOrNull()
        return if (d != null && d.seconds > 0) HikeDrive(d.meters, (d.seconds / 60).toInt().coerceAtLeast(1), false) else Hikes.about(from, to)
    }

    /**
     * The hikes for [b]. [net] false: only what this phone already has (quick, for drawing). Hikes of the note for this town, or whose start
     * is within the drive; with none of those, named hiking trails on OpenStreetMap, without ratings.
     */
    fun load(ctx: Context, b: HikeBase, net: Boolean): Found {
        val note = HikeStore.note(ctx); val tiers = HikeStore.tiers(ctx)
        val own = Hikes.forBase(note.hikes, b.name).map { it.id }.toSet()
        var error: String? = null
        class P(val h: Hike, val at: LL?, val approx: Boolean, val quick: HikeDrive?)
        val near = note.hikes.mapNotNull { h ->
            val at = locate(ctx, h, b.at, net && h.id in own)
            val q = at?.let { Hikes.about(b.at, it.first) }
            if (h.id in own || (q != null && q.minutes <= Hikes.MAX_DRIVE_MIN)) P(h, at?.first, at?.second == true, q) else null
        }.sortedBy { it.quick?.minutes ?: 9999 }
        var items = near.mapIndexed { i, p ->
            val d = p.at?.let { if (i < ORS_MAX) drive(ctx, b.at, it, net) else p.quick }
            Hikes.Item(p.h, p.at, d, d != null && Hikes.worth(p.h, d, tiers), p.approx)
        }
        if (items.isEmpty()) {
            val key = "hikeosm|${RGeo.fmt3(b.at.lat)}|${RGeo.fmt3(b.at.lon)}"
            val text = RouteStore.cacheGet(ctx, key) ?: if (!net || Net.offline) null else runCatching { RouteApis.overpass(Hikes.trailsQuery(b.at, OSM_RADIUS_M)).also { RouteStore.cachePut(ctx, key, it) } }
                .onFailure { error = ErrText.plain(it) }.getOrNull()
            if (text != null) items = runCatching { Hikes.parseTrails(text, b.name) }.getOrDefault(emptyList()).map { h -> Hikes.Item(h, h.start, Hikes.about(b.at, h.start!!), false, true) }
                .sortedBy { it.drive!!.minutes }.take(40)
        }
        return Found(items, note.updated, items.any { it.hike.rating != null }, error)
    }

    /** Hikes between two stops, from the note's hikes whose start is known. */
    fun between(ctx: Context, a: HikeBase, b: HikeBase): List<Hikes.Stop> =
        Hikes.onTheWay(a.at, b.at, HikeStore.note(ctx).hikes.mapNotNull { h -> locate(ctx, h, a.at, false)?.let { h to it.first } })

    // ---------------------------------------------------------------- weather

    /** The forecast's hours for a place (rounded to about 1 km), from this phone unless [net]. */
    fun hours(ctx: Context, at: LL, net: Boolean): List<Weather.Combined> {
        val la = LocRules.round2(at.lat); val lo = LocRules.round2(at.lon)
        val key = "hikewx|$la|$lo"
        val body = RouteStore.cacheGet(ctx, key, WX_MS) ?: if (!net || Net.offline) null else WeatherApi.omBody(la, lo)?.also { RouteStore.cachePut(ctx, key, it) }
        return body?.let { runCatching { Weather.combine(Weather.parseOpenMeteo(it)!!.models) }.getOrNull() }.orEmpty()
    }

    fun sunset(d: LocalDate, at: LL, zone: ZoneId = ZoneId.systemDefault()): Int? {
        val t0 = d.atStartOfDay(zone).toInstant().toEpochMilli()
        return SolarPos.riseSet(t0, at.lat, at.lon)?.second?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalTime().let { t -> t.hour * 60 + t.minute } }
    }

    /** The day's weather and the run intervals.icu has planned for it. */
    fun day(ctx: Context, d: LocalDate, at: LL, h: List<Weather.Combined>, zone: ZoneId = ZoneId.systemDefault()): Hikes.DayWx {
        val r = runCatching { Weather.runOf(RunWindows.weekRuns(ctx), d.toString()) }.getOrNull()?.takeIf { it.planned && it.minutes > 0 }
        return Hikes.dayWx(d, h, zone, sunset(d, at, zone), r?.minutes ?: 0, r?.name)
    }

    // ---------------------------------------------------------------- places for kids, shade, toilets and water

    /** Null when it isn't on this phone yet (and [net] is off). Throws when the map servers don't answer. */
    fun pair(ctx: Context, at: LL, net: Boolean): List<Hikes.Fun>? {
        val key = "hikefun|${RGeo.fmt3(at.lat)}|${RGeo.fmt3(at.lon)}"
        val t = RouteStore.cacheGet(ctx, key) ?: if (!net || Net.offline) return null else RouteApis.overpass(Hikes.funQuery(at)).also { RouteStore.cachePut(ctx, key, it) }
        return Hikes.parseFun(t, at)
    }

    /** [byHour]: how much of the trails near the start is in the shade at each hour; empty when no trees or buildings are mapped. */
    class Around(val byHour: Map<Int, Double>, val named: Boolean, val toilets: Boolean, val water: Boolean)

    fun around(ctx: Context, h: Hike, at: LL, date: LocalDate, net: Boolean, zone: ZoneId = ZoneId.systemDefault()): Around? {
        val box = RGeo.BBox.around(at.lat, at.lon, 1100.0).outward(3)
        val key = "rmap|" + box.key
        val t = RouteStore.cacheGet(ctx, key) ?: if (!net || Net.offline) return null else RouteApis.overpass(RouteMapReq.query(box)).also { RouteStore.cachePut(ctx, key, it) }
        return shade(RouteApis.parse(t), h.name, at, date, zone)
    }

    /** The map round the start, from what [around] keeps on the phone; null when it isn't there yet. */
    fun ground(ctx: Context, h: Hike, at: LL): HikeGround? =
        RouteStore.cacheGet(ctx, "rmap|" + RGeo.BBox.around(at.lat, at.lon, 1100.0).outward(3).key)?.let { HikeGround(RouteApis.parse(it), at, h.name) }

    /** Pure: the trails with the hike's name when there are any, else every trail within about 0.6 mi of the start. */
    fun shade(d: Osm.Data, name: String, at: LL, date: LocalDate, zone: ZoneId): Around {
        val proj = RGeo.Proj(at.lat, at.lon)
        val m = ShadeModel(proj)
        for (a in d.areas) for ((la, lo) in a.rings) {
            val xs = DoubleArray(lo.size) { proj.x(lo[it]) }; val ys = DoubleArray(la.size) { proj.y(la[it]) }
            when (Osm.kind(a)) { Osm.Kind.WOOD -> m.addWood(xs, ys); Osm.Kind.BUILDING -> m.addBuilding(xs, ys, Osm.buildingHeight(a.tags)); else -> {} }
        }
        for (w in d.ways) if (w.tags["natural"] == "tree_row") m.addTreeRow(DoubleArray(w.lon.size) { proj.x(w.lon[it]) }, DoubleArray(w.lat.size) { proj.y(w.lat[it]) })
        for (n in d.nodes) if (n.tags["natural"] == "tree") m.addTree(proj.x(n.lon), proj.y(n.lat))
        val trails = d.ways.filter { Osm.isTrail(it) }
        val own = HikeGround.own(d, name)
        val pts = (own.ifEmpty { trails }).flatMap { w -> RouteShade.resample(w.lat.indices.map { proj.x(w.lon[it]) to proj.y(w.lat[it]) }, 40.0).map { it.first to it.second } }
            .let { l -> if (l.size > 500) l.filterIndexed { i, _ -> i % (l.size / 500 + 1) == 0 } else l }
        val mapped = m.woods.isNotEmpty() || m.trees.isNotEmpty() || m.rows.isNotEmpty() || m.buildings.isNotEmpty()
        val hours = LinkedHashMap<Int, Double>()
        if (mapped && pts.isNotEmpty()) for (hr in 6..18) {
            val sun = SolarPos.at(date.atTime(hr, 30).atZone(zone).toInstant().toEpochMilli(), at.lat, at.lon)
            if (sun.elevation > 0) hours[hr] = pts.count { m.shaded(it.first, it.second, sun.azimuth, sun.elevation) } / pts.size.toDouble()
        }
        fun near(k: String) = d.nodes.any { it.tags["amenity"] == k && RGeo.dist(at.lat, at.lon, it.lat, it.lon) < 400 }
        return Around(hours, own.isNotEmpty(), near("toilets"), near("drinking_water"))
    }
}
