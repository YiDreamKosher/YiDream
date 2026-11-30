package com.yidream.mdm

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.MediaStore

/** Resolve firmware utilities by Android intent and system provenance, never by an app's label. */
internal class ProfileInstalledApplications(private val context: Context) {
    private val packages = context.packageManager
    @Suppress("DEPRECATION")
    private val flags = PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES

    @Suppress("DEPRECATION")
    val installed: Map<String, ApplicationInfo> = packages.getInstalledApplications(flags)
        .filter { it.flags and ApplicationInfo.FLAG_INSTALLED != 0 }.associateBy { it.packageName }

    private fun handlers(intent: Intent): Set<String> = packages.queryIntentActivities(intent, flags)
        .mapTo(mutableSetOf()) { it.activityInfo.packageName }

    val launchable: Set<String> = listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)
        .flatMap { handlers(Intent(Intent.ACTION_MAIN).addCategory(it)) }.toSet()

    val thirdParty: Set<String> = installed.values.filterNot(::system).mapTo(mutableSetOf()) { it.packageName }

    val videos: Set<String> = DeviceAppProfile.knownVideoPackages +
        listOf("video/*", "video/mp4", "video/webm").flatMap { mime ->
            handlers(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse("content://com.yidream.mdm/policy/video"), mime))
        } + installed.keys.filter { name ->
            @Suppress("DEPRECATION")
            runCatching { packages.getPackageInfo(name, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
                .contains("android.permission.READ_MEDIA_VIDEO") }.getOrDefault(false)
        }

    private val utilities: Map<String, Set<String>> = mapOf(
        "calculator" to handlers(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR)),
        "clock" to (handlers(Intent(AlarmClock.ACTION_SHOW_ALARMS)) + handlers(Intent(AlarmClock.ACTION_SET_ALARM))),
        "calendar" to handlers(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALENDAR)),
        "recorder" to handlers(Intent(MediaStore.Audio.Media.RECORD_SOUND_ACTION)),
        "notes" to setOf("com.android.notes", "com.android.notepad", "com.miui.notes",
            "com.samsung.android.app.notes", "com.sonymobile.notes", "com.huawei.notepad")
    )

    fun officialUtility(name: String, families: Set<String>): Boolean =
        installed[name]?.let(::system) == true && families.any { name in utilities[it].orEmpty() }

    private fun system(app: ApplicationInfo): Boolean =
        app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
}
