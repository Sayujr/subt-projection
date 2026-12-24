package dev.subt.trainingwidget

import android.app.Activity
import android.content.Intent
import android.os.Build
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController

/**
 * Asks for Health Connect read permissions, trying in turn:
 *  1. Android 14 and later: the system's runtime permission request ([Activity.requestPermissions], answer in onRequestPermissionsResult);
 *  2. Health Connect's own request screen (answer in onActivityResult);
 *  3. Health Connect's screen of this app's permissions, to switch them on by hand;
 *  4. Health Connect's settings.
 * Each failure is logged; [lastError] keeps the last one so the toast can say why when nothing opened.
 */
object HcAsk {
    var lastError: String? = null
        private set

    fun request(a: Activity, perms: Set<String>, req: Int, what: String): Boolean {
        lastError = null
        val tries = ArrayList<Pair<String, () -> Unit>>()
        if (Build.VERSION.SDK_INT >= 34) tries += "system request" to { a.requestPermissions(perms.toTypedArray(), req) }
        tries += "Health Connect request" to { a.startActivityForResult(PermissionController.createRequestPermissionResultContract().createIntent(a, perms), req) }
        tries += "app permissions" to { a.startActivity(managePermissions(a)) }
        tries += "Health Connect settings" to { a.startActivity(Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)) }
        for ((name, go) in tries) {
            val r = runCatching { go() }
            if (r.isSuccess) { DebugLog.decision("Health Connect permission ($what): opened via $name"); return true }
            val e = r.exceptionOrNull()!!
            lastError = "$name: ${e.javaClass.simpleName}${e.message?.let { " ($it)" } ?: ""}"
            DebugLog.error("Health Connect permission ($what) via $name", e)
        }
        return false
    }

    /** "Health Connect couldn't open" plus the reason, short enough for a toast. */
    fun failText(): String = "Health Connect couldn't open · try again"   // the reason is in the debug log ([lastError] too)

    private fun managePermissions(a: Activity): Intent =
        if (Build.VERSION.SDK_INT >= 34) Intent("android.health.connect.action.MANAGE_HEALTH_PERMISSIONS").putExtra(Intent.EXTRA_PACKAGE_NAME, a.packageName)
        else Intent("androidx.health.ACTION_MANAGE_HEALTH_PERMISSIONS").setPackage("com.google.android.apps.healthdata").putExtra(Intent.EXTRA_PACKAGE_NAME, a.packageName)
}
