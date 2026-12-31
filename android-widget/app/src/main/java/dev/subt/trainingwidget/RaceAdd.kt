package dev.subt.trainingwidget

import android.content.Context
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale

/** Adding a race you know to your intervals.icu calendar: one race event, asked first, with Undo. The price and link go in its description. */
object RaceAdd {
    val DISTANCES = listOf("5K" to 5000.0, "10K" to 10000.0, "Half" to 21097.5, "Marathon" to 42195.0)
    const val MILE = 1609.344

    class Draft(val name: String, val date: LocalDate, val startMin: Int, val distanceM: Double?, val priority: String, val price: String = "", val link: String = "",
                /** Town or start address, and the sign-up site's own numbers for it ("RunSignup 12/34"). */
                val place: String = "", val listing: String = "")

    /** What is missing or wrong, or null when it can be saved. */
    fun problem(d: Draft, today: LocalDate): String? = when {
        d.name.isBlank() -> "Give the race a name"
        d.date.isBefore(today) -> "That date has passed"
        d.distanceM == null || d.distanceM < 400 || d.distanceM > 400_000 -> "Pick a distance"
        d.link.isNotBlank() && url(d.link) == null -> "That sign-up link isn't a web address"
        else -> null
    }

    fun url(t: String): String? {
        val s = t.trim().let { if (it.contains("://")) it else "https://$it" }
        return s.takeIf { Regex("^https?://[^\\s/]+\\.[^\\s/]+\\S*$", RegexOption.IGNORE_CASE).matches(it) }
    }

    fun description(d: Draft): String = listOfNotNull(d.price.trim().takeIf { it.isNotEmpty() }?.let { "Entry: $it" }, d.place.trim().takeIf { it.isNotEmpty() }?.let { "Where: ${it.take(120)}" },
        d.listing.takeIf { it.isNotEmpty() }?.let { "Listing: $it" }, d.link.takeIf { it.isNotBlank() }?.let { url(it) }?.let { "Sign-up: $it" }).joinToString("\n")

    fun body(d: Draft): JSONObject = JSONObject().put("category", "RACE_${d.priority}").put("type", "Run").put("name", d.name.trim())
        .put("start_date_local", "${d.date}T${String.format(Locale.US, "%02d:%02d", d.startMin / 60, d.startMin % 60)}:00").put("distance", d.distanceM)
        .apply { description(d).takeIf { it.isNotEmpty() }?.let { put("description", it) } }

    private fun line(notes: String?, key: String): String? = notes?.lines()?.firstOrNull { it.trim().startsWith("$key:", true) }?.substringAfter(":")?.trim()?.takeIf { it.isNotEmpty() }
    fun entry(notes: String?): String? = line(notes, "Entry")
    fun place(notes: String?): String? = line(notes, "Where")
    /** RunSignup's race and event numbers. */
    fun listing(notes: String?): Pair<Long, Long>? = line(notes, "Listing")?.let { Regex("""^RunSignup (\d+)/(\d+)$""").find(it) }?.let { it.groupValues[1].toLong() to it.groupValues[2].toLong() }
    fun link(notes: String?): String? = notes?.let { Regex("https?://\\S+").find(it)?.value }

    /** Writes it (blocking). A race with the same name on that day is never added twice. */
    fun save(ctx: Context, d: Draft): String {
        problem(d, LocalDate.now())?.let { throw IllegalStateException(it) }
        PreviewAsk.check(ctx)
        return IcuWriteLock.hold {
            val c = Prefs.credentials(ctx) ?: throw IllegalStateException("Connect intervals.icu first")
            val there = IcuApi(c).fetchEventsRaw(d.date, d.date)
            if (there.any { it.optString("category").startsWith("RACE") && it.optString("name").trim().equals(d.name.trim(), true) }) throw IllegalStateException("That race is already on your calendar")
            IcuSets.create(ctx, c, IcuSets.newId(IcuSets.Owner.RACE), d.name.trim(), body(d))
            DebugLog.decision(ctx, "race added (tap)")
            Refresh.now(ctx.applicationContext, replace = true)
            "Added to intervals.icu"
        }
    }

    fun undoable(ctx: Context): IcuSets.Group? = IcuSets.groups(ctx, IcuSets.Owner.RACE).firstOrNull()

    fun undo(ctx: Context, g: IcuSets.Group): String {
        val u = IcuSets.undo(ctx, g)
        Refresh.now(ctx.applicationContext, replace = true)
        if (u.failed > 0) throw IllegalStateException("It couldn't be taken back yet (${u.why}). Try again")
        return if (u.kept.isEmpty()) "Taken off your calendar" else u.text()
    }
}
