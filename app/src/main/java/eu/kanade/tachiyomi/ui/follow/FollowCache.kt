package eu.kanade.tachiyomi.ui.follow

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Request
import tachiyomi.domain.manga.model.Manga
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

internal class FollowCache(context: Context) {
    private val directory = File(context.filesDir, "follow-cache")
    private val mutex = Mutex()
    private val imagePermits = Semaphore(5)
    private val generation = AtomicLong()

    suspend fun read(sourceId: Long, name: String): List<Manga>? = mutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching { Json.decodeFromString<List<Manga>>(AtomicFile(resultFile(sourceId, name)).openRead().bufferedReader().use { it.readText() }) }.getOrNull()
        }
    }

    suspend fun write(source: Source, name: String, manga: List<Manga>, coverCount: Int): List<Manga> {
        val writeGeneration = generation.get()
        return withContext(Dispatchers.IO) {
            val folder = File(directory, source.id.toString())
            val httpSource = source as? HttpSource
            val items = coroutineScope {
                manga.take(coverCount.coerceAtLeast(0)).map { item ->
                    async {
                        val url = item.thumbnailUrl
                        if (url == null || httpSource == null || !url.startsWith("http")) return@async item
                        val image = File(folder, "${hash(url)}.cover")
                        try {
                            imagePermits.withPermit {
                                val exists = mutex.withLock { generation.get() == writeGeneration && image.exists() }
                                if (!exists && generation.get() == writeGeneration) {
                                    val request = Request.Builder().url(url).headers(httpSource.headers).build()
                                    val bytes = httpSource.client.newCall(request).await().use { response ->
                                        check(response.isSuccessful)
                                        check(response.body.contentLength() <= MAX_IMAGE_BYTES)
                                        readImage(response.body.byteStream())
                                    }
                                    val thumbnail = makeThumbnail(bytes)
                                    coroutineContext.ensureActive()
                                    mutex.withLock {
                                        coroutineContext.ensureActive()
                                        if (generation.get() == writeGeneration && !image.exists()) {
                                            folder.mkdirs()
                                            val atomicImage = AtomicFile(image)
                                            val output = atomicImage.startWrite()
                                            try {
                                                output.write(thumbnail)
                                                coroutineContext.ensureActive()
                                                atomicImage.finishWrite(output)
                                            } catch (e: Exception) {
                                                atomicImage.failWrite(output)
                                                throw e
                                            }
                                        }
                                    }
                                }
                                mutex.withLock {
                                    if (generation.get() == writeGeneration && image.exists()) {
                                        item.copy(thumbnailUrl = "file://${image.absolutePath}")
                                    } else {
                                        item
                                    }
                                }
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            item
                        }
                    }
                }.awaitAll() + manga.drop(coverCount.coerceAtLeast(0))
            }
            mutex.withLock {
                coroutineContext.ensureActive()
                if (generation.get() != writeGeneration) return@withLock manga
                folder.mkdirs()
                val file = AtomicFile(resultFile(source.id, name))
                val output = file.startWrite()
                try {
                    output.write(Json.encodeToString(items).toByteArray(Charsets.UTF_8))
                    coroutineContext.ensureActive()
                    file.finishWrite(output)
                } catch (e: Exception) {
                    file.failWrite(output)
                    throw e
                }
                items
            }
        }
    }

    suspend fun clear() = mutex.withLock {
        generation.incrementAndGet()
        withContext(Dispatchers.IO) { directory.deleteRecursively() }
    }

    private suspend fun readImage(input: InputStream): ByteArray {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            coroutineContext.ensureActive()
            val count = input.read(buffer)
            if (count == -1) break
            check(output.size() + count <= MAX_IMAGE_BYTES)
            output.write(buffer, 0, count)
        }
        return output.toByteArray()
    }

    private fun makeThumbnail(bytes: ByteArray): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        check(bounds.outWidth > 0 && bounds.outHeight > 0)
        var sampleSize = 1
        val longest = maxOf(bounds.outWidth, bounds.outHeight)
        while (longest / sampleSize > THUMBNAIL_SIZE * 2 && sampleSize <= Int.MAX_VALUE / 2) {
            sampleSize *= 2
        }
        val options = BitmapFactory.Options().apply { inSampleSize = sampleSize }
        val bitmap = checkNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options))
        var scaled: Bitmap? = null
        try {
            val size = maxOf(bitmap.width, bitmap.height)
            val thumbnail = if (size > THUMBNAIL_SIZE) {
                val width = (bitmap.width.toLong() * THUMBNAIL_SIZE / size).toInt().coerceAtLeast(1)
                val height = (bitmap.height.toLong() * THUMBNAIL_SIZE / size).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bitmap, width, height, true).also { scaled = it }
            } else {
                bitmap
            }
            val output = ByteArrayOutputStream()
            val format = if (thumbnail.hasAlpha()) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG
            check(thumbnail.compress(format, 85, output))
            return output.toByteArray()
        } finally {
            if (scaled !== bitmap) scaled?.recycle()
            bitmap.recycle()
        }
    }

    private fun resultFile(sourceId: Long, name: String) = File(File(directory, sourceId.toString()), "${hash(name)}.json")

    private companion object {
        const val MAX_IMAGE_BYTES = 10 * 1024 * 1024
        const val THUMBNAIL_SIZE = 512
    }

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
