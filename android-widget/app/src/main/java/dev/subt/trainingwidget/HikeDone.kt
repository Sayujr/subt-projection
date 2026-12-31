package dev.subt.trainingwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** Hikes you did: found from the hikes recorded in intervals.icu (read only), or marked by you; and your own rating of them. */
object HikeDone {
    private const val EVERY_MS = 6 * 3600_000L
    private fun sp(ctx: Context) = ctx.getSharedPreferences("hikes", Context.MODE_PRIVATE)

    fun all(ctx: Context): List<Eats.Did> = runCatching { JSONArray(sp(ctx).getString("did", "[]")).let { a -> (0 until a.length()).mapNotNull { Eats.Did.fromJson(a.getJSONObject(it)) } } }.getOrDefault(emptyList())
    private fun save(ctx: Context, l: List<Eats.Did>) = sp(ctx).edit().putString("did", JSONArray(l.map { it.toJson() }).toString()).apply()
    /** By hike, only the ones that count as done. */
    fun byHike(ctx: Context): Map<String, Eats.Did> = all(ctx).filter { !it.off }.associateBy { it.hikeId }
    fun of(ctx: Context, id: String): Eats.Did? = all(ctx).firstOrNull { it.hikeId == id && !it.off }
    fun put(ctx: Context, d: Eats.Did) = save(ctx, all(ctx).filter { it.hikeId != d.hikeId } + d)

    /**
     * Looks for recorded hikes (type Hike, the last year) that passed a listed hike's start, at most every 6 hours. A recorded one's track is
     * read once per version of the note. Read only on intervals.icu.
     */
    fun sync(ctx: Context, creds: Credentials, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - sp(ctx).getLong("note_did_at", 0L) in 0 until EVERY_MS) return
        val hikes = (HikeStore.note(ctx).hikes + HikeStore.saved(ctx)).distinctBy { it.id }
        val starts = hikes.mapNotNull { h -> (h.start ?: HikeFinder.locate(ctx, h, null, false)?.takeIf { !it.second }?.first)?.let { h to it } }
        if (starts.isEmpty()) return
        val api = IcuApi(creds); val today = LocalDate.now()
        val v = "${HikeStore.version(ctx)}:${starts.size}"
        val seen = sp(ctx).getStringSet("note_did_seen", null).orEmpty()
        val got = api.fetchHikes(today.minusDays(365), today)
        val found = ArrayList<Pair<Hike, Eats.Track>>(); val done = HashSet<String>()
        for ((id, date) in got) {
            if ("$id|$v" in seen) { done += "$id|$v"; continue }
            val t = runCatching { api.fetchTrack(id) }.onFailure { DebugLog.error("a hike's track not read", it) }.getOrNull() ?: continue
            done += "$id|$v"
            Eats.match(Eats.Track(id, date, t), starts)?.let { h -> found += h to Eats.Track(id, date, emptyList()) }
        }
        if (found.isNotEmpty()) save(ctx, Eats.merge(all(ctx), found))
        sp(ctx).edit().putStringSet("note_did_seen", done).putLong("note_did_at", now).apply()
        DebugLog.decision(ctx, "hikes: ${got.size} recorded, ${found.size} matched a listed one")
    }

    /** "Done Sat 12 · ★★★★☆ · Kids liked it". */
    fun words(d: Eats.Did): String = (listOf("✓ Done ${BusyStore.dayLabel(d.date)}") + (if (d.rated) listOf(Eats.rateLine(d).removePrefix(Eats.RATE_HEAD).trim()) else emptyList())).joinToString(" · ")

    /** On a hike's page: mark it as done, rate it, and send the rating to intervals.icu when you ask. */
    fun card(a: Activity, col: LinearLayout, h: Hike, redraw: () -> Unit) {
        val ui = GymUi(a); val c = ui.card(col); val d = of(a, h.id)
        if (d == null) {
            ui.text(c, "Did you do this one?", Ui.LEAD, bold = true)
            ui.text(c, "A hike recorded as \"Hike\" that started here is marked by itself. You can also mark it here.", 12.5f, GymColors.DIM, top = 2)
            ui.button(c, "Mark as done…") {
                val t = LocalDate.now()
                android.app.DatePickerDialog(a, { _, y, m, dd -> put(a, (all(a).firstOrNull { it.hikeId == h.id }?.copy(date = LocalDate.of(y, m + 1, dd), act = null, off = false) ?: Eats.Did(h.id, h.name, LocalDate.of(y, m + 1, dd)))); redraw() }, t.year, t.monthValue - 1, t.dayOfMonth)
                    .apply { datePicker.maxDate = System.currentTimeMillis() }.show()
            }
            return
        }
        ui.text(c, "Done ${BusyStore.dayLabel(d.date)}", Ui.LEAD, bold = true)
        ui.text(c, if (d.act != null) "From your recorded hike in intervals.icu" else "Marked by you", 12.5f, GymColors.DIM)
        val r = LinearLayout(a).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        for (n in 1..5) r.addView(TextView(a).apply {
            text = if (n <= d.stars) "★" else "☆"; textSize = 30f; setTextColor(if (n <= d.stars) GymColors.WARN else GymColors.FAINT); gravity = Gravity.CENTER; contentDescription = "$n of 5 stars"
            setOnClickListener { put(a, d.copy(stars = if (d.stars == n) 0 else n)); redraw() }
        }, LinearLayout.LayoutParams(ui.dp(48), ui.dp(48)))
        c.addView(r)
        val f = FlowRow(a, ui.dp(6))
        f.addView(ui.chip("Kids liked it", d.kids) { put(a, d.copy(kids = !d.kids)); redraw() })
        f.addView(ui.chip("Would do again", d.again) { put(a, d.copy(again = !d.again)); redraw() })
        ui.addView(c, f, top = 4)
        if (d.rated) ui.button(c, "Also in intervals.icu…") { send(a, d, redraw) }
        ui.text(c, "Your rating stays on this phone unless you send it.", 12f, GymColors.FAINT, top = 6)
        ui.text(c, "Not done after all", 13f, GymColors.LINK, top = 4).apply { setPadding(0, ui.dp(8), ui.dp(12), ui.dp(4)) }.setOnClickListener {
            put(a, d.copy(off = true)); redraw(); UndoBar.show(a, "${d.name}: not done") { put(a, d); redraw() }
        }
    }

    /** One line in the hike's description, or a note on that day when nothing was recorded. After a yes, with undo. */
    private fun send(a: Activity, d: Eats.Did, redraw: () -> Unit) {
        val line = Eats.rateLine(d)
        val what = if (d.act != null) "This adds one line to the description of your hike on ${BusyStore.dayLabel(d.date)}:" else "No recorded hike is linked, so this puts a note on ${BusyStore.dayLabel(d.date)}:"
        AlertDialog.Builder(a).setTitle("Add to intervals.icu?").setMessage("$what\n\n$line\n\nYou can undo it.").setNegativeButton("Cancel", null).setPositiveButton("Add") { _, _ ->
            val creds = Prefs.credentials(a) ?: run { GymUi(a).toast("Connect intervals.icu first"); return@setPositiveButton }
            val app = a.applicationContext
            Thread {
                runCatching {
                    PreviewAsk.check(app)
                    IcuWriteLock.hold {
                        val api = GymIcu(creds)
                        if (d.act != null) {
                            val old = api.getActivity(d.act).let { if (it.isNull("description")) null else it.optString("description") }
                            FixWrite.activity(app, api, d.act, d.date.toString(), FixLog.Why.OTHER, "Hike rating: ${d.name}", JSONObject().put("description", Eats.withRating(old, d)))
                        } else {
                            // a second send replaces the first note's text
                            val was = d.note?.let { n -> runCatching { api.getEvent(n) }.getOrNull()?.let { n } }
                            if (was != null) FixWrite.event(app, api, was, d.date.toString(), FixLog.Why.OTHER, "Hike rating: ${d.name}", JSONObject().put("description", line), byYou = true)
                            else {
                                val id = IcuApi(creds).createNote(d.date.toString(), "Hike: ${d.name}", line)
                                put(app, d.copy(note = id))
                                FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), d.date.toString(), FixLog.Why.OTHER, FixLog.Kind.EVENT_CREATED, id.toString(), "Hike rating: ${d.name}", null, JSONObject().put("name", d.name)).also { FixLog.add(app, it) }
                            }
                        }
                    }
                }.onSuccess { rec -> SessionFlow.done(a, "Your rating is in intervals.icu.", { FixLog.undo(app, rec); "Undone: the rating is out of intervals.icu." }) { if (!a.isDestroyed) redraw() }; a.runOnUiThread { if (!a.isDestroyed) redraw() } }
                    .onFailure { e -> SessionFlow.fail(a, e) }
            }.start()
        }.show()
    }
}
