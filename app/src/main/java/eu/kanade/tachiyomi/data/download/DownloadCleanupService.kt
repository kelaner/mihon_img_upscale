package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import java.io.File
import java.io.IOException
import kotlin.coroutines.coroutineContext

/**
 * Previews physical manga directories, including ones with no remaining database record.
 * Unknown sources/categories and ambiguous directory roles are deliberately left untouched.
 */
@Inject
@SingleIn(AppScope::class)
class DownloadCleanupService(
    private val context: Context,
    private val storageManager: StorageManager,
    private val sourceManager: SourceManager,
    private val mangaRepository: MangaRepository,
    private val downloadManager: DownloadManager,
    private val cache: DownloadCache,
    private val getCategories: GetCategories,
) {
    class Candidate internal constructor(
        val id: String,
        val title: String,
        val relativePath: String,
        val uri: Uri,
        internal val rootUri: Uri,
    )

    data class Result(val deleted: Int, val failed: Int, val skipped: Int)

    private val deleteMutex = Mutex()

    suspend fun scan(): List<Candidate> = withContext(Dispatchers.IO) {
        val root = storageManager.getDownloadsDirectory() ?: throw IOException("Download directory is unavailable")
        discover(root)
    }

    /**
     * Re-discovers the selected directories instead of trusting a saved path or resolving an arbitrary URI.
     * Only the exact directory previewed is removed; no parent/source/category directory is deleted.
     * Cancellation propagates, including when it happens after some directories have been removed.
     */
    suspend fun delete(candidates: List<Candidate>): Result = withContext(Dispatchers.IO) {
        deleteMutex.withLock {
            try {
                deleteSelected(candidates)
            } finally {
                cache.invalidateCache()
            }
        }
    }

    private suspend fun deleteSelected(candidates: List<Candidate>): Result {
        var deleted = 0
        var failed = 0
        var skipped = 0
        val root = storageManager.getDownloadsDirectory()
        if (root == null || candidates.none { it.rootUri == root.uri }) {
            return Result(0, 0, candidates.size)
        }
        val current = discover(root).associateBy { it.id }
        val seen = mutableSetOf<String>()
        for (candidate in candidates) {
            coroutineContext.ensureActive()
            try {
                val located = current[candidate.id]
                if (!seen.add(candidate.id) || candidate.rootUri != root.uri ||
                    storageManager.getDownloadsDirectory()?.uri != root.uri || located == null ||
                    located.uri != candidate.uri || located.relativePath != candidate.relativePath ||
                    located.title != candidate.title
                ) {
                    skipped++
                    continue
                }

                // Re-read the entire library immediately before each deletion. Protect both historical filename
                // settings and case collisions, even across sources: extra retention is safer than losing a book.
                val protectedNames = libraryNames()
                val directory = resolveDirectory(root, candidate.relativePath)
                if (protectedNames.containsName(candidate.title) || queueNames().containsName(candidate.title) ||
                    storageManager.getDownloadsDirectory()?.uri != root.uri || directory == null ||
                    directory.uri != candidate.uri ||
                    !directory.exists() || !directory.isDirectory || !hasSafeTree(directory, root.uri)
                ) {
                    skipped++
                    continue
                }
                // Tree validation can take time on SAF. Check the mutable guards again after it completes.
                if (libraryNames().containsName(candidate.title) ||
                    resolveDirectory(root, candidate.relativePath)?.uri != candidate.uri ||
                    queueNames().containsName(candidate.title) ||
                    storageManager.getDownloadsDirectory()?.uri != root.uri ||
                    !hasSafeFilePath(directory)
                ) {
                    skipped++
                    continue
                }
                coroutineContext.ensureActive()
                // UniFile may return false without throwing, or a provider may report success while the directory
                // remains. Neither is a successful cleanup. Never turn a real storage error into success.
                val removed = directory.delete()
                if (removed && !directory.exists()) deleted++ else failed++
                coroutineContext.ensureActive()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed++
            }
        }
        return Result(deleted, failed, skipped)
    }

    private suspend fun discover(root: UniFile): List<Candidate> {
        if (!root.isDirectory || !hasSafeFilePath(root)) throw IOException("Invalid download directory")
        val favorites = mangaRepository.getFavorites()
        val protectedNames = nameSet(favorites.flatMap { filenameVariants(it.title) })
        val sources = sourceManager.getAll() + sourceManager.getStubSources() +
            favorites.map { it.source }.distinct().map { sourceManager.getOrStub(it) }
        val sourceNames = nameSet(sources.flatMap { filenameVariants(it.toString()) })
        val categoryNames = nameSet(
            (getCategories.await().map { it.name } + context.stringResource(MR.strings.label_default))
                .flatMap(::filenameVariants),
        )
        val queuedNames = queueNames()
        val result = mutableListOf<Candidate>()
        val rootChildren = childDirectories(root)
        val containers = mutableSetOf(root.uri)
        val sourceDirectories = mutableListOf<Pair<List<String>, UniFile>>()
        for (child in rootChildren) {
            coroutineContext.ensureActive()
            val name = child.name ?: continue
            val isSource = sourceNames.containsName(name)
            val isCategory = categoryNames.containsName(name)
            // For a root named both a source and a category, either depth could be a source, manga, or chapter.
            // Do not descend at all: a name match alone cannot resolve this ambiguity safely.
            if (isSource && isCategory) {
                containers.add(child.uri)
                continue
            }
            if (isSource) {
                containers.add(child.uri)
                sourceDirectories.add(listOf(name) to child)
            } else if (isCategory) {
                containers.add(child.uri)
                childDirectories(child).forEach { sourceDir ->
                    val sourceName = sourceDir.name ?: return@forEach
                    if (sourceNames.containsName(sourceName)) {
                        containers.add(sourceDir.uri)
                        sourceDirectories.add(listOf(name, sourceName) to sourceDir)
                    }
                }
            }
        }
        for ((path, sourceDir) in sourceDirectories) {
            coroutineContext.ensureActive()
            for (mangaDir in childDirectories(sourceDir)) {
                val title = mangaDir.name ?: continue
                // A source-named child may itself be a source in a mixed/colliding layout. Preserve it.
                if (mangaDir.uri in containers || sourceNames.containsName(title) ||
                    protectedNames.containsName(title) || queuedNames.containsName(title)
                ) {
                    continue
                }
                val relativePath = (path + title).joinToString("/")
                result.add(
                    Candidate(
                        id = "${root.uri}\n${mangaDir.uri}",
                        title = title,
                        relativePath = relativePath,
                        uri = mangaDir.uri,
                        rootUri = root.uri,
                    ),
                )
            }
        }
        // A provider exposing one URI in multiple roles/paths is ambiguous; do not delete through an alias.
        return result.groupBy { it.uri }
            .values.filter { it.size == 1 }.map { it.single() }
            .sortedBy { it.relativePath }
    }

    private suspend fun libraryNames(): Set<String> = nameSet(
        mangaRepository.getFavorites().flatMap { filenameVariants(it.title) },
    )

    private fun queueNames(): Set<String> = nameSet(
        (downloadManager.queueState.value + downloadManager.uploadQueueState.value)
            .flatMap { filenameVariants(it.manga.title) },
    )

    private fun filenameVariants(value: String): List<String> = listOf(
        DiskUtil.buildValidFilename(value, disallowNonAscii = false),
        DiskUtil.buildValidFilename(value, disallowNonAscii = true),
    )

    private fun nameSet(names: List<String>): Set<String> = names.toCollection(
        sortedSetOf(String.CASE_INSENSITIVE_ORDER),
    )

    private fun Set<String>.containsName(name: String): Boolean = name in this

    private suspend fun childDirectories(parent: UniFile): List<UniFile> {
        coroutineContext.ensureActive()
        val children = parent.listFiles() ?: throw IOException("Unable to list download directory: ${parent.uri}")
        return children.filter { child ->
            val name = child.name
            child.isDirectory && name != null && name.isNotBlank() && name != "." && name != ".." &&
                '/' !in name && '\\' !in name && child.uri != parent.uri && hasSafeFilePath(child)
        }
    }

    private suspend fun resolveDirectory(root: UniFile, relativePath: String): UniFile? {
        var directory = root
        for (name in relativePath.split('/')) {
            directory = childDirectories(directory).singleOrNull { it.name == name } ?: return null
        }
        return directory
    }

    private suspend fun hasSafeTree(directory: UniFile, rootUri: Uri): Boolean {
        val pending = ArrayDeque<UniFile>()
        val seen = mutableSetOf(rootUri)
        pending.add(directory)
        while (pending.isNotEmpty()) {
            coroutineContext.ensureActive()
            val next = pending.removeFirst()
            if (!seen.add(next.uri) || !hasSafeFilePath(next)) return false
            if (next.isDirectory) {
                val children = next.listFiles()
                    ?: throw IOException("Unable to inspect download directory: ${next.uri}")
                pending.addAll(children)
            }
        }
        return true
    }

    /** UniFile's file backend can follow symlinks during recursive deletion. Never traverse one. */
    private fun hasSafeFilePath(directory: UniFile): Boolean {
        if (directory.uri.scheme != "file") return directory.uri.scheme == "content"
        val path = directory.uri.path ?: return false
        val file = File(path).absoluteFile
        return file == file.canonicalFile
    }
}
