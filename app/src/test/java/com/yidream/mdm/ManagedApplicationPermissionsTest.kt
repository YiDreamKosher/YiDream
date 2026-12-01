package com.yidream.mdm

import android.app.admin.DevicePolicyManager
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PermissionInfo
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 34])
class ManagedApplicationPermissionsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val microphone = "android.permission.RECORD_AUDIO"
    private val contacts = "android.permission.READ_CONTACTS"

    private class Gateway : ManagedPermissionGateway {
        val apps = mutableMapOf<String, ManagedPermissionApp>()
        val states = mutableMapOf<Pair<String, String>, Int>()
        val actual = mutableMapOf<Pair<String, String>, Boolean>()
        val changes = mutableListOf<Triple<String, String, Int>>()
        var refuse = false
        var stateUnavailable = false
        override fun installed(name: String) = apps[name]
        override fun state(name: String, permission: String): Int {
            check(!stateUnavailable) { "A private platform exception must not enter diagnostics" }
            return states[name to permission] ?: 0
        }
        override fun granted(name: String, permission: String) = actual[name to permission] ?: false
        override fun setState(name: String, permission: String, state: Int): Boolean {
            changes.add(Triple(name, permission, state))
            if (refuse) return false
            states[name to permission] = state
            if (state != DevicePolicyManager.PERMISSION_GRANT_STATE_DEFAULT) {
                actual[name to permission] = state == DevicePolicyManager.PERMISSION_GRANT_STATE_GRANTED
            }
            return true
        }
    }

    private fun configureOwner() {
        val owner = DeviceOwnerManager(context)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        // The gateway models permission/signature results; the real package inventory
        // must also contain the apps so DPM visibility checks see installed packages.
        for (name in ManagedApplicationPermissions.musicPackages) {
            shadowOf(context.packageManager).installPackage(PackageInfo().apply {
                packageName = name
                applicationInfo = ApplicationInfo().apply {
                    packageName = name; flags = ApplicationInfo.FLAG_INSTALLED; enabled = true
                }
            })
            assertFalse(owner.isAppBlocked(name))
        }
    }

    private fun app(name: String, signer: String = "a".repeat(64), debug: Boolean = false) =
        ManagedPermissionApp(ApkIdentity(name, 1, setOf(signer)), debug, setOf(microphone, contacts))

    @Test fun refusedAndUnreadablePermissionsReportOnlyTheirCategoryPackageAndPermission() {
        configureOwner()
        val name = "fm.jewishmusic.application"
        val gateway = Gateway().apply { apps[name] = app(name); refuse = true }
        val controller = ManagedApplicationPermissions(context, gateway)
        val rules = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3")
        val issues = mutableListOf<PolicyApplyIssue>()
        assertFalse(controller.apply(rules, issues::add))
        assertEquals(setOf(PolicyApplyIssue("permission_grant_refused", name, contacts),
            PolicyApplyIssue("permission_grant_refused", name, microphone)), issues.toSet())
        assertFalse(gateway.granted(name, microphone))
        issues.clear()
        gateway.stateUnavailable = true
        assertFalse(controller.apply(rules, issues::add))
        assertEquals(setOf(PolicyApplyIssue("permission_state_unavailable", name, contacts),
            PolicyApplyIssue("permission_state_unavailable", name, microphone)), issues.toSet())
    }

    @Test fun anUntrustedMusicIdentityReportsItsPackageWithoutGrantingPermissions() {
        configureOwner()
        val name = "com.jtech.zemer"
        val gateway = Gateway().apply { apps[name] = app(name) }
        val issues = mutableListOf<PolicyApplyIssue>()
        assertFalse(ManagedApplicationPermissions(context, gateway).apply(
            DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3"), issues::add))
        assertEquals(listOf(PolicyApplyIssue("permission_identity_rejected", name)), issues)
        assertTrue(gateway.changes.isEmpty())
    }

    @Test fun grantsOnlyApprovedMusicAppsAndReleasesItsOwnGrantWithoutLosingTheOriginalRuntimeDecision() {
        configureOwner()
        val name = "fm.jewishmusic.application"
        val gateway = Gateway().apply {
            apps[name] = app(name)
            actual[name to contacts] = true // The user had already granted contacts.
            apps["com.example.unrelated"] = app("com.example.unrelated")
        }
        val controller = ManagedApplicationPermissions(context, gateway)
        assertTrue(controller.apply(DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3")))
        assertEquals(1, gateway.state(name, microphone))
        assertTrue(gateway.granted(name, microphone))
        assertTrue(gateway.changes.all { it.first == name })
        controller.restore()
        assertEquals(0, gateway.state(name, microphone))
        assertFalse(gateway.granted(name, microphone))
        assertEquals(0, gateway.state(name, contacts))
        assertTrue(gateway.granted(name, contacts))
    }

    @Test fun explicitAppDenialOrVideoDenialPreventsAutomaticPermissionGrant() {
        configureOwner()
        val name = "app.tfs.prod"
        val gateway = Gateway().apply { apps[name] = app(name) }
        val controller = ManagedApplicationPermissions(context, gateway)
        assertTrue(controller.apply(DevicePolicy(1, mapOf(name to false), emptyMap(), deviceProfile = "mp3")))
        assertTrue(controller.apply(DevicePolicy(2, emptyMap(), emptyMap(), deviceProfile = "mp3", videoDenials = setOf(name))))
        assertTrue(gateway.changes.isEmpty())
        assertTrue(controller.apply(DevicePolicy(3, emptyMap(), emptyMap(), deviceProfile = "mp3")))
        assertEquals(2, gateway.changes.size)
    }

    @Test fun rejectsDebugOrWrongZemerIdentityAndDoesNotPretendThePlatformGrantedARefusedPermission() {
        configureOwner()
        val name = "com.jtech.zemer"
        val gateway = Gateway().apply { apps[name] = app(name) }
        val controller = ManagedApplicationPermissions(context, gateway)
        val policy = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3")
        assertFalse(controller.apply(policy))
        assertTrue(gateway.changes.isEmpty())
        gateway.apps[name] = app(name, ManagedApplicationPermissions.ZEMER_SIGNER, debug = true)
        assertFalse(controller.apply(policy))
        gateway.apps[name] = app(name, ManagedApplicationPermissions.ZEMER_SIGNER)
        gateway.refuse = true
        assertFalse(controller.apply(policy))
        assertFalse(gateway.granted(name, microphone))
    }

    @Test fun anotherCurrentPolicyAndAnUnrelatedReplacementSignerAreNotOverwrittenOnRemoval() {
        configureOwner()
        val name = "fm.jewishmusic.application"
        val gateway = Gateway().apply { apps[name] = app(name) }
        val controller = ManagedApplicationPermissions(context, gateway)
        val policy = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3")
        assertTrue(controller.apply(policy))
        gateway.states[name to microphone] = DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED
        controller.restore()
        assertEquals(DevicePolicyManager.PERMISSION_GRANT_STATE_DENIED, gateway.state(name, microphone))
        gateway.apps[name] = app(name, "b".repeat(64))
        gateway.changes.clear()
        assertFalse(controller.apply(policy))
        controller.restore()
        assertTrue(gateway.changes.isEmpty())
    }

    @Test fun theAndroidGatewayExcludesNormalSpecialAndSignaturePermissions() {
        val name = "app.tfs.prod"
        val runtime = "com.example.requested.runtime"
        val special = "com.example.requested.special"
        val packages = shadowOf(context.packageManager)
        packages.addPermissionInfo(PermissionInfo().apply { this.name = runtime; protectionLevel = PermissionInfo.PROTECTION_DANGEROUS })
        packages.addPermissionInfo(PermissionInfo().apply { this.name = special; protectionLevel = PermissionInfo.PROTECTION_SIGNATURE })
        packages.installPackage(PackageInfo().apply {
            packageName = name
            applicationInfo = ApplicationInfo().apply { packageName = name; flags = ApplicationInfo.FLAG_INSTALLED }
            requestedPermissions = arrayOf(runtime, special, "android.permission.INTERNET", "android.permission.REQUEST_INSTALL_PACKAGES")
        })
        assertEquals(setOf(runtime), AndroidManagedPermissionGateway(context).installed(name)?.runtimePermissions)
    }
}
