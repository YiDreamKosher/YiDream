package com.yidream.mdm

import android.content.Context
import android.os.UserManager
import android.util.Base64
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PolicyProtectionCheckTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val owner get() = DeviceOwnerManager(context)
    private fun codes() = PolicyProtectionCheck.inspect(context).map { it.code }.toSet()

    @Before fun clear() {
        context.getSharedPreferences("yidream_unlock", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test fun anUnconfiguredPhoneNeverClaimsItsSecuritySettingsAreReady() {
        assertEquals(setOf("not_device_owner"), codes())
    }

    @Test fun missingLocksAreExplainedWithoutChangingTheDeviceRestrictions() {
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        assertEquals(setOf("debugging_not_blocked", "unknown_sources_not_blocked", "maintenance_key_missing"), codes())
        val users = requireNotNull(context.getSystemService(UserManager::class.java))
        assertFalse(users.hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES))
        assertFalse(users.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES))
    }

    @Test fun aBlanketInstallationBlockIsReportedWithoutSilentlyUnlockingIt() {
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        owner.dpm.addUserRestriction(owner.adminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES)
        owner.dpm.addUserRestriction(owner.adminComponent, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
        owner.dpm.addUserRestriction(owner.adminComponent, UserManager.DISALLOW_INSTALL_APPS)
        UnlockManager(context).storeIntermediateKey(Base64.encodeToString(ByteArray(32) { 7 }, Base64.NO_WRAP))
        assertEquals(setOf("app_updates_blocked"), codes())
        assertTrue(requireNotNull(context.getSystemService(UserManager::class.java))
            .hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS))
    }

    @Test fun healthyStatusMatchesTheExistingUpdateCompatibleLockdownContract() {
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        owner.dpm.addUserRestriction(owner.adminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES)
        owner.dpm.addUserRestriction(owner.adminComponent, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
        assertTrue(owner.hasUpdateCompatibleLockdown())
        assertTrue(codes().isEmpty())
    }
}
