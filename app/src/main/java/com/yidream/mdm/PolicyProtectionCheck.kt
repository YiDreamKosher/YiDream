package com.yidream.mdm

import android.content.Context
import android.os.UserManager

/** Read-only explanation of the same effective restrictions used by the Home status. */
internal object PolicyProtectionCheck {
    fun inspect(context: Context): List<PolicyApplyIssue> = try {
        val owner = DeviceOwnerManager(context)
        if (!owner.isDeviceOwner()) listOf(PolicyApplyIssue("not_device_owner"))
        else {
            val users = requireNotNull(context.getSystemService(UserManager::class.java))
            buildList {
                if (!users.hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES)) {
                    add(PolicyApplyIssue("debugging_not_blocked"))
                }
                if (!users.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)) {
                    add(PolicyApplyIssue("unknown_sources_not_blocked"))
                }
                if (users.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS)) {
                    add(PolicyApplyIssue("app_updates_blocked"))
                }
                if (isNotEmpty() && !UnlockManager(context).hasKeyConfigured()) {
                    add(PolicyApplyIssue("maintenance_key_missing"))
                }
            }
        }
    } catch (_: Exception) {
        listOf(PolicyApplyIssue("security_state_unavailable"))
    }

    fun explanation(issue: PolicyApplyIssue): Int = when (issue.code) {
        "debugging_not_blocked" -> R.string.protection_debugging_not_blocked
        "unknown_sources_not_blocked" -> R.string.protection_unknown_sources_not_blocked
        "app_updates_blocked" -> R.string.protection_app_updates_blocked
        "maintenance_key_missing" -> R.string.protection_maintenance_key_missing
        else -> R.string.protection_state_unavailable
    }
}
