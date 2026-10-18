package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.Source
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR

class DownloadCleanupServiceTest {
    private val context = mockk<Context>()
    private val storage = mockk<StorageManager>()
    private val sources = mockk<SourceManager>()
    private val repository = mockk<MangaRepository>()
    private val manager = mockk<DownloadManager>()
    private val cache = mockk<DownloadCache>(relaxed = true)
    private val categories = mockk<GetCategories>()
    private val source = mockk<Source>()
    private val queue = MutableStateFlow<List<Download>>(emptyList())
    private val uploads = MutableStateFlow<List<Download>>(emptyList())
    private var favorites = emptyList<Manga>()
    private var nextId = 0
    private val root = directory("downloads")
    private val service = DownloadCleanupService(context, storage, sources, repository, manager, cache, categories)

    @BeforeEach
    fun setUp() {
        mockkStatic("tachiyomi.core.common.i18n.LocalizeKt")
        every { context.stringResource(MR.strings.label_default) } returns "Default"
        every { storage.getDownloadsDirectory() } returns root.file
        every { manager.queueState } returns queue
        every { manager.uploadQueueState } returns uploads
        every { source.toString() } returns "Known source"
        coEvery { sources.getAll() } returns listOf(source)
        coEvery { sources.getStubSources() } returns emptyList()
        coEvery { sources.getOrStub(any()) } returns source
        coEvery { repository.getFavorites() } answers { favorites }
        coEvery { categories.await() } returns listOf(Category(1, "Shelf", 0, 0))
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic("tachiyomi.core.common.i18n.LocalizeKt")
    }

    @Test
    fun `previews orphan folders in both layouts and deletes only the selected folder`() = runTest {
        val legacy = directory("Known source", root)
        val first = directory("Orphan", legacy)
        val category = directory("Shelf", root)
        val categorized = directory("Known source", category)
        val second = directory("Another orphan", categorized)
        val unknown = directory("Unknown source", root)
        directory("Not a candidate", unknown)

        val candidates = service.scan()

        assertEquals(
            listOf("Known source/Orphan", "Shelf/Known source/Another orphan"),
            candidates.map { it.relativePath },
        )
        assertEquals(candidates.map { it.id }, service.scan().map { it.id })
        assertEquals(DownloadCleanupService.Result(1, 0, 0), service.delete(listOf(candidates.first())))
        verify(exactly = 1) { first.file.delete() }
        verify(exactly = 0) { second.file.delete() }
        verify(exactly = 0) { legacy.file.delete() }
        verify(exactly = 0) { categorized.file.delete() }
        verify(exactly = 0) { category.file.delete() }
        verify(exactly = 1) { cache.invalidateCache() }
    }

    @Test
    fun `library protection covers unicode historical encoding and case collisions`() = runTest {
        val sourceDir = directory("Known source", root)
        directory("书", sourceDir)
        directory("E4B9A6", sourceDir)
        directory("book", sourceDir)
        directory("Orphan", sourceDir)
        favorites = listOf(manga("书"), manga("BOOK"))

        assertEquals(listOf("Orphan"), service.scan().map { it.title })
    }

    @Test
    fun `a manga added to library after preview is skipped`() = runTest {
        val dir = directory("Orphan", directory("Known source", root))
        val candidates = service.scan()
        favorites = listOf(manga("ORPHAN"))

        assertEquals(DownloadCleanupService.Result(0, 0, 1), service.delete(candidates))
        verify(exactly = 0) { dir.file.delete() }
    }

    @Test
    fun `a changed download root invalidates the selection`() = runTest {
        val dir = directory("Orphan", directory("Known source", root))
        val candidates = service.scan()
        every { storage.getDownloadsDirectory() } returns directory("other downloads").file

        assertEquals(DownloadCleanupService.Result(0, 0, 1), service.delete(candidates))
        verify(exactly = 0) { dir.file.delete() }
        verify(exactly = 1) { cache.invalidateCache() }
    }

    @Test
    fun `new download and upload queue entries protect selected directories`() = runTest {
        val sourceDir = directory("Known source", root)
        val downloading = directory("Download", sourceDir)
        val uploading = directory("Upload", sourceDir)
        val candidates = service.scan()
        val download = mockk<Download>()
        val upload = mockk<Download>()
        every { download.manga } returns manga("DOWNLOAD")
        every { upload.manga } returns manga("Upload")
        queue.value = listOf(download)
        uploads.value = listOf(upload)

        assertEquals(DownloadCleanupService.Result(0, 0, 2), service.delete(candidates))
        verify(exactly = 0) { downloading.file.delete() }
        verify(exactly = 0) { uploading.file.delete() }
    }

    @Test
    fun `false return exception and a directory remaining after deletion are failures`() = runTest {
        val sourceDir = directory("Known source", root)
        val refused = directory("Refused", sourceDir)
        val throws = directory("Throws", sourceDir)
        val remains = directory("Remains", sourceDir)
        every { refused.file.delete() } returns false
        every { throws.file.delete() } throws SecurityException("Permission lost")
        every { remains.file.delete() } returns true

        assertEquals(DownloadCleanupService.Result(0, 3, 0), service.delete(service.scan()))
        verify(exactly = 1) { cache.invalidateCache() }
    }

    @Test
    fun `source category collisions and unknown layouts are not manga candidates`() = runTest {
        coEvery { categories.await() } returns listOf(Category(1, "Known source", 0, 0))
        val ambiguous = directory("Known source", root)
        directory("Manga or source", ambiguous)
        val unknown = directory("Unknown root", root)
        val misleadingSource = directory("Known source", unknown)
        directory("Chapter must survive", misleadingSource)

        assertEquals(emptyList<DownloadCleanupService.Candidate>(), service.scan())
    }

    @Test
    fun `cancellation from storage propagates and invalidates the cache`() = runTest {
        val dir = directory("Orphan", directory("Known source", root))
        val candidates = service.scan()
        every { dir.file.delete() } throws CancellationException("Cancelled")

        assertThrows(CancellationException::class.java) {
            kotlinx.coroutines.runBlocking { service.delete(candidates) }
        }
        verify(exactly = 1) { cache.invalidateCache() }
    }

    @Test
    fun `cyclic trees are skipped and unreadable trees count as failures`() = runTest {
        val sourceDir = directory("Known source", root)
        val cyclic = directory("Cyclic", sourceDir)
        cyclic.children.add(cyclic.file)
        val unreadable = directory("Unreadable", sourceDir)
        every { unreadable.file.listFiles() } returns null

        assertEquals(DownloadCleanupService.Result(0, 1, 1), service.delete(service.scan()))
        verify(exactly = 0) { cyclic.file.delete() }
        verify(exactly = 0) { unreadable.file.delete() }
    }

    @Test
    fun `replaced directory at the same path is not authorized by an old preview`() = runTest {
        val sourceDir = directory("Known source", root)
        val original = directory("Orphan", sourceDir)
        val candidates = service.scan()
        sourceDir.children.remove(original.file)
        val replacement = directory("Orphan", sourceDir)

        assertEquals(DownloadCleanupService.Result(0, 0, 1), service.delete(candidates))
        verify(exactly = 0) { original.file.delete() }
        verify(exactly = 0) { replacement.file.delete() }
    }

    @Test
    fun `unavailable or invalid download root is an error rather than an empty scan`() = runTest {
        every { storage.getDownloadsDirectory() } returns null
        assertThrows(java.io.IOException::class.java) { kotlinx.coroutines.runBlocking { service.scan() } }
        every { storage.getDownloadsDirectory() } returns root.file
        every { root.file.isDirectory } returns false
        assertThrows(java.io.IOException::class.java) { kotlinx.coroutines.runBlocking { service.scan() } }
    }

    private fun manga(title: String) = Manga.create().copy(id = 1, title = title, source = 1)

    private class Directory(val file: UniFile, val children: MutableList<UniFile>)

    private fun directory(name: String, parent: Directory? = null): Directory {
        val file = mockk<UniFile>()
        val uri = mockk<Uri>()
        val children = mutableListOf<UniFile>()
        var exists = true
        val id = nextId++
        every { uri.scheme } returns "content"
        every { uri.toString() } returns "content://downloads/$id"
        every { file.uri } returns uri
        every { file.name } returns name
        every { file.isDirectory } returns true
        every { file.exists() } answers { exists }
        every { file.listFiles() } answers { children.toTypedArray() }
        every { file.delete() } answers {
            exists = false
            true
        }
        parent?.children?.add(file)
        return Directory(file, children)
    }
}
