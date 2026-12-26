package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Finds places to eat and gyms: the ones in your "Hikes" note, put on the map by name, and more from OpenStreetMap. The map servers get a
 * place's name and town (public places) or coordinates rounded to 3 decimals; nothing is logged.
 */
object EatFinder {
    private const val MAX_FIND_M = 150_000.0

    /** "Downtown" is this near the town's centre. */
    private const val DOWNTOWN_M = 3_200.0

    /** Where a place of the note is; remembered on this phone, "not found" too. Null: not known (yet). */
    fun locate(ctx: Context, e: Eat, near: LL?, net: Boolean): LL? {
        e.at?.let { return it }
        val key = "eatloc|${e.query}".lowercase()
        RouteStore.cacheGet(ctx, key)?.let { t -> return t.split(',').let { p -> val la = p.getOrNull(0)?.toDoubleOrNull(); val lo = p.getOrNull(1)?.toDoubleOrNull(); if (la != null && lo != null) LL(la, lo) else null } }
        if (!net || Net.offline) return null
        val centre = e.centreOf?.let { t -> centre(ctx, t) ?: return null }
        fun ok(l: List<LocPrompt.Place>) = l.firstOrNull { p -> (near == null || RGeo.dist(near.lat, near.lon, p.lat, p.lon) <= MAX_FIND_M) && (centre == null || RGeo.dist(centre.lat, centre.lon, p.lat, p.lon) <= DOWNTOWN_M) }
        // the phone's own search answers with the town when it doesn't know a place: only a street address with a number counts
        val p = e.searches.firstNotNullOfOrNull { ok(StaySearch.osm(it).filter { p -> Eats.named(e.name, p.label) }) } ?: e.searches.firstNotNullOfOrNull { q -> ok(StaySearch.phone(ctx, q).filter { it.label.firstOrNull()?.isDigit() == true }) }
        RouteStore.cachePut(ctx, key, if (p == null) "-" else "${p.lat},${p.lon}")
        return p?.let { LL(it.lat, it.lon) }
    }

    private fun centre(ctx: Context, town: String): LL? {
        val key = "towncentre|$town".lowercase()
        RouteStore.cacheGet(ctx, key)?.split(',')?.let { p -> val la = p.getOrNull(0)?.toDoubleOrNull(); val lo = p.getOrNull(1)?.toDoubleOrNull(); if (la != null && lo != null) return LL(la, lo) }
        val p = StaySearch.osm(town).firstOrNull() ?: return null
        RouteStore.cachePut(ctx, key, "${p.lat},${p.lon}")
        return LL(p.lat, p.lon)
    }

    fun placed(ctx: Context, l: List<Eat>, from: LL, net: Boolean): List<Eats.Near> = Eats.near(l.map { e -> locate(ctx, e, from, net)?.let { e.copy(at = it) } ?: e }, from)

    /** OpenStreetMap's places of one kind around [at]; null when they aren't on this phone yet and [net] is off. Throws when the map doesn't answer. */
    fun onMap(ctx: Context, at: LL, k: Eats.Kind, net: Boolean): List<Eats.Near>? {
        val key = "eatosm|${k.name}|${RGeo.fmt3(at.lat)}|${RGeo.fmt3(at.lon)}"
        val t = RouteStore.cacheGet(ctx, key) ?: if (!net || Net.offline) return null else RouteApis.overpass(Eats.query(k, at)).also { RouteStore.cachePut(ctx, key, it) }
        return Eats.near(Eats.parse(t, at), at)
    }

    /** The place the note names for a hike, with the drive from where the hike starts. [places]: the note's, read once by the caller. */
    fun forHike(ctx: Context, i: Hikes.Item, places: List<Eat>, net: Boolean = false): Eats.Near? {
        val e = Eats.forHike(i.hike, places) ?: return null
        val from = i.start?.takeIf { !i.approx } ?: return Eats.Near(e, null)
        return placed(ctx, listOf(e), from, net).first()
    }

    /** For one hike: the note's pick first, then other places of [k] near it, nearest first. Null: the map part isn't here yet. */
    fun near(ctx: Context, i: Hikes.Item, k: Eats.Kind, net: Boolean): List<Eats.Near>? {
        val places = HikeStore.note(ctx).places.filter { !it.gym }
        val pick = forHike(ctx, i, places, net)
        val at = i.start?.takeIf { !i.approx } ?: return listOfNotNull(pick)
        val own = placed(ctx, Eats.forTown(places, i.hike.base, false).filter { k.ok(it) }, at, net).filter { (it.drive?.minutes ?: 99) <= 30 }
        val map = onMap(ctx, at, k, net) ?: return null
        val out = ArrayList<Eats.Near>()
        pick?.let { out += it }
        for (n in (own + map).sortedBy { it.drive?.meters ?: 1e9 }) if (out.none { Eats.same(it.eat, n.eat) }) out += n
        return out
    }
}

/** Food on the hike cards and pages, one place's sheet, and the gyms of a trip. */
object EatsUi {
    /** "Eat after: Curry House A ★ 4.6 · about 6 min ›"; a tap opens the place. */
    fun line(ui: GymUi, box: LinearLayout, n: Eats.Near?) {
        if (n == null) return
        ui.text(box, "Eat after: ${Eats.short(n)} ›", 13f, GymColors.WARN, top = 2).apply { setPadding(0, ui.dp(4), 0, ui.dp(6)); setOnClickListener { sheet(ui.a, n, null) } }
    }

    /** For Google Maps, which knows "downtown" and then opens the right branch. */
    private fun mapsName(e: Eat): String = e.centreOf?.let { "${e.name} downtown, $it" } ?: e.query

    fun mapsSearch(e: Eat): String = "https://www.google.com/maps/search/?api=1&query=" + Uri.encode(if (e.osm && e.at != null) "${e.name} ${RGeo.fmt3(e.at.lat)},${RGeo.fmt3(e.at.lon)}" else mapsName(e))

    /** One place: what is known, call, drive there, hours in Google Maps, and [add] to the hike's day when there is one. */
    fun sheet(a: Activity, n: Eats.Near, add: (() -> Unit)?) {
        val ui = GymUi(a); val e = n.eat
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(22), ui.dp(4), ui.dp(22), ui.dp(8)) }
        if (e.rating != null) ui.text(box, "★ ${e.rating}" + (e.reviews?.let { " · about ${Hikes.fmt(it)} reviews" } ?: ""), 15f, GymColors.WARN, bold = true)
        ui.text(box, n.drive?.let { Hikes.driveText(it) } ?: "Not found on the map here. Google Maps finds it by name.", 14f, if (n.drive != null) GymColors.GOOD else GymColors.DIM, top = 4)
        Eats.facts(e.copy(reviews = null)).takeIf { it.isNotEmpty() }?.let { ui.text(box, it, 13.5f, GymColors.DIM, top = 4) }
        ui.text(box, "Check the opening hours in Google Maps before you go.", 12.5f, GymColors.FAINT, top = 6)
        var d: AlertDialog? = null
        fun b(t: String, primary: Boolean = false, f: () -> Unit) = ui.button(box, t, primary) { d?.dismiss(); f() }
        if (add != null) b("Add to your day", true) { add() }
        b("Drive there", add == null) { HikeUi.open(a, Hikes.mapsUrl(e.at.takeIf { e.osm }, mapsName(e), null, null)) }
        e.phone?.let { p -> b("Call $p") { runCatching { a.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + p.filter { it.isDigit() || it == '+' }))) }.onFailure { ui.toast("No phone app found") } } }
        b("Hours and reviews in Google Maps") { HikeUi.open(a, mapsSearch(e)) }
        d = AlertDialog.Builder(a).setTitle(e.name).setView(android.widget.ScrollView(a).apply { addView(box) }).setNegativeButton("Close", null).show()
    }

    /** A place in a list: name and rating, the drive, what it is. */
    fun row(ui: GymUi, box: LinearLayout, n: Eats.Near, right: String?, rightColor: Int, from: String = "", tap: () -> Unit): LinearLayout {
        val v = LinearLayout(ui.a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, ui.dp(8), 0, ui.dp(4)); setOnClickListener { tap() } }
        val r = LinearLayout(ui.a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        r.addView(TextView(ui.a).apply { text = n.eat.name + if (right != null && n.eat.rating != null) "  ★ ${n.eat.rating}" else ""; textSize = Ui.BODY; setTextColor(GymColors.TEXT); typeface = android.graphics.Typeface.create("sans-serif-medium", 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        (right ?: n.eat.rating?.let { "★ $it" })?.let { t -> r.addView(TextView(ui.a).apply { text = t; textSize = Ui.BODY; setTextColor(if (right != null) rightColor else GymColors.WARN); setPadding(ui.dp(8), 0, 0, 0) }) }
        v.addView(r)
        n.drive?.let { ui.text(v, Hikes.driveText(it) + from, 13f, GymColors.GOOD, top = 2) }
        Eats.facts(n.eat).takeIf { it.isNotEmpty() }?.let { ui.text(v, it, 12.5f, GymColors.DIM, top = 2) }
        box.addView(v)
        return v
    }

    /** At the bottom of the travel view: the gyms your Hikes note lists for this stop, with the drive from your stay. */
    fun gymsCard(a: Activity, col: LinearLayout, onChange: () -> Unit) {
        val b = HikeFinder.baseOn(a, java.time.LocalDate.now())?.takeIf { !it.home } ?: return
        val ui = GymUi(a)
        val l = Eats.forTown(HikeStore.note(a).places, b.name, true)
        val c = ui.card(col)
        ui.text(c, "Gyms near your stay", Ui.LEAD, bold = true)
        if (l.isEmpty()) { ui.text(c, "None listed for ${b.name} yet. Ask Claude to add gyms for it to your Hikes note.", 13f, GymColors.DIM, top = 4); return }
        for (n in Eats.sort(EatFinder.placed(a, l, b.at, false), Eats.Sort.NEAR)) row(ui, c, n, "Maps ›", GymColors.LINK) { HikeUi.open(a, mapsSearch(n.eat)) }
        ui.text(c, "Looked up for you, so check hours and day-pass prices before you go.", 12f, GymColors.FAINT, top = 6)
        // put them on the map once, in the background
        if (!Net.offline && RouteStore.due("eatgyms|${b.name}|${HikeStore.version(a)}", 6 * 3600_000L)) {
            val app = a.applicationContext
            Thread { runCatching { EatFinder.placed(app, l, b.at, true) }.onFailure { DebugLog.error("gyms not found on the map", it) }; a.runOnUiThread { if (!a.isDestroyed && !a.isFinishing) onChange() } }.start()
        }
    }
}
