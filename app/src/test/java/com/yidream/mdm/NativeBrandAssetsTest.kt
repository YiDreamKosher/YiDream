package com.yidream.mdm

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Path
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.BitmapDrawable
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NativeBrandAssetsTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private fun brandPixel(color: Int): Boolean = Color.alpha(color) > 100 && Color.blue(color) > Color.red(color) + 12 && Color.red(color) < 160

    @Test fun headersUseTheOriginalBitmapWhileLauncherResourcesAreAdaptiveAndNonRecursive() {
        assertTrue(app.getDrawable(R.drawable.yidream_brand_header) is BitmapDrawable)
        assertTrue(app.getDrawable(R.mipmap.ic_launcher) is AdaptiveIconDrawable)
        assertTrue(app.getDrawable(R.mipmap.ic_launcher_round) is AdaptiveIconDrawable)
        assertTrue(app.getDrawable(R.mipmap.ic_launcher_legacy) is BitmapDrawable)
        assertEquals(R.mipmap.ic_launcher, app.applicationInfo.icon)
    }

    @Test fun circularLauncherMaskKeepsTheOriginalBlueMarkAndKosherSymbolInsideTheVisibleArea() {
        val foreground = requireNotNull(app.getDrawable(R.drawable.yidream_launcher_foreground))
        val original = Bitmap.createBitmap(108, 108, Bitmap.Config.ARGB_8888)
        foreground.setBounds(0, 0, 108, 108)
        foreground.draw(Canvas(original))
        val circular = Bitmap.createBitmap(108, 108, Bitmap.Config.ARGB_8888)
        Canvas(circular).apply {
            clipPath(Path().apply { addCircle(54f, 54f, 36f, Path.Direction.CW) })
            foreground.draw(this)
        }
        var mark = 0
        var kept = 0
        var upperRight = 0
        for (y in 0 until 108) for (x in 0 until 108) {
            if (brandPixel(original.getPixel(x, y))) {
                mark++
                if (brandPixel(circular.getPixel(x, y))) kept++
                if (x > 65 && y < 44) upperRight++
            }
        }
        assertTrue("The authentic glyph must be rendered, not an empty white tile", mark > 100)
        assertTrue("The existing circled K remains present", upperRight > 0)
        assertEquals("The circular mask must not cut any colored part of the logo", mark, kept)
        val output = File(requireNotNull(System.getProperty("yidream.uiPreviewDir"))).apply { mkdirs() }
        File(output, "brand-foreground-safe.png").outputStream().use { original.compress(Bitmap.CompressFormat.PNG, 100, it) }
        File(output, "brand-circular-safe.png").outputStream().use { circular.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
