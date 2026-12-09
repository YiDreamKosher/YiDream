package com.yidream.mdm

import org.json.JSONObject

internal enum class UsbAppProfileType(val value: String) {
    MP3("mp3"),
    QIN("qin"),
    OPEN("open")
}

internal data class UsbAppProfile(
    val type: UsbAppProfileType,
    val allowedPackages: Set<String>,
    val videoBlocked: Boolean? = null,
    val videoExceptions: Set<String>? = null,
    val videoCapablePackages: Set<String> = emptySet(),
    val utilityFamilies: Set<String>? = null,
    val appOverrides: Map<String, Boolean>? = null,
    val videoExceptionUtilityFamilies: Set<String>? = null,
    val videoDenials: Set<String> = emptySet()
) {
    internal data class Changes(val hide: Set<String>, val restore: Set<String>)

    val blocksVideo: Boolean get() = videoBlocked ?: (type == UsbAppProfileType.MP3)
    val effectiveVideoExceptions: Set<String> get() = videoExceptions ?: DeviceAppProfile.retainedVideoExceptions
    val effectiveUtilityFamilies: Set<String> get() = utilityFamilies ?: DeviceAppProfile.utilityPackages
        .filterValues { variants -> variants.any { it in allowedPackages } }.keys
    val effectiveVideoExceptionUtilityFamilies: Set<String> get() = videoExceptionUtilityFamilies
        ?: if (type == UsbAppProfileType.MP3) effectiveUtilityFamilies else emptySet()

    fun allows(packageName: String, remoteRules: Map<String, Boolean>, detectedVideo: Boolean = false,
               utilityVideoException: Boolean = false): Boolean {
        val rules = appOverrides ?: remoteRules
        val capable = detectedVideo || packageName in DeviceAppProfile.knownVideoPackages || packageName in videoCapablePackages
        if (rules[packageName] == false || (packageName in videoDenials && capable)) return false
        if (blocksVideo && !utilityVideoException && packageName !in effectiveVideoExceptions && capable) return false
        return rules[packageName] ?: (type == UsbAppProfileType.OPEN || packageName in allowedPackages)
    }

    /** A package hidden outside this profile remains under its existing policy. */
    fun changes(eligible: Set<String>, hiddenByProfile: Set<String>, remoteRules: Map<String, Boolean>,
                detectedVideos: Set<String> = emptySet(), utilityVideoExceptions: Set<String> = emptySet()): Changes {
        val allowed = eligible.filterTo(mutableSetOf()) { allows(it, remoteRules, it in detectedVideos, it in utilityVideoExceptions) }
        return Changes(eligible - allowed, eligible.intersect(hiddenByProfile).intersect(allowed))
    }

    companion object {
        private const val MAX_ALLOWED_PACKAGES = 100
        private val requestIdPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")

        fun requestId(config: JSONObject): String =
            (config.get("profile_request_id") as? String)?.takeIf(requestIdPattern::matches)
                ?: error("Invalid profile request ID")

        fun parse(config: JSONObject): UsbAppProfile? {
            if (!config.has("app_profile")) {
                require(!config.has("allowed_packages") && !config.has("profile_request_id"))
                return null
            }
            val type = UsbAppProfileType.entries.singleOrNull { it.value == config.get("app_profile") }
                ?: error("Invalid app profile")
            val packages = config.getJSONArray("allowed_packages")
            require(packages.length() <= MAX_ALLOWED_PACKAGES)
            require(type != UsbAppProfileType.OPEN || packages.length() == 0)
            fun packageSet(key: String, limit: Int = 100): Set<String> {
                if (!config.has(key)) return emptySet()
                val values = config.getJSONArray(key)
                require(values.length() <= limit)
                val entries = (0 until values.length()).map { index ->
                    (values.get(index) as? String)?.takeIf(DevicePolicy::validPackageName)
                        ?: error("Invalid package name")
                }
                require(entries.distinct().size == entries.size)
                return entries.toSet()
            }
            fun families(key: String): Set<String>? = if (!config.has(key)) null else {
                val values = config.getJSONArray(key)
                require(values.length() <= DeviceAppProfile.utilityFamilies.size)
                val entries = (0 until values.length()).map { values.get(it) as? String ?: error("Invalid utility") }
                require(entries.distinct().size == entries.size && entries.all { it in DeviceAppProfile.utilityFamilies })
                entries.toSet()
            }
            val utilities = families("utility_families")
            val overrides = if (!config.has("app_overrides")) null else {
                val values = config.getJSONObject("app_overrides")
                require(values.length() <= 100)
                values.keys().asSequence().associateWith { key ->
                    require(DevicePolicy.validPackageName(key))
                    values.get(key) as? Boolean ?: error("Invalid app rule")
                }
            }
            val blocked = if (!config.has("video_blocked")) null else config.get("video_blocked") as? Boolean
                ?: error("Invalid video setting")
            return UsbAppProfile(type, (0 until packages.length()).map { index ->
                (packages.get(index) as? String)?.takeIf(DevicePolicy::validPackageName)
                    ?: error("Invalid package name")
            }.toSet(), blocked, if (config.has("video_exceptions")) packageSet("video_exceptions", 200) else null,
                packageSet("video_capable_packages", 200), utilities, overrides)
                .copy(videoExceptionUtilityFamilies = families("video_exception_utility_families"),
                    videoDenials = packageSet("video_denials"))
        }
    }
}
