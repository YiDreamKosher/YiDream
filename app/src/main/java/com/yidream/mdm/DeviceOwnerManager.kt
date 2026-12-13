package com.yidream.mdm

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.provider.Telephony
import android.telecom.TelecomManager
import android.view.inputmethod.InputMethodManager
import android.webkit.WebView

class DeviceOwnerManager(private val context: Context) {

    val dpm: DevicePolicyManager =
        context.getSystemService(Context.DEVICE_POLICY_SERVICE) as DevicePolicyManager

    val adminComponent = ComponentName(context, MyDeviceAdminReceiver::class.java)

    fun isDeviceOwner(): Boolean = dpm.isDeviceOwnerApp(context.packageName)

    // ---------------------------------------------------------------
    // Listes d'apps par catégorie. WhatsApp/messagerie n'est PAS dans
    // cette liste : décision explicite de ne pas restreindre cette
    // catégorie (le blocage fin de fonctionnalités internes à une app
    // tierce comme WhatsApp n'est techniquement pas possible via les
    // API Android de gestion d'appareil).
    // ---------------------------------------------------------------

    val knownBrowsers = listOf(
        "com.android.chrome", "com.chrome.beta", "org.mozilla.firefox",
        "com.sec.android.app.sbrowser", "com.opera.browser", "com.opera.mini.native",
        "com.microsoft.emmx", "com.brave.browser", "com.duckduckgo.mobile.android",
        "com.UCMobile.intl", "com.kiwibrowser.browser", "com.vivaldi.browser",
        "com.android.browser"
    )

    val knownAiApps = listOf(
        "com.openai.chatgpt", "com.google.android.apps.bard", "com.google.android.apps.aichat",
        "com.microsoft.copilot", "com.anthropic.claude", "ai.perplexity.app.android",
        "com.deepseek.chat", "com.x.grok", "com.character.ai"
    )

    val knownSocial = listOf(
        "com.instagram.android", "com.zhiliaoapp.musically", "com.facebook.katana",
        "com.snapchat.android", "com.twitter.android", "com.reddit.frontpage"
    )

    val knownStores = listOf("com.android.vending")

    private val knownProfileUtilities = setOf(
        "com.android.calculator2", "com.android.deskclock", "com.android.calendar", "com.android.soundrecorder",
        "com.jtech.zemer", "tfilon.tfilon", "net.calj.android", "com.rhmsoft.pulsar", "fm.jewishmusic.application",
        "com.waze", "app.kosherscan.kosher_scan"
    )

    private val installationChannelNames = setOf(
        "com.android.vending", "com.amazon.venezia", "com.sec.android.app.samsungapps",
        "com.huawei.appmarket", "com.xiaomi.market", "com.oppo.market", "com.heytap.market",
        "com.bbk.appstore", "com.vivo.appstore", "org.fdroid.fdroid", "com.aurora.store"
    )
    private val lockdownPreferences get() = context.getSharedPreferences("yidream_installation_lock", Context.MODE_PRIVATE)
    private val chromePreferences get() = context.getSharedPreferences("yidream_managed_chrome", Context.MODE_PRIVATE)
    private val usbProfilePreferences get() = context.getSharedPreferences("yidream_usb_app_profile", Context.MODE_PRIVATE)
    private val remoteProfilePreferences get() = context.getSharedPreferences("yidream_managed_app_profile", Context.MODE_PRIVATE)
    private val visibilityPreferences get() = context.getSharedPreferences("yidream_app_visibility_restore", Context.MODE_PRIVATE)
    private val users get() = context.getSystemService(UserManager::class.java)

    private fun installationChannels(): Set<String> {
        val intents = listOf(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MARKET),
            Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${context.packageName}"))
        )
        val packages = context.packageManager
        @Suppress("DEPRECATION")
        val storefronts = intents.flatMap { packages.queryIntentActivities(it,
            PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES) }
            .map { it.activityInfo.packageName }
        return installationChannelNames + storefronts +
            lockdownPreferences.getStringSet("protected_stores", emptySet()).orEmpty()
    }

    internal fun isInstallationChannel(packageName: String): Boolean = packageName in installationChannels()

    internal fun isDebuggingBlocked(): Boolean =
        users?.hasUserRestriction(UserManager.DISALLOW_DEBUGGING_FEATURES) == true

    internal fun hasUpdateCompatibleLockdown(): Boolean =
        isDebuggingBlocked() && users?.hasUserRestriction(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES) == true &&
            users?.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS) == false

    // ---------------------------------------------------------------
    // Blocage / déblocage d'une app (masquage : invisible et inutilisable,
    // sans désinstallation réelle qui n'est pas possible pour toutes les apps).
    // ---------------------------------------------------------------

    fun setAppBlocked(packageName: String, blocked: Boolean): Boolean {
        if (!isDeviceOwner()) return false
        return try {
            if (blocked && packageName in criticalPackages()) return false
            if (!blocked && (isDebuggingBlocked() || usbProfilePreferences.contains("profile")) &&
                isInstallationChannel(packageName)) return false
            val before = dpm.isApplicationHidden(adminComponent, packageName)
            val restore = visibilityPreferences.getStringSet("hidden", emptySet()).orEmpty()
            val newlyTracked = blocked && !before && packageName !in restore
            if (newlyTracked && !visibilityPreferences.edit().putStringSet("hidden", restore + packageName).commit()) return false
            if (before != blocked && !dpm.setApplicationHidden(adminComponent, packageName, blocked)) {
                if (newlyTracked && !dpm.isApplicationHidden(adminComponent, packageName)) {
                    visibilityPreferences.edit().putStringSet("hidden", restore).commit()
                }
                return false
            }
            val applied = dpm.isApplicationHidden(adminComponent, packageName) == blocked
            if (applied && !blocked) return visibilityPreferences.edit().putStringSet("hidden", restore - packageName).commit()
            applied
        } catch (e: Exception) {
            false
        }
    }

    /** The remote rules cover installed user apps and the existing known filter categories. */
    internal fun applyRemoteAppRule(packageName: String, allowed: Boolean): Boolean {
        if (!DevicePolicy.validPackageName(packageName) || packageName == context.packageName) return false
        return try {
            val app = installedApp(packageName) ?: return false
            val hasProfile = usbProfilePreferences.contains("profile") || RemoteDevicePolicy.current(context)?.effectiveProfileApps != null
            if (!canManageApp(app, criticalPackages(), hasProfile)) return false
            if (hasProfile) {
                if (packageName !in profilePackages() && packageName !in knownProfileUtilities &&
                    packageName !in launchableApps().keys) return false
                // A hidden package may disappear from the launcher inventory before a later remote allow.
                if (!allowed) {
                    val managed = usbProfilePreferences.getStringSet("remote_managed", emptySet()).orEmpty()
                    if (packageName !in managed && !usbProfilePreferences.edit()
                            .putStringSet("remote_managed", managed + packageName).commit()) return false
                }
            }
            setAppBlocked(packageName, blocked = !allowed)
        } catch (_: Exception) {
            false
        }
    }

    /** Chrome can only be opened by the dedicated managed configuration. */
    internal fun applyManagedChrome(policy: DevicePolicy, enrollmentIsCurrent: () -> Boolean): ManagedChromeStatus =
        synchronized(chromePolicyLock) {
            if (!enrollmentIsCurrent() || !isDeviceOwner()) return@synchronized ManagedChromeStatus.FAILED
            val chrome = ChromeManagedPolicy.PACKAGE_NAME
            val previouslyManaged = chromePreferences.getBoolean(CHROME_CONFIGURED, false)
            val supported = ChromeManagedPolicy.canManage(context)
            if (!policy.managedChromeEnabled || !policy.webEnabled) {
                if (previouslyManaged && chromeIsWebView()) {
                    // Android must keep its WebView provider available. The administrator
                    // turned off Chrome management, so release our settings without hiding it.
                    val released = ChromeManagedPolicy.clear(context, this) &&
                        chromePreferences.edit().remove(CHROME_CONFIGURED).commit()
                    return@synchronized if (released) ManagedChromeStatus.UNSUPPORTED else ManagedChromeStatus.FAILED
                }
                val closed = when {
                    previouslyManaged -> closeManagedChrome() && ChromeManagedPolicy.clear(context, this)
                    !policy.webEnabled && installedApp(chrome) != null && !chromeIsWebView() -> setAppBlocked(chrome, true)
                    else -> true
                }
                return@synchronized when {
                    !closed -> ManagedChromeStatus.FAILED
                    supported -> ManagedChromeStatus.READY
                    else -> ManagedChromeStatus.UNSUPPORTED
                }
            }
            if (policy.apps[chrome] == false || chrome in policy.videoDenials) {
                if (!chromeIsWebView()) setAppBlocked(chrome, true)
                return@synchronized ManagedChromeStatus.FAILED
            }
            if (!supported) {
                if (!chromeIsWebView()) setAppBlocked(chrome, true)
                return@synchronized ManagedChromeStatus.UNSUPPORTED
            }
            // Restart Chrome on rule changes. Keep it hidden if Android cannot store the policy.
            if (!ChromeManagedPolicy.matches(context, this, policy) &&
                (!setAppBlocked(chrome, true) || !ChromeManagedPolicy.apply(context, this, policy))) {
                return@synchronized ManagedChromeStatus.FAILED
            }
            if (!chromePreferences.edit().putBoolean(CHROME_CONFIGURED, true).commit() ||
                !enrollmentIsCurrent()) {
                setAppBlocked(chrome, true)
                return@synchronized ManagedChromeStatus.FAILED
            }
            if (setAppBlocked(chrome, false)) ManagedChromeStatus.ACTIVE else ManagedChromeStatus.FAILED
        }

    internal fun closeManagedChrome(): Boolean = synchronized(chromePolicyLock) {
        if (!chromePreferences.getBoolean(CHROME_CONFIGURED, false)) return@synchronized true
        !chromeIsWebView() && setAppBlocked(ChromeManagedPolicy.PACKAGE_NAME, true)
    }

    internal fun canOpenManagedChrome(policy: DevicePolicy): Boolean = synchronized(chromePolicyLock) {
        val chrome = ChromeManagedPolicy.PACKAGE_NAME
        policy.webEnabled && policy.managedChromeEnabled && policy.apps[chrome] != false && chrome !in policy.videoDenials &&
            chromePreferences.getBoolean(CHROME_CONFIGURED, false) &&
            ChromeManagedPolicy.matches(context, this, policy) &&
            runCatching { !dpm.isApplicationHidden(adminComponent, chrome) }.getOrDefault(false)
    }

    private fun chromeIsWebView(): Boolean = runCatching {
        WebView.getCurrentWebViewPackage()?.packageName == ChromeManagedPolicy.PACKAGE_NAME
    }.getOrDefault(false)

    internal fun canInstallCatalogApp(packageName: String): Boolean = runCatching {
        !isInstallationChannel(packageName) &&
            (installedApp(packageName) == null || !dpm.isApplicationHidden(adminComponent, packageName))
    }.getOrDefault(false)

    /** Inventory controls mirror the same protections used for a remote application rule. */
    internal fun remotelyManageablePackages(policy: DevicePolicy,
                                           installed: Map<String, ApplicationInfo>): Set<String> {
        if (!isDeviceOwner()) return emptySet()
        val protected = criticalPackages()
        val stores = installationChannels()
        val tracked = remoteProfilePreferences.getStringSet("hidden", emptySet()).orEmpty()
        val classified = policy.effectiveProfileApps != null
        val openProfileApps = if (policy.isOpenProfile) {
            launchablePackages() + usbProfilePreferences.getStringSet("hidden", emptySet()).orEmpty()
        } else emptySet()
        return installed.values.filter { app ->
            DevicePolicy.validPackageName(app.packageName) && app.packageName !in protected &&
                app.packageName !in stores && canManageApp(app,
                    classified || app.packageName in tracked || app.packageName in openProfileApps)
        }.mapTo(mutableSetOf()) { it.packageName }
    }

    private fun launchablePackages(): Set<String> =
        listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER).flatMap { category ->
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            @Suppress("DEPRECATION")
            context.packageManager.queryIntentActivities(intent,
                PackageManager.MATCH_DISABLED_COMPONENTS or PackageManager.MATCH_UNINSTALLED_PACKAGES)
                .map { it.activityInfo.packageName }
        }.toSet()

    private fun canManageApp(app: ApplicationInfo, classified: Boolean): Boolean {
        val system = app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        return classified || !system || app.packageName in knownBrowsers || app.packageName in knownAiApps ||
            app.packageName in knownSocial || app.packageName in knownStores ||
            (classified && app.packageName in DeviceAppProfile.qinPackages)
    }

    /** Preserve unrelated blocks and restore only packages hidden by the selected profile. */
    internal suspend fun applyRemoteAppPolicy(
        policy: DevicePolicy,
        reportIssue: (PolicyApplyIssue) -> Unit = {},
        ensureCurrent: suspend () -> Unit
    ): Boolean {
        if (!isDeviceOwner()) {
            reportIssue(PolicyApplyIssue("not_device_owner"))
            return false
        }
        val baseline = policy.effectiveProfileApps
        val inventory = ProfileInstalledApplications(context)
        val protected = criticalPackages()
        val stores = installationChannels()
        val tracked = remoteProfilePreferences.getStringSet("hidden", emptySet()).orEmpty().toMutableSet()
        val visibilityTracked = visibilityPreferences.getStringSet("hidden", emptySet()).orEmpty()
        val usbHidden = if (policy.isOpenProfile) {
            usbProfilePreferences.getStringSet("hidden", emptySet()).orEmpty().toMutableSet()
        } else mutableSetOf()
        val candidates = if (baseline == null) policy.apps.keys + tracked + usbHidden
            else inventory.launchable + inventory.thirdParty + inventory.videos +
                DeviceAppProfile.qinPackages + baseline + policy.apps.keys + tracked + visibilityTracked
        var applied = true
        fun persist() = remoteProfilePreferences.edit().putStringSet("hidden", tracked.toSet()).commit()
        val dedicatedChrome = policy.managedChromeEnabled || !policy.webEnabled ||
            chromePreferences.getBoolean(CHROME_CONFIGURED, false)
        for (name in candidates) {
            ensureCurrent()
            // Only the dedicated managed-browser policy may open Chrome, including on MP3.
            if (name == ChromeManagedPolicy.PACKAGE_NAME && dedicatedChrome) continue
            val explicit = policy.apps[name]
            if (!DevicePolicy.validPackageName(name) || name in protected) {
                // Phone/SMS and other essential components are intentionally retained.
                // A disallowed browser used as WebView remains an unenforceable conflict.
                if (explicit == false || (name in knownBrowsers && name in inventory.launchable &&
                        !policy.permitsVideoPackage(name, name in inventory.videos))) {
                    reportIssue(PolicyApplyIssue("critical_package_conflict", name))
                    applied = false
                }
                continue
            }
            val app = installedApp(name) ?: continue
            if (name in stores) {
                if (explicit == true) {
                    reportIssue(PolicyApplyIssue("installation_channel_conflict", name))
                    applied = false
                } else if (explicit == false && !setAppBlocked(name, true)) {
                    reportIssue(PolicyApplyIssue("hide_refused", name))
                    applied = false
                }
                continue
            }
            val profileManaged = baseline != null || name in tracked ||
                (policy.isOpenProfile && (name in usbHidden || name in inventory.launchable))
            if (!canManageApp(app, profileManaged)) {
                if (explicit != null) {
                    reportIssue(PolicyApplyIssue("unmanaged_package_conflict", name))
                    applied = false
                }
                continue
            }
            val allowed = policy.allowsResolvedApp(name,
                inventory.officialUtility(name, policy.effectiveUtilityFamilies), name in inventory.videos,
                inventory.officialUtility(name, policy.effectiveVideoExceptionUtilityFamilies))
            val hidden = runCatching { dpm.isApplicationHidden(adminComponent, name) }.getOrNull()
            if (hidden == null) {
                reportIssue(PolicyApplyIssue("visibility_state_failed", name))
                applied = false
                continue
            }
            if (!allowed && !hidden) {
                val newlyTracked = tracked.add(name)
                if (newlyTracked && !persist()) {
                    tracked.remove(name)
                    reportIssue(PolicyApplyIssue("local_cache_failed", name))
                    applied = false
                    continue
                }
                if (!setAppBlocked(name, true)) {
                    reportIssue(PolicyApplyIssue("hide_refused", name))
                    if (newlyTracked && runCatching { !dpm.isApplicationHidden(adminComponent, name) }.getOrDefault(false)) {
                        tracked.remove(name)
                        persist()
                    }
                    applied = false
                }
            } else if (allowed && (explicit == true || name in tracked || name in visibilityTracked || name in usbHidden)) {
                if (hidden && !setAppBlocked(name, false)) {
                    reportIssue(PolicyApplyIssue("restore_refused", name))
                    applied = false
                } else {
                    if (tracked.remove(name) && !persist()) {
                        reportIssue(PolicyApplyIssue("local_cache_failed", name))
                        applied = false
                    }
                    if (usbHidden.remove(name) && !usbProfilePreferences.edit().putStringSet("hidden", usbHidden.toSet()).commit()) {
                        reportIssue(PolicyApplyIssue("local_cache_failed", name))
                        applied = false
                    }
                }
            }
        }
        // Only authorized, available music apps receive requested runtime permissions.
        if (!ManagedApplicationPermissions(context).apply(policy, reportIssue)) applied = false
        return applied
    }

    internal fun isAppAllowedByPolicy(packageName: String, policy: DevicePolicy): Boolean {
        val inventory = ProfileInstalledApplications(context)
        return policy.allowsResolvedApp(packageName,
            inventory.officialUtility(packageName, policy.effectiveUtilityFamilies), packageName in inventory.videos,
            inventory.officialUtility(packageName, policy.effectiveVideoExceptionUtilityFamilies))
    }

    private fun webViewProvider(): String? =
        runCatching { WebView.getCurrentWebViewPackage()?.packageName }.getOrNull()

    internal fun disallowedWebViewBrowser(profile: UsbAppProfile): String? {
        val remoteRules = RemoteDevicePolicy.current(context)?.apps.orEmpty()
        return webViewProvider()?.takeIf { it in knownBrowsers && !profile.allows(it, remoteRules) }
    }

    private fun criticalPackages(): Set<String> = buildSet {
        add(context.packageName)
        listOf("android", "com.android.settings", "com.android.systemui",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.android.packageinstaller", "com.google.android.packageinstaller",
            "com.android.phone", "com.android.server.telecom", "com.android.providers.settings",
            "com.android.providers.telephony", "com.android.providers.contacts", "com.android.providers.media",
            "com.android.providers.calendar", "com.android.providers.downloads", "com.android.bluetooth",
            // Firmware Play services are background infrastructure, even when they request video access.
            // Keep the system-provenance check: an ordinary app cannot exempt itself by using this name.
            "com.google.android.gms").forEach { name ->
            val app = installedApp(name)
            if (app != null && app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) add(name)
        }
        val telecom = context.getSystemService(TelecomManager::class.java)
        telecom?.defaultDialerPackage?.let(::add)
        if (Build.VERSION.SDK_INT >= 29) telecom?.systemDialerPackage?.let(::add)
        Telephony.Sms.getDefaultSmsPackage(context)?.let(::add)
        // Fresh basic phones can expose their stock dialer/SMS before Android has
        // recorded a default role. Retain genuine firmware communication apps too.
        setOf("com.android.dialer", "com.google.android.dialer", "com.samsung.android.dialer",
            "com.android.mms", "com.google.android.apps.messaging", "com.samsung.android.messaging").forEach { name ->
            val app = installedApp(name)
            if (app != null && app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) add(name)
        }
        context.getSystemService(InputMethodManager::class.java)?.enabledInputMethodList
            ?.forEach { add(it.packageName) }
        webViewProvider()?.let(::add)
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        @Suppress("DEPRECATION")
        val selectedHome = context.packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
        selectedHome?.takeIf { installedApp(it) != null }?.let(::add)
        @Suppress("DEPRECATION")
        context.packageManager.queryIntentActivities(home, 0).forEach { resolved ->
            val name = resolved.activityInfo.packageName
            val app = installedApp(name)
            if (app != null && app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) add(name)
        }
    }

    private fun canManageApp(app: ApplicationInfo, protected: Set<String>, useProfileUtilities: Boolean): Boolean {
        if (app.flags and ApplicationInfo.FLAG_INSTALLED == 0 || app.packageName in protected) return false
        val system = app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
        return !system ||
            app.packageName in knownBrowsers || app.packageName in knownAiApps ||
            app.packageName in knownSocial || app.packageName in knownStores ||
            (useProfileUtilities && (app.packageName in knownProfileUtilities || app.packageName in launchableApps() ||
                app.packageName in ProfileInstalledApplications(context).videos))
    }

    private fun launchableApps(): Map<String, ApplicationInfo> {
        @Suppress("DEPRECATION")
        return listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_LEANBACK_LAUNCHER)
            .flatMap { category ->
                val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
                context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_UNINSTALLED_PACKAGES)
            }
            .associate { it.activityInfo.packageName to it.activityInfo.applicationInfo }
    }

    private fun profilePackages(): Set<String> =
        usbProfilePreferences.getStringSet("allowed", emptySet()).orEmpty() +
            usbProfilePreferences.getStringSet("hidden", emptySet()).orEmpty() +
            usbProfilePreferences.getStringSet("remote_managed", emptySet()).orEmpty()

    private fun installedApp(packageName: String): ApplicationInfo? = try {
        @Suppress("DEPRECATION")
        context.packageManager.getApplicationInfo(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES)
            .takeIf { it.flags and ApplicationInfo.FLAG_INSTALLED != 0 }
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** The provisioning file is acknowledged only after the installed apps reach the requested state. */
    internal fun applyUsbAppProfile(profile: UsbAppProfile): Boolean {
        if (!isDeviceOwner() || isDebuggingBlocked()) return false
        return runCatching {
            if (disallowedWebViewBrowser(profile) != null) return@runCatching false
            applyBaseRestrictions()
            if (!blockUnknownSources()) return@runCatching false
            val protected = criticalPackages()
            val stores = installationChannels().filterTo(mutableSetOf()) { installedApp(it) != null }
            if (stores.any { it in protected }) return@runCatching false
            val tracked = usbProfilePreferences.getStringSet("hidden", emptySet()).orEmpty().toMutableSet()
            val inventory = ProfileInstalledApplications(context)
            val candidateNames = inventory.launchable + inventory.thirdParty + inventory.videos + tracked
            val candidates = candidateNames.mapNotNull { name -> inventory.installed[name]?.let { name to it } }.toMap()
            val eligible = candidates.values.filter {
                it.packageName !in stores && canManageApp(it, protected, useProfileUtilities = true)
            }.mapTo(mutableSetOf()) { it.packageName }
            val remoteRules = RemoteDevicePolicy.current(context)?.apps.orEmpty()
            val resolved = profile.copy(allowedPackages = profile.allowedPackages + inventory.installed.keys.filter { name ->
                inventory.officialUtility(name, profile.effectiveUtilityFamilies)
            })
            val utilityVideoExceptions = inventory.installed.keys.filterTo(mutableSetOf()) { name ->
                inventory.officialUtility(name, profile.effectiveVideoExceptionUtilityFamilies)
            }
            val changes = resolved.changes(eligible, tracked, remoteRules, inventory.videos, utilityVideoExceptions)
            fun persistHidden() = usbProfilePreferences.edit().putStringSet("hidden", tracked.toSet()).commit()

            for (name in changes.hide) {
                if (!dpm.isApplicationHidden(adminComponent, name)) {
                    val newlyTracked = tracked.add(name)
                    if (!persistHidden()) return@runCatching false
                    if (!setAppBlocked(name, true)) {
                        if (newlyTracked && runCatching { !dpm.isApplicationHidden(adminComponent, name) }.getOrDefault(false)) {
                            tracked.remove(name)
                            persistHidden()
                        }
                        return@runCatching false
                    }
                }
            }
            for (name in changes.restore) {
                if (!setAppBlocked(name, false)) return@runCatching false
                tracked.remove(name)
                if (!persistHidden()) return@runCatching false
            }
            if (!protectInstallationChannels(stores)) return@runCatching false
            usbProfilePreferences.edit().putString("profile", profile.type.value)
                .putStringSet("allowed", eligible.filterTo(mutableSetOf()) {
                    resolved.allows(it, remoteRules, it in inventory.videos, it in utilityVideoExceptions)
                }).commit()
        }.getOrDefault(false)
    }

    private fun restoreProfileApps() {
        val tracked = usbProfilePreferences.getStringSet("hidden", emptySet()).orEmpty()
        if (tracked.isNotEmpty()) {
            val critical = criticalPackages()
            tracked.forEach { name ->
                val app = installedApp(name) ?: return@forEach
                if (!isInstallationChannel(name) && canManageApp(app, critical, useProfileUtilities = true)) {
                    check(setAppBlocked(name, false))
                }
            }
        }
        check(usbProfilePreferences.edit().clear().commit())
    }

    fun isAppBlocked(packageName: String): Boolean {
        if (!isDeviceOwner()) return false
        return try {
            dpm.isApplicationHidden(adminComponent, packageName)
        } catch (e: Exception) {
            false
        }
    }

    fun applyCategoryBlocking(
        blockBrowsers: Boolean,
        blockAi: Boolean,
        blockSocial: Boolean,
        blockStore: Boolean,
        extraPackages: List<String> = emptyList()
    ) {
        if (!isDeviceOwner()) return
        if (blockBrowsers) knownBrowsers.forEach { setAppBlocked(it, true) }
        if (blockAi) knownAiApps.forEach { setAppBlocked(it, true) }
        if (blockSocial) knownSocial.forEach { setAppBlocked(it, true) }
        if (blockStore) knownStores.forEach { setAppBlocked(it, true) }
        extraPackages.forEach { setAppBlocked(it, true) }
    }

    fun leaveDedicatedMode() {
        if (!isDeviceOwner()) return
        try {
            dpm.setLockTaskPackages(adminComponent, arrayOf(context.packageName))
            dpm.clearPackagePersistentPreferredActivities(adminComponent, context.packageName)
        } catch (_: Exception) { }
    }

    // ---------------------------------------------------------------
    // Restrictions globales de l'appareil.
    // ---------------------------------------------------------------

    private val baseRestrictions = listOf(
        UserManager.DISALLOW_ADD_USER,
        UserManager.DISALLOW_FACTORY_RESET,
        UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES,
        UserManager.DISALLOW_UNINSTALL_APPS,
        UserManager.DISALLOW_SAFE_BOOT,
        UserManager.DISALLOW_CONFIG_DATE_TIME
    ) + if (Build.VERSION.SDK_INT >= 29) listOf(UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY)
        else emptyList()

    fun applyBaseRestrictions() {
        if (!isDeviceOwner()) return
        baseRestrictions.forEach {
            try { dpm.addUserRestriction(adminComponent, it) } catch (e: Exception) { }
        }
        try {
            dpm.setSecureSetting(
                adminComponent,
                android.provider.Settings.Secure.INSTALL_NON_MARKET_APPS,
                "0"
            )
        } catch (e: Exception) { }
    }

    /** Switch from USB setup to the production restrictions on an approved phone. */
    internal fun finishProvisioning(): Boolean {
        if (!isDeviceOwner()) return false
        applyBaseRestrictions()
        val ready = runCatching {
            val restrictions = requireNotNull(users)
            if (!blockUnknownSources()) return@runCatching false

            val storePackages = installationChannels().filter { it != context.packageName && installedApp(it) != null }
            if (!protectInstallationChannels(storePackages)) return@runCatching false

            dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES)
            if (!isDebuggingBlocked()) return@runCatching false
            // The former blanket restriction also prevents the Device Owner from updating apps.
            if (dpm.getUserRestrictions(adminComponent).getBoolean(UserManager.DISALLOW_INSTALL_APPS)) {
                dpm.clearUserRestriction(adminComponent, UserManager.DISALLOW_INSTALL_APPS)
            }
            !restrictions.hasUserRestriction(UserManager.DISALLOW_INSTALL_APPS)
        }.getOrDefault(false)
        if (!ready) {
            runCatching { dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_INSTALL_APPS) }
            runCatching { dpm.addUserRestriction(adminComponent, UserManager.DISALLOW_DEBUGGING_FEATURES) }
        }
        return ready
    }

    internal fun removeManagement() = synchronized(chromePolicyLock) {
        removeBaseRestrictions()
        dpm.clearDeviceOwnerApp(context.packageName)
    }

    private fun blockUnknownSources(): Boolean {
        val restrictions = requireNotNull(users)
        val sources = baseRestrictions.filter {
            it == UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES || it == UserManager.DISALLOW_INSTALL_UNKNOWN_SOURCES_GLOBALLY
        }
        sources.forEach { dpm.addUserRestriction(adminComponent, it) }
        return sources.all(restrictions::hasUserRestriction)
    }

    private fun protectInstallationChannels(storePackages: Collection<String>): Boolean {
        val previous = lockdownPreferences.getStringSet("restore_stores", emptySet()).orEmpty()
        val newlyHidden = storePackages.filterNot { dpm.isApplicationHidden(adminComponent, it) }
        if (!lockdownPreferences.edit().putStringSet("protected_stores", storePackages.toSet())
                .putStringSet("restore_stores", previous + newlyHidden).commit()) return false
        return storePackages.all { setAppBlocked(it, true) }
    }

    fun removeBaseRestrictions() {
        if (!isDeviceOwner()) return
        val restore = visibilityPreferences.getStringSet("hidden", emptySet()).orEmpty() +
            usbProfilePreferences.getStringSet("hidden", emptySet()).orEmpty() +
            remoteProfilePreferences.getStringSet("hidden", emptySet()).orEmpty() +
            lockdownPreferences.getStringSet("restore_stores", emptySet()).orEmpty()
        restoreProfileApps()
        remoteProfilePreferences.edit().clear().apply()
        (baseRestrictions + UserManager.DISALLOW_INSTALL_APPS + UserManager.DISALLOW_DEBUGGING_FEATURES).forEach {
            try { dpm.clearUserRestriction(adminComponent, it) } catch (e: Exception) { }
        }
        val stillHidden = restore.filter { name ->
            installedApp(name) != null && runCatching {
                if (dpm.isApplicationHidden(adminComponent, name)) dpm.setApplicationHidden(adminComponent, name, false)
                dpm.isApplicationHidden(adminComponent, name)
            }.getOrDefault(true)
        }.toSet()
        visibilityPreferences.edit().putStringSet("hidden", stillHidden).commit()
        ManagedApplicationPermissions(context).restore()
        lockdownPreferences.edit().clear().apply()
        synchronized(chromePolicyLock) {
            if (chromePreferences.getBoolean(CHROME_CONFIGURED, false) || ChromeRestrictionBaseline.trackedKeys(context).isNotEmpty()) {
                check(ChromeManagedPolicy.clear(context, this))
                chromePreferences.edit().clear().apply()
            }
        }
    }

    private companion object {
        const val CHROME_CONFIGURED = "policy_configured"
        val chromePolicyLock = Any()
    }
}
