package com.yidream.mdm

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Bundle
import android.webkit.WebView
import org.json.JSONArray
import java.net.URI

internal enum class ManagedChromeStatus(val wireValue: String) {
    READY("ready"),
    ACTIVE("active"),
    UNSUPPORTED("unsupported"),
    FAILED("failed");

    fun accepts(policy: DevicePolicy) = this != FAILED &&
        (!policy.managedChromeEnabled || !policy.webEnabled || this == ACTIVE)
}

/** Projects permanent YiDream site rules into Chrome's managed configuration. */
internal object ChromeManagedPolicy {
    const val PACKAGE_NAME = "com.android.chrome"
    private const val MIN_CHROME_MAJOR = 86
    private const val URL_BLOCKLIST = "URLBlocklist"
    private const val URL_ALLOWLIST = "URLAllowlist"
    private const val MAX_LIST_LENGTH = 1000

    private val urlKeys = setOf(URL_BLOCKLIST, URL_ALLOWLIST)
    private val youtubeDomains = setOf("youtube.com", "youtu.be", "youtube-nocookie.com",
        "googlevideo.com", "ytimg.com", "youtubei.googleapis.com", "youtube.googleapis.com")

    private fun rules(policy: DevicePolicy): Map<String, Boolean> {
        if (!policy.chromeFamily) return policy.sites
        // Approving youtube.com also enables short links and video delivery. A domain can be overridden.
        val youtubeAllowed = policy.sites["youtube.com"] == true
        return youtubeDomains.associateWith { youtubeAllowed } + policy.sites
    }

    fun permits(policy: DevicePolicy, address: URI): Boolean {
        if (!policy.webEnabled || !policy.managedChromeEnabled || !DevicePolicy.isWebAddress(address)) return false
        val permanentRules = rules(policy)
        var host = address.host.lowercase(java.util.Locale.ROOT)
        while (true) {
            permanentRules[host]?.let { return it }
            if (!host.contains('.')) return policy.chromeFamily
            host = host.substringAfter('.')
        }
    }

    fun canManage(context: Context): Boolean = runCatching {
        if (WebView.getCurrentWebViewPackage()?.packageName == PACKAGE_NAME) return false
        @Suppress("DEPRECATION")
        val chrome = context.packageManager.getPackageInfo(PACKAGE_NAME, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        val app = chrome.applicationInfo ?: return false
        val major = chrome.versionName?.substringBefore('.')?.toIntOrNull() ?: return false
        app.enabled && (app.flags and ApplicationInfo.FLAG_INSTALLED) != 0 && major >= MIN_CHROME_MAJOR
    }.getOrDefault(false)

    /** A true result verifies Android's saved bundle, not Chrome's navigation enforcement. */
    @Synchronized
    fun apply(context: Context, owner: DeviceOwnerManager, policy: DevicePolicy): Boolean {
        if (!policy.webEnabled || !owner.isDeviceOwner() || !canManage(context)) return false
        return runCatching {
            val (blocklist, allowlist) = permanentLists(policy)
            val saved = owner.dpm.getApplicationRestrictions(owner.adminComponent, PACKAGE_NAME)
            val managedKeys = if (policy.chromeFamily) urlKeys + ChromeFamilyDnsPolicy.keys else urlKeys
            ChromeRestrictionBaseline.capture(context, saved, managedKeys)
            val releasing = ChromeRestrictionBaseline.trackedKeys(context) - managedKeys
            if (!matches(context, saved, blocklist, allowlist, policy.chromeFamily) || releasing.isNotEmpty()) {
                val updated = Bundle(saved).apply {
                    // Android Chrome declares these list policies as JSON strings.
                    putString(URL_BLOCKLIST, blocklist)
                    putString(URL_ALLOWLIST, allowlist)
                    if (policy.chromeFamily) ChromeFamilyDnsPolicy.applyTo(this)
                    ChromeRestrictionBaseline.restoreInto(context, this, releasing)
                }
                owner.dpm.setApplicationRestrictions(owner.adminComponent, PACKAGE_NAME, updated)
            }
            val verified = owner.dpm.getApplicationRestrictions(owner.adminComponent, PACKAGE_NAME)
            if (!matches(context, verified, blocklist, allowlist, policy.chromeFamily) ||
                !ChromeRestrictionBaseline.matchesOriginal(context, verified, releasing)) return false
            ChromeRestrictionBaseline.forget(context, releasing)
            true
        }.getOrDefault(false)
    }

    @Synchronized
    fun matches(context: Context, owner: DeviceOwnerManager, policy: DevicePolicy): Boolean {
        if (!policy.webEnabled || !owner.isDeviceOwner() || !canManage(context)) return false
        return runCatching {
            val (blocklist, allowlist) = permanentLists(policy)
            val expectedKeys = if (policy.chromeFamily) urlKeys + ChromeFamilyDnsPolicy.keys else urlKeys
            ChromeRestrictionBaseline.trackedKeys(context) == expectedKeys &&
                matches(context, owner.dpm.getApplicationRestrictions(owner.adminComponent, PACKAGE_NAME),
                    blocklist, allowlist, policy.chromeFamily)
        }.getOrDefault(false)
    }

    @Synchronized
    fun clear(context: Context, owner: DeviceOwnerManager): Boolean {
        if (!owner.isDeviceOwner()) return false
        return runCatching {
            val saved = owner.dpm.getApplicationRestrictions(owner.adminComponent, PACKAGE_NAME)
            val keys = ChromeRestrictionBaseline.trackedKeys(context)
            if (keys.isEmpty()) return true
            val updated = Bundle(saved).apply { ChromeRestrictionBaseline.restoreInto(context, this, keys) }
            owner.dpm.setApplicationRestrictions(owner.adminComponent, PACKAGE_NAME, updated)
            val current = owner.dpm.getApplicationRestrictions(owner.adminComponent, PACKAGE_NAME)
            if (!ChromeRestrictionBaseline.matchesOriginal(context, current, keys)) return false
            ChromeRestrictionBaseline.forget(context, keys)
            true
        }.getOrDefault(false)
    }

    private fun permanentLists(policy: DevicePolicy): Pair<String, String> {
        val blocked = JSONArray().put("*")
        val allowed = JSONArray()
        if (policy.chromeFamily) allowed.put("https://*:443")
        // Chrome has no per-rule expiry. Temporary access stays in the YiDream reader.
        for ((host, permit) in rules(policy).toSortedMap()) {
            val address = URI("https", null, host, 443, null, null, null)
            require(address.host == host && DevicePolicy.isWebAddress(address))
            if (permit) allowed.put(address.toASCIIString()) else blocked.put(host)
        }
        require(blocked.length() <= MAX_LIST_LENGTH && allowed.length() <= MAX_LIST_LENGTH)
        return blocked.toString() to allowed.toString()
    }

    private fun matches(context: Context, restrictions: Bundle, blocklist: String, allowlist: String,
                        family: Boolean): Boolean =
        restrictions.getString(URL_BLOCKLIST) == blocklist && restrictions.getString(URL_ALLOWLIST) == allowlist &&
            if (family) ChromeFamilyDnsPolicy.matches(restrictions)
            else ChromeRestrictionBaseline.matchesOriginal(context, restrictions, ChromeFamilyDnsPolicy.keys)
}
