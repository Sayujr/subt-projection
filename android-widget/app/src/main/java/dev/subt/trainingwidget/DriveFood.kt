package dev.subt.trainingwidget

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.LinearLayout
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONObject
import java.io.IOException
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit

/**
 * Closed Cadence days from Google Drive. Two ways: files you pick in Android's file picker (no sign-in), or, once you connect Google Drive,
 * new files from Cadence's folder on their own. Read only: nothing in Drive is ever changed. The days go through [FoodImport.take], exactly
 * like a shared day. The access token is asked from Google each time and is never stored or logged.
 */
object DriveFood {
    const val REQ_FILES = 7301
    const val REQ_AUTH = 7302
    const val FOLDER = "Cadence → Training Today"
    private const val SCOPE = "https://www.googleapis.com/auth/drive.readonly"
    private const val API = "https://www.googleapis.com/drive/v3/files"
    private const val EVERY_MS = 30 * 60_000L
    private val NAME = Regex("""cadence-(\d{4}-\d{2}-\d{2})-v(\d+)\.json""")

    // ---------------------------------------------------------------- pure

    data class Item(val id: String, val name: String) {
        private val m = NAME.matchEntire(name)
        val date: LocalDate? = m?.groupValues?.get(1)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val version: Long = m?.groupValues?.get(2)?.toLongOrNull() ?: -1
    }

    /** Files not read yet, oldest day first; of several versions of a day only the highest. */
    fun toRead(all: List<Item>, seen: Set<String>): List<Item> = all.filter { it.date != null }.groupBy { it.date!! }
        .map { (_, l) -> l.maxBy { it.version } }.filter { it.id !in seen }.sortedBy { it.date }

    fun items(json: String): List<Item> = JSONObject(json).optJSONArray("files")?.let { a ->
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { Item(it.optString("id"), it.optString("name")) } } ?: emptyList()

    fun folderQuery() = "name = '$FOLDER' and mimeType = 'application/vnd.google-apps.folder' and 'me' in owners and trashed = false"

    // ---------------------------------------------------------------- state

    private fun sp(ctx: Context) = ctx.getSharedPreferences("food", Context.MODE_PRIVATE)
    fun on(ctx: Context) = sp(ctx).getBoolean("drive_on", false)
    private fun seen(ctx: Context): Set<String> = sp(ctx).getStringSet("drive_seen", emptySet())!!.toSet()
    private fun line(ctx: Context, s: String, bad: Boolean) = sp(ctx).edit().putString("drive_line", s).putBoolean("drive_bad", bad).putLong("drive_at", System.currentTimeMillis()).apply()
    fun disconnect(ctx: Context) = sp(ctx).edit().remove("drive_on").remove("drive_line").remove("drive_bad").remove("drive_at").apply()

    // ---------------------------------------------------------------- reading

    private class Setup(msg: String) : Exception(msg)

    private fun request() = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(SCOPE))).build()

    /** A fresh token without asking you anything; throws when Google wants you to sign in again. */
    private fun token(ctx: Context): String {
        val r = try { Tasks.await(Identity.getAuthorizationClient(ctx).authorize(request()), 30, TimeUnit.SECONDS) }
        catch (e: ExecutionException) { throw Setup(why(e.cause)) }
        if (r.hasResolution()) throw Setup("Google wants you to connect again")
        return r.accessToken ?: throw Setup("Google gave no access")
    }

    /** 10 is Google's "developer error": the app isn't registered in a Google Cloud project yet. */
    private fun why(e: Throwable?): String = if ((e as? ApiException)?.statusCode == 10) "Google doesn't know this app yet: do the one-time setup first" else "Google sign-in didn't work" + ((e as? ApiException)?.let { " (${it.statusCode})" } ?: "")

    private fun get(url: String, token: String): String {
        val c = Net.open(URL(url))
        try {
            c.connectTimeout = 15_000; c.readTimeout = 20_000
            c.setRequestProperty("Authorization", "Bearer $token")
            val code = c.responseCode
            if (code == 401 || code == 403) throw Setup("Google Drive refused ($code): connect again, or switch on the Drive API in the setup")
            if (code != 200) throw IOException("Google Drive answered $code")
            return c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    /** Takes in what is new; the result lines are the same as for a shared day. Blocking. */
    @Synchronized fun sync(ctx: Context, fetch: ((String) -> String)? = null): List<FoodImport.Result> {
        val out = ArrayList<FoodImport.Result>()
        try {
            val f = fetch ?: token(ctx).let { t -> { u: String -> get(u, t) } }
            val dirs = items(f("$API?q=${enc(folderQuery())}&fields=${enc("files(id,name)")}"))
            if (dirs.isEmpty()) { line(ctx, "No folder “$FOLDER” in your Drive", true); return out }
            val all = ArrayList<Item>()
            for (dir in dirs) {
                var page: String? = null
                do {
                    val j = f("$API?q=${enc("'${dir.id}' in parents and trashed = false")}&pageSize=200&fields=${enc("nextPageToken,files(id,name)")}" + (page?.let { "&pageToken=${enc(it)}" } ?: ""))
                    all += items(j); page = JSONObject(j).optString("nextPageToken").ifBlank { null }
                } while (page != null)
            }
            val done = seen(ctx).toMutableSet()
            for (it0 in toRead(all, done)) {
                val r = FoodImport.take(ctx, f("$API/${it0.id}?alt=media"))
                out += r
                // a day that couldn't be written is tried again next time
                if (r.none { it.error != null }) { done += it0.id; sp(ctx).edit().putStringSet("drive_seen", done.toSet()).apply() }
            }
            val bad = out.count { it.error != null || it.rejected != null }
            line(ctx, if (out.isEmpty()) "Nothing new" else "${out.size - bad} day${if (out.size - bad == 1) "" else "s"} taken in" + (if (bad > 0) ", $bad not" else ""), bad > 0)
        } catch (e: Setup) { line(ctx, e.message!!, true); DebugLog.decision(ctx, "drive food: ${e.message}")
        } catch (e: Exception) { line(ctx, "Couldn't read Drive: ${ErrText.plain(e)}", true); DebugLog.error("drive food", e) }
        return out
    }

    fun syncIfDue(ctx: Context, every: Long = EVERY_MS): List<FoodImport.Result> =
        if (!on(ctx) || System.currentTimeMillis() - sp(ctx).getLong("drive_at", 0) < every) emptyList() else sync(ctx)

    // ---------------------------------------------------------------- picking and connecting

    fun pick(a: Activity) {
        try {
            @Suppress("DEPRECATION")
            a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true), REQ_FILES)
        } catch (e: android.content.ActivityNotFoundException) { GymUi(a).toast("This phone has no file picker") }
    }

    fun picked(data: Intent?): List<Uri> = data?.clipData?.let { c -> (0 until c.itemCount).mapNotNull { c.getItemAt(it).uri } } ?: listOfNotNull(data?.data)

    /** The picked files, one after the other. Blocking. */
    fun read(ctx: Context, uris: List<Uri>): List<FoodImport.Result> = uris.flatMap { u ->
        runCatching { FoodImport.take(ctx, ctx.contentResolver.openInputStream(u)!!.use { s -> s.readBytes().takeIf { it.size < 2_000_000 }!!.toString(Charsets.UTF_8) }) }
            .getOrElse { listOf(FoodImport.Result(null, null, null, rejected = "couldn't open the file")) }
    }.sortedBy { it.dateText }

    /** Asks Google; [done] with true once connected. Google's own screen may open first ([REQ_AUTH]). */
    fun connect(a: Activity, done: (Boolean) -> Unit) {
        Identity.getAuthorizationClient(a).authorize(request()).addOnSuccessListener { r ->
            val p = r.pendingIntent
            if (r.hasResolution() && p != null) runCatching {
                @Suppress("DEPRECATION") a.startIntentSenderForResult(p.intentSender, REQ_AUTH, null, 0, 0, 0)
            }.onFailure { line(a, "Google's sign-in didn't open", true); done(false) } else { connected(a); done(true) }
        }.addOnFailureListener { line(a, why(it), true); done(false) }
    }
    fun answered(a: Activity, data: Intent?): Boolean = try {
        (Identity.getAuthorizationClient(a).getAuthorizationResultFromIntent(data).accessToken != null).also { if (it) connected(a) else line(a, "Google gave no access", true) }
    } catch (e: ApiException) { line(a, why(e), true); false }
    private fun connected(ctx: Context) = sp(ctx).edit().putBoolean("drive_on", true).remove("drive_line").apply()

    /** What Google's one-time setup asks for: this app's name and the fingerprint of its key (both public). */
    fun setup(ctx: Context): String {
        val sha = runCatching {
            @Suppress("DEPRECATION")
            val s = if (android.os.Build.VERSION.SDK_INT >= 28) ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!.apkContentsSigners[0]
                else ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures!![0]
            MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString(":") { "%02X".format(it) }
        }.getOrDefault("not readable")
        return "Package name: ${ctx.packageName}\nSHA-1: $sha"
    }

    /** The lines in Food › Settings. */
    fun settings(ui: GymUi, c: LinearLayout, pick: () -> Unit, connect: () -> Unit, check: () -> Unit, redraw: () -> Unit) {
        val a = ui.a; val s = sp(a)
        ui.text(c, "Cadence days from Google Drive", 14f, top = 12)
        val l = s.getString("drive_line", null); val at = s.getLong("drive_at", 0)
        ui.text(c, when {
            l != null -> l + if (at > 0) " · " + Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).let { "%02d:%02d".format(it.hour, it.minute) } else ""
            on(a) -> "Connected"
            else -> "Pick the files yourself, or connect once and new days come on their own"
        }, 12.5f, if (l != null && s.getBoolean("drive_bad", false)) GymColors.WARN else GymColors.DIM, top = 2)
        if (on(a)) ui.smallButtons(c, listOf(Triple("Check now", true, check), Triple("Disconnect", false) { disconnect(a); redraw() }))
        else ui.smallButtons(c, listOf(Triple("Pick files", true, pick), Triple("Connect Drive", false) {
            android.app.AlertDialog.Builder(a).setTitle("Connect Google Drive?")
                .setMessage("Google will let this app read your Drive. It has no narrower permission for files another app made. Training Today only opens the folder “$FOLDER”, never changes anything, and you can disconnect here or in your Google account.\n\nThis needs a one-time setup in Google Cloud with these two lines:\n\n${setup(a)}")
                .setPositiveButton("Connect") { _, _ -> connect() }
                .setNeutralButton("Copy the two lines") { _, _ ->
                    (a.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).setPrimaryClip(android.content.ClipData.newPlainText("Google setup", setup(a))); ui.toast("Copied") }
                .setNegativeButton("Cancel", null).show(); Unit
        }))
    }
}
