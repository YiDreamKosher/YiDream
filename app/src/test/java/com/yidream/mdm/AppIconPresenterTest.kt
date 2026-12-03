package com.yidream.mdm

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.ColorDrawable
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
class AppIconPresenterTest {
    private lateinit var lifecycle: ActivityController<MainActivity>
    private lateinit var activity: MainActivity
    private lateinit var host: LinearLayout
    private lateinit var image: ImageView
    private lateinit var initials: TextView
    private val url = "https://play-lh.googleusercontent.com/"
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()
    private fun bitmap(color: Int) = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }

    @Before fun launch() {
        AppAccountDependencies.factory = { FakeAppAccountClient(savedSession = true) }
        AppUpdatesDependencies.factory = { OfflineAppUpdateFixture }
        lifecycle = Robolectric.buildActivity(MainActivity::class.java).setup()
        idle()
        activity = lifecycle.get()
        host = LinearLayout(activity)
        image = ImageView(activity)
        initials = TextView(activity).apply { text = "ZA" }
        host.addView(image); host.addView(initials)
        activity.setContentView(host)
    }

    @After fun finish() {
        lifecycle.pause().stop().destroy()
        AppAccountDependencies.factory = { AppAccountService(it) }
        AppUpdatesDependencies.reset()
    }

    @Test fun genuineLauncherAliasIconWinsOverTheApplicationIconWithoutAWebRequest() {
        val pkg = "test.authentic.icon"
        val app = ApplicationInfo().apply { packageName = pkg; enabled = true; icon = 101; flags = ApplicationInfo.FLAG_INSTALLED }
        val alias = ActivityInfo().apply {
            packageName = pkg; name = "$pkg.Alias"; targetActivity = "$pkg.Main"; applicationInfo = app
            enabled = true; exported = true; icon = 202
        }
        val pm = activity.packageManager
        val shadow = shadowOf(pm)
        shadow.installPackage(PackageInfo().apply { packageName = pkg; applicationInfo = app; activities = arrayOf(alias) })
        shadow.addOrUpdateActivity(alias)
        val component = ComponentName(pkg, alias.name)
        shadow.addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) })
        val aliasIcon = ColorDrawable(Color.RED)
        val appIcon = ColorDrawable(Color.BLUE)
        shadow.addDrawableResolution(pkg, 202, aliasIcon)
        shadow.addDrawableResolution(pkg, 101, appIcon)
        assertEquals(component, pm.getLaunchIntentForPackage(pkg)?.component)
        val resolved = PackageManagerAppIcons(pm).resolve(pkg)
        assertTrue(resolved.installed)
        assertSame(aliasIcon, resolved.drawable)
        var webCalls = 0
        AppIconPresenter(activity, object : AppIconBitmapSource {
            override suspend fun load(url: String): Bitmap? { webCalls++; return bitmap(Color.GREEN) }
        }).bind(image, initials, pkg, url + "unused") { true }
        idle()
        assertSame(aliasIcon, image.drawable)
        assertEquals(0, webCalls)
        assertEquals(View.GONE, initials.visibility)
    }

    @Test fun anInstalledAppWithoutARealIconKeepsAnHonestPlaceholderWithoutFetchingArtwork() {
        val pkg = "test.no.icon"
        shadowOf(activity.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg; applicationInfo = ApplicationInfo().apply {
                packageName = pkg; flags = ApplicationInfo.FLAG_INSTALLED; enabled = true; icon = 0
            }
        })
        var webCalls = 0
        AppIconPresenter(activity, object : AppIconBitmapSource {
            override suspend fun load(url: String): Bitmap? { webCalls++; return bitmap(Color.BLUE) }
        }).bind(image, initials, pkg, url + "unused") { true }
        idle()
        assertEquals(0, webCalls)
        assertEquals(View.VISIBLE, initials.visibility)
        assertEquals(View.GONE, image.visibility)
    }

    @Test fun aReusedViewCannotReceiveThePreviousAppIconEvenFromANonCooperativeSource() {
        val first = CompletableDeferred<Bitmap?>()
        val second = CompletableDeferred<Bitmap?>()
        val presenter = AppIconPresenter(activity, object : AppIconBitmapSource {
            override suspend fun load(url: String): Bitmap? = withContext(NonCancellable) {
                if (url.endsWith("first")) first.await() else second.await()
            }
        }, InstalledAppIcons { InstalledAppIcon(false) })
        presenter.bind(image, initials, "test.first", url + "first") { true }; idle()
        presenter.bind(image, initials, "test.second", url + "second") { true }; idle()
        val blue = bitmap(Color.BLUE)
        second.complete(blue); idle()
        assertSame(blue, (image.drawable as BitmapDrawable).bitmap)
        first.complete(bitmap(Color.RED)); idle()
        assertSame(blue, (image.drawable as BitmapDrawable).bitmap)
        presenter.clear()
    }

    @Test fun pausedOrChangedDeviceViewsRejectLateArtworkAndKeepTheirFallback() {
        val response = CompletableDeferred<Bitmap?>()
        var current = true
        val presenter = AppIconPresenter(activity, object : AppIconBitmapSource {
            override suspend fun load(url: String): Bitmap? = withContext(NonCancellable) { response.await() }
        }, InstalledAppIcons { InstalledAppIcon(false) })
        presenter.bind(image, initials, "test.pending", url + "pending") { current }; idle()
        current = false
        presenter.clear()
        response.complete(bitmap(Color.RED)); idle()
        assertEquals(View.GONE, image.visibility)
        assertEquals(View.VISIBLE, initials.visibility)
        assertNull(image.getTag(R.id.approvedAppIconRequest))
    }
}
