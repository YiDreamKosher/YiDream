package com.yidream.mdm

import android.app.LocaleManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Rect
import android.os.Looper
import android.os.LocaleList
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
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
import java.util.Locale

/**
 * Draws the real Android layouts and native catalog cards, with local fixture data only.
 * No pairing credential is installed, no Supabase request is sent, and no install,
 * website-request or filter-removal action is submitted by these tests.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-w360dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@LooperMode(LooperMode.Mode.PAUSED)
class DesignPreservationTest {
    @get:Rule
    val testName = TestName()
    private lateinit var controller: ActivityController<MainActivity>
    private lateinit var activity: MainActivity
    private lateinit var previousLocale: Locale
    private lateinit var previousLocaleList: LocaleList
    private val pages = linkedMapOf(
        R.id.tabHome to R.id.pageHome,
        R.id.tabStore to R.id.pageStore,
        R.id.tabSites to R.id.pageSites,
        R.id.tabSettings to R.id.pageSettings
    )

    @Before
    fun launchWithoutAnyRealDeviceCredential() {
        // A test-only client opens the signed-in UI; production never bypasses its server gate.
        AppAccountDependencies.factory = { FakeAppAccountClient(savedSession = true).apply {
            if (testName.methodName == "mp3OfflineSmallScreenKeepsHomeSettingsAndAdminOverrides")
                access = access.copy(offline = true, offlineUntil = System.currentTimeMillis() + 60_000)
        } }
        AppUpdatesDependencies.factory = { OfflineAppUpdateFixture }
        val app = RuntimeEnvironment.getApplication()
        val rtl = testName.methodName == "rtlScreenKeepsFourTabsAndTheNativeCatalogLayout"
        val qualifiers = when {
            rtl -> "he-ldrtl-w320dp-h640dp-xhdpi"
            testName.methodName == "mp3OfflineSmallScreenKeepsHomeSettingsAndAdminOverrides" -> "fr-w240dp-h320dp-mdpi"
            testName.methodName == "narrowScreenKeepsNavigationAndPrimaryUpdateActionReachable" -> "fr-w320dp-h568dp-xhdpi"
            else -> "fr-w360dp-h800dp-xhdpi"
        }
        // LocaleManager's Robolectric shadow records app locales, but does not
        // apply the framework resource update. Establish both before onCreate so
        // AppCompat cannot inherit a French resource context for an RTL preview.
        RuntimeEnvironment.setQualifiers(qualifiers)
        previousLocale = Locale.getDefault()
        previousLocaleList = LocaleList.getDefault()
        val locales = LocaleList.forLanguageTags(if (rtl) "he" else "fr")
        val locale = requireNotNull(locales[0])
        Locale.setDefault(locale)
        LocaleList.setDefault(locales)
        requireNotNull(app.getSystemService(LocaleManager::class.java)).applicationLocales = locales
        val configuration = Configuration(app.resources.configuration).apply {
            setLocales(locales)
            setLayoutDirection(locale)
        }
        @Suppress("DEPRECATION")
        app.resources.updateConfiguration(configuration, app.resources.displayMetrics)
        app.getSharedPreferences("yidream_device_portal", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("yidream_appearance", Context.MODE_PRIVATE).edit().clear().commit()
        controller = Robolectric.buildActivity(MainActivity::class.java).create().start().resume().visible()
        activity = controller.get()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(MdmService(activity).paired)
    }

    @After
    fun closeActivity() {
        try {
            if (::controller.isInitialized) controller.pause().stop().destroy()
        } finally {
            AppAccountDependencies.factory = { AppAccountService(it) }
        AppUpdatesDependencies.reset()
            if (::previousLocale.isInitialized) Locale.setDefault(previousLocale)
            if (::previousLocaleList.isInitialized) LocaleList.setDefault(previousLocaleList)
        }
    }

    @Test
    fun allScreensAndExistingActionsRemainAccessibleAndHaveNativePreviews() {
        layout(360, 800)
        assertPage(R.id.pageHome)
        listOf(R.id.tabStore, R.id.tabSites, R.id.tabSettings).forEach(::assertAction)
        assertNotNull(activity.findViewById<TextView>(R.id.homeStatus))
        capture("home", 360, 800)

        select(R.id.tabStore, R.id.pageStore)
        showCatalogFixtures()
        layout(360, 800)
        val install = buttons().firstOrNull { it.text.toString() == activity.getString(R.string.store_update) }
        assertNotNull("An installed app exposes an approved update", install)
        assertTrue("The visual update fixture is enabled", install!!.isEnabled)
        assertTrue("The catalog card keeps the update listener", install.hasOnClickListeners())
        assertTrue(texts().any { it.text.toString() == activity.getString(R.string.store_apk_missing) })
        capture("store", 360, 800)

        select(R.id.tabSites, R.id.pageSites)
        // The real unpaired screen must still offer its existing association action.
        assertTrue(buttons().any { it.text.toString() == activity.getString(R.string.mdm_pair) })
        capture("sites", 360, 800)
        showWebsiteStatusFixtures()
        capture("sites-requests", 360, 800)

        select(R.id.tabSettings, R.id.pageSettings)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.settingsMenu).visibility)
        capture("settings", 360, 800)
        activity.findViewById<View>(R.id.settingsOpenAccount).performClick()
        assertTrue(activity.findViewById<View>(R.id.accountIdentity).isShown)
        assertTrue(activity.findViewById<View>(R.id.accountCopyDeviceId).hasOnClickListeners())
        assertEquals("The managed account has no voluntary sign-out action", 0,
            activity.resources.getIdentifier("accountLogout", "id", activity.packageName))
        capture("settings-account", 360, 800)
        activity.findViewById<View>(R.id.settingsBack).performClick()
        activity.findViewById<View>(R.id.settingsOpenLanguage).performClick()
        val languages = activity.findViewById<LinearLayout>(R.id.languageRow)
        assertEquals("All four language choices remain available", 4, languages.childCount)
        (0 until languages.childCount).forEach { assertTrue(languages.getChildAt(it).hasOnClickListeners()) }
        capture("settings-language", 360, 800)
        activity.findViewById<View>(R.id.settingsBack).performClick()
        activity.findViewById<View>(R.id.settingsOpenAppearance).performClick()
        capture("settings-appearance", 360, 800)
        activity.findViewById<View>(R.id.settingsBack).performClick()
        activity.findViewById<View>(R.id.settingsOpenSupport).performClick()
        capture("settings-support", 360, 800)
        activity.findViewById<View>(R.id.rowUpdates).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(activity.findViewById<ViewGroup>(R.id.sectionUpdates).findViewById<View>(R.id.versionLabel))
        assertTrue(activity.findViewById<TextView>(R.id.versionLabel).text.contains(BuildConfig.VERSION_NAME))
        capture("settings-updates", 360, 800)
        activity.findViewById<View>(R.id.settingsBack).performClick()
        activity.findViewById<View>(R.id.settingsOpenFilter).performClick()
        listOf(R.id.rowPairDevice, R.id.rowRemoveFilter).forEach(::assertAction)
        layout(360, 800)
        assertTrue(activity.findViewById<View>(R.id.rowRemoveFilter).getGlobalVisibleRect(Rect()))
        capture("settings-filter", 360, 800)
        activity.findViewById<View>(R.id.settingsBack).performClick()
        activity.findViewById<View>(R.id.settingsOpenContact).performClick()
        assertNotNull(activity.findViewById<ViewGroup>(R.id.settingsContactContent).findViewById<View>(R.id.contactLabel))
        assertNotNull(activity.findViewById<ViewGroup>(R.id.informationContent).findViewById<View>(R.id.contactUsageButton))
        capture("settings-contact", 360, 800)
        val settings = activity.findViewById<ScrollView>(R.id.pageSettings)
        settings.isSmoothScrollingEnabled = false
        layout(360, 800)
        val scrollBottom = (settings.getChildAt(0).measuredHeight -
            (settings.measuredHeight - settings.paddingTop - settings.paddingBottom)).coerceAtLeast(0)
        settings.scrollTo(0, scrollBottom)
        shadowOf(Looper.getMainLooper()).idle()
        capture("settings-about", 360, 800)

        // The persistent top tabs remain the single entry points, without a second set of Home shortcuts.
        select(R.id.tabHome, R.id.pageHome)
        activity.findViewById<View>(R.id.tabStore).performClick()
        assertPage(R.id.pageStore)
        select(R.id.tabHome, R.id.pageHome)
        activity.findViewById<View>(R.id.tabSites).performClick()
        assertPage(R.id.pageSites)
        select(R.id.tabHome, R.id.pageHome)
        activity.findViewById<View>(R.id.tabSettings).performClick()
        assertPage(R.id.pageSettings)
        assertFalse("Preview navigation must never pair a real device", MdmService(activity).paired)
    }

    @Test
    @Config(qualifiers = "fr-w320dp-h568dp-xhdpi")
    fun narrowScreenKeepsNavigationAndPrimaryUpdateActionReachable() {
        layout(320, 568)
        pages.keys.forEach { tab -> assertFullyVisible(activity.findViewById(tab), 320) }
        select(R.id.tabStore, R.id.pageStore)
        showCatalogFixtures()
        layout(320, 568)
        val install = buttons().first { it.text.toString() == activity.getString(R.string.store_update) }
        assertFullyVisible(install, 320)
        assertTrue("Update button keeps a touch target of at least 48 dp", install.height >= dp(48))
        capture("store-narrow", 320, 568)

        // Inflate the real unlock form without opening or submitting filter removal.
        val unlock = activity.layoutInflater.inflate(R.layout.dialog_unlock_code, null)
        unlock.measure(View.MeasureSpec.makeMeasureSpec(dp(272), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(120), View.MeasureSpec.AT_MOST))
        unlock.layout(0, 0, unlock.measuredWidth, unlock.measuredHeight)
        listOf(R.id.codeBox0, R.id.codeBox1, R.id.codeBox2, R.id.codeBox3, R.id.codeBox4, R.id.codeBox5).forEach { id ->
            val box = unlock.findViewById<EditText>(id)
            assertTrue("All six code fields fit the narrow dialog", box.left >= 0 && box.right <= unlock.measuredWidth)
            assertTrue(box.width > 0)
        }
    }

    @Test
    @Config(qualifiers = "he-ldrtl-w320dp-h640dp-xhdpi")
    fun rtlScreenKeepsFourTabsAndTheNativeCatalogLayout() {
        layout(320, 640)
        assertEquals(View.LAYOUT_DIRECTION_RTL, activity.findViewById<View>(R.id.pageHome).layoutDirection)
        val homeTitle = activity.findViewById<TextView>(R.id.homeProtectionTitle).text.toString()
        assertTrue("The actual home summary is Hebrew, not French text in an RTL layout",
            homeTitle.any { it in '\u0590'..'\u05ff' })
        pages.keys.forEach { tab -> assertFullyVisible(activity.findViewById(tab), 320) }
        capture("home-rtl", 320, 640)
        select(R.id.tabStore, R.id.pageStore)
        assertEquals("חנות אפליקציות", activity.getString(R.string.tab_store))
        assertTrue("The real store title is Hebrew",
            descendants(activity.findViewById(R.id.pageStore)).filterIsInstance<TextView>()
                .any { it.text.toString() == "חנות אפליקציות" })
        showCatalogFixtures()
        capture("store-rtl", 320, 640)
    }

    @Test
    @Config(qualifiers = "fr-w240dp-h320dp-mdpi")
    fun mp3OfflineSmallScreenKeepsHomeSettingsAndAdminOverrides() {
        val policy = DevicePolicy(1, emptyMap(), emptyMap(), deviceProfile = "mp3")
        fun applyPolicy(value: DevicePolicy) {
            MainActivity::class.java.getDeclaredMethod("updateRequestNavigation", DevicePolicy::class.java)
                .apply { isAccessible = true }.invoke(activity, value)
        }
        applyPolicy(policy)
        assertEquals(View.VISIBLE, activity.findViewById<View>(R.id.offlineBanner).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.tabStore).visibility)
        assertEquals(View.GONE, activity.findViewById<View>(R.id.tabSites).visibility)
        layout(240, 320)
        listOf(R.id.tabHome, R.id.tabSettings).forEach { assertFullyVisible(activity.findViewById(it), 240) }
        capture("mp3-home-offline-small", 240, 320)
        activity.findViewById<SwipeWorkspaceLayout>(R.id.workspacePager).onPageSwipe?.invoke(true)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(200))
        assertPage(R.id.pageSettings)
        capture("mp3-settings-offline-small", 240, 320)
        activity.findViewById<View>(R.id.settingsOpenLanguage).performClick()
        capture("mp3-languages-small", 240, 320)
        applyPolicy(policy.copy(revision = 2, webSectionEnabled = true, appStoreSectionEnabled = true))
        layout(240, 320)
        pages.keys.forEach { assertFullyVisible(activity.findViewById(it), 240) }
        select(R.id.tabHome, R.id.pageHome)
        capture("mp3-sections-enabled-small", 240, 320)
        assertFalse("Offline previews never register or alter a real device", MdmService(activity).paired)
    }

    private fun select(tab: Int, page: Int) {
        assertTrue(activity.findViewById<View>(tab).performClick())
        shadowOf(Looper.getMainLooper()).idle()
        assertPage(page)
    }

    private fun assertPage(expected: Int) {
        pages.values.forEach { page ->
            assertEquals("Exactly the requested screen is visible", if (page == expected) View.VISIBLE else View.GONE,
                activity.findViewById<View>(page).visibility)
        }
    }

    private fun assertAction(id: Int) {
        val view = activity.findViewById<View>(id)
        assertNotNull(view)
        assertTrue("Existing action ${activity.resources.getResourceEntryName(id)} keeps its listener", view.hasOnClickListeners())
    }

    private fun showCatalogFixtures() {
        val content = activity.findViewById<LinearLayout>(R.id.storeContent)
        content.removeAllViews()
        val catalog = CatalogScreenController(activity, MdmService(activity))
        for (pkg in listOf("com.whatsapp", "com.waze", "net.calj.android")) {
            shadowOf(activity.packageManager).installPackage(PackageInfo().apply {
                packageName = pkg
                versionName = "2.20.0"
                @Suppress("DEPRECATION")
                versionCode = 22000
                applicationInfo = ApplicationInfo().apply {
                    packageName = pkg
                    flags = ApplicationInfo.FLAG_INSTALLED
                }
            })
        }
        fun app(name: String, pkg: String, description: String, ready: Boolean) = JSONObject()
            .put("name", name).put("package_name", pkg).put("description", description)
            .put("is_base", true).put("version_name", "2.24.1").put("version_code", 22401L)
            .put("apk_url", if (ready) "https://example.invalid/$pkg.apk" else JSONObject.NULL)
            .put("sha256", if (ready) "a".repeat(64) else JSONObject.NULL)
        catalog.renderAppCard(app("WhatsApp", "com.whatsapp", "Messagerie et appels, au quotidien.", true), true)
        catalog.renderAppCard(app("Waze", "com.waze", "Navigation et itinéraires.", true), true)
        catalog.renderAppCard(app("CalJ", "net.calj.android", "Calendrier juif, fêtes et horaires.", false), true)
    }

    @Test fun familyPolicyNeverRendersAReaderShortcutForBlockedTemporaryGrants() {
        val content = activity.findViewById<LinearLayout>(R.id.sitesContent)
        val portal = MdmPortalController(activity)
        val serverRow = JSONObject("""{
            "revision":7,"apps":{},"sites":{"youtube.com":false},
            "temporary_sites":{"youtube.com":"2030-01-02T00:00:00Z"},
            "server_time":"2030-01-01T00:00:00Z","web_enabled":true,"device_profile":"open",
            "managed_chrome":{"enabled":true,"mode":"family"}
        }""")
        val item = JSONObject().put("site_url", "https://youtube.com/watch")
            .put("status", "approved").put("allowed_until", "2030-01-02T00:00:00Z")
        fun actions(json: JSONObject): List<String> {
            content.removeAllViews()
            val policy = DevicePolicy.parse(json, requireWindows = true)
            portal.renderSiteRequest(item, "Approved", policy, chromeAvailable = true)
            return descendants(content).filterIsInstance<Button>().map { it.text.toString() }
        }
        assertTrue(actions(serverRow).isEmpty())
        serverRow.getJSONObject("sites").put("youtube.com", true)
        assertEquals(listOf(activity.getString(R.string.managed_sites_open_chrome)), actions(serverRow))
        serverRow.getJSONObject("sites").put("youtube.com", false)
        serverRow.getJSONObject("managed_chrome").put("mode", "approved")
        assertEquals(listOf(activity.getString(R.string.managed_sites_open_reader)), actions(serverRow))
    }

    private fun showWebsiteStatusFixtures() {
        val content = activity.findViewById<LinearLayout>(R.id.sitesContent)
        // Keep the real page title and explanation. Replace only the unpaired fixture
        // controls with local request cards, without creating a device token.
        while (content.childCount > 2) content.removeViewAt(content.childCount - 1)
        val portal = MdmPortalController(activity)
        listOf("pending" to R.string.mdm_pending, "approved" to R.string.mdm_approved,
            "rejected" to R.string.mdm_rejected, "revoked" to R.string.mdm_revoked).forEach { (status, label) ->
            portal.renderSiteRequest(JSONObject().put("site_url", "https://$status.example.org/")
                .put("status", status).put("admin_note", "Réponse de démonstration de l’administrateur."), activity.getString(label))
            assertTrue(texts().any { it.text.toString() == activity.getString(label) })
        }
        assertTrue(texts().any { it.text.toString().contains("Réponse de démonstration") })
        assertFalse(MdmService(activity).paired)
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    private fun content() = activity.findViewById<ViewGroup>(android.R.id.content)

    private fun layout(widthDp: Int, heightDp: Int) {
        val root = content()
        root.measure(View.MeasureSpec.makeMeasureSpec(dp(widthDp), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(dp(heightDp), View.MeasureSpec.EXACTLY))
        root.layout(0, 0, dp(widthDp), dp(heightDp))
    }

    private fun descendants(root: View = content()): List<View> = buildList {
        add(root)
        if (root is ViewGroup) (0 until root.childCount).forEach { addAll(descendants(root.getChildAt(it))) }
    }

    private fun buttons() = descendants().filterIsInstance<Button>()
    private fun texts() = descendants().filterIsInstance<TextView>()

    private fun assertFullyVisible(view: View, viewportWidthDp: Int) {
        val bounds = Rect()
        assertTrue("Action must remain visible", view.getGlobalVisibleRect(bounds))
        assertEquals("The complete action remains inside the visible viewport", view.width, bounds.width())
        assertTrue(bounds.width() <= dp(viewportWidthDp))
    }

    private fun capture(name: String, widthDp: Int, heightDp: Int) {
        layout(widthDp, heightDp)
        val bitmap = Bitmap.createBitmap(dp(widthDp), dp(heightDp), Bitmap.Config.ARGB_8888)
        content().draw(Canvas(bitmap))
        val directory = File(System.getProperty("yidream.uiPreviewDir", "build/ui-previews")).apply { mkdirs() }
        File(directory, "$name.png").outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        File(directory, "README.txt").writeText(
            "Native Robolectric rendering of the real YiDream Android views. " +
            "Catalog cards use demonstration metadata only; no APK was downloaded or installed, " +
            "no website request was submitted, and no Supabase or real device pairing was used.\n")
        bitmap.recycle()
    }
}
