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
    private val cache = FollowCache(context)
    private val semaphore = Semaphore(5)
    private val jobs = mutableMapOf<String, Job>()
    private var currentSource: Long? = null
    private var visibleNames = emptyList<String>()
    private var automatic = true
    private var clearing = false
    private var pendingRefresh = false

    init {
        viewModelScope.launch { mutableSources.value = sourceManager.getAll().sortedBy { it.name.lowercase() } }
    }

    fun retry(sourceId: Long?, name: String, visibleNames: List<String>) {
        if (name !in visibleNames) return
        jobs.remove(name)?.cancel()
        mutableResults.update { it - name }
        search(sourceId, visibleNames, refresh = true, automatic = automatic)
    }

    fun search(sourceId: Long?, names: List<String>, refresh: Boolean = false, automatic: Boolean = true) {
        visibleNames = names
        if (this.automatic && !automatic) {
            cancelJobs()
            mutableResults.update { results -> results.filterValues { it !is SearchItemResult.Loading } }
        }
        this.automatic = automatic
        if (sourceId != currentSource) {
            cancelJobs()
            mutableResults.value = emptyMap()
            currentSource = sourceId
        }
        if (clearing) {
            pendingRefresh = pendingRefresh || refresh
            return
        }
        val visible = names.toSet()
        jobs.keys.filterNot { it in visible }.forEach { name ->
            jobs.remove(name)?.cancel()
            mutableResults.update { if (it[name] is SearchItemResult.Loading) it - name else it }
        }
        if (sourceId == null) return
        names.distinct().forEach { name ->
            if (refresh) jobs.remove(name)?.cancel()
            if (name in jobs) return@forEach
            val previous = mutableResults.value[name]
            if (!refresh && previous != null) return@forEach
            jobs[name] = viewModelScope.launch(start = CoroutineStart.LAZY) {
                try {
                    val cached = (previous as? SearchItemResult.Success)
                        ?: cache.read(sourceId, name)?.let { SearchItemResult.Success(it) }
                    if (cached != null) mutableResults.update { it + (name to cached) }
                    if (!refresh && (cached != null || !automatic)) return@launch
                    if (cached == null) mutableResults.update { it + (name to SearchItemResult.Loading) }
                    val source = sourceManager.getAll().firstOrNull { it.id == sourceId }
                    val result = if (source == null) {
                        SearchItemResult.Error(IllegalStateException())
                    } else {
                        semaphore.withPermit { searchSource(source, name, Dispatchers.IO) { networkToLocalManga(it) } }
                    }
                    coroutineContext.ensureActive()
                    if (result is SearchItemResult.Success && source != null) {
                        val saved = try {
                            cache.write(source, name, result.result)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            result.result
                        }
                        mutableResults.update { it + (name to SearchItemResult.Success(saved)) }
                    } else if (cached == null) {
                        mutableResults.update { it + (name to result) }
                    }
                } finally {
                    if (jobs[name] === coroutineContext[Job]) jobs.remove(name)
                }
            }
            jobs.getValue(name).start()
        }
    }

    private fun cancelJobs() {
        val pendingJobs = jobs.values.toList()
        jobs.clear()
        pendingJobs.forEach { it.cancel() }
    }

    fun clearCache() {
        if (clearing) return
        clearing = true
        pendingRefresh = false
        cancelJobs()
        mutableResults.value = emptyMap()
        viewModelScope.launch {
            cache.clear()
            clearing = false
            val refresh = pendingRefresh
            pendingRefresh = false
            search(currentSource, visibleNames, refresh = refresh, automatic = automatic)
        }
    }
}
