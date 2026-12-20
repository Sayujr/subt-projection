package dev.subt.trainingwidget

import android.app.Activity
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.NutritionRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import kotlinx.coroutines.runBlocking

/**
 * Every Health Connect permission the app uses, asked together once on the first open after an update that adds one
 * (steps read + write, food read + write, heart rate, HRV, resting heart rate, sleep). Saying no is kept: it isn't asked again
 * on open; each screen still has its own Allow button.
 */
object HcPerms {
    const val REQ = 4730
    /** Raise when the set below grows, so the next open asks again for the new ones. */
    private const val ROUND = 1

    val ALL: Set<String> get() = setOf(
        HealthPermission.getReadPermission(StepsRecord::class), HealthPermission.getWritePermission(StepsRecord::class),
        HealthPermission.getReadPermission(NutritionRecord::class), HealthPermission.getWritePermission(NutritionRecord::class),
        HealthPermission.getReadPermission(HeartRateRecord::class),
        HealthPermission.getReadPermission(HeartRateVariabilityRmssdRecord::class),
        HealthPermission.getReadPermission(RestingHeartRateRecord::class),
        HealthPermission.getReadPermission(SleepSessionRecord::class),
    )

    /** Heart rate read (gym sessions, run checks). */
    val HEART_RATE: String get() = HealthPermission.getReadPermission(HeartRateRecord::class)

    /** True when it asked (the caller then skips other pop-ups this time). */
    fun askOnOpen(a: Activity): Boolean {
        val sp = a.getSharedPreferences("hc_perms", Activity.MODE_PRIVATE)
        val roundDue = sp.getInt("asked_round", 0) < ROUND
        // Heart rate gets one ask of its own on open when it isn't granted, also for phones that used up the round above.
        // Saying no is kept, so it isn't asked again on every open.
        val hrDue = !sp.getBoolean("hr_asked", false)
        if (!roundDue && !hrDue) return false
        if (!StepsCheckRun.available(a)) return false
        val granted = runCatching { runBlocking { HealthConnectClient.getOrCreate(a).permissionController.getGrantedPermissions() } }.getOrNull() ?: return false
        sp.edit().putInt("asked_round", ROUND).putBoolean("hr_asked", true).apply()
        val missing = if (roundDue) ALL - granted else setOf(HEART_RATE) - granted
        if (missing.isEmpty()) return false
        DebugLog.decision(a, "Health Connect: asking on open for ${missing.size} permission(s)")
        return HcAsk.request(a, missing, REQ, if (roundDue) "all on open" else "heart rate on open")
    }
}
