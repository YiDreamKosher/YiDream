package com.yidream.mdm

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.ResolveInfo
import android.os.Looper
import android.os.UserManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w240dp-h320dp-mdpi")
class HomeOverviewTest {
    private lateinit var lifecycle: ActivityController<MainActivity>
    private lateinit var activity: MainActivity
    private lateinit var overview: HomeOverviewController
    private val target get() = activity.findViewById<ViewGroup>(R.id.pageHome)
    private val title get() = activity.findViewById<TextView>(R.id.homeProtectionTitle).text.toString()
    private val profile get() = activity.findViewById<TextView>(R.id.homeProfileName).text.toString()

    @Before fun launch() {
        AppAccountDependencies.factory = { FakeAppAccountClient(savedSession = true) }
        AppUpdatesDependencies.factory = { OfflineAppUpdateFixture }
        lifecycle = Robolectric.buildActivity(MainActivity::class.java).setup()
        shadowOf(Looper.getMainLooper()).idle()
        activity = lifecycle.get()
        overview = HomeOverviewController(activity)
    }
    @After fun finish() {
        lifecycle.pause().stop().destroy()
        AppAccountDependencies.factory = { AppAccountService(it) }
        AppUpdatesDependencies.reset()
    }
    private fun labels() = descendants(target).filterIsInstance<TextView>().map { it.text.toString() }
    private fun descendants(view: View): List<View> = buildList {
        add(view)
        if (view is ViewGroup) (0 until view.childCount).forEach { addAll(descendants(view.getChildAt(it))) }
    }
    @Suppress("DEPRECATION")
    private fun install(pkg: String, label: String) {
        val app = ApplicationInfo().apply {
            packageName = pkg; nonLocalizedLabel = label; enabled = true; flags = ApplicationInfo.FLAG_INSTALLED
        }
        val entry = ActivityInfo().apply {
            packageName = pkg; name = "$pkg.MainActivity"; applicationInfo = app; enabled = true; exported = true
        }
        val packages = shadowOf(activity.packageManager)
        packages.installPackage(PackageInfo().apply { packageName = pkg; applicationInfo = app; activities = arrayOf(entry) })
        packages.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER),
            ResolveInfo().apply { activityInfo = entry })
    }

    @Test fun unknownPolicyShowsPreparationInsteadOfInventedProtectionOrApps() {
        install("com.waze", "Waze")
        overview.refresh(null)
        assertEquals(activity.getString(R.string.home_material_waiting_title), title)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.homeProfileCard).visibility)
        assertFalse(labels().contains("Waze"))
        assertFalse("Home has no second set of navigation shortcuts", descendants(target).any { it.isShown && it.isClickable })
    }

    @Test fun profileChangesRefreshTheSummaryWithoutAddingAnInstalledAppGrid() {
        install("com.rhmsoft.pulsar", "Pulsar")
        install("com.waze", "Waze")
        overview.refresh(DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3"))
        assertEquals("MP3", profile)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.homeProfileCard).visibility)
        assertEquals(activity.getString(R.string.home_material_not_configured_title), title)
        overview.refresh(DevicePolicy(2, emptyMap(), emptyMap(), deviceProfile = "qin"))
        assertEquals("Qin", profile)
        assertFalse(labels().any { it in setOf("Pulsar", "Waze") })
        assertFalse(descendants(target).any { it.isShown && it.isClickable })
        assertNotNull("Real update cards have their own mount point", target.findViewById<View>(R.id.homeUpdatesContent))
    }

    @Test fun protectionClaimRequiresTheOwnerAndCompatibleInstallationRestrictions() {
        val owner = DeviceOwnerManager(activity)
        val policy = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3")
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        overview.refresh(policy)
        assertEquals(activity.getString(R.string.home_material_attention_title), title)
        owner.dpm.addUserRestriction(owner.adminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES)
        owner.dpm.addUserRestriction(owner.adminComponent, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
        overview.refresh(policy)
        assertEquals(activity.getString(R.string.home_material_protected_title), title)
        // A legacy all-installations lock breaks the supported update path and must not be called healthy.
        owner.dpm.addUserRestriction(owner.adminComponent, UserManager.DISALLOW_INSTALL_APPS)
        overview.refresh(policy)
        assertEquals(activity.getString(R.string.home_material_attention_title), title)
    }

    @Test fun unavailableProfileNeverRetainsThePreviousProfileLabel() {
        overview.refresh(DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "qin"))
        assertEquals("Qin", profile)
        overview.refresh(null)
        assertEquals("", profile)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.homeProfileCard).visibility)
    }
}
