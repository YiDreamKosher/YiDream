package com.yidream.mdm

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.os.UserManager
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.graphics.ColorUtils
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.textfield.TextInputLayout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.io.File

/** Renders actual native components; no device, network, activation or installation is involved. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class MaterialUiPreviewTest {
    private var controller: ActivityController<MainActivity>? = null
    private val previousNightMode = AppCompatDelegate.getDefaultNightMode()

    @After fun cleanUp() {
        controller?.pause()?.stop()?.destroy()
        AppAccountDependencies.factory = { AppAccountService(it) }
        AppUpdatesDependencies.reset()
        AppCompatDelegate.setDefaultNightMode(previousNightMode)
    }

    private fun launch(signedIn: Boolean, dark: Boolean = false, largeFont: Boolean = false): MainActivity {
        AppCompatDelegate.setDefaultNightMode(if (dark) AppCompatDelegate.MODE_NIGHT_YES else AppCompatDelegate.MODE_NIGHT_NO)
        val app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("yidream_device_portal", Context.MODE_PRIVATE).edit().clear().commit()
        if (largeFont) {
            val configuration = Configuration(app.resources.configuration).apply { fontScale = 1.4f }
            @Suppress("DEPRECATION")
            app.resources.updateConfiguration(configuration, app.resources.displayMetrics)
        }
        AppAccountDependencies.factory = { FakeAppAccountClient(savedSession = signedIn) }
        AppUpdatesDependencies.factory = { OfflineAppUpdateFixture }
        val built = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        controller = built
        shadowOf(Looper.getMainLooper()).idle()
        return built.get()
    }

    @Test fun nativeOutlinedCodeFieldAndButtonsKeepTheUnauthenticatedGateClosed() {
        val activity = launch(signedIn = false)
        assertNull(activity.findViewById<View>(R.id.pageHome))
        val code = activity.findViewById<EditText>(R.id.accountCode)
        assertTrue(code.parent.parent is TextInputLayout)
        val activate = activity.findViewById<MaterialButton>(R.id.accountContinue)
        assertTrue(activate.hasOnClickListeners())
        assertTrue(activity.findViewById<MaterialButton>(R.id.accountWhatsApp).hasOnClickListeners())
        capture(activity, "material-account", 360, 800)
    }

    @Test fun darkSchemeRetainsReadableNativeActionsAndDisabledStates() {
        val activity = launch(signedIn = false, dark = true)
        assertTrue(ColorUtils.calculateLuminance(activity.getColor(R.color.bg_grouped)) < 0.1)
        val button = activity.findViewById<MaterialButton>(R.id.accountContinue)
        val enabledFill = requireNotNull(button.backgroundTintList).getColorForState(button.drawableState, 0)
        assertTrue(ColorUtils.calculateContrast(button.currentTextColor, enabledFill) >= 4.5)
        button.isEnabled = false
        assertFalse(button.isEnabled)
        assertNotEquals(enabledFill, requireNotNull(button.backgroundTintList).getColorForState(button.drawableState, 0))
        capture(activity, "material-account-dark", 360, 800)
    }

    @Test
    @Config(qualifiers = "fr-w240dp-h320dp-mdpi")
    fun compactLargeFontWorkspaceKeepsTopNavigationAndSettingsReachable() {
        val activity = launch(signedIn = true, largeFont = true)
        assertNotNull(activity.findViewById<MaterialToolbar>(R.id.workspaceToolbar))
        listOf(R.id.tabHomeLabel, R.id.tabStoreLabel, R.id.tabSitesLabel, R.id.tabSettingsLabel)
            .forEach { assertEquals(1, activity.findViewById<TextView>(it).maxLines) }
        assertTrue(activity.findViewById<View>(R.id.tabSettings).performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.pageSettings).visibility)
        assertTrue(activity.findViewById<View>(R.id.settingsOpenLanguage).performClick())
        assertNotNull(activity.findViewById<View>(R.id.languageRow))
        assertFalse(MdmService(activity).paired)
        capture(activity, "material-small-large-font", 240, 320)
    }

    @Test fun approvedMp3HomeHasNoDisabledSectionsOrDuplicateLauncherActions() {
        val activity = launch(signedIn = true)
        protectedHome(activity, "mp3")
        assertEquals(View.GONE, activity.findViewById<View>(R.id.tabStore).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.tabSites).visibility)
        assertEquals(activity.getString(R.string.home_material_protected_title),
            activity.findViewById<TextView>(R.id.homeProtectionTitle).text)
        assertEquals("MP3", activity.findViewById<TextView>(R.id.homeProfileName).text)
        capture(activity, "material-home-mp3", 360, 800)
    }

    @Test fun nativeSettingsAndManagedAccountUseTheApprovedPreviewStructure() {
        val activity = launch(signedIn = true)
        activity.findViewById<View>(R.id.tabSettings).performClick()
        assertSame(activity.findViewById<View>(R.id.settingsOpenAppearance).parent,
            activity.findViewById<View>(R.id.settingsOpenLanguage).parent)
        capture(activity, "material-preview-settings", 360, 800)
        activity.findViewById<View>(R.id.workspaceAccount).performClick()
        assertTrue(activity.findViewById<View>(R.id.settingsPageAccount).isShown)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.settingsPageTitle).visibility)
        assertEquals(0, activity.resources.getIdentifier("accountLogout", "id", activity.packageName))
        capture(activity, "material-preview-managed-account", 360, 800)
        activity.findViewById<View>(R.id.settingsBack).performClick()
        activity.findViewById<View>(R.id.settingsOpenAppearance).performClick()
        assertEquals(3, activity.findViewById<ViewGroup>(R.id.themeOptions).childCount)
        capture(activity, "material-preview-appearance", 360, 800)
        activity.findViewById<View>(R.id.settingsBack).performClick()
        activity.findViewById<View>(R.id.settingsOpenSupport).performClick()
        assertTrue(activity.findViewById<View>(R.id.settingsOpenAbout).isShown)
        capture(activity, "material-preview-support", 360, 800)
    }

    @Test fun darkSettingsKeepReadableTextAndTheirAccountAction() {
        val activity = launch(signedIn = true, dark = true)
        activity.findViewById<View>(R.id.tabSettings).performClick()
        assertTrue(ColorUtils.calculateContrast(activity.getColor(R.color.text_primary),
            activity.getColor(R.color.surface_card)) >= 4.5)
        assertTrue(ColorUtils.calculateContrast(activity.getColor(R.color.text_secondary),
            activity.getColor(R.color.surface_card)) >= 4.5)
        assertTrue(activity.findViewById<View>(R.id.workspaceAccount).isShown)
        capture(activity, "material-preview-settings-dark", 360, 800)
    }

    @Test fun pendingAuthorizedUpdatesKeepTheHomeOverviewCompact() {
        val activity = launch(signedIn = true)
        protectedHome(activity, "mp3")
        shadowOf(activity.packageManager).installPackage(android.content.pm.PackageInfo().apply {
            packageName = "com.jtech.zemer"
            @Suppress("DEPRECATION")
            versionCode = 1
            applicationInfo = android.content.pm.ApplicationInfo().apply {
                packageName = "com.jtech.zemer"
                nonLocalizedLabel = "Zemer"
                enabled = true
                flags = android.content.pm.ApplicationInfo.FLAG_INSTALLED
            }
        })
        val updates = HomeAppUpdatesController(activity, { true }, object : HomeAppUpdatesClient {
            override val ready = true
            override suspend fun catalog() = org.json.JSONArray().put(org.json.JSONObject()
                .put("package_name", "com.jtech.zemer").put("version_code", 2).put("version_name", "2.0")
                .put("apk_url", "https://example.invalid/zemer.apk").put("sha256", "a".repeat(64)))
            override suspend fun install(release: org.json.JSONObject): SilentInstaller.Result = error("Rendering cannot install")
        }, { DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3") })
        updates.refresh()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.homeUpdatesContent).visibility)
        assertTrue(activity.findViewById<View>(R.id.homeAppUpdatesAction).hasOnClickListeners())
        capture(activity, "material-preview-home-updates", 360, 800)
        updates.pause()
    }

    @Test
    @Config(qualifiers = "he-w240dp-h320dp-mdpi")
    fun compactHebrewHomePreservesProfileVisibilityAndNativeRightToLeftLayout() {
        val activity = launch(signedIn = true)
        protectedHome(activity, "mp3")
        assertEquals(View.LAYOUT_DIRECTION_RTL, activity.resources.configuration.layoutDirection)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.tabStore).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.tabSites).visibility)
        assertTrue(activity.findViewById<View>(R.id.tabSettings).hasOnClickListeners())
        capture(activity, "material-home-mp3-hebrew-small", 240, 320)
        activity.findViewById<View>(R.id.tabSettings).performClick()
        capture(activity, "material-preview-settings-hebrew-small", 240, 320)
        activity.findViewById<View>(R.id.workspaceAccount).performClick()
        assertTrue(activity.findViewById<View>(R.id.settingsPageAccount).isShown)
        capture(activity, "material-preview-account-hebrew-small", 240, 320)
    }

    private fun protectedHome(activity: MainActivity, profile: String) {
        val owner = DeviceOwnerManager(activity)
        shadowOf(owner.dpm).setDeviceOwner(owner.adminComponent)
        owner.dpm.addUserRestriction(owner.adminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES)
        owner.dpm.addUserRestriction(owner.adminComponent, UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES)
        MainActivity::class.java.getDeclaredMethod("updateRequestNavigation", DevicePolicy::class.java)
            .apply { isAccessible = true }.invoke(activity, DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = profile))
    }

    private fun capture(activity: MainActivity, name: String, width: Int, height: Int) {
        val root = activity.findViewById<ViewGroup>(android.R.id.content)
        root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val directory = File(requireNotNull(System.getProperty("yidream.uiPreviewDir"))).apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }
}
