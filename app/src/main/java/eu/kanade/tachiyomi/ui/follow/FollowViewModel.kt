package eu.kanade.tachiyomi.ui.follow

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.searchSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.source.service.SourceManager
import kotlin.coroutines.coroutineContext

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class FollowViewModel(
    private val sourceManager: SourceManager,
    private val networkToLocalManga: NetworkToLocalManga,
    context: Context,
) : ViewModel() {
    private val mutableSources = MutableStateFlow<List<Source>>(emptyList())
    val sources = mutableSources.asStateFlow()
    private val mutableResults = MutableStateFlow<Map<String, SearchItemResult>>(emptyMap())
    val results = mutableResults.asStateFlow()
    private val mutableCacheChecked = MutableStateFlow<Set<String>>(emptySet())
    val cacheChecked = mutableCacheChecked.asStateFlow()
    private val cache = FollowCache(context)
    private val semaphore = Semaphore(5)
    private val jobs = mutableMapOf<String, Job>()
    private var currentSource: Long? = null
    private var visibleNames = emptyList<String>()
    private var automatic = true
    private var coverCount = 1
    private var clearing = false
    private var pendingRefresh: List<String>? = null
    private val manualJobs = mutableSetOf<String>()

    init {
        viewModelScope.launch { mutableSources.value = sourceManager.getAll().sortedBy { it.name.lowercase() } }
    }

    fun retry(sourceId: Long?, name: String, visibleNames: List<String>) {
        if (name !in visibleNames) return
        manualJobs.remove(name)
        jobs.remove(name)?.cancel()
        mutableResults.update { it - name }
        search(sourceId, visibleNames, refresh = true, automatic = automatic)
    }

    fun search(sourceId: Long?, names: List<String>, refresh: Boolean = false, automatic: Boolean = true, refreshAll: List<String>? = null) {
        visibleNames = names
        if (this.automatic && !automatic) {
            cancelJobs()
            mutableResults.update { results -> results.filterValues { it !is SearchItemResult.Loading } }
        }
        this.automatic = automatic
        if (sourceId != currentSource) {
            cancelJobs()
            pendingRefresh = null
            mutableResults.value = emptyMap()
            mutableCacheChecked.value = emptySet()
            currentSource = sourceId
        }
        if (clearing) {
            if (refreshAll != null) pendingRefresh = refreshAll
            return
        }
        val visible = names.toSet()
        jobs.keys.filterNot { it in visible || it in manualJobs }.forEach { name ->
            jobs.remove(name)?.cancel()
            mutableResults.update { if (it[name] is SearchItemResult.Loading) it - name else it }
        }
        if (sourceId == null) return
        val targets = if (refreshAll != null) names.filter { it in refreshAll } + refreshAll else names
        targets.distinct().forEach { name ->
            val forceRefresh = refresh || refreshAll != null
            if (forceRefresh) {
                manualJobs.remove(name)
                jobs.remove(name)?.cancel()
            }
            if (name in jobs) return@forEach
            val previous = mutableResults.value[name]
            if (!forceRefresh && previous != null) return@forEach
            if (refreshAll != null) manualJobs.add(name)
            jobs[name] = viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val cached = (previous as? SearchItemResult.Success)
                        ?: cache.read(sourceId, name)?.let { SearchItemResult.Success(it) }
                    if (cached != null) mutableResults.update { it + (name to cached) }
                    mutableCacheChecked.update { it + name }
                    if (!forceRefresh && (cached != null || !automatic)) {
                        if (cached != null && cached.result.take(coverCount).any { it.thumbnailUrl?.startsWith("http") == true }) {
                            val source = sourceManager.getAll().firstOrNull { it.id == sourceId }
                            if (source != null) {
                                manualJobs.add(name)
                                try {
                                    cacheResult(source, name, cached)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                }
                            }
                        }
                        return@launch
                    }
                    if (cached == null) mutableResults.update { it + (name to SearchItemResult.Loading) }
                    val source = sourceManager.getAll().firstOrNull { it.id == sourceId }
                    val result = if (source == null) {
                        SearchItemResult.Error(IllegalStateException())
                    } else {
                        semaphore.withPermit { searchSource(source, name, Dispatchers.IO) { networkToLocalManga(it) } }
                    }
                    coroutineContext.ensureActive()
                    if (result is SearchItemResult.Success && source != null) {
                        manualJobs.add(name)
                        mutableResults.update { it + (name to result) }
                        try {
                            cacheResult(source, name, result)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                        }
                    } else if (cached == null) {
                        mutableResults.update { it + (name to result) }
                    }
                } finally {
                    if (jobs[name] === coroutineContext[Job]) {
                        jobs.remove(name)
                        manualJobs.remove(name)
                    }
                }
            }
            jobs.getValue(name).start()
        }
    }

    fun setCoverCount(count: Int) {
        val previousCount = coverCount
        coverCount = count.coerceIn(1, 8)
        if (coverCount <= previousCount || clearing) return
        val source = mutableSources.value.firstOrNull { it.id == currentSource } ?: return
        mutableResults.value.forEach { (name, result) ->
            if (result !is SearchItemResult.Success || name in jobs) return@forEach
            manualJobs.add(name)
            jobs[name] = viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    cacheResult(source, name, result)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                } finally {
                    if (jobs[name] === coroutineContext[Job]) {
                        jobs.remove(name)
                        manualJobs.remove(name)
                    }
                }
            }
            jobs.getValue(name).start()
        }
    }

    private suspend fun cacheResult(source: Source, name: String, initial: SearchItemResult.Success) {
        var result = initial
        do {
            val count = coverCount
            val saved = cache.write(source, name, result.result, count)
            coroutineContext.ensureActive()
            if (jobs[name] !== coroutineContext[Job] || mutableResults.value[name] != result) return
            result = SearchItemResult.Success(saved)
            mutableResults.update { it + (name to result) }
        } while (coverCount > count)
    }

    fun pause() {
        visibleNames = emptyList()
        cancelJobs()
        mutableResults.update { results -> results.filterValues { it !is SearchItemResult.Loading } }
    }

    private fun cancelJobs() {
        val pendingJobs = jobs.values.toList()
        jobs.clear()
        manualJobs.clear()
        pendingJobs.forEach { it.cancel() }
    }

    fun clearCache() {
        if (clearing) return
        clearing = true
        pendingRefresh = null
        cancelJobs()
        mutableResults.value = emptyMap()
        mutableCacheChecked.value = emptySet()
        viewModelScope.launch {
            cache.clear()
            clearing = false
            val refresh = pendingRefresh
            pendingRefresh = null
            search(currentSource, visibleNames, automatic = automatic, refreshAll = refresh)
        }
    }
}
