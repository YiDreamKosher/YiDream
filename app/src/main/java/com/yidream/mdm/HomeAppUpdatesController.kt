package com.yidream.mdm

import android.content.Context
import android.content.pm.PackageInfo
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/** Replace only I/O in tests; production uses the existing verified device-catalog installer. */
internal interface HomeAppUpdatesClient {
    val ready: Boolean
    suspend fun catalog(): JSONArray
    suspend fun install(release: JSONObject): SilentInstaller.Result
}

private class VerifiedHomeAppUpdatesClient(context: Context) : HomeAppUpdatesClient {
    private val app = context.applicationContext
    private val account = AppAccountService(app)
    private val service = MdmService(app)
    private val owner = DeviceOwnerManager(app)
    override val ready: Boolean get() = account.hasSession && service.paired && owner.isDeviceOwner() &&
        InternetReachability.hasInternetRoute(app)
    override suspend fun catalog(): JSONArray = service.catalog()
    override suspend fun install(release: JSONObject): SilentInstaller.Result = CatalogInstaller(app).install(release)
}

/** Maintenance updates remain available even when the profile hides the application store. */
internal class HomeAppUpdatesController(
    private val activity: AppCompatActivity,
    private val isWorkspaceActive: () -> Boolean,
    private val client: HomeAppUpdatesClient = VerifiedHomeAppUpdatesClient(activity),
    private val currentPolicy: () -> DevicePolicy? = { RemoteDevicePolicy.current(activity) }
) {
    private val owner = DeviceOwnerManager(activity)
    private val appIcons = AppIconPresenter(activity)
    private val container: LinearLayout? get() = activity.findViewById(R.id.homeUpdatesContent)
    private var releases = emptyList<JSONObject>()
    private var generation = 0
    private var loadJob: Job? = null
    private var installJob: Job? = null
    private var installing = false
    private var paused = false
    private var progress: String? = null
    private var summary: String? = null
    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()
    private fun usable() = !paused && isWorkspaceActive() && !activity.isDestroyed && !activity.isFinishing &&
        runCatching { client.ready }.getOrDefault(false)

    /** Called after account validation and after relevant policy or connectivity changes. */
    fun refresh() {
        paused = false
        if (!usable() || currentPolicy() == null) { pause(); return }
        if (installing) { render(); return }
        val request = ++generation
        loadJob?.cancel()
        releases = emptyList()
        render()
        loadJob = activity.lifecycleScope.launch {
            try {
                val response = client.catalog()
                currentCoroutineContext().ensureActive()
                if (request != generation || !usable()) return@launch
                releases = (0 until response.length()).mapNotNull { response.optJSONObject(it) }
                    .filter(::eligible).groupBy { it.optString("package_name") }.values
                    .map { candidates -> JSONObject(candidates.maxBy { it.optLong("version_code") }.toString()) }
                    .sortedBy { installed(it.optString("package_name"))?.applicationInfo?.loadLabel(activity.packageManager)?.toString().orEmpty() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                // A failed check is not an assertion that the device is up to date.
                if (request == generation) releases = emptyList()
            } finally {
                if (request == generation) render()
            }
        }
    }

    /** Cancels pending work and removes its actions before a hidden or signed-out workspace. */
    fun pause() {
        paused = true
        generation++
        loadJob?.cancel()
        installJob?.cancel()
        installing = false
        releases = emptyList()
        progress = null
        summary = null
        appIcons.clear()
        container?.apply { removeAllViews(); visibility = View.GONE }
        adaptProtectionHeader(false)
    }

    @Suppress("DEPRECATION")
    private fun installed(packageName: String): PackageInfo? = runCatching {
        activity.packageManager.getPackageInfo(packageName, 0)
    }.getOrNull()

    private fun version(info: PackageInfo): Long = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()

    private fun eligible(release: JSONObject): Boolean {
        val packageName = release.optString("package_name")
        val policy = currentPolicy() ?: return false
        if (packageName == activity.packageName || !DevicePolicy.validPackageName(packageName)) return false
        val info = installed(packageName) ?: return false
        if (!CatalogUpdatePolicy.isReady(release.optString("apk_url"), release.optString("sha256"), release.optLong("version_code")) ||
            !CatalogUpdatePolicy.shouldUpdate(version(info), release.optLong("version_code"))) return false
        return owner.isAppAllowedByPolicy(packageName, policy) && !owner.isInstallationChannel(packageName) &&
            !owner.isAppBlocked(packageName)
    }

    private fun updateAll() {
        if (installing) return
        if (!usable()) { pause(); return }
        val snapshot = releases.filter(::eligible)
        if (snapshot.isEmpty()) { releases = emptyList(); summary = null; render(); return }
        installing = true
        summary = null
        val request = ++generation
        loadJob?.cancel()
        render()
        installJob = activity.lifecycleScope.launch {
            var succeeded = 0
            var failed = 0
            var interrupted = false
            try {
                for ((index, release) in snapshot.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    if (request != generation || !usable()) { interrupted = true; break }
                    // An app removed or revoked since the list was shown can never become a first install.
                    if (!eligible(release)) continue
                    val info = installed(release.getString("package_name")) ?: continue
                    val label = info.applicationInfo?.loadLabel(activity.packageManager)?.toString()
                        ?: release.getString("package_name")
                    progress = activity.getString(R.string.store_install_progress, index + 1, snapshot.size, label)
                    render()
                    val result = client.install(JSONObject(release.toString()))
                    currentCoroutineContext().ensureActive()
                    if (request != generation) return@launch
                    if (result is SilentInstaller.Result.Success) succeeded++ else failed++
                }
                if (request == generation && usable()) {
                    summary = if (interrupted) activity.getString(R.string.home_updates_interrupted)
                        else activity.getString(R.string.store_batch_result, succeeded, failed)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (request == generation) summary = activity.getString(R.string.home_updates_retry)
            } finally {
                if (request == generation) {
                    installing = false
                    progress = null
                    if (usable()) refresh() else pause()
                }
            }
        }
    }

    private fun render() {
        val target = container ?: return
        appIcons.clear()
        target.removeAllViews()
        val visible = if (usable()) releases.filter(::eligible) else emptyList()
        if (!usable() || (visible.isEmpty() && summary == null && !installing)) {
            target.visibility = View.GONE
            adaptProtectionHeader(false)
            return
        }
        target.visibility = View.VISIBLE
        adaptProtectionHeader(true)
        target.addView(View(activity).apply { setBackgroundColor(activity.getColor(R.color.divider)) },
            LinearLayout.LayoutParams(-1, dp(1)))
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(23), 0, dp(16))
        }
        target.addView(card, LinearLayout.LayoutParams(-1, -2))
        paragraph(card, activity.getString(R.string.home_updates_title), heading = true)
        visible.forEach { release -> appRow(card, release) }
        (progress ?: summary)?.let { paragraph(card, it, status = true) }
        if (visible.isNotEmpty()) card.addView(MaterialUi.button(activity, MaterialUi.ButtonKind.PRIMARY).apply {
            id = R.id.homeAppUpdatesAction
            setText(if (installing) R.string.home_updates_installing else R.string.home_updates_all)
            isEnabled = !installing
            setOnClickListener { updateAll() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
    }

    private fun appRow(card: LinearLayout, release: JSONObject) {
        val info = installed(release.optString("package_name")) ?: return
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        card.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        val avatar = FrameLayout(activity)
        row.addView(avatar, LinearLayout.LayoutParams(dp(42), dp(42)).apply { marginEnd = dp(13) })
        val image = ImageView(activity).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val initials = TextView(activity).apply {
            text = info.applicationInfo?.loadLabel(activity.packageManager)?.toString()?.take(1)?.uppercase().orEmpty()
            gravity = Gravity.CENTER
            textSize = 20f
            setTextColor(activity.getColor(R.color.on_secondary_container))
            setBackgroundResource(R.drawable.bg_account_avatar)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        avatar.addView(image, FrameLayout.LayoutParams(-1, -1))
        avatar.addView(initials, FrameLayout.LayoutParams(-1, -1))
        val request = generation
        val target = container
        appIcons.bind(image, initials, info.packageName, AppIconUrl.fromCatalog(release)) {
            request == generation && container === target && usable()
        }
        val text = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        row.addView(text, LinearLayout.LayoutParams(0, -2, 1f))
        paragraph(text, info.applicationInfo?.loadLabel(activity.packageManager)?.toString() ?: info.packageName)
        val available = release.optString("version_name").takeIf { it.isNotBlank() && it != "null" }
            ?: release.optLong("version_code").toString()
        paragraph(text, activity.getString(R.string.home_updates_version, available), secondary = true)
    }

    private fun paragraph(parent: LinearLayout, text: String, heading: Boolean = false, secondary: Boolean = false, status: Boolean = false) {
        parent.addView(TextView(activity).apply {
            this.text = text
            textSize = when { heading -> 22f; secondary || status -> 14f; else -> 16f }
            setTextColor(activity.getColor(if (secondary || status) R.color.text_secondary else R.color.text_primary))
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            if (status) { id = R.id.homeAppUpdatesStatus; accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        }, LinearLayout.LayoutParams(-1, -2).apply { if (status) topMargin = dp(12) })
    }

    private fun adaptProtectionHeader(withUpdates: Boolean) {
        val compact = activity.resources.configuration.screenWidthDp < 320
        activity.findViewById<View>(R.id.homeHero)?.apply {
            setPadding(paddingLeft, if (withUpdates) dp(if (compact) 12 else 16)
                else activity.resources.getDimensionPixelSize(R.dimen.home_hero_top), paddingRight, dp(26))
        }
        activity.findViewById<View>(R.id.homeProtectionEmblem)?.apply {
            val size = if (withUpdates) dp(if (compact) 50 else 64)
                else activity.resources.getDimensionPixelSize(R.dimen.home_emblem_size)
            layoutParams = layoutParams.apply { width = size; height = size }
        }
        activity.findViewById<View>(R.id.homeProtectionIcon)?.apply {
            val size = if (withUpdates) dp(if (compact) 29 else 36)
                else activity.resources.getDimensionPixelSize(R.dimen.home_emblem_icon_size)
            layoutParams = layoutParams.apply { width = size; height = size }
        }
    }
}
