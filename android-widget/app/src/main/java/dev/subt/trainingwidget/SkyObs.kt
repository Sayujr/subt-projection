package dev.subt.trainingwidget

import android.content.Context

/** Stores the latest observed sky ("now") per source and tells when a new look is due. See [Weather.pickObs]. */
object SkyObs {
    const val STALE_MIN = 30
    private val SRCS = listOf("user", "station", "tile")
    private fun key(src: String) = "rw_obs_$src"

    fun save(ctx: Context, src: String, cloud: Double, t: Long) =
        RwStore.putStr(ctx, key(src), Weather.obsEncode(Weather.Obs(src, cloud.coerceIn(0.0, 100.0), t)))

    fun load(ctx: Context): List<Weather.Obs> = SRCS.mapNotNull { Weather.obsDecode(it, RwStore.getStr(ctx, key(it))) }

    /** Raw stored strings, for the data cache key. */
    fun stamp(ctx: Context): String = SRCS.joinToString("|") { RwStore.getStr(ctx, key(it)).orEmpty() }

    /** True when neither satellite nor station has been read in the last [STALE_MIN] minutes. */
    fun stale(ctx: Context, nowSec: Long = System.currentTimeMillis() / 1000): Boolean =
        load(ctx).none { it.src != "user" && nowSec - it.t < STALE_MIN * 60 }
}
