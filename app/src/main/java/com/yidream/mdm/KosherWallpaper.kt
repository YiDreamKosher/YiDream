package com.yidream.mdm

import android.app.WallpaperManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

internal enum class KosherSealDesign(val drawable: Int, val label: Int) {
    CLASSIC(R.drawable.kosher_seal_classic, R.string.kosher_wallpaper_classic),
    BEADED(R.drawable.kosher_seal_beaded, R.string.kosher_wallpaper_beaded),
    MINIMAL(R.drawable.kosher_seal_minimal, R.string.kosher_wallpaper_minimal);

    companion object {
        fun restore(value: String?) = values().firstOrNull { it.name == value } ?: CLASSIC
    }
}

internal enum class KosherSealPosition { BOTTOM, CENTER;
    companion object {
        fun restore(value: String?) = values().firstOrNull { it.name == value } ?: BOTTOM
    }
}

internal data class KosherWallpaperOptions(
    val design: KosherSealDesign = KosherSealDesign.CLASSIC,
    val position: KosherSealPosition = KosherSealPosition.BOTTOM,
    val intensity: Int = 28
) {
    val boundedIntensity get() = intensity.coerceIn(8, 55)
}

/** A home wallpaper, never a window drawn over another application. */
internal object KosherWallpaper {
    private const val MAX_PIXELS = 2_073_600

    fun boundedSize(width: Int, height: Int): Pair<Int, Int> {
        val w = width.coerceIn(64, 4096)
        val h = height.coerceIn(64, 4096)
        val scale = min(1.0, sqrt(MAX_PIXELS.toDouble() / (w.toDouble() * h)))
        return max(64, (w * scale).toInt()) to max(64, (h * scale).toInt())
    }

    fun render(context: Context, width: Int, height: Int, background: Bitmap? = null,
               options: KosherWallpaperOptions = KosherWallpaperOptions()): Bitmap {
        val (w, h) = boundedSize(width, height)
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
            draw(context, Canvas(it), w, h, background, options)
        }
    }

    /** Equal sides preserve the true circle, including on wide wallpaper canvases. */
    fun sealBounds(width: Int, height: Int, position: KosherSealPosition): RectF {
        val diameter = min(width * .30f, height * .19f)
        val centerY = height * if (position == KosherSealPosition.CENTER) .40f else .78f
        return RectF((width - diameter) / 2f, centerY - diameter / 2f,
            (width + diameter) / 2f, centerY + diameter / 2f)
    }

    fun draw(context: Context, canvas: Canvas, width: Int, height: Int, background: Bitmap?,
             options: KosherWallpaperOptions = KosherWallpaperOptions()) {
        if (width <= 0 || height <= 0) return
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (background != null && !background.isRecycled) {
            val scale = max(width.toFloat() / background.width, height.toFloat() / background.height)
            val targetWidth = background.width * scale
            val targetHeight = background.height * scale
            val left = (width - targetWidth) / 2f
            val top = (height - targetHeight) / 2f
            canvas.drawBitmap(background, null, RectF(left, top, left + targetWidth, top + targetHeight), paint)
        } else {
            paint.shader = LinearGradient(0f, 0f, width.toFloat(), height.toFloat(),
                Color.rgb(220, 231, 247), Color.rgb(180, 200, 226), Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.shader = null
            paint.color = Color.rgb(142, 170, 208)
            canvas.drawPath(Path().apply {
                moveTo(width.toFloat(), height * .23f)
                cubicTo(width * .29f, height * .10f, width * .12f, height * .47f, 0f, height.toFloat())
                lineTo(width.toFloat(), height.toFloat()); close()
            }, paint)
            paint.color = Color.rgb(180, 200, 226)
            canvas.drawPath(Path().apply {
                moveTo(0f, height * .62f)
                cubicTo(width * .64f, height * .57f, width * .82f, height * .85f, width.toFloat(), height.toFloat())
                lineTo(0f, height.toFloat()); close()
            }, paint)
        }
        val bounds = sealBounds(width, height, options.position)
        val bright = background == null || runCatching {
            // Sample the selected seal position after applying the same center crop as
            // the wallpaper image. Center placement may have a different background tone.
            val scale = max(width.toFloat() / background.width, height.toFloat() / background.height)
            val left = (width - background.width * scale) / 2f
            val top = (height - background.height * scale) / 2f
            val x = ((bounds.centerX() - left) / scale).toInt().coerceIn(0, background.width - 1)
            val y = ((bounds.centerY() - top) / scale).toInt().coerceIn(0, background.height - 1)
            val pixel = background.getPixel(x, y)
            Color.red(pixel) * .299 + Color.green(pixel) * .587 + Color.blue(pixel) * .114 > 140
        }.getOrDefault(true)
        // These original vector seals contain outlined Hebrew: no device-font substitution,
        // bidi inversion or non-uniform stretching at render time.
        val seal = requireNotNull(context.getDrawable(options.design.drawable)).mutate()
        seal.setTint(if (bright) Color.rgb(17, 58, 101) else Color.rgb(236, 243, 255))
        seal.alpha = options.boundedIntensity * 255 / 100
        val save = canvas.save()
        canvas.translate(bounds.left, bounds.top)
        // Use the same integer diameter on both axes, including subpixel canvas positions.
        val size = bounds.width().toInt().coerceAtLeast(1)
        seal.setBounds(0, 0, size, size)
        seal.draw(canvas)
        canvas.restoreToCount(save)
    }
}

internal interface HomeWallpaperGateway {
    fun supported(): Boolean
    fun currentId(): Int
    fun set(bitmap: Bitmap, which: Int): Int
}

internal class SystemHomeWallpaperGateway(context: Context) : HomeWallpaperGateway {
    // Looking up this optional system service must never be part of constructing the workspace.
    private val wallpaper by lazy { WallpaperManager.getInstance(context.applicationContext) }
    override fun supported() = wallpaper.isWallpaperSupported && wallpaper.isSetWallpaperAllowed
    override fun currentId() = wallpaper.getWallpaperId(WallpaperManager.FLAG_SYSTEM)
    override fun set(bitmap: Bitmap, which: Int) = wallpaper.setBitmap(bitmap, null, false, which)
}

internal class KosherWallpaperState(context: Context) {
    private val preferences = context.getSharedPreferences("kosher_home_wallpaper", Context.MODE_PRIVATE)
    var appliedId: Int
        get() = preferences.getInt("wallpaper_id", 0)
        set(value) { preferences.edit().putInt("wallpaper_id", value).apply() }

    var options: KosherWallpaperOptions
        get() = KosherWallpaperOptions(KosherSealDesign.restore(preferences.getString("design", null)),
            KosherSealPosition.restore(preferences.getString("position", null)), preferences.getInt("intensity", 28))
        set(value) {
            preferences.edit().putString("design", value.design.name).putString("position", value.position.name)
                .putInt("intensity", value.boundedIntensity).apply()
        }

    fun isActive(gateway: HomeWallpaperGateway): Boolean = appliedId.takeIf { it > 0 }?.let { id ->
        runCatching { gateway.currentId() == id }.getOrDefault(false)
    } ?: false
}

internal class KosherWallpaperInstaller(private val gateway: HomeWallpaperGateway,
    private val state: KosherWallpaperState) {
    fun apply(bitmap: Bitmap) {
        if (!gateway.supported()) throw IOException("WALLPAPER_UNAVAILABLE")
        // Never write FLAG_LOCK, clear a wallpaper, or inspect the user's existing image.
        val id = gateway.set(bitmap, WallpaperManager.FLAG_SYSTEM)
        if (id <= 0) throw IOException("WALLPAPER_NOT_APPLIED")
        state.appliedId = id
    }
}

internal fun wallpaperChooserIntent() = Intent(Intent.ACTION_SET_WALLPAPER)

class KosherWallpaperPreview @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var backgroundImage: Bitmap? = null
        set(value) { field = value; invalidate() }
    internal var options = KosherWallpaperOptions()
        set(value) { field = value; invalidate() }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        // Fit the actual display aspect ratio inside the preview instead of stretching
        // a tall wallpaper into a wide settings card.
        val display = resources.displayMetrics
        val displayWidth = display.widthPixels.coerceAtLeast(1)
        val displayHeight = display.heightPixels.coerceAtLeast(1)
        val scale = min(width.toFloat() / displayWidth, height.toFloat() / displayHeight)
        val save = canvas.save()
        canvas.translate((width - displayWidth * scale) / 2f, (height - displayHeight * scale) / 2f)
        canvas.scale(scale, scale)
        canvas.clipRect(0, 0, displayWidth, displayHeight)
        KosherWallpaper.draw(context, canvas, displayWidth, displayHeight, backgroundImage, options)
        canvas.restoreToCount(save)
    }
}
