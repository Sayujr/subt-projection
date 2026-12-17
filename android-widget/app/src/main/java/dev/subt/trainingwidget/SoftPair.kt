package dev.subt.trainingwidget

/**
 * A run that intervals.icu hasn't linked to the day's planned run still counts as doing it (display and projection only; nothing is
 * written to intervals.icu). Each unlinked done run or ride takes one unlinked planned workout of the same sport on the same day:
 * the main workout first, a double only when a second one is done (so a double stays to do after one run), then the closest start time.
 */
object SoftPair {
    data class Ev(val id: Long, val date: String, val type: String, val name: String, val description: String, val startLocal: String, val category: String)
    data class Act(val id: String, val date: String, val type: String, val startLocal: String)

    fun family(type: String): String? = when {
        type.contains("Run", ignoreCase = true) -> "Run"
        BikeCore.isRide(type) -> "Ride"
        else -> null
    }

    fun isDouble(e: Ev) = e.name.contains("double", ignoreCase = true) || e.description.contains("double", ignoreCase = true)

    private fun minutes(startLocal: String): Int? {
        val t = startLocal.substringAfter('T', "").take(5)
        if (t.length < 5) return null
        return runCatching { t.take(2).toInt() * 60 + t.drop(3).toInt() }.getOrNull()
    }

    /** Event id → activity id, for unlinked events and activities only ([linkedEvents] / [linkedActs] are intervals.icu's own links). */
    fun pairs(events: List<Ev>, acts: List<Act>, linkedEvents: Set<Long>, linkedActs: Set<String>): Map<Long, String> {
        val free = events.filter { it.category == "WORKOUT" && it.id !in linkedEvents && family(it.type) != null }.toMutableList()
        val out = mutableMapOf<Long, String>()
        for (a in acts.filter { it.id !in linkedActs }.sortedBy { it.startLocal }) {
            val fam = family(a.type) ?: continue
            val am = minutes(a.startLocal)
            val pick = free.filter { it.date == a.date && family(it.type) == fam }
                .minWithOrNull(compareBy<Ev>({ isDouble(it) }, { e -> val em = minutes(e.startLocal); if (am == null || em == null || em == 0) 0 else kotlin.math.abs(em - am) }))
                ?: continue
            out[pick.id] = a.id
            free.remove(pick)
        }
        return out
    }
}
