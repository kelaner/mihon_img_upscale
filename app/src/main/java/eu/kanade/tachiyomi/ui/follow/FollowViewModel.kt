package eu.kanade.tachiyomi.ui.follow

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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
) : ViewModel() {
    private val mutableSources = MutableStateFlow<List<Source>>(emptyList())
    val sources = mutableSources.asStateFlow()
    private val mutableResults = MutableStateFlow<Map<String, SearchItemResult>>(emptyMap())
    val results = mutableResults.asStateFlow()
    private val cache = mutableMapOf<Pair<Long, String>, SearchItemResult.Success>()
    private val semaphore = Semaphore(5)
    private val jobs = mutableMapOf<String, Job>()
    private var currentSource: Long? = null

    init {
        viewModelScope.launch { mutableSources.value = sourceManager.getAll().sortedBy { it.name.lowercase() } }
    }

    fun retry(sourceId: Long?, name: String, visibleNames: List<String>) {
        mutableResults.update { it - name }
        search(sourceId, visibleNames)
    }

    fun search(sourceId: Long?, names: List<String>, refresh: Boolean = false) {
        if (sourceId != currentSource || refresh) {
            jobs.values.forEach { it.cancel() }
            jobs.clear()
            mutableResults.value = emptyMap()
            currentSource = sourceId
            if (refresh && sourceId != null) cache.keys.removeAll { it.first == sourceId }
        }
        val visible = names.toSet()
        jobs.keys.filterNot { it in visible }.forEach { name -> jobs.remove(name)?.cancel() }
        if (sourceId == null) return
        names.forEach { name ->
            val cached = cache[sourceId to name]
            if (cached != null) {
                mutableResults.update { it + (name to cached) }
            } else if (name !in jobs && mutableResults.value[name] !is SearchItemResult.Error) {
                mutableResults.update { it + (name to SearchItemResult.Loading) }
                jobs[name] = viewModelScope.launch(start = CoroutineStart.LAZY) {
                    val source = sourceManager.getAll().firstOrNull { it.id == sourceId }
                    if (source == null) {
                        mutableResults.update { it + (name to SearchItemResult.Error(IllegalStateException())) }
                    } else {
                        val result = semaphore.withPermit {
                            searchSource(source, name, Dispatchers.IO) { networkToLocalManga(it) }
                        }
                        if (result is SearchItemResult.Success) cache[sourceId to name] = result
                        mutableResults.update { it + (name to result) }
                    }
                    jobs.remove(name)
                }
                jobs.getValue(name).start()
            }
        }
    }
}
