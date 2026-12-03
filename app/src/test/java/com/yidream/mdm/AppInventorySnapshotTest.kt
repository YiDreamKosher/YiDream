package com.yidream.mdm

import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import kotlinx.coroutines.runBlocking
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
class AppInventorySnapshotTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val owner get() = DeviceOwnerManager(app)
    private val policy = DevicePolicy(8, emptyMap(), emptyMap(), deviceProfile = "mp3")

    @Suppress("DEPRECATION")
    private fun install(name: String, system: Boolean = false, enabled: Boolean = true,
                        label: String = name, installed: Boolean = true, video: Boolean = false) {
        val info = ApplicationInfo().apply {
            packageName = name
            nonLocalizedLabel = label
            this.enabled = enabled
            flags = (if (installed) ApplicationInfo.FLAG_INSTALLED else 0) or
                (if (system) ApplicationInfo.FLAG_SYSTEM else 0)
        }
        val packageInfo = PackageInfo().apply {
            packageName = name
            applicationInfo = info
            requestedPermissions = if (video) arrayOf("android.permission.READ_MEDIA_VIDEO") else emptyArray()
        }
        val packages = shadowOf(app.packageManager)
        if (installed) {
            packages.installPackage(packageInfo)
        } else {
            // installPackage always adds FLAG_INSTALLED, even for a previously removed app.
            packages.addPackageNoDefaults(packageInfo)
        }
    }

    private fun rows(snapshot: JSONObject): Map<String, JSONObject> = snapshot.getJSONArray("apps").let { entries ->
        (0 until entries.length()).associate { index -> entries.getJSONObject(index).let { it.getString("package_name") to it } }
    }

    @Test fun currentInstalledInventoryIncludesHiddenAppsAndPreservesActualEnabledAndVideoStates() = runBlocking {
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        install("com.example.hidden", label = "Hidden app")
        install("com.example.disabled", enabled = false, video = true)
        install("com.example.removed", installed = false)
        assertTrue(owner.dpm.setApplicationHidden(owner.adminComponent, "com.example.hidden", true))

        val snapshot = AppInventorySnapshot(app).collect(policy)
        val apps = rows(snapshot)
        assertTrue(apps.getValue("com.example.hidden").getBoolean("hidden"))
        assertEquals("Hidden app", apps.getValue("com.example.hidden").getString("label"))
        assertTrue(apps.getValue("com.example.hidden").getBoolean("manageable"))
        assertFalse(apps.getValue("com.example.disabled").getBoolean("enabled"))
        assertTrue(apps.getValue("com.example.disabled").getBoolean("video_capable"))
        assertFalse(apps.containsKey("com.example.removed"))
        assertEquals(setOf("package_name", "label", "hidden", "enabled", "system", "manageable", "video_capable"),
            apps.getValue("com.example.hidden").keys().asSequence().toSet())
        assertEquals(setOf("schema_version", "total_installed", "truncated", "apps"), snapshot.keys().asSequence().toSet())
    }

    @Test fun essentialFirmwareAndInstallationChannelsAreNotExposedAsEditableApps() = runBlocking {
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        install("com.android.phone", system = true)
        install("com.google.android.gms", system = true)
        install("com.android.vending", system = true)
        install("com.example.user")
        val apps = rows(AppInventorySnapshot(app).collect(policy))
        for (name in listOf("com.android.phone", "com.google.android.gms", "com.android.vending")) {
            assertFalse(name, apps.getValue(name).getBoolean("manageable"))
            assertTrue(name, apps.getValue(name).getBoolean("system"))
        }
        assertTrue(apps.getValue("com.example.user").getBoolean("manageable"))
    }

    @Test fun aHiddenStateReadFailureRemainsUnknownInsteadOfClaimingTheAppIsVisible() = runBlocking {
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        install("com.example.unreadable")
        val snapshot = AppInventorySnapshot(app) { _, name ->
            if (name == "com.example.unreadable") throw SecurityException("not readable")
            false
        }.collect(policy)
        assertTrue(rows(snapshot).getValue("com.example.unreadable").isNull("hidden"))
    }

    private fun entry(index: Int, label: String = "App $index", hidden: Boolean = false) =
        AppInventoryEntry("com.example.app$index", label, hidden, true, false, true, false)

    @Test fun inventoryIsBoundedAndPrioritizesHiddenAppsBeforeTruncation() {
        val entries = (0 until 600).map { entry(it, hidden = it >= 550) }
        val snapshot = AppInventorySnapshot.encode(entries, entries.size)
        val apps = snapshot.getJSONArray("apps")
        assertEquals(500, apps.length())
        assertEquals(600, snapshot.getInt("total_installed"))
        assertTrue(snapshot.getBoolean("truncated"))
        for (index in 0 until 50) assertTrue(apps.getJSONObject(index).getBoolean("hidden"))
        assertTrue(snapshot.toString().toByteArray(Charsets.UTF_8).size <= AppInventorySnapshot.MAX_BYTES)
    }

    @Test fun unicodeLabelsCannotExceedThePayloadOrCharacterBoundsAndControlsAreRemoved() {
        val entries = (0 until 500).map { index -> entry(index, "😀".repeat(200)).copy(
            packageName = "com.example.app$index" + "x".repeat(175)) }
        val snapshot = AppInventorySnapshot.encode(entries, entries.size)
        val apps = snapshot.getJSONArray("apps")
        assertTrue(apps.length() in 1 until 500)
        assertTrue(snapshot.getBoolean("truncated"))
        val wireBytes = snapshot.toString().toByteArray(Charsets.UTF_8).size
        assertTrue(wireBytes <= AppInventorySnapshot.MAX_BYTES)
        // Seven fields per row plus separators/envelope leave room for JSONB's stored spacing.
        assertTrue(wireBytes + apps.length() * 15 + 32 <= AppInventorySnapshot.SERVER_MAX_BYTES)
        for (index in 0 until apps.length()) {
            val label = apps.getJSONObject(index).getString("label")
            assertEquals(120, label.codePointCount(0, label.length))
        }
        val sanitized = rows(AppInventorySnapshot.encode(listOf(entry(1, "\u0000\nVisible\u0085")), 1))
        assertEquals("Visible", sanitized.getValue("com.example.app1").getString("label"))
        val blank = rows(AppInventorySnapshot.encode(listOf(entry(2, "\uFEFF\u00A0")), 1))
        assertEquals("com.example.app2", blank.getValue("com.example.app2").getString("label"))
    }

    @Test fun anUnmanagedOrReplacedSessionCannotProduceAnInventory() = runBlocking {
        val unmanaged = runCatching { AppInventorySnapshot(app).collect(policy) }.exceptionOrNull()
        assertEquals("SESSION_CHANGED", unmanaged?.message)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        val replaced = runCatching {
            AppInventorySnapshot(app).collect(policy) { error("SESSION_CHANGED") }
        }.exceptionOrNull()
        assertEquals("SESSION_CHANGED", replaced?.message)
    }
}
