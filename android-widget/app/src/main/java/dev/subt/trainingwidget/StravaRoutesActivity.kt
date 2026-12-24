package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * My Strava routes: the athlete's own routes (name, distance, climb); a tap downloads the GPX and opens it on the route map. Read only.
 * Also receives the Strava sign-in answer started from Settings › Strava (trainingtoday://localhost/strava-routes).
 */
class StravaRoutesActivity : Activity() {
    companion object {
        fun intent(ctx: Context): Intent = Intent(ctx, StravaRoutesActivity::class.java).apply { if (ctx !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        fun open(ctx: Context) = ctx.startActivity(intent(ctx))
        private const val MAP_CLASS = "dev.subt.trainingwidget.RouteMapActivity"

        /** The last list, for this run of the app only, so coming back shows it at once. */
        @Volatile private var lastList: List<StravaCore.Route>? = null
    }

    private lateinit var ui: GymUi
    private lateinit var col: LinearLayout
    private var routes: List<StravaCore.Route>? = null
    private var loading = false
    private var error: String? = null
    private var reconnect = false
    private var busyId: String? = null
    private var gen = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ui = GymUi(this)
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false; fitsSystemWindows = true }
        col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(ui.dp(12), ui.dp(12), ui.dp(12), ui.dp(24)) }
        scroll.addView(col)
        setContentView(scroll)
        routes = lastList
        if (!handleCallback(intent)) load()
        render()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleCallback(intent) }

    /** True when [i] is Strava's sign-in answer (the list loads after the code exchange). */
    private fun handleCallback(i: Intent?): Boolean {
        val u = i?.data ?: return false
        if (u.scheme != "trainingtoday" || u.host != StravaCore.CALLBACK_DOMAIN || u.path != "/strava-routes") return false
        val code = u.getQueryParameter("code"); val state = u.getQueryParameter("state")
        val err = u.getQueryParameter("error"); val scope = u.getQueryParameter("scope")
        // the code is used once: don't run it again on rotation
        setIntent(Intent(this, StravaRoutesActivity::class.java))
        loading = true; error = null; render()
        Thread {
            val msg = runCatching { StravaRoutes.finish(applicationContext, code, state, err, scope) }.getOrElse { "Strava: ${ErrText.shown("StravaRoutesActivity connect", it, "couldn't connect · try again")}" }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                ui.toast(msg)
                loading = false
                if (RouteApis.stravaConnected(this)) load() else render()
            }
        }.start()
        return true
    }

    private fun load() {
        if (!RouteApis.stravaConnected(this)) { render(); return }
        val my = ++gen
        loading = true; error = null; reconnect = false
        render()
        Thread {
            val r = runCatching { StravaRoutes.routes(applicationContext) }.getOrElse { StravaRoutes.Res.Err("Couldn't load your routes: ${ErrText.shown("StravaRoutesActivity routes", it)}") }
            runOnUiThread {
                if (my != gen || isFinishing) return@runOnUiThread
                loading = false
                when (r) {
                    is StravaRoutes.Res.Ok -> { routes = r.v; lastList = r.v }
                    is StravaRoutes.Res.Err -> { error = r.msg; reconnect = r.reconnect }
                }
                render()
            }
        }.start()
    }

    private fun connect() {
        val u = StravaRoutes.authStart(this)
        if (u == null || !RouteApis.stravaConfigured(this)) { ui.toast("Enter the Client ID and Secret in Settings › Strava first."); openSettings(); return }
        runCatching { startActivity(WidgetRenderer.browserIntent(this, u)) }.onFailure { ui.toast("No browser to open Strava") }
    }

    private fun openSettings() {
        runCatching { startActivity(Intent(this, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_OPEN, "strava")) }
    }

    private fun pick(r: StravaCore.Route) {
        if (busyId != null) return
        busyId = r.id; render()
        Thread {
            val res = runCatching { StravaRoutes.downloadGpx(applicationContext, r.id) }.getOrElse { StravaRoutes.Res.Err("Couldn't download the route: ${ErrText.shown("StravaRoutesActivity gpx", it)}") }
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                busyId = null
                when (res) {
                    is StravaRoutes.Res.Ok -> openMap(res.v.absolutePath, r.name)
                    is StravaRoutes.Res.Err -> { ui.toast(res.msg); if (res.reconnect) { error = res.msg; reconnect = true } }
                }
                render()
            }
        }.start()
    }

    private fun openMap(path: String, title: String) {
        val i = Intent().setClassName(packageName, MAP_CLASS).putExtra("gpx", path).putExtra("title", title)
        runCatching { startActivity(i) }.onFailure { ui.toast("The route map isn't in this version of the app yet") }
    }

    private fun render() {
        col.removeAllViews()
        ui.header(col, "My Strava routes", "Your own routes · read only", onBack = { finish() })
        if (!RouteApis.stravaConfigured(this)) {
            val c = ui.card(col)
            ui.text(c, "Strava isn't set up on this phone yet.", 14f, GymColors.DIM)
            ui.button(c, "Open Settings › Strava", primary = true) { openSettings() }
            return
        }
        if (!RouteApis.stravaConnected(this)) {
            val c = ui.card(col)
            ui.text(c, if (loading) "Connecting to Strava…" else "Not connected to Strava.", 14f, GymColors.DIM)
            if (!loading) ui.button(c, "Connect Strava", primary = true) { connect() }
            return
        }
        val e = error
        if (e != null) {
            val c = ui.card(col)
            ui.text(c, e, 14f, GymColors.BAD)
            if (reconnect) ui.button(c, "Reconnect Strava", primary = true) { connect() } else ui.button(c, "Try again") { load() }
        }
        if (!StravaRoutes.hasPrivate(this)) {
            val c = ui.card(col)
            ui.text(c, "Only public routes may show. Reconnect to include your private routes.", 13f, GymColors.DIM)
            ui.button(c, "Reconnect Strava") { connect() }
        }
        val list = routes
        if (loading) ui.text(col, if (list == null) "Loading your routes…" else "Updating…", 13f, GymColors.DIM).setPadding(ui.dp(4), 0, 0, ui.dp(8))
        if (list != null) {
            if (list.isEmpty() && !loading) ui.text(ui.card(col), "No routes on your Strava account yet. Make one on strava.com or in the Strava app.", 14f, GymColors.DIM)
            for (r in list) {
                val c = ui.card(col)
                ui.text(c, r.name, 15f, GymColors.TEXT, bold = true)
                val extra = listOfNotNull(if (r.run == false) "ride" else null, if (r.isPrivate) "private" else null).joinToString(" · ")
                ui.text(c, StravaCore.line(r) + if (extra.isNotEmpty()) " · $extra" else "", 13f, GymColors.DIM, top = 2)
                if (busyId == r.id) ui.text(c, "Downloading GPX…", 12.5f, GymColors.LINK, top = 4)
                c.setOnClickListener { pick(r) }
            }
        }
        if (!loading) ui.button(col, "Refresh") { load() }
        ui.text(col, "Tap a route to open it on the map. Read only: nothing is ever changed on Strava.", 12f, GymColors.FAINT, top = 10)
    }
}

/** Settings › Strava: setup steps, the Client ID and Secret (encrypted), Connect / Disconnect and My Strava routes. */
object StravaUi {
    fun settingsSub(ctx: Context): String = when {
        RouteApis.stravaConnected(ctx) -> "Connected (read only)"
        RouteApis.stravaConfigured(ctx) -> "Keys saved · not connected"
        else -> "Your routes from Strava · optional"
    }

    fun settingsViews(a: Activity, note: (String) -> TextView, button: (String, () -> Unit) -> View, say: (String) -> Unit): List<View> {
        val d = a.resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val out = ArrayList<View>()
        fun line(t: String, color: Int = GymColors.TEXT, size: Float = 14f) = TextView(a).apply { text = t; setTextColor(color); textSize = size; setPadding(0, dp(6), 0, 0) }
        fun field(hint: String, secret: Boolean) = EditText(a).apply {
            this.hint = hint; setTextColor(GymColors.TEXT); setHintTextColor(GymColors.FAINT); textSize = 15f
            setBackgroundResource(R.drawable.input_bg); isSingleLine = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            inputType = if (secret) android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD else android.text.InputType.TYPE_CLASS_TEXT
        }

        out += line("Set up (once):", GymColors.DIM, 12.5f)
        out += line("1. Create a free API app at strava.com/settings/api.", GymColors.TEXT, 13.5f)
        out += line("2. Set its Authorization Callback Domain to: ${StravaCore.CALLBACK_DOMAIN}", GymColors.TEXT, 13.5f)
        out += line("3. Enter the app's Client ID and Client Secret below, then tap Connect Strava.", GymColors.TEXT, 13.5f)

        val status = line("", GymColors.TEXT)
        fun label() {
            status.text = when {
                RouteApis.stravaConnected(a) -> "✓ Connected (read only) · Client ID ${RouteKeys.masked(a, RouteKeys.STRAVA_ID) ?: ""} · " +
                    StravaCore.scopeStatus(StravaRoutes.scope(a))
                RouteApis.stravaConfigured(a) -> "Client ID and Secret saved · not connected yet"
                else -> "Not set up"
            }
        }
        label()
        out += status
        val idF = field("Client ID", false)
        val secF = field("Client Secret", true)
        out += idF; out += secF
        out += button("Save") {
            val id = RouteKeys.clean(idF.text.toString()); val sec = RouteKeys.clean(secF.text.toString())
            if (id.isEmpty() && sec.isEmpty()) { say("Enter the Client ID and Secret first."); return@button }
            val ok = (id.isEmpty() || RouteKeys.save(a, RouteKeys.STRAVA_ID, id)) && (sec.isEmpty() || RouteKeys.save(a, RouteKeys.STRAVA_SECRET, sec))
            idF.setText(""); secF.setText("")
            label(); say(if (ok) "✓ Saved (encrypted on this phone)" else "This phone couldn't store them securely, so they were not saved.")
        }
        out += button("Connect Strava") {
            val u = StravaRoutes.authStart(a)
            if (u == null || !RouteApis.stravaConfigured(a)) { say("Save the Client ID and Secret first."); return@button }
            runCatching { a.startActivity(WidgetRenderer.browserIntent(a, u)) }.onFailure { say("No browser to open Strava") }
        }
        out += button("Disconnect") { StravaRoutes.disconnect(a); label(); say("Strava disconnected on this phone.") }
        out += button("Remove keys") { StravaRoutes.removeKeys(a); label(); say("Strava keys removed from this phone.") }
        out += button("My Strava routes ›") { StravaRoutesActivity.open(a) }
        out += note("Read only: the app lists your routes and downloads their GPX; it never writes to Strava. The keys and sign-in are " +
            "encrypted on this phone and never logged. The same sign-in gives Routes its running popularity (Settings › Routes).")
        return out
    }
}
