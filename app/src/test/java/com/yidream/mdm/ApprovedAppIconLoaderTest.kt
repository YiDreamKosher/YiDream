package com.yidream.mdm

import android.graphics.Bitmap
import android.graphics.Color
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ApprovedAppIconLoaderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val directory get() = File(app.cacheDir, "icon_loader_test")
    private var now = 1_000_000L
    private val base = "https://play-lh.googleusercontent.com/"

    @Before fun prepare() { directory.deleteRecursively() }
    @After fun clean() { directory.deleteRecursively() }

    private fun bitmapBytes(size: Int = 8, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG,
                            height: Int = size, noise: Boolean = true): ByteArray {
        val random = Random(size.toLong())
        val bitmap = Bitmap.createBitmap(size, height, Bitmap.Config.ARGB_8888)
        if (noise) for (y in 0 until height) for (x in 0 until size) bitmap.setPixel(x, y, Color.rgb(random.nextInt(256), random.nextInt(256), random.nextInt(256)))
        else bitmap.eraseColor(Color.BLUE)
        return ByteArrayOutputStream().also { assertTrue(bitmap.compress(format, 100, it)); bitmap.recycle() }.toByteArray()
    }

    private fun response(bytes: ByteArray, type: String = "image/png") =
        AppIconResponse(200, type, bytes.size.toLong(), body = ByteArrayInputStream(bytes))

    @Test fun optionalMetadataAndOnlyTheApprovedPublicHostsAreAccepted() {
        listOf(base + "real_icon=s180-rw", "https://lh3.googleusercontent.com/a/b-c_2",
            "https://yidreamkosher.github.io/YiDream-Suite/assets/app-icons/yuni-debug.png").forEach {
            assertEquals(it, AppIconUrl.approved(it))
        }
        listOf("http://play-lh.googleusercontent.com/icon", "https://play-lh.googleusercontent.com.evil.invalid/icon",
            "https://user@play-lh.googleusercontent.com/icon", base + "icon?token=secret", base + "icon#fragment",
            "https://play-lh.googleusercontent.com:443/icon", base + "%2e%2e/icon", base + "../icon",
            "https://yidreamkosher.github.io/YiDream-Suite/assets/app-icons/../icon.png",
            "https://yidreamkosher.github.io/YiDream-Suite/assets/app-icons/_bad.png",
            "https://yidreamkosher.github.io/YiDream-Suite/assets/app-icons/-bad.png",
            "https://yidreamkosher.github.io/other/icon.png", base + "x".repeat(2050)).forEach {
            assertNull(it, AppIconUrl.approved(it))
        }
        assertNull(AppIconUrl.fromCatalog(JSONObject()))
        assertNull(AppIconUrl.fromCatalog(JSONObject().put("icon_url", JSONObject.NULL)))
        assertNull(AppIconUrl.fromCatalog(JSONObject().put("icon_url", 123)))
    }

    @Test fun redirectsAreValidatedBeforeTheNextConnectionAndCannotLoop() = runBlocking {
        val png = bitmapBytes()
        val opened = mutableListOf<String>()
        val source = ApprovedAppIconLoader(app, AppIconTransport { url ->
            opened += url.toString()
            if (opened.size == 1) AppIconResponse(302, null, location = "/final") else response(png)
        }, directory = directory)
        assertNotNull(source.load(base + "initial"))
        assertEquals(listOf(base + "initial", base + "final"), opened)
        opened.clear()
        val unsafe = ApprovedAppIconLoader(app, AppIconTransport { url ->
            opened += url.toString(); AppIconResponse(302, null, location = "https://evil.invalid/icon.png")
        }, directory = File(directory, "unsafe"))
        assertNull(unsafe.load(base + "unsafe"))
        assertEquals(1, opened.size)
        opened.clear()
        val looping = ApprovedAppIconLoader(app, AppIconTransport { url ->
            opened += url.toString(); AppIconResponse(302, null, location = "/loop")
        }, directory = File(directory, "looping"))
        assertNull(looping.load(base + "loop"))
        assertEquals(3, opened.size)
    }

    @Test fun contentTypeSignaturesByteLimitAndDimensionsAreEnforced() = runBlocking {
        var supplied = response(bitmapBytes(), "image/jpeg")
        val source = ApprovedAppIconLoader(app, AppIconTransport { supplied }, diskBytes = 0, directory = directory)
        assertNull(source.load(base + "wrong_type"))
        supplied = response("<svg/>".toByteArray(), "image/svg+xml")
        assertNull(source.load(base + "svg"))
        supplied = AppIconResponse(200, "image/png", ApprovedAppIconLoader.MAX_BYTES + 1L,
            body = object : InputStream() { override fun read(): Int = error("Oversize response must not be read") })
        assertNull(source.load(base + "advertised_oversize"))
        supplied = AppIconResponse(200, "image/png", -1,
            body = ByteArrayInputStream(ByteArray(ApprovedAppIconLoader.MAX_BYTES + 1)))
        assertNull(source.load(base + "stream_oversize"))
        supplied = response(bitmapBytes(1025, height = 1))
        assertNull(source.load(base + "dimension_oversize"))
        supplied = response(bitmapBytes(385, noise = false))
        val sampled = requireNotNull(source.load(base + "sampled"))
        assertTrue(sampled.width <= 192 && sampled.height <= 192)
    }

    @Test fun genuinePngJpegAndWebpDecodeWithoutASecondNetworkFetch() = runBlocking {
        @Suppress("DEPRECATION")
        val formats = listOf(Bitmap.CompressFormat.PNG to "image/png", Bitmap.CompressFormat.JPEG to "image/jpeg",
            Bitmap.CompressFormat.WEBP to "image/webp")
        for ((index, format) in formats.withIndex()) {
            val bytes = bitmapBytes(format = format.first)
            var reads = 0
            val source = ApprovedAppIconLoader(app, AppIconTransport { reads++; response(bytes, format.second) },
                directory = File(directory, "format_$index"))
            assertNotNull(source.load(base + "format_$index"))
            assertNotNull(source.load(base + "format_$index"))
            assertEquals(1, reads)
        }
    }

    @Test fun diskCacheExpiresAndEvictionUsesTheActualRemovedFileSizes() = runBlocking {
        val images = mapOf("small" to bitmapBytes(1), "medium" to bitmapBytes(8), "large" to bitmapBytes(16))
        val budget = images.getValue("medium").size + images.getValue("large").size - 1L
        var reads = 0
        val transport = AppIconTransport { url -> reads++; response(images.getValue(url.path.substring(1))) }
        val source = ApprovedAppIconLoader(app, transport, { now }, memoryBytes = 1, diskBytes = budget, directory = directory)
        for (name in images.keys) { assertNotNull(source.load(base + name)); now += 1000 }
        val files = directory.listFiles().orEmpty().filter { it.extension == "img" }
        assertTrue(files.sumOf { it.length() } <= budget)
        assertEquals(1, files.size)
        val second = ApprovedAppIconLoader(app, transport, { now }, directory = directory)
        assertNotNull(second.load(base + "large"))
        assertEquals(3, reads)
        now += ApprovedAppIconLoader.CACHE_AGE + 1
        assertNotNull(ApprovedAppIconLoader(app, transport, { now }, directory = directory).load(base + "large"))
        assertEquals(4, reads)
    }

    @Test fun cancellationPropagatesAndClosesTheResponse() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val closed = AtomicBoolean(false)
        val source = ApprovedAppIconLoader(app, AppIconTransport {
            AppIconResponse(200, "image/png", body = object : InputStream() {
                override fun read(): Int { entered.complete(Unit); release.await(2, TimeUnit.SECONDS); return -1 }
                override fun close() { closed.set(true) }
            })
        }, directory = directory)
        val task = async { source.load(base + "cancel") }
        try {
            entered.await()
            task.cancel()
            release.countDown()
            try { task.await(); fail("Cancellation must not become an ordinary image failure") }
            catch (_: CancellationException) { }
        } finally { release.countDown() }
        assertTrue(closed.get())
    }
}
