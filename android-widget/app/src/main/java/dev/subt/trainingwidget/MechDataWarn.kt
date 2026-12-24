package dev.subt.trainingwidget

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities

/**
 * The one question before the Mechanics page's first download (about 150 days of run streams, roughly 20 MB) while the phone is on
 * mobile data. The answer is kept until the app's process ends (this session only); on Wi-Fi nothing is asked.
 */
object MechDataWarn {
    const val TEXT = "First load downloads about 20 MB of run data. On mobile data now."
    const val NOW = "Download now"
    const val WAIT = "Wait for Wi-Fi"
    const val WAITING = "Waiting for Wi-Fi to load your runs. Tap Refresh to load now."

    /** This session's answer: true = download now, false = wait for Wi-Fi, null = not asked yet. */
    @Volatile var choice: Boolean? = null

    /** On mobile data and not on Wi-Fi. False when it can't be told (then nothing is asked). */
    fun onMobileData(ctx: Context): Boolean = runCatching {
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return@runCatching false
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }.getOrDefault(false)

    /** What to do before a sync: ask, wait, or go. Pure. [firstLoad]: nothing saved yet; [tapped]: you tapped Refresh. */
    enum class Step { GO, ASK, WAIT }

    fun step(firstLoad: Boolean, mobile: Boolean, choice: Boolean?, tapped: Boolean): Step = when {
        !firstLoad || !mobile -> Step.GO
        choice == true -> Step.GO
        choice == false && !tapped -> Step.WAIT
        else -> Step.ASK
    }
}
