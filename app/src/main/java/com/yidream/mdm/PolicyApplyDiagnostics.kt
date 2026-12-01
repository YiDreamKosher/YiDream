package com.yidream.mdm

import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/** Only finite failure categories and Android identifiers may leave the device. */
internal data class PolicyApplyIssue(
    val code: String,
    val packageName: String? = null,
    val permission: String? = null
) {
    init { require(code in codes) }

    companion object {
        private val codes = setOf(
            "not_device_owner", "critical_package_conflict", "installation_channel_conflict",
            "unmanaged_package_conflict", "visibility_state_failed", "hide_refused", "restore_refused",
            "permission_identity_rejected", "permission_state_unavailable", "permission_grant_refused",
            "local_cache_failed", "debugging_not_blocked", "unknown_sources_not_blocked",
            "app_updates_blocked", "maintenance_key_missing", "security_state_unavailable"
        )
    }
}

internal class PolicyApplyDiagnostics {
    private val failures = linkedSetOf<PolicyApplyIssue>()
    private val identifier = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

    fun record(issue: PolicyApplyIssue) {
        if (failures.size >= 12) return
        failures.add(issue.copy(
            packageName = issue.packageName?.takeIf { it.length <= 200 && identifier.matches(it) },
            permission = issue.permission?.takeIf { it.length <= 200 && identifier.matches(it) }
        ))
    }

    fun toJson(): JSONObject = JSONObject()
        .put("app_version", BuildConfig.VERSION_NAME)
        .put("app_version_code", BuildConfig.VERSION_CODE)
        .put("android_sdk", Build.VERSION.SDK_INT)
        .put("failures", JSONArray(failures.map { issue ->
            JSONObject().put("code", issue.code).apply {
                issue.packageName?.let { put("package_name", it) }
                issue.permission?.let { put("permission", it) }
            }
        }))
}
