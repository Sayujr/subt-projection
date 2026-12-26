package dev.subt.trainingwidget

import org.json.JSONArray
import org.json.JSONObject

/**
 * intervals.icu's per-sport Fitness / Fatigue weighting: the athlete setting `icu_type_settings` (type, ctlFactor, atlFactor).
 * A session's load goes into Fitness × ctlFactor and into Fatigue × atlFactor; types not listed count in full (1.0 / 1.0).
 * Read from intervals.icu, never set here; used wherever the app plays loads forward itself.
 */
object LoadFactors {
    data class F(val ctl: Double, val atl: Double)

    private val FULL = F(1.0, 1.0)

    /** The factors in use (set from the latest snapshot, like [FormCalc.percent]). */
    @Volatile var current: Map<String, F> = emptyMap()

    fun parse(arr: JSONArray?): Map<String, F> {
        if (arr == null) return emptyMap()
        val out = LinkedHashMap<String, F>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val t = o.optString("type").takeIf { it.isNotBlank() } ?: continue
            val c = o.optDouble("ctlFactor"); val a = o.optDouble("atlFactor")
            out[t] = F(if (c.isNaN()) 1.0 else c, if (a.isNaN()) 1.0 else a)
        }
        return out
    }

    fun toJson(m: Map<String, F>): JSONArray = JSONArray().apply { m.forEach { (t, f) -> put(JSONObject().put("type", t).put("ctlFactor", f.ctl).put("atlFactor", f.atl)) } }

    fun of(type: String, m: Map<String, F> = current): F = m[type] ?: FULL

    /** Load that goes into Fitness. */
    fun fit(type: String, load: Double, m: Map<String, F> = current) = load * of(type, m).ctl

    /** Load that goes into Fatigue. */
    fun fat(type: String, load: Double, m: Map<String, F> = current) = load * of(type, m).atl

    /** The sport a session counts as: a Strava stub (no type through the API) by [GymLink.stubType]. */
    fun typeOf(w: Workout) = if (GymLink.isStravaId(w.activityId)) GymLink.stubType(w) else w.type

    fun fit(w: Workout, m: Map<String, F> = current) = fit(typeOf(w), w.load.toDouble(), m)
    fun fat(w: Workout, m: Map<String, F> = current) = fat(typeOf(w), w.load.toDouble(), m)

    /**
     * intervals.icu's Load of a set of sessions (its day / week row): each session's load ([sel], the session's own load by default)
     * × its sport's ctlFactor, each one rounded and then summed (as intervals.icu's own day and week totals add up).
     */
    fun sum(ws: List<Workout>, sel: (Workout) -> Int = { it.load }): Int =
        ws.sumOf { Math.round(fit(typeOf(it), sel(it).toDouble())) }.toInt()
}
