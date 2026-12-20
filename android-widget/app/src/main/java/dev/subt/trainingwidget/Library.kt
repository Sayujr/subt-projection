package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.time.LocalDate

/**
 * Your intervals.icu workout library (folders and their workouts): read, put one on a day, add a new one, edit one.
 * Every write is on your tap and logged with Undo (an edit puts the old fields back; anything added is removed again).
 * Time and load are intervals.icu's own, worked out by intervals.icu from the workout text when it saves.
 */
object Library {
    data class Item(
        val id: Long, val folderId: Long?, val folder: String, val name: String, val type: String,
        val seconds: Int, val load: Int?, val description: String?, val doc: JSONObject? = null,
    ) {
        fun toJson(): JSONObject = JSONObject().put("id", id).putOpt("f", folderId).put("fo", folder).put("n", name).put("t", type)
            .put("s", seconds).putOpt("l", load).putOpt("d", description).putOpt("w", doc)
        companion object {
            fun fromJson(o: JSONObject) = Item(o.getLong("id"), if (o.has("f")) o.getLong("f") else null, o.optString("fo"), o.optString("n"),
                o.optString("t"), o.optInt("s"), if (o.has("l")) o.getInt("l") else null, if (o.has("d")) o.getString("d") else null, o.optJSONObject("w"))
        }
    }

    data class Folder(val id: Long, val name: String)

    private fun ath(c: Credentials) = URLEncoder.encode(c.athleteId, "UTF-8")
    private fun str(o: JSONObject, k: String): String? = if (!o.has(k) || o.isNull(k)) null else o.optString(k)

    /** Folders you can edit, and every workout in the /folders answer (workouts sit in each folder's children). */
    fun parse(folders: JSONArray): Pair<List<Folder>, List<Item>> {
        val fs = ArrayList<Folder>(); val items = ArrayList<Item>()
        for (i in 0 until folders.length()) {
            val f = folders.optJSONObject(i) ?: continue
            val fid = f.optLong("id"); val fname = str(f, "name") ?: ""
            if (f.optString("type") == "FOLDER" && f.optBoolean("canEdit", true)) fs += Folder(fid, fname)
            val ch = f.optJSONArray("children") ?: continue
            for (j in 0 until ch.length()) {
                val w = ch.optJSONObject(j) ?: continue
                val load = if (w.isNull("icu_training_load")) null else w.optDouble("icu_training_load").takeIf { !it.isNaN() }?.toInt()
                items += Item(w.optLong("id"), fid, fname, str(w, "name") ?: "Workout", str(w, "type") ?: "", w.optInt("moving_time", 0), load,
                    str(w, "description"), w.optJSONObject("workout_doc"))
            }
        }
        return fs to items
    }

    private fun cache(ctx: Context) = File(ctx.filesDir, "library_cache.json")

    fun cached(ctx: Context): Pair<List<Folder>, List<Item>>? = runCatching {
        val o = JSONObject(cache(ctx).readText())
        val fa = o.getJSONArray("f"); val ia = o.getJSONArray("i")
        (0 until fa.length()).map { fa.getJSONObject(it).let { f -> Folder(f.getLong("id"), f.getString("n")) } } to
            (0 until ia.length()).map { Item.fromJson(ia.getJSONObject(it)) }
    }.getOrNull()

    /** Reads the library (blocking) and keeps a copy so it opens fast next time. */
    fun fetch(ctx: Context, c: Credentials): Pair<List<Folder>, List<Item>> {
        val r = parse(JSONArray(IcuHttp.request(c, "GET", "/athlete/${ath(c)}/folders")))
        runCatching {
            cache(ctx).writeText(JSONObject().put("f", JSONArray(r.first.map { JSONObject().put("id", it.id).put("n", it.name) }))
                .put("i", JSONArray(r.second.map { it.toJson() })).toString())
        }
        return r
    }

    /** Search over name and folder (any case), and a type filter ("Run", "Ride", "WeightTraining"; null: all). */
    fun filter(items: List<Item>, q: String, type: String?): List<Item> = items.filter {
        (type == null || it.type.contains(type, true)) && (q.isBlank() || it.name.contains(q.trim(), true) || it.folder.contains(q.trim(), true))
    }

    // ---------------------------------------------------------------- writes (your tap only)

    internal fun put(c: Credentials, id: Long, body: JSONObject) { IcuHttp.request(c, "PUT", "/athlete/${ath(c)}/workouts/$id", body) }
    // Nothing is ever deleted from your library by this app: "delete" moves a workout into the Trash folder (made when missing),
    // where you can restore it in intervals.icu.
    const val TRASH = "Trash"

    /** The id of the library's Trash folder, made in intervals.icu the first time it's needed. */
    fun trashFolderId(ctx: Context, c: Credentials): Long {
        cached(ctx)?.first?.firstOrNull { it.name.equals(TRASH, true) }?.let { return it.id }
        fetch(ctx, c).first.firstOrNull { it.name.equals(TRASH, true) }?.let { return it.id }
        val o = JSONObject(IcuHttp.request(c, "POST", "/athlete/${ath(c)}/folders", JSONObject().put("name", TRASH).put("type", "FOLDER")))
        runCatching { fetch(ctx, c) }
        return o.getLong("id")
    }

    /** Moves a library workout into Trash (Undo puts it back in its folder). */
    fun toTrash(ctx: Context, it: Item): FixLog.Rec {
        val c = guard(ctx)
        val tid = trashFolderId(ctx, c)
        return moveTo(ctx, c, it, tid, "Library: ${it.name} → $TRASH")
    }

    /** Moves a library workout to another folder (Undo moves it back). */
    fun toFolder(ctx: Context, it: Item, folder: Folder): FixLog.Rec = moveTo(ctx, guard(ctx), it, folder.id, "Library: ${it.name} → ${folder.name}")

    private fun moveTo(ctx: Context, c: Credentials, it: Item, folderId: Long, title: String): FixLog.Rec = IcuWriteLock.hold {
        val before = JSONObject().put("folder_id", it.folderId ?: JSONObject.NULL)
        val after = JSONObject().put("folder_id", folderId)
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), LocalDate.now().toString(), FixLog.Why.LIBRARY, FixLog.Kind.LIBRARY,
            it.id.toString(), title, before, after)
        FixWrite.recorded(ctx, rec) { put(c, it.id, after) }
        rec
    }

    /** A copy of a calendar workout saved into Trash (before it comes off the calendar). */
    fun trashCopy(ctx: Context, name: String, type: String, text: String): FixLog.Rec {
        val tid = trashFolderId(ctx, guard(ctx))
        return create(ctx, tid, name, type, text)
    }

    /** Undo of a workout the app added: it goes to Trash, never deleted. */
    internal fun undoCreated(ctx: Context, c: Credentials, id: Long) { put(c, id, JSONObject().put("folder_id", trashFolderId(ctx, c))) }

    private fun guard(ctx: Context): Credentials {
        if (PreviewStore.active(ctx)) throw IllegalStateException(PreviewStore.NOTHING_SAVED)
        return Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
    }

    /** Puts a planned workout on [date] (name, type and text; intervals.icu works out time and load). Undo removes it again. */
    fun addToDay(ctx: Context, name: String, type: String, text: String?, seconds: Int, date: LocalDate): FixLog.Rec = IcuWriteLock.hold {
        val c = guard(ctx)
        val body = JSONObject().put("category", "WORKOUT").put("type", type.ifBlank { "Run" }).put("start_date_local", "${date}T00:00:00").put("name", name)
        if (!text.isNullOrBlank()) body.put("description", text)
        if (seconds > 0) body.put("moving_time", seconds)
        val id = JSONObject(IcuHttp.request(c, "POST", "/athlete/${ath(c)}/events", body)).getLong("id")
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), date.toString(), FixLog.Why.CALENDAR, FixLog.Kind.EVENT_CREATED, id.toString(),
            "Added $name on ${Gym.dayLabel(date)}", null, JSONObject().put("name", name))
        FixLog.add(ctx, rec)
        DebugLog.decision(ctx, "calendar: '$name' added on $date as event $id (tap)")
        rec
    }

    fun addToDay(ctx: Context, it: Item, date: LocalDate) = addToDay(ctx, it.name, it.type, it.description, it.seconds, date)

    /** Saves a new workout in [folderId] (null: no folder). Undo removes it. */
    fun create(ctx: Context, folderId: Long?, name: String, type: String, text: String): FixLog.Rec = IcuWriteLock.hold {
        val c = guard(ctx)
        val body = JSONObject().putOpt("folder_id", folderId).put("name", name).put("type", type).put("description", text)
        val id = JSONObject(IcuHttp.request(c, "POST", "/athlete/${ath(c)}/workouts", body)).getLong("id")
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), LocalDate.now().toString(), FixLog.Why.LIBRARY, FixLog.Kind.LIBRARY_CREATED,
            id.toString(), "Library: added $name", null, JSONObject().put("name", name))
        FixLog.add(ctx, rec)
        rec
    }

    /** Changes a library workout's name / type / text; the old values are kept for Undo. */
    fun edit(ctx: Context, id: Long, oldName: String, oldType: String, oldText: String?, name: String, type: String, text: String): FixLog.Rec = IcuWriteLock.hold {
        val c = guard(ctx)
        val before = JSONObject().put("name", oldName).put("type", oldType).put("description", oldText ?: JSONObject.NULL)
        val after = JSONObject().put("name", name).put("type", type).put("description", text)
        val rec = FixLog.Rec(FixLog.newId(), System.currentTimeMillis(), LocalDate.now().toString(), FixLog.Why.LIBRARY, FixLog.Kind.LIBRARY,
            id.toString(), "Library: edited $oldName", before, after)
        FixWrite.recorded(ctx, rec) { put(c, id, after) }
        rec
    }
}
