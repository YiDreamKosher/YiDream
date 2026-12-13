package com.yidream.mdm

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Bundle
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowWebView
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class ChromeManagedPolicyTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val chrome = ChromeManagedPolicy.PACKAGE_NAME

    @Test fun savesPermanentRulesWithoutExposingChromeOrErasingOtherSettings() {
        val owner = configureOwner()
        installChrome()
        assertTrue(owner.setAppBlocked(chrome, true))
        owner.dpm.setApplicationRestrictions(owner.adminComponent, chrome, Bundle().apply {
            putInt("IncognitoModeAvailability", 1)
        })
        val policy = DevicePolicy(
            revision = 1,
            apps = mapOf(chrome to true),
            sites = mapOf("example.org" to true, "blocked.example.org" to false),
            temporarySites = mapOf("travel.example.net" to Instant.parse("2099-01-01T00:00:00Z"))
        )

        assertFalse(ChromeManagedPolicy.matches(context, owner, policy))
        assertTrue(ChromeManagedPolicy.apply(context, owner, policy))
        assertTrue(ChromeManagedPolicy.matches(context, owner, policy))
        assertTrue(owner.isAppBlocked(chrome))
        val saved = restrictions(owner)
        assertEquals("[\"*\",\"blocked.example.org\"]", saved.getString("URLBlocklist"))
        val allowed = JSONArray(saved.getString("URLAllowlist"))
        assertEquals(1, allowed.length())
        assertEquals("https://example.org:443", allowed.getString(0))
        assertEquals(1, saved.getInt("IncognitoModeAvailability"))
    }

    @Test fun emptyPermanentRulesBlockAllAndClearPreservesOtherKeys() {
        val owner = configureOwner()
        installChrome()
        owner.dpm.setApplicationRestrictions(owner.adminComponent, chrome, Bundle().apply {
            putInt("BrowserSignin", 0)
        })

        assertTrue(ChromeManagedPolicy.apply(context, owner, DevicePolicy(1, emptyMap(), emptyMap())))
        assertEquals("[\"*\"]", restrictions(owner).getString("URLBlocklist"))
        assertEquals("[]", restrictions(owner).getString("URLAllowlist"))
        assertTrue(ChromeManagedPolicy.clear(context, owner))
        assertTrue(ChromeManagedPolicy.clear(context, owner))
        assertEquals(setOf("BrowserSignin"), restrictions(owner).keySet())
    }

    @Test fun rejectsMissingUnsupportedAndWebViewProviderChrome() {
        val owner = configureOwner()
        val requested = DevicePolicy(1, emptyMap(), emptyMap(), managedChromeEnabled = true)
        assertFalse(ChromeManagedPolicy.canManage(context))
        assertEquals(ManagedChromeStatus.UNSUPPORTED, owner.applyManagedChrome(requested) { true })
        installChrome("85.0.0.0")
        assertFalse(ChromeManagedPolicy.canManage(context))
        val current = installChrome("86.0.0.0")
        assertTrue(ChromeManagedPolicy.canManage(context))
        ShadowWebView.setCurrentWebViewPackage(current)
        try {
            assertFalse(ChromeManagedPolicy.canManage(context))
        } finally {
            ShadowWebView.setCurrentWebViewPackage(null)
        }
    }

    @Test fun refusesInvalidHostsAndNonOwners() {
        installChrome()
        val valid = DevicePolicy(1, emptyMap(), mapOf("example.org" to true))
        assertFalse(ChromeManagedPolicy.apply(context, DeviceOwnerManager(context), valid))

        val owner = configureOwner()
        val invalid = valid.copy(sites = mapOf("*.example.org" to true))
        assertFalse(ChromeManagedPolicy.apply(context, owner, invalid))
        assertTrue(restrictions(owner).isEmpty)
    }

    @Test fun ownerKeepsChromeHiddenUntilTheCurrentDevicePolicyIsApplied() {
        val owner = configureOwner()
        installChrome()
        assertTrue(owner.setAppBlocked(chrome, true))
        val legacy = DevicePolicy(1, mapOf(chrome to true), mapOf("example.org" to true))
        assertEquals(ManagedChromeStatus.READY, owner.applyManagedChrome(legacy) { true })
        assertFalse(owner.canOpenManagedChrome(legacy))
        assertTrue(owner.isAppBlocked(chrome))

        val policy = legacy.copy(managedChromeEnabled = true)

        assertEquals(ManagedChromeStatus.FAILED, owner.applyManagedChrome(policy) { false })
        assertTrue(owner.isAppBlocked(chrome))
        assertEquals(ManagedChromeStatus.ACTIVE, owner.applyManagedChrome(policy) { true })
        assertTrue(owner.canOpenManagedChrome(policy))
        assertFalse(owner.isAppBlocked(chrome))

        val invalid = policy.copy(sites = mapOf("*.example.org" to true))
        assertEquals(ManagedChromeStatus.FAILED, owner.applyManagedChrome(invalid) { true })
        assertTrue(owner.isAppBlocked(chrome))
        assertEquals(ManagedChromeStatus.ACTIVE, owner.applyManagedChrome(policy) { true })
        val disabled = policy.copy(managedChromeEnabled = false)
        assertEquals(ManagedChromeStatus.READY, owner.applyManagedChrome(disabled) { true })
        assertFalse(owner.canOpenManagedChrome(disabled))
        assertTrue(owner.isAppBlocked(chrome))
        assertTrue(ChromeRestrictionBaseline.trackedKeys(context).isEmpty())
        assertEquals(ManagedChromeStatus.ACTIVE, owner.applyManagedChrome(policy) { true })
        assertTrue(owner.closeManagedChrome())
        assertFalse(owner.canOpenManagedChrome(policy))
        assertTrue(owner.isAppBlocked(chrome))
    }

    @Test fun mp3RequiresAnExplicitWebOverrideAndGenericAppRulesCannotReopenChrome() = runBlocking {
        val owner = configureOwner()
        installChrome()
        val mp3 = DevicePolicy(4, mapOf(chrome to true), mapOf("example.org" to true),
            deviceProfile = "mp3", managedChromeEnabled = true)

        assertFalse(ChromeManagedPolicy.apply(context, owner, mp3))
        assertEquals(ManagedChromeStatus.READY, owner.applyManagedChrome(mp3) { true })
        assertTrue(owner.isAppBlocked(chrome))
        assertTrue(owner.applyRemoteAppPolicy(mp3) {})
        assertTrue(owner.isAppBlocked(chrome))
        assertFalse(owner.canOpenManagedChrome(mp3))

        val enabled = mp3.copy(webSectionEnabled = true)
        assertEquals(ManagedChromeStatus.ACTIVE, owner.applyManagedChrome(enabled) { true })
        assertTrue(owner.canOpenManagedChrome(enabled))
        assertFalse(owner.isAppBlocked(chrome))
        val blocked = enabled.copy(apps = mapOf(chrome to false))
        assertEquals(ManagedChromeStatus.FAILED, owner.applyManagedChrome(blocked) { true })
        assertTrue(owner.applyRemoteAppPolicy(blocked) {})
        assertTrue(owner.isAppBlocked(chrome))
    }

    @Test fun turningOffTheWebSectionClosesPreviouslyManagedChromeForEitherProfile() {
        val owner = configureOwner()
        installChrome()
        for (profile in listOf("mp3", "qin")) {
            val enabled = DevicePolicy(5, emptyMap(), mapOf("example.org" to true),
                deviceProfile = profile, webSectionEnabled = true, managedChromeEnabled = true)
            assertEquals(ManagedChromeStatus.ACTIVE, owner.applyManagedChrome(enabled) { true })
            assertFalse(owner.isAppBlocked(chrome))

            val disabled = enabled.copy(revision = 6, webSectionEnabled = false)
            assertEquals(ManagedChromeStatus.READY, owner.applyManagedChrome(disabled) { true })
            assertTrue(owner.isAppBlocked(chrome))
            assertFalse(owner.canOpenManagedChrome(disabled))
            assertFalse(ChromeManagedPolicy.matches(context, owner, disabled))
        }
    }

    @Test fun familyUsesManagedDnsAllowsOrdinarySitesAndHonorsIndividualBlocks() {
        val owner = configureOwner()
        installChrome()
        val policy = DevicePolicy(6, emptyMap(), mapOf("news.example.org" to false),
            managedChromeEnabled = true, chromeFamily = true)
        assertEquals(ManagedChromeStatus.ACTIVE, owner.applyManagedChrome(policy) { true })
        val saved = restrictions(owner)
        assertTrue(ChromeFamilyDnsPolicy.matches(saved))
        assertTrue(JSONArray(saved.getString("URLAllowlist")).getString(0) == "https://*:443")
        assertTrue(saved.getString("URLBlocklist")!!.contains("youtube.com"))
        fun mayVisit(host: String) = ChromeManagedPolicy.permits(policy, java.net.URI("https://" + host))
        assertTrue(mayVisit("shop.example.org"))
        assertFalse(mayVisit("mobile.news.example.org"))
        assertFalse(mayVisit("m.youtube.com"))
        assertFalse(mayVisit("youtu.be"))
        assertFalse(policy.permits(java.net.URI("https://shopping.example.org")))
        val allowed = policy.copy(sites = mapOf("youtube.com" to true, "youtu.be" to false))
        assertTrue(ChromeManagedPolicy.permits(allowed, java.net.URI("https://m.youtube.com")))
        assertTrue(ChromeManagedPolicy.permits(allowed, java.net.URI("https://video.googlevideo.com")))
        assertFalse(ChromeManagedPolicy.permits(allowed, java.net.URI("https://youtu.be")))
        assertFalse(ChromeManagedPolicy.permits(policy, java.net.URI("http://shop.example.org")))
        assertFalse(ChromeManagedPolicy.permits(policy, java.net.URI("file:///data/example.org")))
    }

    @Test fun changingFamilyToApprovedRestoresPriorDnsButKeepsChromeLockedToApprovedSites() {
        val owner = configureOwner()
        installChrome()
        owner.dpm.setApplicationRestrictions(owner.adminComponent, chrome, Bundle().apply {
            putString("DnsOverHttpsMode", "automatic")
            putString("URLAllowlist", "[\"https://before.example.org\"]")
        })
        val family = DevicePolicy(7, emptyMap(), mapOf("shop.example.org" to true), managedChromeEnabled = true, chromeFamily = true)
        assertEquals(ManagedChromeStatus.ACTIVE, owner.applyManagedChrome(family) { true })
        val approved = family.copy(chromeFamily = false, deviceProfile = "open")
        assertEquals(ManagedChromeStatus.ACTIVE, owner.applyManagedChrome(approved) { true })
        val saved = restrictions(owner)
        assertEquals("automatic", saved.getString("DnsOverHttpsMode"))
        assertFalse(saved.containsKey("DnsOverHttpsTemplates"))
        assertEquals("[\"*\"]", saved.getString("URLBlocklist"))
        val shopping = java.net.URI("https://sub.shop.example.org/cart")
        assertTrue(ChromeManagedPolicy.permits(approved, shopping))
        assertFalse(ChromeManagedPolicy.permits(approved, java.net.URI("https://other.example.org")))
        assertFalse(approved.permits(java.net.URI("https://other.example.org")))
        assertTrue(ChromeManagedPolicy.clear(context, owner))
        assertEquals("[\"https://before.example.org\"]", restrictions(owner).getString("URLAllowlist"))
    }

    @Test fun neverConfiguredOpenPhoneKeepsItsExistingChromeVisibility() = runBlocking {
        val owner = configureOwner()
        installChrome()
        val policy = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "open")
        assertFalse(owner.isAppBlocked(chrome))
        assertEquals(ManagedChromeStatus.READY, owner.applyManagedChrome(policy) { true })
        assertTrue(owner.applyRemoteAppPolicy(policy) {})
        assertFalse(owner.isAppBlocked(chrome))
        assertFalse(owner.canOpenManagedChrome(policy))
    }

    @Test fun turningOffChromeRestoresItsSettingsEvenIfItBecameTheSystemWebView() {
        val owner = configureOwner()
        val chromePackage = installChrome()
        val original = Bundle().apply { putString("DnsOverHttpsMode", "automatic") }
        owner.dpm.setApplicationRestrictions(owner.adminComponent, chrome, original)
        val policy = DevicePolicy(4, emptyMap(), emptyMap(), managedChromeEnabled = true, chromeFamily = true)
        assertEquals(ManagedChromeStatus.ACTIVE, owner.applyManagedChrome(policy) { true })
        ShadowWebView.setCurrentWebViewPackage(chromePackage)
        try {
            val off = policy.copy(managedChromeEnabled = false)
            assertEquals(ManagedChromeStatus.UNSUPPORTED, owner.applyManagedChrome(off) { true })
            assertEquals(setOf("DnsOverHttpsMode"), restrictions(owner).keySet())
            assertEquals("automatic", restrictions(owner).getString("DnsOverHttpsMode"))
            assertTrue(ChromeRestrictionBaseline.trackedKeys(context).isEmpty())
            assertFalse(owner.isAppBlocked(chrome))
            assertTrue(owner.closeManagedChrome())
        } finally {
            ShadowWebView.setCurrentWebViewPackage(null)
        }
    }

    private fun configureOwner(): DeviceOwnerManager = DeviceOwnerManager(context).also { owner ->
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
    }

    private fun installChrome(version: String = "130.0.0.0"): PackageInfo = PackageInfo().apply {
        packageName = chrome
        versionName = version
        applicationInfo = ApplicationInfo().apply {
            packageName = chrome
            enabled = true
            flags = ApplicationInfo.FLAG_INSTALLED
        }
        shadowOf(context.packageManager).installPackage(this)
    }

    private fun restrictions(owner: DeviceOwnerManager): Bundle =
        owner.dpm.getApplicationRestrictions(owner.adminComponent, chrome)
}
