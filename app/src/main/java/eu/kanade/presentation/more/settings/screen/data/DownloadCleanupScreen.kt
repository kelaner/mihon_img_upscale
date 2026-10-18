package eu.kanade.presentation.more.settings.screen.data

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.download.DownloadCleanupService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.LazyColumnWithAction
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen

class DownloadCleanupScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = metroViewModel<DownloadCleanupViewModel>()
        val state by viewModel.state.collectAsState()
        var showConfirmation by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { viewModel.scan() }
        BackHandler(enabled = state.deleting) { }

        if (showConfirmation) {
            AlertDialog(
                onDismissRequest = { showConfirmation = false },
                title = { Text(stringResource(MR.strings.download_cleanup_title)) },
                text = { Text(stringResource(MR.strings.download_cleanup_confirm, state.selection.size)) },
                confirmButton = {
                    TextButton(onClick = {
                        showConfirmation = false
                        viewModel.deleteSelected()
                    }) {
                        Text(stringResource(MR.strings.action_delete))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showConfirmation = false }) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(MR.strings.download_cleanup_title),
                    navigateUp = { if (!state.deleting) navigator.pop() },
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            if (state.loading || state.deleting) {
                Column(modifier = Modifier.padding(contentPadding)) {
                    Text(
                        text = stringResource(
                            if (state.deleting) {
                                MR.strings.download_cleanup_deleting
                            } else {
                                MR.strings.download_cleanup_scanning
                            },
                        ),
                        modifier = Modifier.padding(16.dp),
                    )
                    LoadingScreen()
                }
            } else {
                LazyColumnWithAction(
                    contentPadding = contentPadding,
                    actionLabel = stringResource(MR.strings.download_cleanup_delete_selected, state.selection.size),
                    actionEnabled = state.selection.isNotEmpty() && !state.error,
                    onClickAction = { showConfirmation = true },
                ) {
                    item {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(MR.strings.download_cleanup_scope))
                            Text(
                                text = stringResource(MR.strings.download_cleanup_limits),
                                style = MaterialTheme.typography.bodySmall,
                            )
                            state.result?.let { result ->
                                Text(
                                    stringResource(
                                        MR.strings.download_cleanup_result,
                                        result.deleted,
                                        result.failed,
                                        result.skipped,
                                    ),
                                )
                            }
                            if (state.error) {
                                Text(
                                    text = stringResource(MR.strings.download_cleanup_error),
                                    color = MaterialTheme.colorScheme.error,
                                )
                            } else if (state.items.isEmpty()) {
                                Text(stringResource(MR.strings.download_cleanup_empty))
                            } else {
                                Text(stringResource(MR.strings.download_cleanup_count, state.items.size))
                                TextButton(onClick = viewModel::toggleAll) {
                                    Text(
                                        stringResource(
                                            if (state.selection.size == state.items.size) {
                                                MR.strings.download_cleanup_deselect_all
                                            } else {
                                                MR.strings.action_select_all
                                            },
                                        ),
                                    )
                                }
                            }
                            TextButton(onClick = viewModel::scan) {
                                Text(stringResource(MR.strings.download_cleanup_rescan))
                            }
                        }
                    }
                    items(state.items, key = { it.id }) { candidate ->
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clickable { viewModel.toggle(candidate.id) }
                                .padding(horizontal = 8.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = candidate.id in state.selection,
                                onCheckedChange = { viewModel.toggle(candidate.id) },
                            )
                            Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                                Text(candidate.title, style = MaterialTheme.typography.bodyLarge)
                                Text(candidate.relativePath, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Inject
@ContributesIntoMap(AppScope::class, binding<ViewModel>())
@ViewModelKey(DownloadCleanupViewModel::class)
class DownloadCleanupViewModel(private val service: DownloadCleanupService) : ViewModel() {
    data class State(
        val loading: Boolean = true,
        val deleting: Boolean = false,
        val items: List<DownloadCleanupService.Candidate> = emptyList(),
        val selection: Set<String> = emptySet(),
        val error: Boolean = false,
        val result: DownloadCleanupService.Result? = null,
    )

    private var scanJob: kotlinx.coroutines.Job? = null
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    init {
        scan()
    }

    fun scan() {
        if (state.value.deleting || scanJob?.isActive == true) return
        mutableState.update { it.copy(loading = true, error = false, selection = emptySet()) }
        scanJob = viewModelScope.launch {
            try {
                val items = service.scan()
                mutableState.update { it.copy(loading = false, items = items) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutableState.update { it.copy(loading = false, items = emptyList(), error = true) }
            }
        }
    }

    fun toggle(id: String) {
        mutableState.update { current ->
            if (current.loading || current.deleting) {
                current
            } else {
                current.copy(
                    selection = if (id in current.selection) current.selection - id else current.selection + id,
                )
            }
        }
    }

    fun toggleAll() {
        mutableState.update { current ->
            current.copy(
                selection = if (current.selection.size == current.items.size) {
                    emptySet()
                } else {
                    current.items.map { it.id }.toSet()
                },
            )
        }
    }

    fun deleteSelected() {
        val current = state.value
        if (current.loading || current.deleting || current.selection.isEmpty()) return
        val candidates = current.items.filter { it.id in current.selection }
        mutableState.update { it.copy(deleting = true, error = false) }
        viewModelScope.launch {
            try {
                val result = service.delete(candidates)
                mutableState.update { it.copy(deleting = false, result = result, selection = emptySet()) }
                scan()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                mutableState.update { it.copy(deleting = false, error = true, selection = emptySet()) }
            }
        }
    }
}
