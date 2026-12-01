package com.yidream.mdm

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import org.json.JSONObject

internal data class ManagedPermissionApp(
    val identity: ApkIdentity, val debuggable: Boolean, val runtimePermissions: Set<String>
)

internal interface ManagedPermissionGateway {
    fun installed(name: String): ManagedPermissionApp?
    fun state(name: String, permission: String): Int
    fun granted(name: String, permission: String): Boolean
    fun setState(name: String, permission: String, state: Int): Boolean
}

/** Grant only requested runtime permissions; special access and installation permissions stay with Android. */
internal class ManagedApplicationPermissions(
    private val context: Context,
    private val gateway: ManagedPermissionGateway = AndroidManagedPermissionGateway(context)
) {
    private val preferences = context.getSharedPreferences("yidream_music_permission_grants", Context.MODE_PRIVATE)

    fun apply(policy: DevicePolicy, reportIssue: (PolicyApplyIssue) -> Unit = {}): Boolean {
        if (!DeviceOwnerManager(context).isDeviceOwner()) {
            reportIssue(PolicyApplyIssue("not_device_owner"))
            return false
        }
        var applied = true
        for (name in musicPackages) {
            val owner = DeviceOwnerManager(context)
            if (!owner.isAppAllowedByPolicy(name, policy) || owner.isAppBlocked(name)) continue
            val app = gateway.installed(name) ?: continue
            if (app.runtimePermissions.isEmpty()) continue
            if (!trustApprovedInstallation(name, app, reportIssue)) {
                applied = false
                continue
            }
            val saved = runCatching { JSONObject(preferences.getString("previous:$name", "{}")!!) }.getOrNull()
            if (saved == null) {
                reportIssue(PolicyApplyIssue("local_cache_failed", name))
                applied = false
                continue
            }
            // Foreground location/audio permission is considered before a background counterpart.
            for (permission in app.runtimePermissions.sortedWith(compareBy<String> { "BACKGROUND" in it }.thenBy { it })) {
                val before = runCatching { gateway.state(name, permission) }.getOrNull()
                if (before == null) {
                    reportIssue(PolicyApplyIssue("permission_state_unavailable", name, permission))
                    applied = false
                    continue
                }
                if (before == DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED) {
                    if (!runCatching { gateway.granted(name, permission) }.getOrDefault(false)) {
                        reportIssue(PolicyApplyIssue("permission_grant_refused", name, permission))
                        applied = false
                    }
                    continue
                }
                if (!saved.has(permission)) {
                    val originallyGranted = runCatching { gateway.granted(name, permission) }.getOrNull()
                    if (originallyGranted == null) {
                        reportIssue(PolicyApplyIssue("permission_state_unavailable", name, permission))
                        applied = false
                        continue
                    }
                    saved.put(permission, JSONObject().put("state", before).put("granted", originallyGranted))
                    if (!preferences.edit().putString("previous:$name", saved.toString()).commit()) {
                        reportIssue(PolicyApplyIssue("local_cache_failed", name, permission))
                        applied = false
                        continue
                    }
                }
                val granted = runCatching {
                    gateway.setState(name, permission, DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED) &&
                        gateway.state(name, permission) == DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED &&
                        gateway.granted(name, permission)
                }.getOrDefault(false)
                if (!granted) {
                    reportIssue(PolicyApplyIssue("permission_grant_refused", name, permission))
                    applied = false
                }
            }
        }
        return applied
    }

    fun restore() {
        for (name in musicPackages) {
            val app = gateway.installed(name) ?: continue
            if (!matchesSavedIdentity(name, app.identity)) continue
            val previous = runCatching { JSONObject(preferences.getString("previous:$name", "{}")!!) }.getOrNull() ?: continue
            for (permission in previous.keys().asSequence().toList()) {
                val entry = previous.optJSONObject(permission) ?: continue
                val state = entry.optInt("state", -1)
                if (state !in 0..2 || permission !in app.runtimePermissions) continue
                val restored = runCatching {
                    // Another current policy wins if this is no longer our fixed grant.
                    if (gateway.state(name, permission) != DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED) true
                    else if (state == DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT) {
                        // DEFAULT releases management but does not itself undo a runtime grant.
                        val original = if (entry.optBoolean("granted")) DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
                            else DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
                        gateway.setState(name, permission, original) && gateway.setState(name, permission, state) &&
                            gateway.state(name, permission) == state && gateway.granted(name, permission) == entry.optBoolean("granted")
                    } else gateway.setState(name, permission, state) && gateway.state(name, permission) == state
                }.getOrDefault(false)
                if (restored) previous.remove(permission)
            }
            preferences.edit().putString("previous:$name", previous.toString()).commit()
        }
    }

    private fun trustApprovedInstallation(
        name: String, app: ManagedPermissionApp, reportIssue: (PolicyApplyIssue) -> Unit
    ): Boolean {
        val trusted = !app.debuggable && app.identity.packageName == name && app.identity.signers.isNotEmpty() &&
            (name != "com.jtech.zemer" || ZEMER_SIGNER in (app.identity.signers + app.identity.signingHistory)) &&
            (!preferences.contains("signers:$name") || matchesSavedIdentity(name, app.identity))
        if (!trusted) {
            reportIssue(PolicyApplyIssue("permission_identity_rejected", name))
            return false
        }
        if (preferences.contains("signers:$name")) return true
        // Zing/24Six inherit the administrator-approved installed identity. Subsequent
        // replacements must preserve that identity or PackageManager's verified key lineage.
        val stored = preferences.edit().putStringSet("signers:$name", app.identity.signers).commit()
        if (!stored) reportIssue(PolicyApplyIssue("local_cache_failed", name))
        return stored
    }

    private fun matchesSavedIdentity(name: String, identity: ApkIdentity): Boolean {
        val original = preferences.getStringSet("signers:$name", emptySet()).orEmpty()
        return original.isNotEmpty() && (original == identity.signers ||
            (original.size == 1 && identity.signers.size == 1 && original.single() in identity.signingHistory))
    }

    companion object {
        val musicPackages = setOf("com.jtech.zemer", "fm.jewishmusic.application", "app.tfs.prod")
        const val ZEMER_SIGNER = "89cd74c05a2bf5d50e742614926d5e5d015b9b344d8576963f130310347b10f5"
    }
}

internal class AndroidManagedPermissionGateway(private val context: Context) : ManagedPermissionGateway {
    private val manager get() = context.packageManager
    private val policy get() = context.getSystemService(DevicePolicyManager::class.java)!!
    private val admin get() = ComponentName(context, MyDeviceAdminReceiver::class.java)

    override fun installed(name: String): ManagedPermissionApp? = runCatching {
        @Suppress("DEPRECATION")
        val info = manager.getPackageInfo(name, PackageManager.GET_PERMISSIONS or PackageManager.MATCH_UNINSTALLED_PACKAGES)
        val app = requireNotNull(info.applicationInfo)
        if (app.flags and ApplicationInfo.FLAG_INSTALLED == 0) return null
        val dangerous = info.requestedPermissions.orEmpty().filterTo(mutableSetOf()) { permission ->
            @Suppress("DEPRECATION")
            runCatching { manager.getPermissionInfo(permission, 0).protectionLevel and PermissionInfo.PROTECTION_MASK_BASE ==
                PermissionInfo.PROTECTION_DANGEROUS }.getOrDefault(false)
        }
        ManagedPermissionApp(ApkMetadata(manager).installed(name) ?: return null,
            app.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0, dangerous)
    }.getOrNull()

    override fun state(name: String, permission: String) = policy.getPermissionGrantState(admin, name, permission)
    override fun granted(name: String, permission: String) = manager.checkPermission(permission, name) == PackageManager.PERMISSION_GRANTED
    override fun setState(name: String, permission: String, state: Int) = policy.setPermissionGrantState(admin, name, permission, state)
}
