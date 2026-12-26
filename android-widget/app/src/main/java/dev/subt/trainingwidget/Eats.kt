package dev.subt.trainingwidget

import org.json.JSONObject
import java.util.Locale

/** A place to eat, or a gym: from your "Hikes" note (with a rating that was looked up) or from OpenStreetMap (no rating). */
data class Eat(
    val name: String, val area: String? = null,
    /** The town it stood under in the note. */
    val base: String = "", val tags: List<String> = emptyList(), val rating: Double? = null, val reviews: Int? = null,
    val gym: Boolean = false, val at: LL? = null, val hours: String? = null, val phone: String? = null, val osm: Boolean = false,
) {
    val id: String get() = (name + "|" + (area ?: "") + "|" + base).lowercase()
    fun has(w: String) = tags.any { it.contains(w, true) } || name.contains(w, true)
    /** What to search for on a map: the name, its area and its town. */
    val query: String get() = listOfNotNull(name, part, town?.takeIf { part == null || !it.substringBefore(',').trim().equals(part, true) } ?: town?.let { state }).joinToString(", ")
    private val part: String? get() = area?.takeIf { !it.equals("downtown", true) }
    private val town: String? get() = base.takeIf { it.isNotEmpty() && it != Hikes.HOME && !it.equals("On the road", true) }
    private val state: String? get() = town?.substringAfter(',', "")?.trim()?.ifEmpty { null }
    /** The town whose centre a "downtown" place has to be near, so another branch across town isn't taken for it. */
    val centreOf: String? get() = town?.takeIf { area.equals("downtown", true) }
    /** What to ask a map server, best first: an area can be a part of the town ("Old Town") or a town next to it ("Town D", with the state). */
    val searches: List<String> get() = listOfNotNull(part?.let { listOfNotNull(name, it, state).joinToString(", ") }, town?.let { "$name, $it" }, name.takeIf { part == null && town == null }).distinct()
}

/** Food near a hike, a town or you, and gyms on a trip. Pure. */
object Eats {
    /** What you feel like. [cuisine]: OpenStreetMap's words for it. */
    enum class Kind(val label: String, val radiusM: Int) {
        INDIAN("Indian", 16_000), KIDS("Kid-friendly", 5_000), VEG("Vegetarian", 10_000), ANY("Any", 3_000), COFFEE("Coffee", 5_000);
        fun ok(e: Eat): Boolean = when (this) {
            INDIAN -> INDIAN_WORDS.any { e.has(it) }
            KIDS -> listOf("kid", "family", "high chair", "play area", "pizza", "burger", "pancake", "ice cream").any { e.has(it) }
            VEG -> e.has("vegetarian") || e.has("vegan")
            ANY -> !e.coffee
            COFFEE -> e.coffee
        }
    }
    private val Eat.coffee: Boolean get() = has("coffee") || has("café") || has("cafe")
    private val INDIAN_WORDS = listOf("indian", "pakistani", "bangladeshi", "nepal", "sri lankan", "dosa", "tandoor")
    enum class Sort(val label: String) { RATED("Best rated"), NEAR("Closest") }

    // ================================================================ the note

    private val HEAD = Regex("""^(food|gyms?)\s*(\(.*\))?\s*:?$""", RegexOption.IGNORE_CASE)
    private val RATED = Regex("""\b([0-5]\.\d)(?:\s*(?:from|\()\s*(?:about\s*)?([\d,]*\d)(?:\s*reviews?)?\)?)?""", RegexOption.IGNORE_CASE)

    /** "Food (Yelp ratings, …)" or "Gyms" opens a list in the note: true for gyms, null when [l] is something else. */
    fun heading(l: String): Boolean? = HEAD.find(l.trim())?.let { it.groupValues[1].startsWith("gym", true) }

    /** "Curry House A, Old Town: Indian, vegetarian, 4.5 from about 1,200 reviews" (the rating is optional). Null when it isn't one. */
    fun line(l: String, base: String, gym: Boolean): Eat? {
        val t = l.trim().removePrefix("- ").trim()
        val cut = t.indexOf(": ").takeIf { it > 0 } ?: return null
        val head = t.take(cut).trim(); var rest = t.drop(cut + 2)
        val name = head.substringBefore(", ").trim().takeIf { it.any { c -> c.isLetter() } } ?: return null
        val r = if (gym) null else RATED.find(rest)
        if (r != null) rest = rest.removeRange(r.range)
        val tags = rest.split(Regex(""",\s+|;\s*""")).map { it.trim(' ', ',', '.', ';') }.filter { it.isNotEmpty() }
        return Eat(name, head.substringAfter(", ", "").trim().ifEmpty { null }, base, tags, r?.groupValues?.get(1)?.toDoubleOrNull(), r?.groupValues?.get(2)?.replace(",", "")?.toIntOrNull(), gym)
    }

    /** The place a hike's "eat: Curry House A Old Town (Indian 4.5)" means: the one listed in the note, else what the words say. */
    fun forHike(h: Hike, all: List<Eat>): Eat? {
        val t = h.eat ?: return null
        val low = t.lowercase()
        val hits = all.filter { !it.gym && low.startsWith(it.name.lowercase()) }
        hits.sortedWith(compareByDescending<Eat> { it.area != null && low.contains(it.area.lowercase()) }.thenByDescending { it.base.equals(h.base, true) }.thenByDescending { it.name.length }).firstOrNull()?.let { return it }
        val inside = Regex("""\(([^)]*)\)\s*$""").find(t)?.groupValues?.get(1).orEmpty()
        val r = Regex("""\b[0-5]\.\d\b""").find(inside)?.value
        return Eat(t.substringBefore(" (").trim(), null, h.base, listOf(inside.replace(r ?: "", "").trim(' ', ',')).filter { it.isNotEmpty() }, r?.toDoubleOrNull())
    }

    fun forTown(all: List<Eat>, town: String, gym: Boolean): List<Eat> {
        fun key(s: String) = s.substringBefore(',').trim().lowercase()
        return all.filter { it.gym == gym && key(it.base) == key(town) }
    }

    // ================================================================ OpenStreetMap

    fun query(k: Kind, at: LL): String {
        val a = "around:${k.radiusM},${RGeo.fmt3(at.lat)},${RGeo.fmt3(at.lon)}"
        val eat = "[\"amenity\"~\"^(restaurant|fast_food|cafe|food_court)$\"][\"name\"]"
        val q = when (k) {
            Kind.INDIAN -> "nwr$eat[\"cuisine\"~\"(^|;) ?(indian|south_indian|north_indian|pakistani|bangladeshi|nepalese|nepali|sri_lankan)\"]($a);"
            Kind.VEG -> "nwr$eat[\"diet:vegetarian\"~\"^(yes|only)$\"]($a);nwr$eat[\"diet:vegan\"~\"^(yes|only)$\"]($a);nwr$eat[\"cuisine\"~\"vegetarian|vegan\"]($a);"
            Kind.KIDS -> "nwr$eat[\"highchair\"~\"^(yes|[1-9])\"]($a);nwr$eat[\"kids_area\"=\"yes\"]($a);nwr$eat[\"cuisine\"~\"pizza|burger|pancake\"]($a);"
            Kind.COFFEE -> "nwr[\"amenity\"=\"cafe\"][\"name\"]($a);"
            Kind.ANY -> "nwr[\"amenity\"=\"restaurant\"][\"name\"]($a);"
        }
        return "[out:json][timeout:${RouteReq.OVERPASS_TIMEOUT_S}];($q);out tags center 400;"
    }

    private val WORD = mapOf("coffee_shop" to "coffee", "ice_cream" to "ice cream")

    /** The answer as places, nearest first, each name once per spot. */
    fun parse(json: String, at: LL): List<Eat> {
        val a = JSONObject(json).optJSONArray("elements") ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            val t = o.optJSONObject("tags") ?: return@mapNotNull null
            val c = o.optJSONObject("center") ?: o
            val n = t.optString("name").trim()
            if (n.isEmpty() || !c.has("lat") || !c.has("lon")) return@mapNotNull null
            val tags = ArrayList<String>()
            t.optString("cuisine").split(';').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.take(3).forEach { tags += (WORD[it] ?: it.replace('_', ' ')).let { w -> if (w.endsWith("indian")) w.split(' ').joinToString(" ") { x -> x.replaceFirstChar { c0 -> c0.titlecase(Locale.US) } } else w } }
            if (t.optString("amenity") == "cafe" && tags.none { it == "coffee" }) tags += "café"
            fun yes(k: String) = t.optString(k).let { it == "yes" || it == "only" }
            if (yes("diet:vegetarian") && tags.none { it == "vegetarian" }) tags += "vegetarian" else if (yes("diet:vegan") && tags.none { it == "vegan" }) tags += "vegan"
            if (t.optString("highchair").let { it.isNotEmpty() && it != "no" && it != "0" }) tags += "high chairs"
            if (yes("kids_area")) tags += "play area"
            Eat(n, tags = tags.distinct(), at = LL(c.getDouble("lat"), c.getDouble("lon")), osm = true,
                hours = t.optString("opening_hours").trim().takeIf { it.isNotEmpty() && it.length <= 60 }, phone = (t.optString("phone").ifEmpty { t.optString("contact:phone") }).substringBefore(';').trim().ifEmpty { null })
        }.sortedBy { RGeo.dist(at.lat, at.lon, it.at!!.lat, it.at.lon) }.distinctBy { it.name.lowercase() + RGeo.fmt3(it.at!!.lat) + RGeo.fmt3(it.at.lon) }
    }

    /** Whether a map server's answer ("Curry House A Restaurant, 1, Some Street, …") is the place asked for, not one with a similar name. */
    fun named(name: String, label: String): Boolean = same(Eat(name), Eat(label.substringBefore(',')))

    /** The same place in the note and on the map: the names are one another's start ("Curry House A" and "Curry House A Restaurant"). */
    fun same(a: Eat, b: Eat): Boolean {
        fun k(s: String) = s.lowercase().filter { it.isLetterOrDigit() }
        val x = k(a.name); val y = k(b.name)
        return x.isNotEmpty() && y.isNotEmpty() && (x.startsWith(y) || y.startsWith(x)) && (a.at == null || b.at == null || RGeo.dist(a.at.lat, a.at.lon, b.at.lat, b.at.lon) < 800)
    }

    // ================================================================ order and words

    /** A place with the drive to it from where you look ([drive] null: not found on the map yet). */
    class Near(val eat: Eat, val drive: HikeDrive?)

    fun near(l: List<Eat>, from: LL): List<Near> = l.map { e -> Near(e, e.at?.let { Hikes.about(from, it) }) }

    fun sort(l: List<Near>, s: Sort): List<Near> = when (s) {
        // a good place next door beats a slightly better one far away: 0.1 of a star for every 5 minutes
        Sort.RATED -> l.sortedWith(compareByDescending<Near> { it.eat.rating != null }.thenByDescending { (it.eat.rating ?: 0.0) - (it.drive?.minutes ?: 40) / 50.0 })
        Sort.NEAR -> l.sortedBy { it.drive?.meters ?: 1e9 }
    }

    /** The one to show on a hike: the note's pick, else the nearest that fits [k] within 25 minutes. */
    fun best(pick: Near?, near: List<Near>, k: Kind): Near? = pick ?: near.filter { k.ok(it.eat) && (it.drive?.minutes ?: 99) <= 25 }.minByOrNull { it.drive!!.meters }

    /** "Curry House A ★ 4.6 · about 6 min". */
    fun short(n: Near): String = n.eat.name + (n.eat.rating?.let { " ★ $it" } ?: "") + (n.drive?.let { " · ${if (it.about) "about " else ""}${Hikes.dur(it.minutes)}" } ?: "")
    /** "Indian · vegetarian · about 1,200 reviews · hours on the map: …". */
    fun facts(e: Eat): String = (listOfNotNull(e.area) + e.tags.map { it } + listOfNotNull(e.reviews?.let { "about ${Hikes.fmt(it)} reviews" }, e.hours?.let { "hours on the map: $it" })).joinToString(" · ")

    // ================================================================ did it, and your rating

    /** A hike you did. [act]: its activity in intervals.icu, or null when you marked it yourself. [off]: you said it wasn't this one. */
    data class Did(val hikeId: String, val name: String, val date: java.time.LocalDate, val act: String? = null, val stars: Int = 0, val kids: Boolean = false, val again: Boolean = false, val off: Boolean = false,
                   /** The note this app made for the rating, when no activity is linked. */
                   val note: Long? = null) {
        fun toJson(): JSONObject = JSONObject().put("i", hikeId).put("n", name).put("d", date.toString()).putOpt("a", act).put("s", stars).put("k", kids).put("g", again).put("o", off).putOpt("t", note)
        val rated: Boolean get() = stars > 0 || kids || again
        companion object {
            fun fromJson(o: JSONObject): Did? = runCatching { Did(o.getString("i"), o.getString("n"), java.time.LocalDate.parse(o.getString("d")), o.optString("a").ifEmpty { null }, o.optInt("s"), o.optBoolean("k"), o.optBoolean("g"), o.optBoolean("o"), o.optLong("t").takeIf { it > 0 }) }.getOrNull()
        }
    }

    fun stars(n: Int): String = "★".repeat(n.coerceIn(0, 5)) + "☆".repeat(5 - n.coerceIn(0, 5))
    const val RATE_HEAD = "Hike rating:"
    /** "Hike rating: ★★★★☆ · Kids liked it · Would do again". */
    fun rateLine(d: Did): String = RATE_HEAD + " " + listOfNotNull(stars(d.stars).takeIf { d.stars > 0 }, "Kids liked it".takeIf { d.kids }, "Would do again".takeIf { d.again }).joinToString(" · ")
    /** [text] with the rating's line added at the end, or put in place of an earlier one; the rest stays as it is. */
    fun withRating(text: String?, d: Did): String {
        val l = text.orEmpty().lines().toMutableList()
        val i = l.indexOfFirst { it.trim().startsWith(RATE_HEAD) }
        if (i >= 0) { l[i] = rateLine(d); return l.joinToString("\n") }
        return if (text.isNullOrBlank()) rateLine(d) else text.trimEnd() + "\n\n" + rateLine(d)
    }

    /** A recorded hike: some points along its track. */
    class Track(val act: String, val date: java.time.LocalDate, val pts: List<LL>)

    /** Which hike a recorded one was: the listed start that lies closest to its track, within [withinM]. */
    fun match(t: Track, starts: List<Pair<Hike, LL>>, withinM: Double = 800.0): Hike? = starts.mapNotNull { (h, s) ->
        t.pts.minOfOrNull { RGeo.dist(s.lat, s.lon, it.lat, it.lon) }?.takeIf { it <= withinM }?.let { h to it }
    }.minByOrNull { it.second }?.first

    /** Your marks and ratings with the recorded hikes added: a newer recording updates the date, and what you switched off stays off for that recording. */
    fun merge(mine: List<Did>, found: List<Pair<Hike, Track>>): List<Did> {
        val out = LinkedHashMap<String, Did>()
        for (d in mine) out[d.hikeId] = d
        for ((h, t) in found.sortedBy { it.second.date }) {
            val was = out[h.id]
            out[h.id] = when {
                was == null -> Did(h.id, h.name, t.date, t.act)
                was.act == t.act -> was
                was.off && !t.date.isAfter(was.date) -> was
                was.act == null && !was.off && was.date == t.date -> was.copy(act = t.act)
                t.date.isAfter(was.date) -> was.copy(date = t.date, act = t.act, off = false)
                else -> was
            }
        }
        return out.values.toList()
    }
}
