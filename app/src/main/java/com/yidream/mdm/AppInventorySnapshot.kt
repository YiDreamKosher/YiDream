package com.yidream.mdm

import android.content.Context
import android.content.pm.ApplicationInfo
import org.json.JSONArray
import org.json.JSONObject

internal data class AppInventoryEntry(
    val packageName: String,
    val label: String,
    val hidden: Boolean?,
    val enabled: Boolean,
    val system: Boolean,
    val manageable: Boolean,
    val videoCapable: Boolean,
    val userFacing: Boolean = false
)

/** Current-user package metadata only: no icons, permissions, app data or usage information. */
internal class AppInventorySnapshot(
    private val context: Context,
    private val readHidden: (DeviceOwnerManager, String) -> Boolean = { owner, name ->
        owner.dpm.isApplicationHidden(owner.adminComponent, name)
    }
) {
    suspend fun collect(policy: DevicePolicy, ensureCurrent: suspend () -> Unit = {}): JSONObject {
        ensureCurrent()
        val owner = DeviceOwnerManager(context)
        check(owner.isDeviceOwner()) { "SESSION_CHANGED" }
        val source = ProfileInstalledApplications(context)
        check(source.installed.size <= MAX_TOTAL) { "INVENTORY_TOO_LARGE" }
        val manageable = owner.remotelyManageablePackages(policy, source.installed)
        val entries = ArrayList<AppInventoryEntry>(source.installed.size)
        for ((name, app) in source.installed) {
            ensureCurrent()
            val hidden = runCatching { readHidden(owner, name) }.getOrNull()
            val label = runCatching { app.loadLabel(context.packageManager).toString() }.getOrDefault(name)
            entries += AppInventoryEntry(name, label, hidden, app.enabled,
                app.flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0,
                name in manageable, name in source.videos,
                name in source.launchable || name in source.thirdParty)
        }
        ensureCurrent()
        return encode(entries, source.installed.size)
    }

    companion object {
        const val MAX_APPS = 500
        const val MAX_TOTAL = 10_000
        const val SERVER_MAX_BYTES = 196_608
        // PostgreSQL JSONB adds canonical spacing; reserve it beyond the compact wire payload.
        const val MAX_BYTES = 175 * 1024
        private val packageId = Regex("^[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+$")

        private fun label(value: String, fallback: String): String {
            val safe = StringBuilder()
            value.codePoints().filter { !Character.isISOControl(it) && it != 0xFEFF && it !in 0xD800..0xDFFF }
                .limit(120).forEach { safe.appendCodePoint(it) }
            return safe.toString().trim().ifEmpty { fallback.take(120) }
        }

        internal fun encode(entries: List<AppInventoryEntry>, totalInstalled: Int): JSONObject {
            require(totalInstalled in 0..MAX_TOTAL && totalInstalled >= entries.size)
            val apps = JSONArray()
            // Reserve more than the final envelope needs, including a possible truncation flag.
            var bytes = 512
            val unique = entries.distinctBy { it.packageName }.sortedWith(
                compareBy<AppInventoryEntry> { if (it.hidden == true) 0 else if (it.userFacing) 1 else 2 }
                    .thenBy { it.packageName })
            for (entry in unique) {
                if (entry.packageName.length > 200 || !packageId.matches(entry.packageName)) continue
                if (apps.length() == MAX_APPS) break
                val row = JSONObject().put("package_name", entry.packageName)
                    .put("label", label(entry.label, entry.packageName))
                    .put("hidden", entry.hidden ?: JSONObject.NULL)
                    .put("enabled", entry.enabled).put("system", entry.system)
                    .put("manageable", entry.manageable).put("video_capable", entry.videoCapable)
                val size = row.toString().toByteArray(Charsets.UTF_8).size + 1
                if (bytes + size > MAX_BYTES) break
                apps.put(row)
                bytes += size
            }
            return JSONObject().put("schema_version", 1).put("total_installed", totalInstalled)
                .put("truncated", totalInstalled > apps.length()).put("apps", apps).also {
                    check(it.toString().toByteArray(Charsets.UTF_8).size <= MAX_BYTES)
                }
        }
    }
}
