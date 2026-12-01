package com.yidream.mdm

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CompletableDeferred
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w240dp-h320dp-mdpi")
@LooperMode(LooperMode.Mode.PAUSED)
class HomeAppUpdatesTest {
    private lateinit var lifecycle: ActivityController<MainActivity>
    private lateinit var activity: MainActivity
    private lateinit var updates: HomeAppUpdatesController
    private lateinit var client: FakeClient
    private var active = true
    private var policy: DevicePolicy? = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3")
    private val content get() = activity.findViewById<LinearLayout>(R.id.homeUpdatesContent)

    private class FakeClient : HomeAppUpdatesClient {
        override var ready = true
        var response = JSONArray()
        var gate: CompletableDeferred<JSONArray>? = null
        var checks = 0
        val installs = mutableListOf<String>()
        var onInstall: (JSONObject) -> SilentInstaller.Result = { SilentInstaller.Result.Failure("not installed") }
        override suspend fun catalog(): JSONArray { checks++; return gate?.await() ?: response }
        override suspend fun install(release: JSONObject): SilentInstaller.Result {
            installs += release.getString("package_name")
            return onInstall(release)
        }
    }

    @Before fun launch() {
        AppAccountDependencies.factory = { FakeAppAccountClient(savedSession = true) }
        AppUpdatesDependencies.factory = { OfflineAppUpdateFixture }
        lifecycle = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        activity = lifecycle.get()
        client = FakeClient()
        updates = HomeAppUpdatesController(activity, isWorkspaceActive = { active }, client = client, currentPolicy = { policy })
    }

    @After fun finish() {
        updates.pause()
        lifecycle.pause().stop().destroy()
        AppAccountDependencies.factory = { AppAccountService(it) }
        AppUpdatesDependencies.reset()
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun children(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) (0 until view.childCount).forEach { addAll(children(view.getChildAt(it))) }
    }
    private fun labels() = children(content).filterIsInstance<TextView>().map { it.text.toString() }
    private fun action(): Button = activity.findViewById(R.id.homeAppUpdatesAction)

    @Suppress("DEPRECATION")
    private fun install(pkg: String, label: String = pkg, version: Int = 1) {
        shadowOf(activity.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg; versionName = version.toString(); versionCode = version
            applicationInfo = ApplicationInfo().apply {
                packageName = pkg; nonLocalizedLabel = label; enabled = true; flags = ApplicationInfo.FLAG_INSTALLED
            }
        })
    }

    private fun release(pkg: String, version: Int = 2) = JSONObject()
        .put("package_name", pkg).put("name", "Untrusted remote label")
        .put("version_code", version).put("version_name", "$version.0")
        .put("apk_url", "https://example.invalid/$pkg.apk").put("sha256", "a".repeat(64))

    @Test fun mp3HomeOffersOneMaintenanceActionOnlyForActualPendingAuthorizedInstalledApps() {
        val zemer = "com.jtech.zemer"
        install(zemer, "Zemer")
        install("com.waze", "Waze")
        install("com.rhmsoft.pulsar", "Pulsar", 3)
        install("fm.jewishmusic.application", "Zing")
        client.response = JSONArray().put(release(zemer)).put(release(zemer))
            .put(release("com.waze")).put(release("tfilon.tfilon"))
            .put(release("com.rhmsoft.pulsar")).put(release("fm.jewishmusic.application").put("sha256", "invalid"))
        assertFalse(requireNotNull(policy).appStoreEnabled)
        updates.refresh(); idle()
        assertEquals(View.VISIBLE, content.visibility)
        assertTrue(labels().contains("Zemer"))
        assertFalse(labels().contains("Untrusted remote label"))
        assertFalse(labels().contains("Waze"))
        assertFalse(labels().contains("Pulsar"))
        assertFalse(labels().contains("Zing"))
        assertEquals(1, labels().count { it == "Zemer" })
        assertEquals(1, children(content).count { it is Button })
        assertEquals(activity.getString(R.string.home_updates_all), action().text)
        assertTrue(client.installs.isEmpty())
    }

    @Test fun revokedOrRemovedAppNeverBecomesAFirstInstallWhenAnOldActionIsPressed() {
        val pkg = "com.jtech.zemer"
        install(pkg, "Zemer")
        client.response = JSONArray().put(release(pkg))
        updates.refresh(); idle()
        val staleAction = action()
        policy = DevicePolicy(2, mapOf(pkg to false), emptyMap(), deviceProfile = "mp3")
        staleAction.performClick(); idle()
        assertTrue(client.installs.isEmpty())
        assertEquals(View.GONE, content.visibility)

        policy = DevicePolicy(3, emptyMap(), emptyMap(), deviceProfile = "mp3")
        updates.refresh(); idle()
        val removedAction = action()
        shadowOf(activity.packageManager).removePackage(pkg)
        removedAction.performClick(); idle()
        assertTrue(client.installs.isEmpty())
        assertEquals(View.GONE, content.visibility)
    }

    @Test fun unknownPolicyOfflineOrHiddenWorkspaceCannotStartChecksOrInstallations() {
        policy = null
        updates.refresh(); idle()
        assertEquals(0, client.checks)
        assertEquals(View.GONE, content.visibility)
        policy = DevicePolicy(2, emptyMap(), emptyMap(), deviceProfile = "mp3")
        install("com.jtech.zemer", "Zemer")
        client.response = JSONArray().put(release("com.jtech.zemer"))
        updates.refresh(); idle()
        val staleAction = action()
        client.ready = false
        staleAction.performClick(); idle()
        assertTrue(client.installs.isEmpty())
        assertEquals(View.GONE, content.visibility)
        val checks = client.checks
        client.ready = true
        active = false
        updates.refresh(); idle()
        assertEquals(checks, client.checks)
        assertEquals(View.GONE, content.visibility)
    }

    @Test fun delayedCatalogCannotRestoreRevokedAppsOrAPausedWorkspace() {
        val pkg = "com.jtech.zemer"
        install(pkg, "Zemer")
        client.gate = CompletableDeferred()
        updates.refresh(); idle()
        policy = DevicePolicy(2, mapOf(pkg to false), emptyMap(), deviceProfile = "mp3")
        client.gate!!.complete(JSONArray().put(release(pkg))); idle()
        assertEquals(View.GONE, content.visibility)

        policy = DevicePolicy(3, emptyMap(), emptyMap(), deviceProfile = "mp3")
        client.gate = CompletableDeferred()
        updates.refresh(); idle()
        updates.pause()
        client.gate!!.complete(JSONArray().put(release(pkg))); idle()
        assertEquals(View.GONE, content.visibility)
        assertTrue(client.installs.isEmpty())
    }

    @Test fun batchRechecksPolicyBetweenAppsAndCountsOnlyInstallerResults() {
        val first = "com.jtech.zemer"
        val second = "com.rhmsoft.pulsar"
        install(first, "A Zemer")
        install(second, "B Pulsar")
        client.response = JSONArray().put(release(first)).put(release(second))
        client.onInstall = { release ->
            assertEquals(first, release.getString("package_name"))
            install(first, "A Zemer", 2)
            policy = DevicePolicy(2, mapOf(second to false), emptyMap(), deviceProfile = "mp3")
            SilentInstaller.Result.Success
        }
        updates.refresh(); idle()
        action().performClick(); idle()
        assertEquals(listOf(first), client.installs)
        assertTrue(labels().contains(activity.getString(R.string.store_batch_result, 1, 0)))
        assertFalse(labels().contains("B Pulsar"))
        assertNull(activity.findViewById<Button>(R.id.homeAppUpdatesAction))
    }

    @Test fun failedInstallerResultDoesNotProduceASuccessClaim() {
        install("com.jtech.zemer", "Zemer")
        client.response = JSONArray().put(release("com.jtech.zemer"))
        updates.refresh(); idle()
        action().performClick(); idle()
        assertEquals(listOf("com.jtech.zemer"), client.installs)
        assertTrue(labels().contains(activity.getString(R.string.store_batch_result, 0, 1)))
        assertTrue(action().isEnabled)
    }
}
