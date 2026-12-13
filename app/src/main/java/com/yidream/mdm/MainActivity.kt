package com.yidream.mdm

import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.Closeable
import java.io.File

class MainActivity : AppCompatActivity() {

    private lateinit var deviceOwnerManager: DeviceOwnerManager
    private lateinit var allowedAppUpdates: CatalogScreenController
    private lateinit var homeOverview: HomeOverviewController
    private lateinit var homeAppUpdates: HomeAppUpdatesController
    private lateinit var appUpdates: AppUpdatesController
    private lateinit var settingsMenu: SettingsMenuController
    private lateinit var unlockManager: UnlockManager

    private lateinit var portal: MdmPortalController
    private lateinit var accountClient: AppAccountClient
    private lateinit var accountGate: AccountGateController
    private var mainVisible = false
    private var usbConfigurationImported = false
    private var usbProfileFailed = false
    private var connectivityObserver: Closeable? = null
    private var offlineExpiry: Job? = null
    private var restoredTab: String? = null
    private var restoredSettingsPage: String? = null
    private var navigationBackCallback: OnBackPressedCallback? = null
    private var visiblePolicy: DevicePolicy? = null
    private var workspaceAccess: AppAccess? = null
    private var protectionCompletionDevice: String? = null
    private val webAvailable get() = visiblePolicy?.webEnabled != false
    private val storeAvailable get() = visiblePolicy?.appStoreEnabled != false

    private lateinit var pages: Map<String, View>
    private lateinit var tabs: Map<String, View>

    override fun onCreate(savedInstanceState: Bundle?) {
        AppearancePreferences.applySaved(this)
        super.onCreate(savedInstanceState)
        deviceOwnerManager = DeviceOwnerManager(this)
        restoreFilterAppRole()
        unlockManager = UnlockManager(this)
        usbConfigurationImported = savedInstanceState?.getBoolean("usbPreparationOpen", false) == true
        usbProfileFailed = savedInstanceState?.getBoolean("usbPreparationFailed", false) == true
        restoredTab = savedInstanceState?.getString("selectedTab")
        restoredSettingsPage = savedInstanceState?.getString("settingsPage")
        // Device Owner filtering and its configuration remain independent from account sign-in.
        importWebAdbConfigIfPresent()
        accountClient = AppAccountDependencies.factory(this)
        if (!accountClient.hasSession) deviceOwnerManager.closeManagedChrome()
        accountGate = AccountGateController(this, accountClient,
            canRecover = {
                deviceOwnerManager.isDeviceOwner() && deviceOwnerManager.isDebuggingBlocked() &&
                    unlockManager.hasKeyConfigured()
            }, recover = ::onRemoveFilterClicked, authenticated = ::showWorkspace,
            validationFinished = { protectionCompletionDevice = null })
        accountGate.showLogin()
    }

    private fun showWorkspace(access: AppAccess, justActivated: Boolean) {
        val completionDevice = protectionCompletionDevice
        protectionCompletionDevice = null
        val explicitCompletion = completionDevice != null
        val mayComplete = completionDevice == access.deviceId && canCompleteProtection(access)
        if (explicitCompletion && !mayComplete) {
            Toast.makeText(this, if (access.offline) R.string.protection_complete_online
                else R.string.protection_complete_unavailable, Toast.LENGTH_LONG).show()
        }
        val normalCompletion = !explicitCompletion && !access.offline && access.deviceId != null &&
            deviceOwnerManager.isDeviceOwner() && !usbProfileFailed && (justActivated || !usbConfigurationImported)
        if ((explicitCompletion && mayComplete) || normalCompletion) {
            if (unlockManager.hasKeyConfigured() && deviceOwnerManager.finishProvisioning()) {
                usbConfigurationImported = false
            } else {
                Toast.makeText(this, R.string.lockdown_incomplete, Toast.LENGTH_LONG).show()
            }
        }
        workspaceAccess = access
        // Keep a newly approved workspace hidden until all core controllers and actions are ready.
        val workspace = layoutInflater.inflate(R.layout.activity_main, null).apply { visibility = View.INVISIBLE }
        setContentView(workspace)
        mainVisible = false
        findViewById<View>(R.id.offlineBanner).visibility = if (access.offline) View.VISIBLE else View.GONE
        offlineExpiry?.cancel()
        offlineExpiry = access.offlineUntil?.let { expires ->
            lifecycleScope.launch {
                delay((expires - System.currentTimeMillis()).coerceAtLeast(1L))
                if (mainVisible) {
                    hideWorkspace()
                    accountGate.resume(null)
                }
            }
        }
        OfflineRequests.schedule(applicationContext)
        selectedTab = MainNavigation.restore(restoredTab)
        visiblePolicy = RemoteDevicePolicy.current(this)

        pages = mapOf(
            "home" to findViewById(R.id.pageHome),
            "store" to findViewById(R.id.pageStore),
            "settings" to findViewById(R.id.pageSettings),
            "sites" to findViewById(R.id.pageSites)
        )
        tabs = mapOf(
            "home" to findViewById(R.id.tabHome),
            "store" to findViewById(R.id.tabStore),
            "settings" to findViewById(R.id.tabSettings),
            "sites" to findViewById(R.id.tabSites)
        )

        tabs.forEach { (key, view) -> view.setOnClickListener { selectTab(key) } }

        portal = MdmPortalController(this, access)
        appUpdates = AppUpdatesController(this)
        allowedAppUpdates = CatalogScreenController(this, MdmService(this), R.id.allowedAppUpdatesContent, allowFirstInstalls = false)
        homeOverview = HomeOverviewController(this, canComplete = {
            workspaceAccess?.let(::canCompleteProtection) == true
        }, complete = ::requestProtectionCompletion)
        homeOverview.refresh(visiblePolicy)
        homeAppUpdates = HomeAppUpdatesController(this, isWorkspaceActive = { mainVisible && !access.offline })
        settingsMenu = SettingsMenuController(this) {
            appUpdates.mount(findViewById<LinearLayout>(R.id.appUpdatesContent))
            allowedAppUpdates.load { portal.pair() }
        }
        findViewById<View>(R.id.rowPairDevice).setOnClickListener { portal.pair() }
        setupTabNavigation()
        setupQuickSettingsLaunch()
        setupThemePicker()
        setupLanguagePicker()
        AdminContactController(this, findViewById<LinearLayout>(R.id.settingsContactContent)).apply {
            bind()
            bindInformation(findViewById<LinearLayout>(R.id.informationContent))
        }
        setupVersionAndContact()

        settingsMenu.bind(restoredSettingsPage)
        setupAccountPresentation(access)
        findViewById<View>(R.id.rowRemoveFilter).setOnClickListener { onRemoveFilterClicked() }

        findViewById<TextView>(R.id.accountIdentity).apply {
            text = access.account.email
            setTextIsSelectable(true)
        }
        findViewById<View>(R.id.accountCopyDeviceId).apply {
            val deviceId = access.deviceId
            visibility = if (deviceId == null) View.GONE else View.VISIBLE
            if (deviceId != null) setOnClickListener {
                getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(
                    android.content.ClipData.newPlainText(getString(R.string.account_copy_device_id), deviceId)
                )
            }
        }
        listOf(R.id.accountCopyDeviceId, R.id.accountSettingsWhatsApp).forEach { id ->
            MaterialUi.styleButton(findViewById(id), MaterialUi.ButtonKind.TEXT)
        }
        findViewById<View>(R.id.accountSettingsWhatsApp).setOnClickListener { AccountGateController.openWhatsApp(this) }
        mainVisible = true
        refreshStatus()
        selectTab(MainNavigation.restore(restoredTab))
        workspace.visibility = View.VISIBLE
        // Wallpaper support is optional; its controller disables only that card when unavailable.
        KosherWatermarkController(this).bind()
        val currentSettings = settingsMenu
        if (!access.offline) {
            lifecycleScope.launch(Dispatchers.IO) { OfflineRequests.flush(applicationContext) }
            appUpdates.checkAvailability { available ->
                if (mainVisible && settingsMenu === currentSettings) currentSettings.setUpdateAvailable(available)
            }
            RemoteDevicePolicy.start(applicationContext, ::updateRequestNavigation)
        }
    }

    private fun updateRequestNavigation(policy: DevicePolicy) {
        if (!mainVisible) return
        val previous = visiblePolicy
        val webChanged = webAvailable != policy.webEnabled
        val storeChanged = storeAvailable != policy.appStoreEnabled
        val sitesChanged = previous?.canRequestSites != policy.canRequestSites ||
            previous?.sites != policy.sites || previous?.temporarySites != policy.temporarySites
        val appsChanged = previous?.deviceProfile != policy.deviceProfile || previous?.apps != policy.apps
        val appRequestsChanged = previous?.appRequestsEnabled != policy.appRequestsEnabled
        visiblePolicy = policy
        updateAccountProfile(policy)
        if (storeChanged && !storeAvailable) portal.pauseStoreUpdates()
        homeOverview.refresh(policy)
        if (appsChanged || previous?.revision != policy.revision) homeAppUpdates.refresh()
        when {
            webChanged || storeChanged || (sitesChanged && selectedTab == "sites") ||
                (appsChanged && selectedTab == "store") -> selectTab(selectedTab)
            appRequestsChanged && selectedTab == "store" -> portal.refreshAppRequests()
        }
    }

    /** USB preparation stays readable until the signed-in user explicitly finishes it. */
    private fun canCompleteProtection(access: AppAccess): Boolean = runCatching {
        !access.offline && access.deviceId != null && deviceOwnerManager.isDeviceOwner() &&
            unlockManager.hasKeyConfigured() && !deviceOwnerManager.isDebuggingBlocked() &&
            !usbProfileFailed && !File(getExternalFilesDir(null), "yidream_config.json").exists()
    }.getOrDefault(false)

    private fun requestProtectionCompletion() {
        val access = workspaceAccess ?: return
        if (!mainVisible || !canCompleteProtection(access)) return
        protectionCompletionDevice = access.deviceId
        hideWorkspace()
        // A stored session is not sufficient: the existing gate validates it online again.
        accountGate.resume(null)
    }

    /** Remove only the former music launcher policy; keep the configured filter and owner. */
    private fun restoreFilterAppRole() {
        val preferences = getSharedPreferences("yidream_role_migration", MODE_PRIVATE)
        if (!deviceOwnerManager.isDeviceOwner() || preferences.getBoolean("filter_app_v56", false)) return
        try {
            stopLockTask()
        } catch (_: IllegalArgumentException) {
            // No lock-task session is active.
        } catch (_: SecurityException) {
            // Android already ended the old activity's lock-task session.
        }
        deviceOwnerManager.leaveDedicatedMode()
        preferences.edit().putBoolean("filter_app_v56", true).apply()
    }

    // ------------------------------------------------------------------
    // Navigation par onglets
    // ------------------------------------------------------------------

    private var selectedTab = "home"

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("selectedTab", selectedTab)
        // Theme and language changes recreate the Activity; they must not end USB preparation.
        outState.putBoolean("usbPreparationOpen", usbConfigurationImported)
        outState.putBoolean("usbPreparationFailed", usbProfileFailed)
        outState.putString("settingsPage", if (mainVisible && ::settingsMenu.isInitialized) settingsMenu.selected else restoredSettingsPage)
        super.onSaveInstanceState(outState)
    }

    private fun selectTab(requestedKey: String) {
        if (!mainVisible) return
        val key = MainNavigation.restore(requestedKey, webAvailable, storeAvailable)
        if (key != selectedTab && ::settingsMenu.isInitialized) settingsMenu.open(null)
        selectedTab = key
        applyNavigationStyle()
        if (key == "home") homeAppUpdates.refresh()
        if (key == "store") portal.refreshStore()
        if (key == "sites") portal.refreshSites()
        pages.forEach { (k, v) ->
            v.animate().cancel()
            v.translationX = 0f
            v.alpha = 1f
            v.visibility = if (k == key) View.VISIBLE else View.GONE
        }
        tabs.forEach { (k, v) ->
            v.isSelected = k == key
            v.alpha = 1.0f
            v.setBackgroundResource(R.drawable.bg_top_tab)
            if (v is LinearLayout) for (i in 0 until v.childCount) {
                val child = v.getChildAt(i)
                val color = getColor(if (k == key) R.color.accent_blue else R.color.text_secondary)
                if (child is TextView) child.setTextColor(color)
                if (child is android.widget.ImageView) child.setColorFilter(color)
            }
        }
    }

    private fun setupTabNavigation() {
        findViewById<SwipeWorkspaceLayout>(R.id.workspacePager).onPageSwipe = { forward ->
            val next = MainNavigation.adjacent(selectedTab, forward, webAvailable, storeAvailable)
            if (next != selectedTab) {
                selectTab(next)
                if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    pages[next]?.apply {
                        val rtl = layoutDirection == View.LAYOUT_DIRECTION_RTL
                        translationX = width * (if (forward != rtl) 0.12f else -0.12f)
                        alpha = 0.6f
                        animate().translationX(0f).alpha(1f).setDuration(160).start()
                    }
                }
            }
        }
        navigationBackCallback?.remove()
        navigationBackCallback = object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (mainVisible && selectedTab == "settings" && ::settingsMenu.isInitialized && settingsMenu.back()) {
                    return
                } else if (mainVisible && selectedTab != "home") {
                    selectTab("home")
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        }.also { onBackPressedDispatcher.addCallback(this, it) }
    }

    private fun applyNavigationStyle() {
        findViewById<View>(R.id.navigationBar).visibility = View.VISIBLE
        tabs["sites"]?.visibility = if (webAvailable) View.VISIBLE else View.GONE
        tabs["store"]?.visibility = if (storeAvailable) View.VISIBLE else View.GONE
    }

    private fun setupQuickSettingsLaunch() {
        val launch = QuickSettingsLaunch(this)
        val button = findViewById<com.google.android.material.materialswitch.MaterialSwitch>(R.id.quickSettingsLauncher)
        fun refresh() {
            button.isChecked = launch.launcherHidden
        }
        refresh()
        button.setOnClickListener {
            if (launch.launcherHidden) {
                launch.restoreLauncher()
                refresh()
            } else {
                button.isEnabled = false
                launch.requestHide(this) { hidden ->
                    button.isEnabled = true
                    refresh()
                    if (!hidden && !isDestroyed) Toast.makeText(this,
                        R.string.quick_settings_add_first, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun setupThemePicker() {
        val list = findViewById<LinearLayout>(R.id.themeOptions)
        list.removeAllViews()
        listOf(AppCompatDelegate.MODE_NIGHT_NO to R.string.preview_theme_light,
            AppCompatDelegate.MODE_NIGHT_YES to R.string.preview_theme_dark,
            AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM to R.string.preview_theme_system).forEach { (mode, label) ->
            list.addView(com.google.android.material.radiobutton.MaterialRadioButton(this).apply {
                id = when (mode) {
                    AppCompatDelegate.MODE_NIGHT_NO -> R.id.themeLight
                    AppCompatDelegate.MODE_NIGHT_YES -> R.id.themeDark
                    else -> R.id.themeSystem
                }
                setText(label)
                textSize = 16f
                isChecked = AppearancePreferences.selected(this@MainActivity) == mode
                minHeight = (64 * resources.displayMetrics.density).toInt()
                setPadding((18 * resources.displayMetrics.density).toInt(), 0,
                    (18 * resources.displayMetrics.density).toInt(), 0)
                setTextColor(getColor(R.color.text_primary))
                setUseMaterialThemeColors(true)
                setOnClickListener { AppearancePreferences.select(this@MainActivity, mode) }
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    private fun setupAccountPresentation(access: AppAccess) {
        val initial = access.account.email.firstOrNull()?.uppercaseChar()?.toString() ?: "Y"
        findViewById<TextView>(R.id.accountAvatar).text = initial
        findViewById<TextView>(R.id.settingsAccountSubtitle).text = access.account.email
        findViewById<TextView>(R.id.accountDeviceName).text = android.os.Build.MODEL
        findViewById<TextView>(R.id.accountPhone).text = access.account.phone
        findViewById<TextView>(R.id.accountDeviceId).text = access.deviceId ?: getString(R.string.preview_device_unlinked)
        findViewById<View>(R.id.accountDeviceIdRow).visibility = if (access.deviceId == null) View.GONE else View.VISIBLE
        updateAccountProfile(visiblePolicy)

        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.workspaceToolbar)
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        // Keep a 48dp action target around the smaller visual avatar.
        val action = android.widget.FrameLayout(this).apply {
            id = R.id.workspaceAccount
            contentDescription = getString(R.string.account_settings_title)
            isClickable = true
            isFocusable = true
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = android.widget.Button::class.java.name
                }
            }
            layoutParams = androidx.appcompat.widget.ActionMenuView.LayoutParams(dp(48), dp(48))
            foreground = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
                .let { attributes -> attributes.getDrawable(0).also { attributes.recycle() } }
            setOnClickListener {
                selectTab("settings")
                settingsMenu.open("account")
            }
        }
        action.addView(TextView(this).apply {
            text = initial
            gravity = android.view.Gravity.CENTER
            textSize = 15f
            setTextColor(getColor(R.color.on_secondary_container))
            setBackgroundResource(R.drawable.bg_account_avatar)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, android.widget.FrameLayout.LayoutParams(dp(36), dp(36), android.view.Gravity.CENTER))
        toolbar.menu.add(getString(R.string.account_settings_title)).apply {
            setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
            actionView = action
        }
        if (resources.configuration.screenWidthDp >= 320) toolbar.addView(TextView(this).apply {
            text = "בס״ד"
            textDirection = View.TEXT_DIRECTION_RTL
            textSize = 13f
            setTextColor(getColor(R.color.text_secondary))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, androidx.appcompat.widget.Toolbar.LayoutParams(-2, -2,
            android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL).apply { marginEnd = dp(8) })
        // Toolbar logos use intrinsic icon size unless explicitly constrained.
        for (index in 0 until toolbar.childCount) {
            val child = toolbar.getChildAt(index)
            if (child is android.widget.ImageView && child.drawable === toolbar.logo) {
                child.layoutParams = child.layoutParams.apply { width = dp(25); height = dp(25) }
            }
        }
    }

    private fun updateAccountProfile(policy: DevicePolicy?) {
        findViewById<TextView>(R.id.accountProfileName)?.text = when (policy?.deviceProfile) {
            "mp3" -> getString(R.string.home_material_profile_mp3)
            "qin" -> getString(R.string.home_material_profile_qin)
            "open" -> getString(R.string.home_material_profile_open)
            else -> getString(R.string.preview_profile_pending)
        }
    }

    // ------------------------------------------------------------------
    // Réglages — langue
    // ------------------------------------------------------------------

    private fun setupLanguagePicker() {
        val options = listOf("en" to "English", "fr" to "Français", "he" to "עברית", "yi" to "ייִדיש")
        val row = findViewById<LinearLayout>(R.id.languageRow)
        row.removeAllViews()
        val currentLanguage = AppCompatDelegate.getApplicationLocales().get(0)?.language
            ?: resources.configuration.locales[0].language
        val selected = when (currentLanguage) { "iw" -> "he"; "ji" -> "yi"; else -> currentLanguage }
        findViewById<TextView>(R.id.settingsLanguageSubtitle).text = options.firstOrNull { it.first == selected }?.second ?: "English"
        options.forEach { (tag, label) ->
            row.addView(com.google.android.material.radiobutton.MaterialRadioButton(this).apply {
                text = label
                textSize = 16f
                isChecked = tag == selected
                minHeight = (64 * resources.displayMetrics.density).toInt()
                setPadding((18 * resources.displayMetrics.density).toInt(), 0, (18 * resources.displayMetrics.density).toInt(), 0)
                setTextColor(getColor(R.color.accent_navy))
                setUseMaterialThemeColors(true)
                contentDescription = label
                setOnClickListener { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(tag)) }
            }, LinearLayout.LayoutParams(-1, -2))
        }
    }

    // ------------------------------------------------------------------
    // Réglages — statut + mises à jour
    // ------------------------------------------------------------------

    private fun refreshStatus() {
        // WebADB imports can apply policy before the account gate inflates any workspace views.
        if (!mainVisible) return
        val statusBanner = findViewById<TextView>(R.id.statusBanner)
        val isOwner = deviceOwnerManager.isDeviceOwner()
        val isProtected = isOwner && deviceOwnerManager.hasUpdateCompatibleLockdown()
        statusBanner.setText(when {
            isProtected -> R.string.status_owner
            isOwner -> R.string.lockdown_incomplete
            else -> R.string.status_not_owner
        })
        if (::homeOverview.isInitialized) homeOverview.refresh(visiblePolicy)
        if (isProtected) {
            statusBanner.setBackgroundResource(R.drawable.bg_status_success)
            statusBanner.setTextColor(getColor(R.color.status_success_text))
        } else {
            statusBanner.setBackgroundResource(R.drawable.bg_status_warning)
            statusBanner.setTextColor(getColor(R.color.status_warning_text))
        }
    }


    // ------------------------------------------------------------------
    // À propos — version, contact, suppression du filtre
    // ------------------------------------------------------------------

    private fun setupVersionAndContact() {
        @Suppress("DEPRECATION")
        val installed = packageManager.getPackageInfo(packageName, 0)
        val code = if (android.os.Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
        findViewById<TextView>(R.id.versionLabel).text =
            "${getString(R.string.about_version_label)} : ${installed.versionName} (build $code)"
    }

    override fun onResume() {
        super.onResume()
        if (::accountGate.isInitialized) {
            mainVisible = false
            accountGate.resume(UsbActivation.take())
            connectivityObserver = InternetReachability.observe(this) {
                hideWorkspace()
                accountGate.resume(null)
            }
        }
    }

    override fun onPause() {
        protectionCompletionDevice = null
        connectivityObserver?.close()
        connectivityObserver = null
        if (::accountGate.isInitialized) accountGate.pause()
        hideWorkspace()
        super.onPause()
    }

    private fun hideWorkspace() {
        workspaceAccess = null
        offlineExpiry?.cancel()
        offlineExpiry = null
        if (::portal.isInitialized) portal.pauseStoreUpdates()
        RemoteDevicePolicy.pause()
        if (::appUpdates.isInitialized) appUpdates.cancel()
        if (::homeAppUpdates.isInitialized) homeAppUpdates.pause()
        if (::allowedAppUpdates.isInitialized) allowedAppUpdates.pause()
        if (mainVisible) {
            restoredTab = selectedTab
            restoredSettingsPage = if (::settingsMenu.isInitialized) settingsMenu.selected else null
            mainVisible = false
            // Mask the workspace before Android keeps a paused activity or task snapshot.
            accountGate.showLogin()
        }
    }

    private fun onRemoveFilterClicked() {
        val view = layoutInflater.inflate(R.layout.dialog_unlock_code, null)
        val boxes = listOf(
            view.findViewById<EditText>(R.id.codeBox0),
            view.findViewById<EditText>(R.id.codeBox1),
            view.findViewById<EditText>(R.id.codeBox2),
            view.findViewById<EditText>(R.id.codeBox3),
            view.findViewById<EditText>(R.id.codeBox4),
            view.findViewById<EditText>(R.id.codeBox5)
        )

        // Avance automatiquement au champ suivant après chaque caractère,
        // et revient en arrière au backspace sur un champ vide.
        boxes.forEachIndexed { index, box ->
            box.addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(s: android.text.Editable?) {
                    if (!s.isNullOrEmpty() && index < boxes.size - 1) {
                        boxes[index + 1].requestFocus()
                    }
                }
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            })
            box.setOnKeyListener { _, keyCode, event ->
                if (keyCode == android.view.KeyEvent.KEYCODE_DEL && event.action == android.view.KeyEvent.ACTION_DOWN
                    && box.text.isEmpty() && index > 0
                ) {
                    boxes[index - 1].requestFocus()
                    boxes[index - 1].setText("")
                }
                false
            }
        }
        boxes.first().requestFocus()

        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.unlock_dialog_title))
            .setMessage(getString(R.string.unlock_dialog_message))
            .setView(view)
            .setPositiveButton(getString(R.string.about_remove_filter)) { _, _ ->
                val code = boxes.joinToString("") { it.text.toString() }
                when (unlockManager.verify(code)) {
                    UnlockManager.Verification.ACCEPTED -> removeFilterConfirmed()
                    UnlockManager.Verification.INCORRECT ->
                        Toast.makeText(this, R.string.unlock_invalid, Toast.LENGTH_LONG).show()
                    UnlockManager.Verification.LOCKED ->
                        Toast.makeText(this, R.string.lockdown_retry_code, Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun removeFilterConfirmed() {
        try {
            if (!deviceOwnerManager.isDeviceOwner()) return
            if (::portal.isInitialized) portal.pauseStoreUpdates()
            if (::homeAppUpdates.isInitialized) homeAppUpdates.pause()
            RemoteDevicePolicy.cancel(applicationContext, closeChrome = false)
            runCatching { stopLockTask() }
            deviceOwnerManager.leaveDedicatedMode()
            deviceOwnerManager.removeManagement()
            if (!mainVisible) accountGate.showLogin()
            Toast.makeText(this, getString(R.string.unlock_success), Toast.LENGTH_LONG).show()
            refreshStatus()
        } catch (e: Exception) {
            Toast.makeText(this, "❌ Erreur : ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    // ------------------------------------------------------------------
    // Import de la config poussée une fois par le Web ADB
    // ------------------------------------------------------------------

    private fun importWebAdbConfigIfPresent() {
        val configFile = File(getExternalFilesDir(null), "yidream_config.json")
        if (!configFile.exists()) return
        if (deviceOwnerManager.isDebuggingBlocked()) {
            configFile.delete()
            return
        }

        try {
            usbProfileFailed = true
            val json = configFile.inputStream().buffered().use { input ->
                val bytes = ByteArray(64 * 1024 + 1)
                var count = 0
                while (count < bytes.size) {
                    val read = input.read(bytes, count, bytes.size - count)
                    if (read < 0) break
                    count += read
                }
                require(count in 1 until bytes.size)
                JSONObject(String(bytes, 0, count, Charsets.UTF_8))
            }
            val profile = UsbAppProfile.parse(json)
            if (profile != null) {
                val requestId = UsbAppProfile.requestId(json)
                check(deviceOwnerManager.isDeviceOwner())
                val browser = deviceOwnerManager.disallowedWebViewBrowser(profile)
                if (browser != null) {
                    Toast.makeText(this, getString(R.string.usb_profile_webview, browser), Toast.LENGTH_LONG).show()
                    return
                }
                unlockManager.storeIntermediateKey(json.getString("unlock_intermediate_key"))
                check(deviceOwnerManager.applyUsbAppProfile(profile))
                check(configFile.delete())
                writeUsbProfileReceipt(configFile, requestId)
                usbConfigurationImported = true
                usbProfileFailed = false
                refreshStatus()
                Toast.makeText(this, "Configuration importée et appliquée.", Toast.LENGTH_LONG).show()
                return
            }
            usbProfileFailed = false

            val extraPackages = mutableListOf<String>()
            json.optJSONArray("extra_packages")?.let {
                for (i in 0 until it.length()) extraPackages.add(it.getString(i))
            }

            if (deviceOwnerManager.isDeviceOwner()) {
                val key = json.optString("unlock_intermediate_key")
                if (key.isNotBlank()) unlockManager.storeIntermediateKey(key)
                deviceOwnerManager.applyCategoryBlocking(
                    blockBrowsers = json.optBoolean("block_browsers", false),
                    blockAi = json.optBoolean("block_ai", false),
                    blockSocial = json.optBoolean("block_social", false),
                    blockStore = json.optBoolean("block_store", false),
                    extraPackages = extraPackages
                )
                deviceOwnerManager.applyBaseRestrictions()
                usbConfigurationImported = true
            }

            refreshStatus()
            Toast.makeText(this, "Configuration importée et appliquée.", Toast.LENGTH_LONG).show()
            configFile.delete()
        } catch (_: Exception) {
            if (usbProfileFailed) {
                Toast.makeText(this, R.string.lockdown_incomplete, Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "Config invalide, ignorée.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun writeUsbProfileReceipt(config: File, requestId: String) {
        val receipt = File(config.parentFile, "yidream_config_applied.json")
        val pending = File(config.parentFile, "yidream_config_applied.tmp")
        try {
            pending.writeText(JSONObject().put("profile_request_id", requestId).toString())
            check(pending.renameTo(receipt))
        } finally {
            pending.delete()
        }
    }
}

