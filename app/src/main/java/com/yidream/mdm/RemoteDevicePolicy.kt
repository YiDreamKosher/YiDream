package com.yidream.mdm

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.json.JSONArray
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import java.util.Locale

internal data class DevicePolicy(
    val revision: Long,
    val apps: Map<String, Boolean>,
    val sites: Map<String, Boolean>,
    val temporarySites: Map<String, Instant> = emptyMap(),
    val deviceProfile: String? = null,
    val appRequestsEnabled: Boolean = true,
    val siteRequestsEnabled: Boolean = true,
    val webSectionEnabled: Boolean? = null,
    val appStoreSectionEnabled: Boolean? = null,
    val profileApps: Set<String>? = null,
    val utilityFamilies: Set<String>? = null,
    val videoBlocked: Boolean? = null,
    val videoExceptions: Set<String>? = null,
    val videoCapablePackages: Set<String> = emptySet(),
    val videoExceptionUtilityFamilies: Set<String>? = null,
    val videoDenials: Set<String> = emptySet(),
    val managedChromeEnabled: Boolean = false,
    val chromeFamily: Boolean = false
) {
    data class SiteAccess(val allowed: Boolean, val expiresAt: Instant? = null)

    val isOpenProfile: Boolean get() = deviceProfile == "open"
    val webEnabled: Boolean get() = webSectionEnabled ?: (deviceProfile != "mp3")
    val appStoreEnabled: Boolean get() = appStoreSectionEnabled ?: (deviceProfile != "mp3")
    val canRequestSites: Boolean get() = webEnabled && siteRequestsEnabled
    val effectiveProfileApps: Set<String>? get() = profileApps ?: DeviceAppProfile.packages(deviceProfile)
    val effectiveUtilityFamilies: Set<String> get() = utilityFamilies
        ?: if (deviceProfile in setOf("mp3", "qin")) DeviceAppProfile.utilityFamilies else emptySet()
    val blocksVideo: Boolean get() = videoBlocked ?: (deviceProfile == "mp3")
    val effectiveVideoExceptions: Set<String> get() = videoExceptions ?: DeviceAppProfile.retainedVideoExceptions
    val effectiveVideoExceptionUtilityFamilies: Set<String> get() = videoExceptionUtilityFamilies
        ?: if (deviceProfile == "mp3") effectiveUtilityFamilies else emptySet()

    fun permitsVideoPackage(packageName: String, detectedVideo: Boolean = false, utilityVideoException: Boolean = false): Boolean {
        val capable = detectedVideo || packageName in DeviceAppProfile.knownVideoPackages || packageName in videoCapablePackages
        if (packageName in videoDenials && capable) return false
        return !blocksVideo || packageName in effectiveVideoExceptions || utilityVideoException ||
            !capable
    }

    fun allowsApp(packageName: String): Boolean =
        allowsResolvedApp(packageName, officialUtility = false, detectedVideo = false)

    fun allowsResolvedApp(packageName: String, officialUtility: Boolean, detectedVideo: Boolean,
                          utilityVideoException: Boolean = false): Boolean {
        if (apps[packageName] == false || !permitsVideoPackage(packageName, detectedVideo, utilityVideoException)) return false
        return apps[packageName] ?: (effectiveProfileApps?.let { packageName in it || officialUtility } ?: true)
    }

    private var timeAtFetch = Instant.now()
    private var fetchElapsed = SystemClock.elapsedRealtime()

    fun currentTime(elapsed: Long = SystemClock.elapsedRealtime()): Instant =
        timeAtFetch.plusMillis((elapsed - fetchElapsed).coerceAtLeast(0))

    fun permits(address: URI): Boolean = siteAccess(address).allowed

    fun siteAccess(address: URI, now: Instant = currentTime()): SiteAccess {
        if (!webEnabled || (managedChromeEnabled && chromeFamily) || !isWebAddress(address)) return SiteAccess(false)
        var host = address.host.lowercase(Locale.ROOT)
        while (true) {
            temporarySites[host]?.takeIf { it > now }?.let { return SiteAccess(true, it) }
            sites[host]?.let { return SiteAccess(it) }
            if (!host.contains('.')) return SiteAccess(isOpenProfile && !managedChromeEnabled)
            host = host.substringAfter('.')
        }
    }

    fun toJson(): JSONObject = JSONObject()
        .put("revision", revision).put("apps", JSONObject(apps)).put("sites", JSONObject(sites))
        .put("temporary_sites", JSONObject(temporarySites.mapValues { it.value.toString() }))
        .put("device_profile", deviceProfile ?: JSONObject.NULL)
        .put("app_requests_enabled", appRequestsEnabled)
        .put("site_requests_enabled", siteRequestsEnabled)
        .apply {
            webSectionEnabled?.let { put("web_enabled", it) }
            appStoreSectionEnabled?.let { put("app_store_enabled", it) }
            profileApps?.let { put("profile_apps", JSONArray(it.sorted())) }
            utilityFamilies?.let { put("utility_families", JSONArray(it.sorted())) }
            videoBlocked?.let { put("video_blocked", it) }
            videoExceptions?.let { put("video_exceptions", JSONArray(it.sorted())) }
            put("video_capable_packages", JSONArray(videoCapablePackages.sorted()))
            videoExceptionUtilityFamilies?.let { put("video_exception_utility_families", JSONArray(it.sorted())) }
            put("video_denials", JSONArray(videoDenials.sorted()))
        }
        .put("managed_chrome", JSONObject().put("enabled", managedChromeEnabled)
            .put("mode", if (chromeFamily) "family" else "approved"))

    fun toBootCache(boot: Int): JSONObject = toJson()
        .put("server_time", timeAtFetch.toString()).put("checked_elapsed", fetchElapsed).put("boot", boot)

    companion object {
        fun restoreBootCache(value: JSONObject, boot: Int, elapsed: Long): DevicePolicy? {
            if (boot < 0 || boot != value.optInt("boot", -1)) return null
            val anchor = value.optLong("checked_elapsed", -1)
            if (anchor !in 0..elapsed) return null
            return runCatching { parse(value, requireWindows = true, elapsedAtFetch = anchor) }.getOrNull()
        }

        private val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        private val dnsLabel = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

        fun validPackageName(name: String) = name.length <= 255 && packageName.matches(name)

        private fun validHost(host: String): Boolean {
            if (host.length !in 3..253 || !host.contains('.')) return false
            val labels = host.split('.')
            return labels.last().any { it in 'a'..'z' } && labels.all(dnsLabel::matches)
        }

        fun isWebAddress(address: URI): Boolean {
            val host = address.host?.lowercase(Locale.ROOT) ?: return false
            return address.scheme.equals("https", ignoreCase = true) && address.rawUserInfo == null &&
                address.port in listOf(-1, 443) && validHost(host) && address.toASCIIString().length <= 2048
        }

        fun parse(
            value: JSONObject,
            requireWindows: Boolean = false,
            elapsedAtFetch: Long = SystemClock.elapsedRealtime(),
            acceptsManagedChrome: Boolean = true
        ): DevicePolicy {
            val revision = when (val number = value.get("revision")) {
                is Int -> number.toLong()
                is Long -> number
                else -> error("INVALID_POLICY")
            }
            require(revision in 0..9_007_199_254_740_991L)
            fun rules(name: String, limit: Int, valid: (String) -> Boolean): Map<String, Boolean> {
                val objectRules = value.getJSONObject(name)
                require(objectRules.length() <= limit)
                return objectRules.keys().asSequence().associateWith { key ->
                    require(valid(key))
                    objectRules.get(key) as? Boolean ?: error("INVALID_POLICY")
                }
            }
            val windows = if (requireWindows) value.getJSONObject("temporary_sites")
                else value.optJSONObject("temporary_sites") ?: JSONObject()
            require(windows.length() <= 1000)
            val temporarySites = windows.keys().asSequence().associateWith { host ->
                require(validHost(host))
                parseSiteWindowTime(windows.getString(host))
            }
            require(!value.isNull("server_time") || (!requireWindows && temporarySites.isEmpty()))
            val serverTime = if (value.isNull("server_time")) Instant.now()
                else parseSiteWindowTime(value.getString("server_time"))
            val profile = if (value.isNull("device_profile")) null else value.getString("device_profile")
            require(profile == null || profile == "mp3" || profile == "qin" || profile == "open") { "INVALID_POLICY" }
            require(profile != "open" || value.isNull("profile_apps")) { "INVALID_POLICY" }
            fun enabled(key: String): Boolean = if (!value.has(key)) true
                else value.get(key) as? Boolean ?: error("INVALID_POLICY")
            fun packageSet(key: String, limit: Int = 100): Set<String> {
                if (!value.has(key)) return emptySet()
                val list = value.get(key) as? JSONArray ?: error("INVALID_POLICY")
                require(list.length() <= limit) { "INVALID_POLICY" }
                val result = (0 until list.length()).map { index ->
                    (list.get(index) as? String)?.takeIf(::validPackageName) ?: error("INVALID_POLICY")
                }
                require(result.distinct().size == result.size) { "INVALID_POLICY" }
                return result.toSet()
            }
            fun families(key: String): Set<String>? = if (value.isNull(key)) null else {
                val list = value.get(key) as? JSONArray ?: error("INVALID_POLICY")
                require(list.length() <= DeviceAppProfile.utilityFamilies.size) { "INVALID_POLICY" }
                val families = (0 until list.length()).map { list.get(it) as? String ?: error("INVALID_POLICY") }
                require(families.distinct().size == families.size && families.all { it in DeviceAppProfile.utilityFamilies })
                families.toSet()
            }
            val chrome = if (!acceptsManagedChrome || value.isNull("managed_chrome")) null
                else value.getJSONObject("managed_chrome").also {
                    require(it.get("enabled") is Boolean && (!it.has("mode") || it.getString("mode") in setOf("approved", "family")))
                }
            val utilities = families("utility_families")
            return DevicePolicy(revision, rules("apps", if (value.isNull("profile_apps")) 100 else 300, ::validPackageName),
                rules("sites", 200, ::validHost), temporarySites, profile,
                enabled("app_requests_enabled"), enabled("site_requests_enabled"),
                if (value.has("web_enabled")) enabled("web_enabled") else null,
                if (value.has("app_store_enabled")) enabled("app_store_enabled") else null,
                if (value.isNull("profile_apps")) null else packageSet("profile_apps"),
                utilities,
                if (value.has("video_blocked")) enabled("video_blocked") else null,
                if (value.has("video_exceptions")) packageSet("video_exceptions", 200) else null,
                packageSet("video_capable_packages", 200), families("video_exception_utility_families"),
                packageSet("video_denials"),
                managedChromeEnabled = chrome?.opt("enabled") == true,
                chromeFamily = chrome?.optString("mode") == "family").apply {
                timeAtFetch = serverTime
                fetchElapsed = elapsedAtFetch
            }
        }
    }
}

internal sealed interface PolicySync {
    data class Accepted(val policy: DevicePolicy) : PolicySync
    data class Cached(val policy: DevicePolicy, val leaseDeadlineElapsed: Long) : PolicySync
    data object Unavailable : PolicySync
    data object NotEnrolled : PolicySync
    data object Denied : PolicySync
}

/** Android retains its installed restrictions while offline. Only the current device can fetch its rules. */
internal object RemoteDevicePolicy {
    private const val JOB_ID = 181092
    private const val SYNC_INTERVAL_MS = 15 * 60_000L
    const val FOREGROUND_INTERVAL_MS = 30_000L
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var foreground: Job? = null
    private data class CachedPolicy(val deviceId: String, val credential: String, val policy: DevicePolicy)
    @Volatile private var latest: CachedPolicy? = null

    private fun preferences(context: Context) =
        context.getSharedPreferences("yidream_device_policy", Context.MODE_PRIVATE)

    fun current(context: Context): DevicePolicy? {
        val device = MdmService(context).deviceCredential() ?: return null
        val credential = credentialHash(device.second)
        latest?.takeIf { it.deviceId == device.first && it.credential == credential }?.let { return it.policy }
        val cached = matchingPreferences(context, device) ?: return null
        val base = readBase(cached) ?: return null
        val lease = AppAccountService(context).offlineAccess()
        return if (lease?.deviceId == device.first) readConfirmed(context, cached, base) ?: base else base
    }

    private fun matchingPreferences(context: Context, device: Pair<String, String>): SharedPreferences? =
        preferences(context).takeIf {
            it.getInt("format", 0) == 2 && it.getString("device", null) == device.first &&
                it.getString("credential", null) == credentialHash(device.second)
        }

    private fun readBase(cached: SharedPreferences): DevicePolicy? = runCatching {
        DevicePolicy.parse(JSONObject(cached.getString("policy", null) ?: return null)).copy(temporarySites = emptyMap())
    }.getOrNull()

    private fun readConfirmed(context: Context, cached: SharedPreferences, base: DevicePolicy): DevicePolicy? =
        runCatching {
            val saved = JSONObject(cached.getString("confirmed_policy", null) ?: return null)
            DevicePolicy.restoreBootCache(saved, androidBootCount(context), SystemClock.elapsedRealtime())
                ?.takeIf { it.copy(temporarySites = emptyMap()) == base }
        }.getOrNull()

    private fun cachedForReader(context: Context, device: Pair<String, String>): PolicySync {
        val account = AppAccountService(context)
        val lease = account.offlineAccess()?.takeIf { it.deviceId == device.first } ?: return PolicySync.Unavailable
        val validUntil = lease.offlineUntil ?: return PolicySync.Unavailable
        val elapsed = SystemClock.elapsedRealtime()
        val remaining = validUntil - System.currentTimeMillis()
        if (remaining <= 0 || account.deviceCredential() != device) return PolicySync.Unavailable
        val cached = matchingPreferences(context, device) ?: return PolicySync.Unavailable
        val base = readBase(cached) ?: return PolicySync.Unavailable
        val policy = readConfirmed(context, cached, base) ?: return PolicySync.Unavailable
        return PolicySync.Cached(policy, elapsed + remaining)
    }

    private fun forgetConfirmed(context: Context, device: Pair<String, String>) {
        val credential = credentialHash(device.second)
        if (latest?.let { it.deviceId == device.first && it.credential == credential } == true) latest = null
        matchingPreferences(context, device)?.edit()?.remove("confirmed_policy")?.commit()
    }

    private fun credentialHash(token: String): String = MessageDigest.getInstance("SHA-256")
        .digest(token.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }

    fun start(context: Context, onPolicy: (DevicePolicy) -> Unit) {
        val app = context.applicationContext
        pause()
        if (!DeviceOwnerManager(app).isDeviceOwner() || !MdmService(app).paired) return
        val scheduler = app.getSystemService(JobScheduler::class.java)
        if (scheduler != null && scheduler.getPendingJob(JOB_ID) == null) {
            scheduler.schedule(JobInfo.Builder(JOB_ID, ComponentName(app, DevicePolicyJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true)
                .setPeriodic(SYNC_INTERVAL_MS)
                .build())
        }
        foreground = scope.launch {
            while (isActive) {
                val outcome = sync(app)
                if (outcome is PolicySync.Accepted) onPolicy(outcome.policy)
                if (outcome == PolicySync.Denied || outcome == PolicySync.NotEnrolled) break
                delay(FOREGROUND_INTERVAL_MS)
            }
        }
    }

    fun pause() {
        foreground?.cancel()
        foreground = null
    }

    fun cancel(context: Context, closeChrome: Boolean = true) {
        pause()
        latest = null
        if (closeChrome) DeviceOwnerManager(context).closeManagedChrome()
        preferences(context).edit().remove("confirmed_policy").apply()
        context.getSystemService(JobScheduler::class.java)?.cancel(JOB_ID)
    }

    suspend fun sync(context: Context, renewSession: Boolean = false): PolicySync = withContext(Dispatchers.IO) {
        mutex.withLock { synchronize(context, renewSession) }
    }

    /** A newly installed package must meet the last approved rules even while offline. */
    suspend fun enforceLocal(context: Context): Boolean = withContext(Dispatchers.IO) {
        mutex.withLock {
            val service = MdmService(context)
            val device = service.deviceCredential() ?: return@withLock false
            val owner = DeviceOwnerManager(context)
            val rules = current(context) ?: return@withLock false
            if (!owner.isDeviceOwner()) return@withLock false
            val chromeStatus = owner.applyManagedChrome(rules) { service.deviceCredential() == device && owner.isDeviceOwner() }
            val appsApplied = owner.applyRemoteAppPolicy(rules) {
                currentCoroutineContext().ensureActive()
                check(service.deviceCredential() == device && owner.isDeviceOwner()) { "SESSION_CHANGED" }
            }
            appsApplied && chromeStatus.accepts(rules)
        }
    }

    private suspend fun synchronize(context: Context, renewSession: Boolean): PolicySync {
        val owner = DeviceOwnerManager(context)
        val service = MdmService(context)
        if (!owner.isDeviceOwner()) return PolicySync.NotEnrolled
        val device = service.deviceCredential() ?: run {
            owner.closeManagedChrome()
            return PolicySync.NotEnrolled
        }
        if (!InternetReachability.hasInternetRoute(context)) return cachedForReader(context, device)
        return try {
            if (renewSession) AppAccountService(context).validateSession()
            val policy = service.devicePolicy(device)
            currentCoroutineContext().ensureActive()
            check(service.deviceCredential() == device && owner.isDeviceOwner()) { "SESSION_CHANGED" }
            if ((current(context)?.revision ?: 0) > policy.revision) return PolicySync.Unavailable

            val diagnostics = PolicyApplyDiagnostics()
            val protectionIssues = PolicyProtectionCheck.inspect(context)
            protectionIssues.forEach(diagnostics::record)
            val chromeStatus = owner.applyManagedChrome(policy) {
                service.deviceCredential() == device && owner.isDeviceOwner()
            }
            val appsApplied = owner.applyRemoteAppPolicy(policy, reportIssue = diagnostics::record) {
                currentCoroutineContext().ensureActive()
                check(service.deviceCredential() == device && owner.isDeviceOwner()) { "SESSION_CHANGED" }
            }
            currentCoroutineContext().ensureActive()
            check(service.deviceCredential() == device && owner.isDeviceOwner()) { "SESSION_CHANGED" }
            val applied = appsApplied && chromeStatus.accepts(policy)
            // Only base rules may be persisted before the server confirms the same revision.
            val credential = credentialHash(device.second)
            latest = null
            val stored = preferences(context).edit()
                .putInt("format", 2)
                .putString("device", device.first)
                .putString("credential", credential)
                .putString("policy", policy.copy(temporarySites = emptyMap()).toJson().toString())
                .remove("confirmed_policy")
                .commit()
            if (!stored) diagnostics.record(PolicyApplyIssue("local_cache_failed"))
            val report = try {
                service.reportPolicy(device, policy.revision,
                    applied && stored && protectionIssues.isEmpty(), diagnostics.toJson(), chromeStatus)
            } catch (error: Exception) {
                if (error is CancellationException || error.message == "APP_ACCESS_DENIED" ||
                    error.message == "SESSION_CHANGED" || error.message == "SESSION_EXPIRED" ||
                    error.message == "SIGN_IN_REQUIRED") throw error
                null
            }
            if (!stored) return PolicySync.Unavailable
            currentCoroutineContext().ensureActive()
            check(service.deviceCredential() == device && owner.isDeviceOwner()) { "SESSION_CHANGED" }
            if (policy.managedChromeEnabled && report != null && (report.revision != policy.revision || !report.managedChromeEnabled || !report.webEnabled)) {
                owner.closeManagedChrome()
            }
            val confirmed = report?.takeIf { it.revision == policy.revision }
            val accepted = confirmed ?: (report?.takeIf { it.revision > policy.revision } ?: policy)
                .copy(temporarySites = emptyMap())
            val boot = androidBootCount(context)
            if (confirmed != null && boot >= 0) {
                preferences(context).edit().putString("confirmed_policy", confirmed.toBootCache(boot).toString()).commit()
            }
            latest = CachedPolicy(device.first, credential, accepted)
            if (accepted.revision == policy.revision) service.reportApps(device, policy.revision) {
                AppInventorySnapshot(context).collect(policy) {
                    currentCoroutineContext().ensureActive()
                    check(service.deviceCredential() == device && owner.isDeviceOwner()) { "SESSION_CHANGED" }
                }
            }
            PolicySync.Accepted(accepted)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            when (error.message) {
                "APP_ACCESS_DENIED", "SESSION_EXPIRED", "SIGN_IN_REQUIRED" -> {
                    if (service.deviceCredential() == device) owner.closeManagedChrome()
                    forgetConfirmed(context, device)
                    PolicySync.Denied
                }
                "SESSION_CHANGED" -> {
                    forgetConfirmed(context, device)
                    PolicySync.NotEnrolled
                }
                else -> if (error is IOException || error.message == "SERVICE_UNAVAILABLE") {
                    cachedForReader(context, device)
                } else PolicySync.Unavailable
            }
        }
    }
}

class DevicePolicyJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var sync: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        sync = scope.launch {
            val result = RemoteDevicePolicy.sync(applicationContext, renewSession = true)
            jobFinished(params, result == PolicySync.Unavailable || result is PolicySync.Cached)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        sync?.cancel()
        sync = null
        return true
    }

    override fun onDestroy() {
        sync?.cancel()
        super.onDestroy()
    }
}
