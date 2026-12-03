package com.yidream.mdm

import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal data class InstalledAppIcon(val installed: Boolean, val drawable: Drawable? = null)
internal fun interface InstalledAppIcons { fun resolve(packageName: String): InstalledAppIcon }

/** Launcher aliases can define the real icon even when ApplicationInfo has no icon. */
internal class PackageManagerAppIcons(private val packages: PackageManager) : InstalledAppIcons {
    @Suppress("DEPRECATION")
    override fun resolve(packageName: String): InstalledAppIcon {
        if (!DevicePolicy.validPackageName(packageName)) return InstalledAppIcon(true)
        val application = try {
            packages.getApplicationInfo(packageName, PackageManager.MATCH_DISABLED_COMPONENTS)
        } catch (_: PackageManager.NameNotFoundException) { return InstalledAppIcon(false) }
        catch (_: Exception) { return InstalledAppIcon(true) }
        if (application.flags and android.content.pm.ApplicationInfo.FLAG_INSTALLED == 0) return InstalledAppIcon(false)
        val launcher = runCatching {
            val component = packages.getLaunchIntentForPackage(packageName)?.component
                ?.takeIf { it.packageName == packageName } ?: return@runCatching null
            val activity = packages.getActivityInfo(component, PackageManager.MATCH_DISABLED_COMPONENTS)
            if (activity.icon == 0 && activity.applicationInfo.icon == 0) null else activity.loadIcon(packages)
        }.getOrNull()
        val fallback = if (application.icon == 0) null else runCatching { application.loadIcon(packages) }.getOrNull()
        return InstalledAppIcon(true, launcher ?: fallback)
    }
}

/** Decorative artwork never changes app approval, installation or the authenticated scope. */
internal class AppIconPresenter(
    private val activity: AppCompatActivity,
    private val source: AppIconBitmapSource = ApprovedAppIconLoader.shared(activity),
    private val installed: InstalledAppIcons = PackageManagerAppIcons(activity.packageManager)
) {
    private val pending = mutableSetOf<Request>()
    private inner class Request(val view: ImageView) : View.OnAttachStateChangeListener {
        var job: Job? = null
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onViewDetachedFromWindow(view: View) = cancel()
        fun cancel() {
            job?.cancel()
            if (view.getTag(R.id.approvedAppIconRequest) === this) view.setTag(R.id.approvedAppIconRequest, null)
            view.removeOnAttachStateChangeListener(this)
            pending.remove(this)
        }
    }

    fun bind(view: ImageView, initials: TextView, packageName: String, iconUrl: String?, isCurrent: () -> Boolean) {
        (view.getTag(R.id.approvedAppIconRequest) as? Request)?.cancel()
        view.setImageDrawable(null)
        view.visibility = View.GONE
        initials.visibility = View.VISIBLE
        val local = installed.resolve(packageName)
        if (local.drawable != null) {
            view.setImageDrawable(local.drawable)
            view.visibility = View.VISIBLE
            initials.visibility = View.GONE
            return
        }
        // Do not contact a web host for an installed app, even if it supplies no icon.
        if (local.installed) return
        val url = AppIconUrl.approved(iconUrl) ?: return
        val request = Request(view)
        pending += request
        view.setTag(R.id.approvedAppIconRequest, request)
        view.addOnAttachStateChangeListener(request)
        request.job = activity.lifecycleScope.launch {
            try {
                val bitmap = source.load(url)
                currentCoroutineContext().ensureActive()
                if (bitmap != null && view.getTag(R.id.approvedAppIconRequest) === request &&
                    isCurrent() && !activity.isDestroyed && !activity.isFinishing) {
                    view.setImageBitmap(bitmap)
                    view.visibility = View.VISIBLE
                    initials.visibility = View.GONE
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* Keep the honest placeholder when artwork is unavailable. */ }
            finally {
                if (view.getTag(R.id.approvedAppIconRequest) === request) view.setTag(R.id.approvedAppIconRequest, null)
                view.removeOnAttachStateChangeListener(request)
                pending.remove(request)
            }
        }
    }

    fun clear() { pending.toList().forEach { it.cancel() } }
}
