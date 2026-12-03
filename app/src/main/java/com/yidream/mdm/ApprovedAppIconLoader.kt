package com.yidream.mdm

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Only public app artwork URLs are accepted. Account and device tokens never enter this loader. */
internal object AppIconUrl {
    fun approved(value: String?): String? {
        if (value == null || value.length !in 1..2048 || value.any { it.isWhitespace() } || '%' in value) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port != -1 ||
            uri.rawQuery != null || uri.rawFragment != null || uri.rawAuthority != uri.host) return null
        val path = uri.rawPath ?: return null
        val allowed = when (uri.host) {
            "play-lh.googleusercontent.com", "lh3.googleusercontent.com" ->
                path.matches(Regex("^/[A-Za-z0-9_-]+(?:/[A-Za-z0-9_-]+)*(?:=[A-Za-z0-9_-]+)?$"))
            "yidreamkosher.github.io" -> path.matches(Regex(
                "^/YiDream-Suite/assets/app-icons/[a-z0-9][a-z0-9_-]{0,119}\\.(?:png|webp|jpg|jpeg)$"))
            else -> false
        }
        return value.takeIf { allowed }
    }

    fun fromCatalog(app: JSONObject): String? = (app.opt("icon_url") as? String)?.let(::approved)
}

internal interface AppIconBitmapSource { suspend fun load(url: String): Bitmap? }

internal class AppIconResponse(
    val status: Int, val contentType: String?, val length: Long = -1,
    val location: String? = null, val body: InputStream = ByteArrayInputStream(byteArrayOf()),
    private val disconnect: () -> Unit = {}
) : Closeable {
    override fun close() { try { body.close() } finally { disconnect() } }
}

internal fun interface AppIconTransport { fun open(url: URL): AppIconResponse }

private object PublicAppIconTransport : AppIconTransport {
    override fun open(url: URL): AppIconResponse {
        val connection = url.openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.setRequestProperty("Accept", "image/png,image/jpeg,image/webp")
            val status = connection.responseCode
            return AppIconResponse(status, connection.contentType, connection.contentLengthLong,
                connection.getHeaderField("Location"),
                if (status == 200) connection.inputStream else ByteArrayInputStream(byteArrayOf()),
                connection::disconnect)
        } catch (error: Exception) {
            connection.disconnect()
            throw error
        }
    }
}

/** Small, expiring caches keep offline artwork available without retaining private catalogue data. */
internal class ApprovedAppIconLoader(
    context: Context,
    private val transport: AppIconTransport = PublicAppIconTransport,
    private val clock: () -> Long = System::currentTimeMillis,
    memoryBytes: Int = 2 * 1024 * 1024,
    private val diskBytes: Long = 4L * 1024 * 1024,
    private val directory: File = File(context.applicationContext.cacheDir, "approved_app_icons_v1")
) : AppIconBitmapSource {
    private data class Cached(val bitmap: Bitmap, val time: Long)
    private val memory = object : LruCache<String, Cached>(memoryBytes) {
        override fun sizeOf(key: String, value: Cached) = value.bitmap.allocationByteCount
    }

    override suspend fun load(url: String): Bitmap? = withContext(Dispatchers.IO) {
        val approved = AppIconUrl.approved(url) ?: return@withContext null
        currentCoroutineContext().ensureActive()
        val key = MessageDigest.getInstance("SHA-256").digest(approved.toByteArray())
            .joinToString("") { "%02x".format(it) }
        memory.get(key)?.takeIf { fresh(it.time) }?.let { return@withContext it.bitmap }
        memory.remove(key)
        try {
            cachedBytes(key)?.let { bytes ->
                decode(bytes, mime(bytes))?.let { bitmap ->
                    currentCoroutineContext().ensureActive()
                    memory.put(key, Cached(bitmap, clock()))
                    return@withContext bitmap
                }
            }
            REQUESTS.withPermit {
                currentCoroutineContext().ensureActive()
                // A parallel row may already have completed the same public image.
                memory.get(key)?.takeIf { fresh(it.time) }?.let { return@withPermit it.bitmap }
                val bytes = download(approved) ?: return@withPermit null
                val bitmap = decode(bytes.first, bytes.second) ?: return@withPermit null
                currentCoroutineContext().ensureActive()
                storeBytes(key, bytes.first)
                currentCoroutineContext().ensureActive()
                memory.put(key, Cached(bitmap, clock()))
                bitmap
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun fresh(time: Long): Boolean = clock() - time in 0..CACHE_AGE

    private fun cachedBytes(key: String): ByteArray? = synchronized(DISK_LOCK) {
        val file = File(directory, "$key.img")
        if (!file.isFile) return@synchronized null
        if (!fresh(file.lastModified()) || file.length() !in 1..MAX_BYTES.toLong()) {
            file.delete(); return@synchronized null
        }
        file.inputStream().use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val size = input.read(buffer)
                if (size < 0) break
                if (output.size() + size > MAX_BYTES) return@synchronized null
                output.write(buffer, 0, size)
            }
            output.toByteArray()
        }
    }

    private fun storeBytes(key: String, bytes: ByteArray) = synchronized(DISK_LOCK) {
        if (diskBytes <= 0) return@synchronized
        // Caching is optional: read-only/full storage must not suppress a valid icon.
        runCatching {
            if (!directory.isDirectory && !directory.mkdirs()) return@runCatching
            val temp = File.createTempFile("icon_", ".tmp", directory)
            try {
                temp.writeBytes(bytes)
                Files.move(temp.toPath(), File(directory, "$key.img").toPath(), StandardCopyOption.REPLACE_EXISTING)
                File(directory, "$key.img").setLastModified(clock())
            } finally { temp.delete() }
            var files = directory.listFiles()?.filter { it.name.matches(Regex("[a-f0-9]{64}\\.img")) }
                ?.sortedBy { it.lastModified() }.orEmpty()
            files.filterNot { fresh(it.lastModified()) }.forEach { it.delete() }
            files = files.filter { it.exists() }
            var total = files.sumOf { it.length() }
            var count = files.size
            for (file in files) {
                if (total <= diskBytes && count <= 64) break
                val length = file.length()
                if (file.delete()) { total -= length; count-- }
            }
        }
    }

    private suspend fun download(initial: String): Pair<ByteArray, String>? {
        var address = initial
        repeat(3) { hop ->
            currentCoroutineContext().ensureActive()
            val approved = AppIconUrl.approved(address) ?: return null
            transport.open(URL(approved)).use { response ->
                if (response.status in 300..399) {
                    if (hop == 2) return null
                    address = URL(URL(approved), response.location ?: return null).toExternalForm()
                } else {
                    if (response.status != 200 || response.length > MAX_BYTES) return null
                    val type = response.contentType?.substringBefore(';')?.trim()?.lowercase()
                        ?.takeIf { it in setOf("image/png", "image/jpeg", "image/webp") } ?: return null
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(8192)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val size = response.body.read(buffer)
                        if (size < 0) break
                        if (output.size() + size > MAX_BYTES) return null
                        output.write(buffer, 0, size)
                    }
                    currentCoroutineContext().ensureActive()
                    val data = output.toByteArray()
                    if (mime(data) != type) return null
                    return data to type
                }
            }
        }
        return null
    }

    private fun decode(bytes: ByteArray, type: String?): Bitmap? {
        if (bytes.isEmpty() || bytes.size > MAX_BYTES || type == null || mime(bytes) != type) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth !in 1..1024 || bounds.outHeight !in 1..1024 || bounds.outMimeType != type) return null
        var sample = 1
        while ((maxOf(bounds.outWidth, bounds.outHeight) + sample - 1) / sample > 192) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
            inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888; inScaled = false
        })?.takeIf { it.width <= 192 && it.height <= 192 }
    }

    private fun mime(data: ByteArray): String? = when {
        data.size >= 8 && data.take(8).toByteArray().contentEquals(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) -> "image/png"
        data.size >= 3 && data[0] == 0xff.toByte() && data[1] == 0xd8.toByte() && data[2] == 0xff.toByte() -> "image/jpeg"
        data.size >= 12 && String(data, 0, 4, Charsets.US_ASCII) == "RIFF" &&
            String(data, 8, 4, Charsets.US_ASCII) == "WEBP" -> "image/webp"
        else -> null
    }

    companion object {
        internal const val MAX_BYTES = 512 * 1024
        internal const val CACHE_AGE = 7L * 24 * 60 * 60 * 1000
        private val DISK_LOCK = Any()
        private val REQUESTS = Semaphore(2)
        @Volatile private var shared: ApprovedAppIconLoader? = null
        fun shared(context: Context): ApprovedAppIconLoader = shared ?: synchronized(this) {
            shared ?: ApprovedAppIconLoader(context.applicationContext).also { shared = it }
        }
    }
}
