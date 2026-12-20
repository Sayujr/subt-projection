package dev.subt.trainingwidget

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.work.Constraints
import androidx.work.NetworkType

/**
 * Settings › Notifications & refresh › "Wi‑Fi only": when on, background and periodic work (the hourly refresh, the gym check,
 * run-window checks, the daily alarm's refresh) only runs on an unmetered network; on mobile data it waits until Wi‑Fi is back.
 * Anything the user starts by hand (pull to refresh, buttons) always runs. Wattson's live run and its after-run upload are not
 * affected. Default off.
 */
object WifiOnly {
    private const val FILE = "wifi_only"
    private const val KEY = "on"

    fun on(ctx: Context): Boolean = runCatching { ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY, false) }.getOrDefault(false)

    /** Saves the setting and re-schedules the periodic jobs so their network rule follows it. */
    fun set(ctx: Context, value: Boolean) {
        ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY, value).apply()
        DebugLog.decision(ctx, "Wi-Fi only background sync ${if (value) "on" else "off"}")
        runCatching { Refresh.schedulePeriodic(ctx, update = true) }
        runCatching { GymSchedule.ensure(ctx, update = true) }
        runCatching { RunWindowSchedule.ensure(ctx, update = true) }
    }

    /** Network type for a background job that needs the network. */
    fun networkType(ctx: Context): NetworkType = networkTypeFor(on(ctx))

    fun networkTypeFor(wifiOnly: Boolean): NetworkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED

    /** Constraints for a background job that needs the network. */
    fun constraints(ctx: Context): Constraints = Constraints.Builder().setRequiredNetworkType(networkType(ctx)).build()

    /** True when background work should wait now: the setting is on and the phone isn't on an unmetered network. */
    fun blocked(ctx: Context): Boolean = mustWait(on(ctx), unmeteredNow(ctx))

    /** Pure rule, unit tested. */
    fun mustWait(wifiOnly: Boolean, unmetered: Boolean): Boolean = wifiOnly && !unmetered

    private fun unmeteredNow(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }.getOrDefault(false)
}
