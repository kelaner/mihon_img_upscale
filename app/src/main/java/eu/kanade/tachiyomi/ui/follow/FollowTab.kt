package eu.kanade.tachiyomi.ui.follow

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Favorite
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.TabOptions
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.library.components.MangaComfortableGridItem
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

data object FollowTab : Tab {
    override val options: TabOptions
        @Composable get() = TabOptions(index = 5u, title = stringResource(MR.strings.follow_title), icon = rememberVectorPainter(MaterialSymbols.Rounded.Favorite))

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val store = remember { FollowStore.get(context) }
        val state by store.state.collectAsStateWithLifecycle()
        val model = metroViewModel<FollowViewModel>()
        val sources by model.sources.collectAsStateWithLifecycle()
        val results by model.results.collectAsStateWithLifecycle()
        var selected by remember { mutableStateOf(setOf<String>()) }
        var selecting by remember { mutableStateOf(false) }
        var dialog by remember { mutableStateOf(false) }
        var input by remember { mutableStateOf("") }
        var settings by remember { mutableStateOf(false) }
        var confirmDelete by remember { mutableStateOf(false) }
        var importResult by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        var visibleNames by remember { mutableStateOf(emptyList<String>()) }
        val listState = rememberLazyListState()
        var randomSeed by remember { mutableIntStateOf(0) }
        val sorted = remember(state.keywords, state.sortOrder, randomSeed) {
            when (state.sortOrder) {
                FollowSortOrder.ADDED_DESC -> state.keywords.sortedByDescending { it.addedAt }
                FollowSortOrder.ADDED_ASC -> state.keywords.sortedBy { it.addedAt }
                FollowSortOrder.NAME_ASC -> state.keywords.sortedBy { it.name.lowercase() }
                FollowSortOrder.NAME_DESC -> state.keywords.sortedByDescending { it.name.lowercase() }
                FollowSortOrder.RANDOM -> state.keywords.shuffled()
            }
        }
        LaunchedEffect(listState) {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String } }
                .collect { visibleNames = it }
        }
        LaunchedEffect(state.sourceId, visibleNames) {
            model.search(state.sourceId, visibleNames)
        }
        DisposableEffect(model) {
            onDispose { model.search(null, emptyList()) }
        }
        Column(Modifier.fillMaxSize().statusBarsPadding()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(MR.strings.follow_title), style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(16.dp))
                TextButton(onClick = { settings = true }) { Text(stringResource(MR.strings.follow_settings)) }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
                item { TextButton(onClick = { model.search(state.sourceId, visibleNames, true); randomSeed++ }) { Text(stringResource(MR.strings.follow_refresh)) } }
                if (selecting) {
                    item { TextButton(onClick = { selected = state.keywords.map { it.name }.toSet() }) { Text(stringResource(MR.strings.action_select_all)) } }
                    item { TextButton(onClick = { selecting = false; selected = emptySet() }) { Text(stringResource(MR.strings.follow_cancel)) } }
                    if (selected.isNotEmpty()) item { TextButton(onClick = { confirmDelete = true }) { Text(stringResource(MR.strings.follow_delete_count, selected.size)) } }
                }
            }
            if (state.keywords.isEmpty()) Text(stringResource(MR.strings.follow_empty), modifier = Modifier.padding(16.dp))
            if (state.sourceId == null && state.keywords.isNotEmpty()) Text(stringResource(MR.strings.follow_select_source), modifier = Modifier.padding(16.dp))
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxSize()) {
                items(sorted, key = { it.name }) { keyword ->
                    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        Row(Modifier.fillMaxWidth()) {
                            if (selecting) Checkbox(checked = keyword.name in selected, onCheckedChange = { checked -> selected = if (checked) selected + keyword.name else selected - keyword.name })
                            Text(keyword.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).clickable {
                                if (selecting) selected = if (keyword.name in selected) selected - keyword.name else selected + keyword.name
                                else navigator.push(GlobalSearchScreen(keyword.name))
                            }.padding(12.dp))
                        }
                        when (val result = results[keyword.name]) {
                            SearchItemResult.Loading -> Text(stringResource(MR.strings.follow_loading), modifier = Modifier.padding(12.dp))
                            is SearchItemResult.Error -> Row {
                                Text(stringResource(MR.strings.follow_load_error), modifier = Modifier.weight(1f).padding(12.dp))
                                TextButton(onClick = { model.retry(state.sourceId, keyword.name, visibleNames) }) { Text(stringResource(MR.strings.action_retry)) }
                            }
                            is SearchItemResult.Success -> if (result.result.isEmpty()) {
                                Text(stringResource(MR.strings.follow_no_results), modifier = Modifier.padding(12.dp))
                            } else {
                                BoxWithConstraints(Modifier.fillMaxWidth().padding(12.dp)) {
                                    val count = state.coverCount.coerceIn(1, 8)
                                    val columns = minOf(count, (maxWidth / 80.dp).toInt().coerceAtLeast(1))
                                    val coverWidth = (maxWidth - 8.dp * (columns - 1)) / columns
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(result.result.take(count), key = { it.id }) { manga ->
                                            Box(Modifier.width(coverWidth)) {
                                                MangaComfortableGridItem(title = manga.title, coverData = manga.asMangaCover(), onClick = { navigator.push(MangaScreen(manga.id, true)) }, onLongClick = { navigator.push(MangaScreen(manga.id, true)) })
                                            }
                                        }
                                    }
                                }
                            }
                            null -> if (state.sourceId != null && keyword.name in visibleNames) Text(stringResource(MR.strings.follow_loading), modifier = Modifier.padding(12.dp))
                        }
                    }
                }
            }
        }
        if (settings) {
            AlertDialog(
                onDismissRequest = { settings = false },
                title = { Text(stringResource(MR.strings.follow_settings_title)) },
                text = {
                    Column {
                        val sortOptions = listOf(
                            stringResource(MR.strings.follow_sort_newest),
                            stringResource(MR.strings.follow_sort_oldest),
                            stringResource(MR.strings.follow_sort_name_asc),
                            stringResource(MR.strings.follow_sort_name_desc),
                            stringResource(MR.strings.follow_sort_random),
                        )
                        val sourceName = sources.firstOrNull { it.id == state.sourceId }?.name ?: stringResource(MR.strings.follow_source_choose)
                        Selector(stringResource(MR.strings.follow_source_label, sourceName), sources.map { "${it.name} (${it.lang})" }) { store.setSourceId(sources[it].id) }
                        Selector(stringResource(MR.strings.follow_sort_label, sortOptions[state.sortOrder.ordinal]), sortOptions) { store.setSortOrder(FollowSortOrder.entries[it]); randomSeed++ }
                        Selector(stringResource(MR.strings.follow_cover_count, state.coverCount), (1..8).map { it.toString() }) { store.setCoverCount(it + 1) }
                        TextButton(onClick = { settings = false; input = ""; dialog = true }) { Text(stringResource(MR.strings.follow_add_import)) }
                        TextButton(onClick = { settings = false; selecting = true; selected = emptySet() }) { Text(stringResource(MR.strings.follow_delete_title)) }
                    }
                },
                confirmButton = { TextButton(onClick = { settings = false }) { Text(stringResource(MR.strings.follow_done)) } },
            )
        }
        if (confirmDelete) {
            AlertDialog(
                onDismissRequest = { confirmDelete = false },
                title = { Text(stringResource(MR.strings.follow_delete_title)) },
                text = { Text(stringResource(MR.strings.follow_delete_confirmation, selected.size)) },
                confirmButton = { TextButton(onClick = { selected.forEach(store::remove); selected = emptySet(); selecting = false; confirmDelete = false }) { Text(stringResource(MR.strings.follow_delete)) } },
                dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(stringResource(MR.strings.follow_cancel)) } },
            )
        }
        importResult?.let { (added, skipped) ->
            AlertDialog(
                onDismissRequest = { importResult = null },
                title = { Text(stringResource(MR.strings.follow_import_result_title)) },
                text = { Text(stringResource(MR.strings.follow_import_result, added, skipped)) },
                confirmButton = { TextButton(onClick = { importResult = null }) { Text(stringResource(MR.strings.follow_ok)) } },
            )
        }
        if (dialog) {
            AlertDialog(
                onDismissRequest = { dialog = false },
                title = { Text(stringResource(MR.strings.follow_add)) },
                text = { OutlinedTextField(value = input, onValueChange = { input = it }, label = { Text(stringResource(MR.strings.follow_keyword_input)) }) },
                confirmButton = { Button(onClick = {
                    val names = input.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    val added = store.importKeywords(names)
                    importResult = added to (names.size - added)
                    dialog = false
                }) { Text(stringResource(MR.strings.follow_import)) } },
                dismissButton = { TextButton(onClick = { dialog = false }) { Text(stringResource(MR.strings.follow_cancel)) } },
            )
        }
    }
}

@Composable
private fun Selector(label: String, options: List<String>, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }) { Text(label) }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { onSelect(index); expanded = false })
            }
        }
    }
}
