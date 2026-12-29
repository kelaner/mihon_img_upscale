package eu.kanade.tachiyomi.ui.follow

import android.content.Context
import android.util.AtomicFile
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Request
import tachiyomi.domain.manga.model.Manga
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

internal class FollowCache(context: Context) {
    private val directory = File(context.filesDir, "follow-cache")
    private val mutex = Mutex()

    suspend fun read(sourceId: Long, name: String): List<Manga>? = mutex.withLock {
        withContext(Dispatchers.IO) {
            runCatching { Json.decodeFromString<List<Manga>>(AtomicFile(resultFile(sourceId, name)).openRead().bufferedReader().use { it.readText() }) }.getOrNull()
        }
    }

    suspend fun write(source: Source, name: String, manga: List<Manga>): List<Manga> = mutex.withLock {
        withContext(Dispatchers.IO) {
            val folder = File(directory, source.id.toString())
            folder.mkdirs()
            val items = manga.map { item ->
                coroutineContext.ensureActive()
                val url = item.thumbnailUrl
                val httpSource = source as? HttpSource
                if (url == null || httpSource == null || !url.startsWith("http")) {
                    item
                } else {
                    val image = File(folder, "${hash(url)}.cover")
                    try {
                        if (!image.exists()) {
                            val request = Request.Builder().url(url).headers(httpSource.headers).build()
                            httpSource.client.newCall(request).await().use { response ->
                                check(response.isSuccessful)
                                val bytes = response.body.bytes()
                                coroutineContext.ensureActive()
                                val atomicImage = AtomicFile(image)
                                val output = atomicImage.startWrite()
                                try {
                                    output.write(bytes)
                                    coroutineContext.ensureActive()
                                    atomicImage.finishWrite(output)
                                } catch (e: Exception) {
                                    atomicImage.failWrite(output)
                                    throw e
                                }
                            }
                        }
                        item.copy(thumbnailUrl = "file://${image.absolutePath}")
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        item
                    }
                }
            }
            coroutineContext.ensureActive()
            val file = AtomicFile(resultFile(source.id, name))
            val output = file.startWrite()
            try {
                output.write(Json.encodeToString(items).toByteArray(Charsets.UTF_8))
                file.finishWrite(output)
            } catch (e: Exception) {
                file.failWrite(output)
                throw e
            }
            items
        }
    }

    suspend fun clear() = mutex.withLock {
        withContext(Dispatchers.IO) { directory.deleteRecursively() }
    }

    private fun resultFile(sourceId: Long, name: String) = File(File(directory, sourceId.toString()), "${hash(name)}.json")

    private fun hash(value: String): String = MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
