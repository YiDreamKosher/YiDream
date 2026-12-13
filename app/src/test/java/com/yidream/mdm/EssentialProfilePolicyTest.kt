package com.yidream.mdm

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EssentialProfilePolicyTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun absentApplicationRulesDoNotCreateAnApplicationFailure() = runBlocking {
        val owner = DeviceOwnerManager(context)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        val issues = mutableListOf<PolicyApplyIssue>()
        val rules = DevicePolicy(1, mapOf("com.example.absentallowed" to true,
            "com.example.absentblocked" to false), emptyMap(), deviceProfile = "mp3")
        assertTrue(owner.applyRemoteAppPolicy(rules, issues::add) {})
        assertTrue(issues.isEmpty())
    }

    @Test fun aProtectedApplicationDenialIsReportedAndTheComponentStaysAvailable() = runBlocking {
        val owner = DeviceOwnerManager(context)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        val name = "com.android.phone"
        install(name, system = true)
        val issues = mutableListOf<PolicyApplyIssue>()
        assertFalse(owner.applyRemoteAppPolicy(DevicePolicy(1, mapOf(name to false), emptyMap()), issues::add) {})
        assertEquals(listOf(PolicyApplyIssue("critical_package_conflict", name)), issues)
        assertFalse(owner.isAppBlocked(name))
    }

    @Test fun anInstalledStoreAllowanceReportsTheInstallationChannelConflict() = runBlocking {
        val owner = DeviceOwnerManager(context)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        val name = "com.android.vending"
        install(name, system = true)
        val issues = mutableListOf<PolicyApplyIssue>()
        assertFalse(owner.applyRemoteAppPolicy(DevicePolicy(1, mapOf(name to true), emptyMap()), issues::add) {})
        assertEquals(listOf(PolicyApplyIssue("installation_channel_conflict", name)), issues)
    }

    @Test fun openProfileRestoresOnlyYiDreamProfileAppsAndKeepsExplicitBlocks() = runBlocking {
        val owner = DeviceOwnerManager(context)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        val usbHidden = "com.vendor.usbhidden"
        val blocked = "com.vendor.explicitlyblocked"
        val externallyHidden = "com.vendor.externallyhidden"
        val store = "com.android.vending"
        for (name in listOf(usbHidden, blocked, externallyHidden, store)) install(name, system = true)
        assertTrue(owner.dpm.setApplicationHidden(owner.adminComponent, externallyHidden, true))
        assertTrue(owner.applyUsbAppProfile(UsbAppProfile(UsbAppProfileType.QIN, emptySet())))
        assertTrue(owner.isAppBlocked(usbHidden))
        assertTrue(owner.isAppBlocked(blocked))
        assertTrue(owner.isAppBlocked(store))

        val open = DevicePolicy(2, mapOf(blocked to false), emptyMap(), deviceProfile = "open")
        assertTrue(owner.applyRemoteAppPolicy(open) {})
        assertFalse(owner.isAppBlocked(usbHidden))
        assertTrue(owner.isAppBlocked(blocked))
        assertTrue(owner.isAppBlocked(externallyHidden))
        assertTrue(owner.isAppBlocked(store))
        assertTrue(owner.isDeviceOwner())

        assertTrue(owner.dpm.setApplicationHidden(owner.adminComponent, usbHidden, true))
        assertTrue(owner.applyRemoteAppPolicy(open.copy(revision = 3, apps = emptyMap())) {})
        assertTrue(owner.isAppBlocked(usbHidden))
        assertFalse(owner.isAppBlocked(blocked))
    }

    @Test fun openUsbProfileKeepsAppsVisibleExceptForDeviceOverrides() {
        val json = JSONObject("""{
            "app_profile":"open","allowed_packages":[],"utility_families":[],
            "app_overrides":{"com.example.blocked":false}
        }""")
        val profile = requireNotNull(UsbAppProfile.parse(json))
        val packages = setOf("com.example.newapp", "com.example.blocked")
        assertEquals(UsbAppProfileType.OPEN, profile.type)
        assertEquals(
            UsbAppProfile.Changes(hide = setOf("com.example.blocked"), restore = setOf("com.example.newapp")),
            profile.changes(packages, packages, remoteRules = mapOf("com.example.newapp" to false))
        )
        assertTrue(runCatching {
            UsbAppProfile.parse(json.put("allowed_packages", JSONArray(listOf("com.example.newapp"))))
        }.isFailure)
    }

    @Test fun firmwarePlayServicesRemainAvailableWhenVideoPermissionMakesThemAProfileCandidate() = runBlocking {
        val owner = DeviceOwnerManager(context)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        val name = "com.google.android.gms"
        val rules = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3", profileApps = emptySet())
        for (provenance in listOf(ApplicationInfo.FLAG_SYSTEM, ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) {
            installBackgroundVideoPackage(name, provenance)
            val inventory = ProfileInstalledApplications(context)
            assertTrue(name in inventory.videos)
            assertFalse(name in inventory.launchable)
            val issues = mutableListOf<PolicyApplyIssue>()
            assertTrue(owner.applyRemoteAppPolicy(rules, issues::add) {})
            assertTrue(issues.isEmpty())
            assertFalse(owner.isAppBlocked(name))
            assertFalse(owner.setAppBlocked(name, true))
            assertTrue(owner.applyUsbAppProfile(UsbAppProfile(UsbAppProfileType.MP3, emptySet())))
            assertFalse(owner.isAppBlocked(name))
            // Infrastructure visibility does not grant an application allowance in the profile.
            assertFalse(owner.isAppAllowedByPolicy(name, rules))
        }
    }

    @Test fun aThirdPartyPlayServicesNameAndUnlistedSystemFilesRemainBlocked() = runBlocking {
        val owner = DeviceOwnerManager(context)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        val impostor = "com.google.android.gms"
        val files = "com.google.android.apps.nbu.files"
        installBackgroundVideoPackage(impostor)
        installBackgroundVideoPackage(files, ApplicationInfo.FLAG_SYSTEM)
        val rules = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3", profileApps = emptySet())
        assertTrue(owner.applyRemoteAppPolicy(rules) {})
        assertTrue(owner.isAppBlocked(impostor))
        assertTrue(owner.isAppBlocked(files))
    }

    @Test fun anExplicitFirmwarePlayServicesDenialStillReportsAProtectedPackageConflict() = runBlocking {
        val owner = DeviceOwnerManager(context)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        val name = "com.google.android.gms"
        installBackgroundVideoPackage(name, ApplicationInfo.FLAG_SYSTEM)
        val issues = mutableListOf<PolicyApplyIssue>()
        assertFalse(owner.applyRemoteAppPolicy(DevicePolicy(1, mapOf(name to false), emptyMap(),
            deviceProfile = "mp3", profileApps = emptySet()), issues::add) {})
        assertEquals(listOf(PolicyApplyIssue("critical_package_conflict", name)), issues)
        assertFalse(owner.isAppBlocked(name))
    }

    @Test fun modernProfileAndVideoExceptionsSurviveOfflineCachingAndRespectEmptyOwnerDefaults() {
        val json = JSONObject("""{"revision":12,"apps":{},"sites":{},"device_profile":"mp3",
            "profile_apps":["com.example.allowed"],"utility_families":[],"video_blocked":true,
            "video_exceptions":[],"video_capable_packages":["com.example.allowed"],
            "video_exception_utility_families":[],"video_denials":[]}""")
        val blocked = DevicePolicy.parse(json)
        assertFalse(blocked.allowsApp("com.example.allowed"))
        assertFalse(blocked.allowsApp("com.jtech.zemer"))
        val excepted = DevicePolicy.parse(json.put("video_exceptions", JSONArray(listOf("com.example.allowed"))))
        assertTrue(excepted.allowsApp("com.example.allowed"))
        val saved = excepted.toBootCache(7)
        assertEquals(excepted, DevicePolicy.restoreBootCache(saved, 7, saved.getLong("checked_elapsed")))
        val empty = DevicePolicy.parse(json.put("profile_apps", JSONArray()))
        assertFalse(empty.allowsApp("com.example.allowed"))
        assertFalse(empty.allowsApp("com.jtech.zemer"))
    }

    @Test fun retainedTwelveAreAllowedButAnAppGrantDoesNotSilentlyAllowFilesVideo() {
        val baseline = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3")
        for (pkg in listOf("com.jtech.zemer", "fm.jewishmusic.application", "app.tfs.prod", "app.tfs.music", "com.pixel.offlineplayer", "com.theveloper.pixelplayer", "com.pixelmusickosher.player.debug")) {
            assertTrue(pkg, baseline.allowsResolvedApp(pkg, false, detectedVideo = true))
        }
        assertTrue(DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "qin").allowsApp("com.theveloper.pixelplayer"))
        assertFalse(baseline.copy(apps = mapOf("com.theveloper.pixelplayer" to false)).allowsApp("com.theveloper.pixelplayer"))
        assertTrue(DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "qin").allowsApp("com.pixelmusickosher.player.debug"))
        assertFalse(baseline.copy(apps = mapOf("com.pixelmusickosher.player.debug" to false)).allowsApp("com.pixelmusickosher.player.debug"))
        assertTrue(DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "qin").allowsApp("app.tfs.music"))
        assertFalse(baseline.copy(apps = mapOf("app.tfs.music" to false)).allowsApp("app.tfs.music"))
        val nova = "com.teslacoilsw.launcher"
        assertTrue(baseline.allowsApp(nova))
        assertTrue(DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "qin").allowsApp(nova))
        assertFalse(baseline.copy(apps = mapOf(nova to false)).allowsApp(nova))
        assertFalse(baseline.allowsResolvedApp(nova, false, detectedVideo = true))
        val files = "com.google.android.apps.nbu.files"
        val appOnly = baseline.copy(apps = mapOf(files to true))
        assertFalse(appOnly.allowsApp(files))
        assertFalse(baseline.copy(videoExceptions = setOf(files)).allowsApp(files))
        assertTrue(appOnly.copy(videoExceptions = setOf(files)).allowsApp(files))
        assertFalse(appOnly.copy(apps = mapOf(files to false), videoExceptions = setOf(files)).allowsApp(files))
        assertFalse(baseline.allowsApp("it.ncaferra.pixelplayerfree"))
    }

    @Test fun stockAndroidFilesAreInheritedWithAnExplicitVideoExceptionAndDeviceDenialsStillWin() {
        for (profile in listOf("mp3", "qin")) {
            val rules = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = profile)
            val usb = UsbAppProfile(UsbAppProfileType.valueOf(profile.uppercase()),
                requireNotNull(DeviceAppProfile.packages(profile)))
            for (name in listOf("com.android.documentsui", "com.google.android.documentsui")) {
                assertTrue(name in DeviceAppProfile.knownVideoPackages)
                assertTrue(rules.allowsResolvedApp(name, false, detectedVideo = true))
                assertTrue(usb.allows(name, emptyMap(), detectedVideo = true))
                assertFalse(rules.copy(apps = mapOf(name to false)).allowsApp(name))
                assertFalse(rules.copy(videoDenials = setOf(name)).allowsApp(name))
                assertFalse(rules.copy(profileApps = emptySet()).allowsApp(name))
                assertFalse(usb.copy(videoDenials = setOf(name)).allows(name, emptyMap()))
                assertFalse(usb.allows(name, mapOf(name to false)))
            }
            assertFalse(rules.allowsApp("com.google.android.apps.nbu.files"))
            assertFalse(rules.allowsApp("com.sec.android.app.myfiles"))
        }
    }

    @Test fun aVideoDenialOverridesQinAndInheritedExceptionsOnlyWhenVideoCapable() {
        val policy = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "qin",
            videoDenials = setOf("app.tfs.prod", "com.jtech.zemer"))
        assertFalse(policy.allowsApp("app.tfs.prod"))
        assertTrue(policy.allowsApp("com.jtech.zemer"))
        assertFalse(policy.allowsResolvedApp("com.jtech.zemer", false, detectedVideo = true))
    }

    @Test fun malformedOrUnboundedModernSettingsNeverBroadenTheProfile() {
        val source = JSONObject("""{"revision":1,"apps":{},"sites":{},"device_profile":"mp3"}""")
        for (key in listOf("profile_apps", "video_exceptions", "video_denials", "video_capable_packages")) {
            for (invalid in listOf("all", JSONArray(listOf("bad package")), JSONArray(listOf("com.example.a", "com.example.a")))) {
                assertTrue(key, runCatching { DevicePolicy.parse(JSONObject(source.toString()).put(key, invalid)) }.isFailure)
            }
        }
        assertTrue(runCatching { DevicePolicy.parse(JSONObject(source.toString()).put("video_blocked", "false")) }.isFailure)
        assertTrue(runCatching { DevicePolicy.parse(JSONObject(source.toString()).put("utility_families", JSONArray(listOf("browser")))) }.isFailure)
        assertTrue(runCatching { DevicePolicy.parse(JSONObject(source.toString()).put("video_exception_utility_families", JSONArray(listOf("notes", "notes")))) }.isFailure)
    }

    @Test fun preAccountUsbUsesTheFreshServerRulesAndIndependentVideoExceptions() {
        val config = JSONObject("""{"app_profile":"mp3","allowed_packages":["app.tfs.prod"],
            "video_blocked":true,"video_exceptions":[],"app_overrides":{},"utility_families":[],
            "video_exception_utility_families":[],"video_denials":[]}""")
        val closed = requireNotNull(UsbAppProfile.parse(config))
        assertFalse(closed.allows("app.tfs.prod", mapOf("app.tfs.prod" to true)))
        val granted = requireNotNull(UsbAppProfile.parse(config.put("video_exceptions", JSONArray(listOf("app.tfs.prod")))))
        assertTrue(granted.allows("app.tfs.prod", mapOf("app.tfs.prod" to false)))
        assertFalse(requireNotNull(UsbAppProfile.parse(config.put("video_denials", JSONArray(listOf("app.tfs.prod")))))
            .allows("app.tfs.prod", emptyMap()))
        config.put("video_denials", JSONArray()).put("app_overrides", JSONObject().put("app.tfs.prod", false))
        assertFalse(requireNotNull(UsbAppProfile.parse(config)).allows("app.tfs.prod", mapOf("app.tfs.prod" to true)))
    }

    @Test fun combinedOwnerAndDeviceExceptionsFitTheBoundedModernPolicyEnvelope() {
        val exceptions = (0 until 200).map { "com.example.video$it" }
        val appRules = JSONObject().apply {
            (0 until 300).forEach { put("com.example.app$it", false) }
        }
        val json = JSONObject().put("revision", 1).put("device_profile", "mp3")
            .put("apps", appRules).put("sites", JSONObject()).put("profile_apps", JSONArray())
            .put("video_exceptions", JSONArray(exceptions))
        val rules = DevicePolicy.parse(json)
        assertEquals(200, rules.videoExceptions?.size)
        assertEquals(300, rules.apps.size)
        assertFalse(rules.allowsApp("com.example.video0")) // Exception alone grants no application.
        appRules.put("com.example.overflow", false)
        assertTrue(runCatching { DevicePolicy.parse(json) }.isFailure)
        appRules.remove("com.example.overflow")
        json.remove("profile_apps")
        assertTrue(runCatching { DevicePolicy.parse(json) }.isFailure)
        val config = JSONObject().put("app_profile", "mp3").put("allowed_packages", JSONArray())
            .put("video_exceptions", JSONArray(exceptions))
        assertEquals(200, UsbAppProfile.parse(config)?.videoExceptions?.size)
        config.getJSONArray("video_exceptions").put("com.example.overflow")
        assertTrue(runCatching { UsbAppProfile.parse(config) }.isFailure)
    }

    @Test fun genuineFirmwareUtilitiesAreAllowedWhileUnlistedSystemFileAppsDisappearAndRestore() = runBlocking {
        val owner = DeviceOwnerManager(context)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        val calculator = "com.vendor.stockcalculator"
        val falseCalculator = "com.example.claimscalculator"
        val files = "com.google.android.apps.nbu.files"
        val external = "com.vendor.alreadyhidden"
        install(calculator, system = true, category = Intent.CATEGORY_APP_CALCULATOR)
        install(falseCalculator, category = Intent.CATEGORY_APP_CALCULATOR)
        install(files, system = true)
        install(external, system = true)
        install("com.android.phone", system = true)
        install("com.google.android.apps.messaging", system = true, video = true)
        assertTrue(owner.dpm.setApplicationHidden(owner.adminComponent, external, true))
        val policy = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3",
            profileApps = emptySet(), utilityFamilies = setOf("calculator"),
            videoExceptions = emptySet(), videoExceptionUtilityFamilies = emptySet())
        assertTrue(owner.applyRemoteAppPolicy(policy) {})
        assertFalse(owner.isAppBlocked(calculator))
        assertTrue(owner.isAppBlocked(falseCalculator))
        assertTrue(owner.isAppBlocked(files))
        assertFalse(owner.isAppBlocked("com.android.phone"))
        assertFalse(owner.isAppBlocked("com.google.android.apps.messaging"))
        assertFalse(owner.setAppBlocked("com.android.phone", true))
        assertTrue(owner.isAppAllowedByPolicy(calculator, policy))
        assertFalse(owner.isAppAllowedByPolicy(falseCalculator, policy))
        owner.removeBaseRestrictions()
        assertFalse(owner.isAppBlocked(files))
        assertFalse(owner.isAppBlocked(falseCalculator))
        assertTrue(owner.isAppBlocked(external))
    }

    @Test fun aCompletedCatalogInstallCannotBeOpenedBeforeItsCurrentPolicyCanBeRead() = runBlocking {
        val owner = DeviceOwnerManager(context)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        val packageName = "com.example.justinstalled"
        install(packageName)
        assertFalse(owner.isAppBlocked(packageName))
        // A restarted installer callback without an available account must fail closed.
        assertFalse(confirmInstalledCatalogApp(context, packageName))
        assertTrue(owner.isAppBlocked(packageName))
        assertTrue(confirmInstalledCatalogApp(context, context.packageName))
    }

    @Test fun runtimeResolvedFirmwareUtilitiesCanUpdateButCannotImplicitlyBeFirstInstalled() {
        val rules = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3", profileApps = emptySet())
        assertTrue(CatalogUpdatePolicy.canInstall(rules, "com.vendor.stockcalculator", 1L, 2L,
            allowFirstInstall = false, resolvedAllowed = true))
        assertFalse(CatalogUpdatePolicy.canInstall(rules, "com.vendor.stockcalculator", null, 2L,
            allowFirstInstall = true, resolvedAllowed = true))
    }

    @Test fun declaringHomeOrUsingACorePackageNameDoesNotExemptAnUnselectedThirdPartyApp() = runBlocking {
        val owner = DeviceOwnerManager(context)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        val selected = install("com.example.chosenhome")
        val impostor = install("com.example.unselectedhome")
        val system = install("com.vendor.stockhome", system = true)
        install("com.android.bluetooth") // A name alone is not firmware provenance.
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        shadowOf(context.packageManager).addResolveInfoForIntent(home, listOf(
            ResolveInfo().apply { activityInfo = selected; priority = 100 },
            ResolveInfo().apply { activityInfo = impostor },
            ResolveInfo().apply { activityInfo = system }
        ))
        assertEquals(selected.packageName, context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName)
        val policy = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3", profileApps = emptySet())
        assertTrue(owner.applyRemoteAppPolicy(policy) {})
        assertFalse(owner.isAppBlocked(selected.packageName))
        assertFalse(owner.isAppBlocked(system.packageName))
        assertTrue(owner.isAppBlocked(impostor.packageName))
        assertTrue(owner.isAppBlocked("com.android.bluetooth"))
    }

    @Test fun aUtilityVideoExceptionRequiresItsGenuineFamilyAndDoesNotGrantAnUnrelatedApp() {
        val name = "com.vendor.stocknotes"
        val rules = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3", profileApps = emptySet(),
            utilityFamilies = setOf("notes"), videoExceptionUtilityFamilies = setOf("notes"))
        assertFalse(rules.allowsResolvedApp(name, officialUtility = true, detectedVideo = true))
        assertTrue(rules.allowsResolvedApp(name, officialUtility = true, detectedVideo = true, utilityVideoException = true))
        assertFalse(rules.allowsResolvedApp(name, officialUtility = false, detectedVideo = true, utilityVideoException = true))
        assertFalse(rules.copy(videoDenials = setOf(name)).allowsResolvedApp(name,
            officialUtility = true, detectedVideo = true, utilityVideoException = true))
    }

    private fun installBackgroundVideoPackage(name: String, provenance: Int = 0) {
        shadowOf(context.packageManager).installPackage(PackageInfo().apply {
            packageName = name
            applicationInfo = ApplicationInfo().apply {
                packageName = name
                flags = ApplicationInfo.FLAG_INSTALLED or provenance
                enabled = true
            }
            requestedPermissions = arrayOf("android.permission.READ_MEDIA_VIDEO")
        })
    }

    private fun install(name: String, system: Boolean = false, category: String? = null, video: Boolean = false): ActivityInfo {
        val application = ApplicationInfo().apply {
            packageName = name
            flags = ApplicationInfo.FLAG_INSTALLED or if (system) ApplicationInfo.FLAG_SYSTEM else 0
            enabled = true
        }
        val activity = ActivityInfo().apply {
            packageName = name
            this.name = "$name.MainActivity"
            applicationInfo = application
            enabled = true
            exported = true
        }
        val manager = shadowOf(context.packageManager)
        manager.installPackage(PackageInfo().apply {
            packageName = name; applicationInfo = application; activities = arrayOf(activity)
            if (video) requestedPermissions = arrayOf("android.permission.READ_MEDIA_VIDEO")
        })
        val info = ResolveInfo().apply { activityInfo = activity }
        manager.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), info)
        category?.let { manager.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(it), info) }
        return activity
    }
}
