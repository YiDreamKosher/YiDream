package com.yidream.mdm

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.URI
import java.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DevicePolicyTest {
    @Test
    fun onlyExplicitHttpsHostsAndTheirSubdomainsAreAllowed() {
        val policy = DevicePolicy(1, emptyMap(), mapOf("example.org" to true, "private.example.org" to false))
        assertTrue(policy.permits(URI("https://EXAMPLE.ORG/public")))
        assertTrue(policy.permits(URI("https://news.example.org/")))
        listOf("https://private.example.org", "https://child.private.example.org",
            "https://notexample.org", "https://example.org.other.net",
            "https://name@example.org", "https://example.org:444",
            "http://example.org", "file:///example.org", "https://example.org.").forEach {
            assertFalse(it, policy.permits(URI(it)))
        }
    }

    @Test
    fun openProfileAllowsUnlistedAppsAndHttpsSitesWhileRespectingDeviceRules() {
        val json = JSONObject("""{
            "revision":4,"device_profile":"open","profile_apps":null,
            "apps":{"com.example.blocked":false},"sites":{"youtube.com":false},
            "temporary_sites":{},"server_time":"2026-11-12T11:00:00Z"
        }""")
        val policy = DevicePolicy.parse(json, requireWindows = true)
        assertNull(policy.effectiveProfileApps)
        assertTrue(policy.allowsApp("com.example.newlyinstalled"))
        assertFalse(policy.allowsApp("com.example.blocked"))
        assertTrue(policy.permits(URI("https://shopping.example.org/")))
        assertFalse(policy.permits(URI("https://m.youtube.com/watch")))
        assertFalse(policy.permits(URI("http://shopping.example.org/")))
        assertFalse(policy.permits(URI("https://127.0.0.1/")))
        assertFalse(policy.copy(webSectionEnabled = false).permits(URI("https://shopping.example.org/")))

        val cache = policy.toBootCache(4)
        assertEquals(policy, DevicePolicy.restoreBootCache(cache, 4, cache.getLong("checked_elapsed")))
        assertTrue(runCatching {
            DevicePolicy.parse(json.put("profile_apps", org.json.JSONArray()))
        }.isFailure)
    }

    @Test
    fun redirectsCannotFetchAnUnapprovedDomainOrDowngradeHttps() {
        val policy = DevicePolicy(1, emptyMap(), mapOf("example.org" to true))
        val source = URI("https://example.org/a")
        assertEquals(URI("https://example.org/b"), ManagedWebPage.redirect(source, "/b", policy::permits))
        for (target in listOf("//other.org", "http://example.org/", "https://127.0.0.1", "https://example.org@other.org")) {
            try {
                ManagedWebPage.redirect(source, target, policy::permits)
                fail("Redirect accepted: $target")
            } catch (error: IllegalArgumentException) {
                assertEquals("SITE_BLOCKED", error.message)
            }
        }
    }

    @Test
    fun temporaryAccessExpiresAndUsesTheBaseRuleAtItsDeadline() {
        val deadline = Instant.parse("2026-11-12T12:00:00Z")
        val policy = DevicePolicy(
            8, emptyMap(),
            mapOf("always.example.org" to true, "blocked.example.org" to false, "private.trip.example.org" to false),
            mapOf("always.example.org" to deadline, "blocked.example.org" to deadline, "trip.example.org" to deadline)
        )
        val before = deadline.minusMillis(1)
        val trip = URI("https://news.trip.example.org/")
        val blocked = URI("https://blocked.example.org/")
        val permanent = URI("https://always.example.org/")
        assertEquals(DevicePolicy.SiteAccess(true, deadline), policy.siteAccess(trip, before))
        assertEquals(DevicePolicy.SiteAccess(true, deadline), policy.siteAccess(blocked, before))
        assertFalse(policy.siteAccess(URI("https://private.trip.example.org/"), before).allowed)
        assertFalse(policy.siteAccess(trip, deadline).allowed)
        assertFalse(policy.siteAccess(blocked, deadline.plusSeconds(1)).allowed)
        assertEquals(DevicePolicy.SiteAccess(true), policy.siteAccess(permanent, deadline))
    }

    @Test
    fun v2PolicyRequiresAnAuthoritativeClockAndWindowRules() {
        val value = JSONObject("""{"revision":4,"apps":{},"sites":{},"server_time":"2026-11-12T11:00:00+00:00"}""")
        assertTrue(runCatching { DevicePolicy.parse(value, requireWindows = true) }.isFailure)
        value.put("temporary_sites", JSONObject().put("example.org", "2026-11-12T12:00:00+00:00"))
        val policy = DevicePolicy.parse(value, requireWindows = true)
        assertTrue(policy.permits(URI("https://example.org/")))
        value.remove("server_time")
        assertTrue(runCatching { DevicePolicy.parse(value, requireWindows = true) }.isFailure)
    }

    @Test
    fun savedWindowsRetainServerDeadlineOnlyOnTheSameBoot() {
        val address = URI("https://trip.example.org/")
        val value = JSONObject("""{
            "revision":4,"apps":{},"sites":{},"server_time":"2026-11-12T11:00:00Z",
            "temporary_sites":{"trip.example.org":"2026-11-12T11:00:10Z"}
        }""")
        val elapsedAtFetch = 1_000L
        val beforeExpiry = 10_999L
        val atExpiry = 11_000L
        val stored = DevicePolicy.parse(value, requireWindows = true, elapsedAtFetch = elapsedAtFetch).toBootCache(4)
        val restored = requireNotNull(DevicePolicy.restoreBootCache(stored, 4, beforeExpiry))
        assertTrue(restored.siteAccess(address, restored.currentTime(beforeExpiry)).allowed)
        assertFalse(restored.siteAccess(address, restored.currentTime(atExpiry)).allowed)
        assertNull(DevicePolicy.restoreBootCache(stored, 5, beforeExpiry))
        assertNull(DevicePolicy.restoreBootCache(stored, -1, beforeExpiry))
        assertNull(DevicePolicy.restoreBootCache(stored, 4, elapsedAtFetch - 1))
    }

    @Test
    fun policyParsingDoesNotCoerceMalformedValuesIntoRules() {
        val value = JSONObject("""{"revision":4,"apps":{"com.example.test":false},"sites":{"example.org":true}}""")
        val policy = DevicePolicy.parse(value)
        assertEquals(4L, policy.revision)
        assertEquals(false, policy.apps["com.example.test"])
        assertEquals(policy, DevicePolicy.parse(policy.toJson()))
        value.getJSONObject("sites").put("example.org", "true")
        assertTrue(runCatching { DevicePolicy.parse(value) }.isFailure)
        value.getJSONObject("sites").remove("example.org")
        value.getJSONObject("sites").put("127.0.0.1", true)
        assertTrue(runCatching { DevicePolicy.parse(value) }.isFailure)
    }

    @Test
    fun onlyTheDedicatedBooleanCanEnableManagedChromeAndItSurvivesCaching() {
        val value = JSONObject("""{"revision":4,"apps":{"com.android.chrome":true},"sites":{}}""")
        assertFalse(DevicePolicy.parse(value).managedChromeEnabled)
        val chrome = JSONObject().put("enabled", "true")
        value.put("managed_chrome", chrome)
        assertTrue(runCatching { DevicePolicy.parse(value) }.isFailure)
        chrome.put("enabled", true).put("mode","family")
        assertFalse(DevicePolicy.parse(value, acceptsManagedChrome = false).managedChromeEnabled)
        val enabled = DevicePolicy.parse(value)
        assertTrue(enabled.managedChromeEnabled)
        assertTrue(enabled.chromeFamily)
        assertEquals(enabled, DevicePolicy.parse(enabled.toJson()))
    }

    @Test fun managedChromePolicyRetainsProfileSectionAndRequestFlagsThroughOfflineCaching() {
        val value = JSONObject("""{
            "revision":12,"apps":{},"sites":{"example.org":true},"temporary_sites":{},
            "server_time":"2026-11-19T14:00:00Z","device_profile":"mp3",
            "app_requests_enabled":false,"site_requests_enabled":false,
            "web_enabled":true,"app_store_enabled":false,"managed_chrome":{"enabled":true}
        }""")
        val policy = DevicePolicy.parse(value, requireWindows = true)
        val cache = policy.toBootCache(2)
        val restored = requireNotNull(DevicePolicy.restoreBootCache(cache, 2, cache.getLong("checked_elapsed")))
        assertEquals(policy, restored)
        assertEquals("mp3", restored.deviceProfile)
        assertTrue(restored.webEnabled)
        assertFalse(restored.appStoreEnabled)
        assertFalse(restored.appRequestsEnabled)
        assertFalse(restored.canRequestSites)
        assertTrue(restored.managedChromeEnabled)
        assertFalse(DevicePolicy.parse(value, acceptsManagedChrome = false).managedChromeEnabled)
    }

    @Test fun mp3DoesNotOpenPermanentOrTemporaryWebRulesAndKeepsSeparateAppRequestPermission() {
        val value = JSONObject("""{
            "revision":8,"apps":{},"sites":{"example.org":true},"server_time":"2026-11-12T11:00:00Z",
            "temporary_sites":{"trip.example.org":"2026-11-13T11:00:00Z"},
            "device_profile":"mp3","app_requests_enabled":true,"site_requests_enabled":true
        }""")
        val policy = DevicePolicy.parse(value, requireWindows = true)
        val cache = policy.toBootCache(2)
        val restored = requireNotNull(DevicePolicy.restoreBootCache(cache, 2, cache.getLong("checked_elapsed")))
        assertFalse(restored.webEnabled)
        assertFalse(restored.canRequestSites)
        assertTrue(restored.appRequestsEnabled)
        assertFalse(restored.permits(URI("https://example.org/")))
        assertFalse(restored.permits(URI("https://trip.example.org/")))
        assertFalse(restored.appStoreEnabled)
        assertEquals("home", MainNavigation.restore("sites", restored.webEnabled, restored.appStoreEnabled))
    }

    @Test fun legacyPolicyPreservesBothRequestActionsAndQinUsesIndependentSwitches() {
        val value = JSONObject("""{"revision":4,"apps":{},"sites":{}}""")
        val legacy = DevicePolicy.parse(value)
        assertTrue(legacy.canRequestSites)
        assertTrue(legacy.appRequestsEnabled)
        val qin = DevicePolicy.parse(value.put("device_profile", "qin").put("app_requests_enabled", false))
        assertTrue(qin.canRequestSites)
        assertFalse(qin.appRequestsEnabled)
        value.put("site_requests_enabled", "false")
        assertTrue(runCatching { DevicePolicy.parse(value) }.isFailure)
    }

    @Test fun anUninstalledCatalogPackageRequiresExplicitApprovalEvenWhenItIsInTheProfile() {
        val app = "com.rhmsoft.pulsar"
        val mp3 = DevicePolicy(8, emptyMap(), emptyMap(), deviceProfile = "mp3")
        assertTrue(CatalogUpdatePolicy.canInstall(mp3, app, 1L, 2L, allowFirstInstall = false))
        assertFalse(CatalogUpdatePolicy.canInstall(mp3, app, null, 2L, allowFirstInstall = true))
        val approved = mp3.copy(apps = mapOf(app to true))
        assertTrue(CatalogUpdatePolicy.canInstall(approved, app, null, 2L, allowFirstInstall = true))
        assertFalse(CatalogUpdatePolicy.canInstall(approved, app, null, 2L, allowFirstInstall = false))
        assertFalse(CatalogUpdatePolicy.canInstall(mp3.copy(apps = mapOf(app to false)), app, 1L, 2L,
            allowFirstInstall = false))
    }

    @Test fun adminCanEnableEachMp3SectionWithoutGrantingUnapprovedSitesOrApps() {
        val value = JSONObject("""{
            "revision":9,"apps":{"com.example.denied":false},"sites":{"example.org":true},
            "device_profile":"mp3","web_enabled":true,"app_store_enabled":true,
            "site_requests_enabled":false
        }""")
        val policy = DevicePolicy.parse(value)
        assertTrue(policy.webEnabled)
        assertTrue(policy.appStoreEnabled)
        assertFalse(policy.canRequestSites)
        assertTrue(policy.permits(URI("https://example.org/")))
        assertFalse(policy.permits(URI("https://unapproved.org/")))
        assertFalse(policy.allowsApp("com.example.denied"))
        assertEquals(policy, DevicePolicy.parse(policy.toJson()))
        val cached = policy.toBootCache(2)
        val offline = requireNotNull(DevicePolicy.restoreBootCache(cached, 2, cached.getLong("checked_elapsed")))
        assertTrue(offline.webEnabled)
        assertTrue(offline.appStoreEnabled)
        assertEquals(listOf("home", "store", "sites", "settings"),
            MainNavigation.visibleTabs(offline.webEnabled, offline.appStoreEnabled))
    }

    @Test fun disablingASectionDoesNotChangeInstalledAppUpdateAuthorization() {
        val app = "com.rhmsoft.pulsar"
        val policy = DevicePolicy(10, emptyMap(), emptyMap(), deviceProfile = "qin",
            webSectionEnabled = false, appStoreSectionEnabled = false)
        assertFalse(policy.webEnabled)
        assertFalse(policy.appStoreEnabled)
        assertEquals(listOf("home", "settings"), MainNavigation.visibleTabs(policy.webEnabled, policy.appStoreEnabled))
        assertTrue(CatalogUpdatePolicy.canInstall(policy, app, 1L, 2L, allowFirstInstall = false))
        assertEquals(policy, DevicePolicy.parse(policy.toJson()))
    }

    @Test fun sectionFlagsAcceptOnlyExplicitBooleansAndPreserveLegacyProfileDefaults() {
        val value = JSONObject("""{"revision":1,"apps":{},"sites":{}}""")
        assertTrue(DevicePolicy.parse(value).appStoreEnabled)
        assertTrue(DevicePolicy.parse(value.put("device_profile", "qin")).webEnabled)
        val mp3 = DevicePolicy.parse(value.put("device_profile", "mp3"))
        assertFalse(mp3.webEnabled)
        assertFalse(mp3.appStoreEnabled)
        for (key in listOf("web_enabled", "app_store_enabled")) {
            for (invalid in listOf("true", "false", 1, JSONObject.NULL)) {
                assertTrue(runCatching { DevicePolicy.parse(JSONObject(value.toString()).put(key, invalid)) }.isFailure)
            }
        }
        val onlyWeb = DevicePolicy.parse(value.put("web_enabled", true))
        assertTrue(onlyWeb.webEnabled)
        assertFalse(onlyWeb.appStoreEnabled)
    }

    @Test fun installedZemerKeepsVerifiedUpdatesOnBothProfilesWithStoreHidden() {
        val pkg = "com.jtech.zemer"
        for (profile in listOf("mp3", "qin")) {
            val policy = DevicePolicy(10, emptyMap(), emptyMap(), deviceProfile = profile,
                appStoreSectionEnabled = false)
            assertTrue(CatalogUpdatePolicy.canInstall(policy, pkg, 1L, 2L, allowFirstInstall = false))
            assertFalse(CatalogUpdatePolicy.canInstall(policy, pkg, null, 2L, allowFirstInstall = true))
            assertFalse(CatalogUpdatePolicy.canInstall(policy.copy(apps = mapOf(pkg to false)),
                pkg, 1L, 2L, allowFirstInstall = false))
            assertFalse(CatalogUpdatePolicy.isReady("https://example.invalid/zemer.apk", "", 2L))
            assertFalse(CatalogUpdatePolicy.canInstall(policy, pkg, 2L, 1L, allowFirstInstall = false))
        }
    }

    @Test fun acceptsExactPlayListingAndPackageIdentifiers() {
        assertEquals("com.example.app", MdmService.normalizeAppPackage("com.example.app"))
        assertEquals("com.example.app", MdmService.normalizeAppPackage(
            "https://play.google.com/store/apps/details?id=com.example.app&hl=fr"
        ))
        listOf(
            "https://play.google.com.example.org/store/apps/details?id=com.example.app",
            "https://play.google.com/store/apps/details?id=com.example.app&id=com.other.app",
            "https://play.google.com/store/search?id=com.example.app"
        ).forEach { input ->
            assertTrue(runCatching { MdmService.normalizeAppPackage(input) }.isFailure)
        }
    }
}
