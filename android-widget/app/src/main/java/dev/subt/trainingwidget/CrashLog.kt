package dev.subt.trainingwidget

import android.app.Application
import android.content.Context
import android.os.Build
import java.io.File

/** Keeps the last few crashes on the phone so they can be shared from Settings → Crash reports. */
object CrashLog {
    private fun file(ctx: Context) = File(ctx.filesDir, "crashes.txt")

    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val f = file(app)
                val entry = buildString {
                    append("=== ").append(java.time.LocalDateTime.now().withNano(0)).append("  ·  app ").append(Updater.currentName(app))
                    append("  ·  Android ").append(Build.VERSION.RELEASE).append(" (").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(")\n")
                    append("thread ").append(t.name).append('\n')
                    append(android.util.Log.getStackTraceString(e)).append('\n')
                }
                // keep roughly the last 5 crashes
                val old = if (f.exists()) f.readText().split("=== ").filter { it.isNotBlank() }.takeLast(4).joinToString("") { "=== $it" } else ""
                f.writeText(old + entry)
                DebugLog.log(app, DebugLog.ERR, "crash on thread " + t.name + ": " + android.util.Log.getStackTraceString(e).take(1800))
            }
            previous?.uncaughtException(t, e)
        }
    }

    fun read(ctx: Context): String? = file(ctx).takeIf { it.exists() && it.length() > 0 }?.readText()
    fun count(ctx: Context): Int = read(ctx)?.split("=== ")?.count { it.isNotBlank() } ?: 0
    fun lastTime(ctx: Context): String? = read(ctx)?.split("=== ")?.lastOrNull { it.isNotBlank() }?.substringBefore("  ·")
    fun clear(ctx: Context) { file(ctx).delete() }
}

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        DebugLog.init(this)
        PreviewAsk.install(this)
        NoticeOrder.watchOpens(this)
        runCatching { QuietHours.load(this) }
        DayCache.store = object : DayStore {
            private val sp = getSharedPreferences("training_widget", MODE_PRIVATE)
            override fun load(key: String): String? = sp.getString(key, null)
            override fun save(key: String, value: String) { sp.edit().putString(key, value).apply() }
        }
        LoadTotals.hevyStarts = { GymStore.hevyCached(this).mapNotNull { it.start } }
        // the 15 notification categories (one-time move from the old channels); not in Wattson's own process
        if (Build.VERSION.SDK_INT < 28 || Application.getProcessName() == packageName) runCatching { Notifier.ensureChannels(this) }
        // one-time move of the gym names and hours to per-phone settings (see GymHours.Store.migrate)
        if (Build.VERSION.SDK_INT < 28 || Application.getProcessName() == packageName) runCatching { GymHours.Store.migrate(this) }
    }
}
