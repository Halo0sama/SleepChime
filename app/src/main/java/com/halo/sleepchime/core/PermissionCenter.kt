package com.halo.sleepchime.core

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import com.halo.sleepchime.core.model.PermissionSnapshot

/** 需要用户 / Shizuku 授权的各项系统能力。 */
enum class AppPermission {
    NOTIFICATIONS,
    EXACT_ALARM,
    FULL_SCREEN_INTENT,
    DND_ACCESS,
    BATTERY_OPTIMIZATION,
    HEALTH_CONNECT,
    SHIZUKU,
}

/** 系统权限的检查与设置页跳转。Health Connect / Shizuku 的状态由 AppRepository 合并。 */
class PermissionCenter(private val context: Context) {

    private val nm = context.getSystemService(NotificationManager::class.java)
    private val am = context.getSystemService(AlarmManager::class.java)
    private val pm = context.getSystemService(PowerManager::class.java)

    fun systemSnapshot(): PermissionSnapshot = PermissionSnapshot(
        notifications = notificationsGranted(),
        exactAlarm = canScheduleExactAlarms(),
        fullScreenIntent = canUseFullScreenIntent(),
        dndAccess = nm.isNotificationPolicyAccessGranted,
        batteryUnrestricted = pm.isIgnoringBatteryOptimizations(context.packageName),
    )

    fun notificationsGranted(): Boolean =
        if (Build.VERSION.SDK_INT >= 33) {
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            nm.areNotificationsEnabled()
        }

    fun canScheduleExactAlarms(): Boolean = am.canScheduleExactAlarms()

    fun canUseFullScreenIntent(): Boolean =
        if (Build.VERSION.SDK_INT >= 34) nm.canUseFullScreenIntent() else true

    fun settingsIntent(permission: AppPermission): Intent? = when (permission) {
        AppPermission.NOTIFICATIONS -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)

        AppPermission.EXACT_ALARM -> Intent(
            Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
            Uri.fromParts("package", context.packageName, null),
        )

        AppPermission.FULL_SCREEN_INTENT ->
            if (Build.VERSION.SDK_INT >= 34) {
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
                    .setData(Uri.fromParts("package", context.packageName, null))
            } else {
                appDetailsIntent()
            }

        AppPermission.DND_ACCESS -> Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)

        AppPermission.BATTERY_OPTIMIZATION -> Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.fromParts("package", context.packageName, null),
        )

        AppPermission.HEALTH_CONNECT -> appDetailsIntent()

        AppPermission.SHIZUKU -> context.packageManager.getLaunchIntentForPackage(SHIZUKU_PACKAGE)
    }

    fun appDetailsIntent(): Intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    )

    companion object {
        const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
    }
}
