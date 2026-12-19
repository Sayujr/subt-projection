package dev.subt.trainingwidget

import android.content.Context
import java.io.File
import java.net.HttpURLConnection

/**
 * Settings → Debug log. Off by default; once on it stays on until switched off (Wattson also turns it on for the length of a run). While on, the app writes one line per network request
 * (method, path, HTTP status, time, size), per decision (with its inputs), cache hit and error to a rolling file of about 2 MB
 * (the newest lines are kept). Keys, Authorization headers and tokens are redacted before anything is written.
 * Line format: `2026-11-30T09:15:02.123|NET|GET /api/v1/activity/i1 -> 200 120ms 5.1kB`.
 */
object DebugLog {
    const val MAX_BYTES = 2_000_000L
    private const val PREFS = "training_widget"
    private const val K_ON = "debug_log_on"
    private const val K_SINCE = "debug_log_since"
    const val NET = "NET"; const val DEC = "DEC"; const val ERR = "ERR"

    enum class Filter(val label: String, val tags: Set<String>?) {
        ALL("All", null), NETWORK("Network", setOf(NET)), DECISIONS("Decisions", setOf(DEC)), ERRORS("Errors", setOf(ERR))
    }

    @Volatile private var app: Context? = null
    /** Tests point this at a temp file. */
    @Volatile internal var fileOverride: File? = null
    private val startNs = ThreadLocal<Long>()

    fun init(ctx: Context) { app = ctx.applicationContext }

    private fun file(ctx: Context?): File? = fileOverride ?: ctx?.let { File(it.filesDir, "debug.log") }

    // ---------------------------------------------------------------- switch

    fun isOn(ctx: Context?, now: Long = System.currentTimeMillis()): Boolean {
        if (fileOverride != null && ctx == null) return true
        val c = ctx ?: return false
        val sp = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return sp.getBoolean(K_ON, false)
    }

    fun setOn(ctx: Context, on: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(K_ON, on).putLong(K_SINCE, System.currentTimeMillis()).apply()
        if (on) log(ctx, DEC, "debug log switched on")
    }

    private const val K_BY_WATTSON = "debug_log_by_wattson"

    /** Wattson run starts: switch the log on if it is off (and remember that Wattson did it). */
    fun wattsonStart(ctx: Context) {
        if (isOn(ctx)) return
        setOn(ctx, true)
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(K_BY_WATTSON, true).apply()
        log(ctx, DEC, "debug log switched on for a Wattson run")
    }

    /** Wattson run ends: switch it back off only if Wattson switched it on. */
    fun wattsonEnd(ctx: Context) {
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!sp.getBoolean(K_BY_WATTSON, false)) return
        log(ctx, DEC, "Wattson run over: debug log back off")
        sp.edit().putBoolean(K_BY_WATTSON, false).putBoolean(K_ON, false).apply()
    }

    // ---------------------------------------------------------------- redaction

    private val keyValue = Regex("""(?i)\b(authorization|api[-_ ]?key|ocp-apim-subscription-key|x-api-key|subscription-key|access[-_]?token|token|apikey|secret|password|key)(["']?\s*[:=]\s*["']?)(?:(?:Basic|Bearer)\s+)?[^\s&,;"'}]+""")
    private val scheme = Regex("""(?i)\b(Basic|Bearer)\s+[A-Za-z0-9+/=._~-]{8,}""")

    /** [s] with keys, Authorization headers and tokens replaced by [redacted]; [secrets] (the stored keys) are removed wherever they appear. */
    fun redact(s: String, secrets: Collection<String> = emptyList()): String {
        var out = s
        for (k in secrets) if (k.length >= 6) out = out.replace(k, "[redacted]")
        out = keyValue.replace(out) { m -> m.groupValues[1] + m.groupValues[2] + "[redacted]" }
        out = scheme.replace(out) { m -> m.groupValues[1] + " [redacted]" }
        return out
    }

    /** The stored keys to remove from every line: decrypted once and kept for a minute, not once per line (a Keystore call each time is slow). */
    @Volatile private var secretsCache: List<String>? = null
    @Volatile private var secretsAt = 0L
    private const val SECRETS_TTL_MS = 60_000L

    /** Forget the remembered keys (call after a key is saved or removed). */
    fun forgetSecrets() { secretsCache = null }

    private fun secretsOf(ctx: Context?): List<String> {
        val c = ctx ?: return emptyList()
        val now = System.currentTimeMillis()
        secretsCache?.let { if (now - secretsAt < SECRETS_TTL_MS) return it }
        val fresh = runCatching { listOfNotNull(Prefs.credentials(c)?.apiKey, SecureKey.loadHevy(c), SecureKey.load(c)) + RouteKeys.all(c) }.getOrDefault(emptyList())
        secretsCache = fresh; secretsAt = now
        return fresh
    }

    // ---------------------------------------------------------------- writing

    /** Appends one line to [f] and keeps the file under [max] bytes by dropping the oldest lines. Does nothing when [on] is false. */
    internal fun append(f: File, line: String, on: Boolean, max: Long = MAX_BYTES) {
        if (!on) return
        runCatching {
            synchronized(this) {
                f.appendText(line.replace('\n', '⏎').replace("\r", "") + "\n")
                if (f.length() > max) {
                    val text = f.readText()
                    val keep = text.takeLast((max * 3 / 4).toInt())
                    f.writeText(keep.substringAfter('\n', keep))
                }
            }
        }
    }

    fun log(ctx: Context?, tag: String, msg: String) {
        val c = ctx ?: app
        val on = fileOverride != null || isOn(c)
        if (!on) return
        val f = file(c) ?: return
        val line = java.time.LocalDateTime.now().withNano(0).toString().replace('T', ' ') + "|" + tag + "|" + redact(msg, secretsOf(c))
        append(f, line, true)
    }

    fun decision(msg: String) = log(null, DEC, msg)
    fun decision(ctx: Context?, msg: String) = log(ctx, DEC, msg)
    fun error(where: String, e: Throwable) = log(null, ERR, where + ": " + android.util.Log.getStackTraceString(e).take(1800))

    /** Call from [Net.open], and again once the throttle wait is over: remembers when the network time starts. */
    internal fun started() { startNs.set(System.nanoTime()) }

    /**
     * Call right after `conn.responseCode`: one NET line with method, path, status, time and size. Never headers.
     * The time is the network time only; a wait for the request throttle is [waitMs] and shown separately ("wait 1500ms").
     */
    fun net(conn: HttpURLConnection, code: Int, waitMs: Long = 0L) {
        val c = app
        if (fileOverride == null && !isOn(c)) return
        val ms = startNs.get()?.let { (System.nanoTime() - it) / 1_000_000 } ?: -1
        val u = conn.url
        val q = u.query?.let { "?" + it } ?: ""
        val len = conn.contentLength
        log(c, NET, "${conn.requestMethod} ${u.host}${u.path}$q -> $code ${ms}ms${if (waitMs > 0) " wait ${waitMs}ms" else ""} ${if (len >= 0) sizeText(len.toLong()) else "?"}")
    }

    fun netError(url: String, e: Throwable) = log(null, NET, "$url failed: ${e.javaClass.simpleName} ${e.message ?: ""}")

    fun sizeText(b: Long): String = if (b < 1024) "${b}B" else String.format(java.util.Locale.US, "%.1fkB", b / 1024.0)

    // ---------------------------------------------------------------- reading

    fun read(ctx: Context?): List<String> = runCatching { file(ctx ?: app)?.takeIf { it.exists() }?.readLines().orEmpty() }.getOrDefault(emptyList())

    fun filtered(lines: List<String>, f: Filter): List<String> =
        if (f.tags == null) lines else lines.filter { l -> l.split('|', limit = 3).getOrNull(1) in f.tags }

    fun tail(ctx: Context?, n: Int = 50): List<String> = read(ctx).takeLast(n)

    fun clear(ctx: Context?) { runCatching { file(ctx ?: app)?.delete() } }

    /** Text for "Copy debug info": [info] lines (a screen's inputs) then the last [n] log lines. */
    fun debugInfo(ctx: Context, title: String, info: List<String>, n: Int = 50): String = buildString {
        append("Training Today debug info — ").append(title).append('\n')
        append("app ").append(runCatching { Updater.currentName(ctx) }.getOrDefault("?")).append(" · ").append(java.time.LocalDateTime.now().withNano(0)).append('\n')
        info.forEach { append(redact(it, secretsOf(ctx))).append('\n') }
        append("--- last $n log lines (").append(if (isOn(ctx)) "debug log on" else "debug log off: switch it on in Settings → Debug log").append(") ---\n")
        tail(ctx, n).forEach { append(it).append('\n') }
    }
}
