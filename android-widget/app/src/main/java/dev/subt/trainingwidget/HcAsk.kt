package dev.subt.trainingwidget

import android.app.Activity
import android.os.Build
import androidx.health.connect.client.PermissionController

/**
 * Asks for Health Connect read permissions. On Android 14 and later they are the system's own runtime permissions, so they are asked with
 * [Activity.requestPermissions] (the answer comes to onRequestPermissionsResult); starting Health Connect's request screen as an activity fails
 * there ("Health Connect couldn't open"). Before Android 14, Health Connect's own screen (the answer comes to onActivityResult).
 */
object HcAsk {
    fun request(a: Activity, perms: Set<String>, req: Int, what: String): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= 34) a.requestPermissions(perms.toTypedArray(), req)
        else a.startActivityForResult(PermissionController.createRequestPermissionResultContract().createIntent(a, perms), req)
        true
    }.onFailure { DebugLog.error("Health Connect permission ($what)", it) }.getOrDefault(false)
}
