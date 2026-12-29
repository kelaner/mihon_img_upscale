package eu.kanade.tachiyomi.ui.follow

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.TabOptions
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.library.components.MangaCompactGridItem
import eu.kanade.presentation.library.components.MangaComfortableGridItem
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.SearchItemResult
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.ArrowUpward
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.Favorite
import mihon.icons.materialsymbols.rounded.Image
import mihon.icons.materialsymbols.rounded.KeyboardArrowRight
import mihon.icons.materialsymbols.rounded.Refresh
import mihon.icons.materialsymbols.rounded.Settings
import mihon.icons.materialsymbols.rounded.SortByAlpha
import mihon.icons.materialsymbols.rounded.Storage
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

data object FollowTab : Tab {
    override val options: TabOptions
        @Composable get() = TabOptions(index = 5u, title = stringResource(MR.strings.follow_title), icon = rememberVectorPainter(MaterialSymbols.Rounded.Favorite))

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val isDefaultTheme = context.appGraph.uiPreferences.appTheme.get() == AppTheme.DEFAULT
        val dark = isSystemInDarkTheme()
        val amoled = dark && context.appGraph.uiPreferences.themeDarkAmoled.get()
        val accent = if (isDefaultTheme) Color(0xFF635FD2) else MaterialTheme.colorScheme.primary
        val background = if (isDefaultTheme && !amoled) { if (dark) Color(0xFF0E1015) else Color(0xFFF6F7FB) } else MaterialTheme.colorScheme.background
        val cardColor = if (isDefaultTheme && !amoled) { if (dark) Color(0xFF191B23) else Color.White } else MaterialTheme.colorScheme.surfaceContainerLow
        val cardBorder = if (isDefaultTheme) { if (dark) Color.White.copy(alpha = 0.09f) else Color(0xFFDFE2EC) } else MaterialTheme.colorScheme.outlineVariant
        val navigator = LocalNavigator.currentOrThrow
        val store = remember { FollowStore.get(context) }
        val state by store.state.collectAsStateWithLifecycle()
        val model = metroViewModel<FollowViewModel>()
        val sources by model.sources.collectAsStateWithLifecycle()
        val results by model.results.collectAsStateWithLifecycle()
        val cacheChecked by model.cacheChecked.collectAsStateWithLifecycle()
        var selected by remember { mutableStateOf(setOf<String>()) }
        var selecting by remember { mutableStateOf(false) }
        var dialog by remember { mutableStateOf(false) }
        var input by remember { mutableStateOf("") }
        var settings by remember { mutableStateOf(false) }
        var confirmDelete by remember { mutableStateOf(false) }
        var confirmClearCache by remember { mutableStateOf(false) }
        var importResult by remember { mutableStateOf<Pair<Int, Int>?>(null) }
        var visibleNames by remember { mutableStateOf(emptyList<String>()) }
        val listState = rememberLazyListState()
        var returnKey by rememberSaveable { mutableStateOf<String?>(null) }
        var returnOffset by rememberSaveable { mutableIntStateOf(0) }
        val restoring = navigator.lastItem == HomeScreen && returnKey != null
        val dragging by listState.interactionSource.collectIsDraggedAsState()
        val scope = rememberCoroutineScope()
        var randomSeed by rememberSaveable { mutableIntStateOf(kotlin.random.Random.nextInt()) }
        var favoritesOnly by rememberSaveable { mutableStateOf(false) }
        val sorted = remember(state.keywords, state.sortOrder, randomSeed) {
            when (state.sortOrder) {
                FollowSortOrder.ADDED_DESC -> state.keywords.sortedByDescending { it.addedAt }
                FollowSortOrder.ADDED_ASC -> state.keywords.sortedBy { it.addedAt }
                FollowSortOrder.NAME_ASC -> state.keywords.sortedBy { it.name.lowercase() }
                FollowSortOrder.NAME_DESC -> state.keywords.sortedByDescending { it.name.lowercase() }
                FollowSortOrder.RANDOM -> state.keywords.shuffled(kotlin.random.Random(randomSeed))
            }
        }
        val displayed = remember(sorted, favoritesOnly) { if (favoritesOnly) sorted.filter { it.isFavorite } else sorted }
        val currentDisplayed by rememberUpdatedState(displayed)
        LaunchedEffect(displayed) { selected = selected.intersect(displayed.map { it.name }.toSet()) }
        LaunchedEffect(dragging, restoring) { if (dragging && restoring) returnKey = null }
        fun saveReturnPosition() {
            returnKey = displayed.getOrNull(listState.firstVisibleItemIndex)?.name
            returnOffset = listState.firstVisibleItemScrollOffset
        }
        LaunchedEffect(listState) {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String } }
                .collect { visibleNames = it }
        }
        LaunchedEffect(state.sourceId, visibleNames, state.autoRefresh, state.coverCount, restoring) {
            model.setCoverCount(state.coverCount)
            val names = if (restoring) (visibleNames + listOfNotNull(returnKey)).distinct() else visibleNames
            model.search(state.sourceId, names, automatic = state.autoRefresh)
        }
        LaunchedEffect(restoring, returnKey, state.sourceId, state.autoRefresh) {
            val key = returnKey
            if (restoring && key != null) {
                snapshotFlow { results[key] to (key in cacheChecked) }
                    .first { (result, checked) -> state.sourceId == null || (!state.autoRefresh && checked) || (result != null && result !is SearchItemResult.Loading) }
                withFrameNanos { }
                withFrameNanos { }
                val index = currentDisplayed.indexOfFirst { it.name == key }
                if (index >= 0 && !listState.isScrollInProgress) listState.scrollToItem(index, returnOffset)
                returnKey = null
            }
        }
        DisposableEffect(model) {
            onDispose { model.pause() }
        }
        Box(Modifier.fillMaxSize().background(background)) {
            Column(Modifier.fillMaxSize().statusBarsPadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(MR.strings.follow_title), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    FilledTonalIconButton(onClick = { model.search(state.sourceId, visibleNames, automatic = state.autoRefresh, refreshAll = sorted.map { it.name }); randomSeed++ }) {
                        Icon(MaterialSymbols.Rounded.Refresh, contentDescription = stringResource(MR.strings.follow_refresh))
                    }
                    IconButton(onClick = { settings = true }) { Icon(MaterialSymbols.Rounded.Settings, contentDescription = stringResource(MR.strings.follow_settings)) }
                }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                item { FilterChip(selected = !favoritesOnly, onClick = { favoritesOnly = false; selected = emptySet() }, label = { Text(stringResource(MR.strings.follow_filter_all)) }) }
                item { FilterChip(selected = favoritesOnly, onClick = { favoritesOnly = true; selected = emptySet() }, label = { Text(stringResource(MR.strings.follow_filter_favorites)) }) }
                if (selecting) {
                    item { TextButton(onClick = { selected = displayed.map { it.name }.toSet() }) { Text(stringResource(MR.strings.action_select_all)) } }
                    item { TextButton(onClick = { selecting = false; selected = emptySet() }) { Text(stringResource(MR.strings.follow_cancel)) } }
                    if (selected.isNotEmpty()) item { TextButton(onClick = { confirmDelete = true }) { Text(stringResource(MR.strings.follow_delete_count, selected.size)) } }
                }
            }
            if (state.keywords.isEmpty()) Text(stringResource(MR.strings.follow_empty), modifier = Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (favoritesOnly && state.keywords.isNotEmpty() && displayed.isEmpty()) Text(stringResource(MR.strings.follow_favorites_empty), modifier = Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (state.sourceId == null && state.keywords.isNotEmpty()) Text(stringResource(MR.strings.follow_select_source), modifier = Modifier.padding(16.dp))
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxSize()) {
                items(displayed, key = { it.name }) { keyword ->
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).border(1.dp, cardBorder, RoundedCornerShape(18.dp)),
                        shape = RoundedCornerShape(18.dp),
                        colors = CardDefaults.cardColors(containerColor = cardColor),
                        elevation = CardDefaults.cardElevation(defaultElevation = if (dark) 0.dp else 2.dp),
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.padding(start = 16.dp).width(3.dp).height(22.dp).background(Brush.verticalGradient(listOf(accent, if (isDefaultTheme) Color(0xFF8B5CF6) else accent)), RoundedCornerShape(2.dp)))
                            if (selecting) Checkbox(checked = keyword.name in selected, onCheckedChange = { checked -> selected = if (checked) selected + keyword.name else selected - keyword.name })
                            Text(keyword.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).clickable {
                                if (selecting) selected = if (keyword.name in selected) selected - keyword.name else selected + keyword.name
                                else { saveReturnPosition(); navigator.push(GlobalSearchScreen(keyword.name)) }
                            }.padding(12.dp))
                            val favoriteDescription = stringResource(if (keyword.isFavorite) MR.strings.follow_unmark_favorite else MR.strings.follow_mark_favorite)
                            IconButton(onClick = { store.toggleFavorite(keyword.name) }, modifier = Modifier.semantics { contentDescription = favoriteDescription }) {
                                Text(if (keyword.isFavorite) "★" else "☆", style = MaterialTheme.typography.headlineSmall, color = if (keyword.isFavorite) accent else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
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
                                                val open: () -> Unit = { saveReturnPosition(); navigator.push(MangaScreen(manga.id, true)) }
                                                when (state.titleMode) {
                                                    FollowTitleMode.BELOW -> MangaComfortableGridItem(title = manga.title, coverData = manga.asMangaCover(), onClick = open, onLongClick = open)
                                                    FollowTitleMode.IN_COVER, FollowTitleMode.HIDDEN -> MangaCompactGridItem(title = manga.title.takeIf { state.titleMode == FollowTitleMode.IN_COVER }, coverData = manga.asMangaCover(), onClick = open, onLongClick = open)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            null -> if (state.sourceId != null && keyword.name in visibleNames) {
                                Text(stringResource(if (state.autoRefresh) MR.strings.follow_loading else MR.strings.follow_manual_refresh_hint), modifier = Modifier.padding(12.dp))
                            }
                        }
                    }
                }
            }
            }
            AnimatedVisibility(visible = listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0, modifier = Modifier.align(Alignment.BottomEnd).padding(20.dp)) {
                SmallFloatingActionButton(onClick = { scope.launch { listState.animateScrollToItem(0) } }, containerColor = accent, contentColor = if (isDefaultTheme) Color.White else MaterialTheme.colorScheme.onPrimary) {
                    Icon(MaterialSymbols.Rounded.ArrowUpward, contentDescription = stringResource(MR.strings.follow_back_to_top))
                }
            }
        }
        if (settings) {
            Dialog(onDismissRequest = { settings = false }) {
                Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.fillMaxWidth().padding(24.dp)) {
                        Text(stringResource(MR.strings.follow_settings_title), style = MaterialTheme.typography.headlineSmall)
                        Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                            val sortOptions = listOf(
                                stringResource(MR.strings.follow_sort_date),
                                stringResource(MR.strings.follow_sort_name),
                                stringResource(MR.strings.follow_sort_random),
                            )
                            val sortIndex = when (state.sortOrder) {
                                FollowSortOrder.ADDED_ASC, FollowSortOrder.ADDED_DESC -> 0
                                FollowSortOrder.NAME_ASC, FollowSortOrder.NAME_DESC -> 1
                                FollowSortOrder.RANDOM -> 2
                            }
                            val ascending = state.sortOrder == FollowSortOrder.ADDED_ASC || state.sortOrder == FollowSortOrder.NAME_ASC
                            val sourceName = sources.firstOrNull { it.id == state.sourceId }?.name ?: stringResource(MR.strings.follow_source_choose)
                            SettingsSection(stringResource(MR.strings.follow_display_settings))
                            Selector(stringResource(MR.strings.follow_source_setting), sourceName, MaterialSymbols.Rounded.Settings, sources.map { "${it.name} (${it.lang})" }) { store.setSourceId(sources[it].id) }
                            Selector(stringResource(MR.strings.follow_sort_setting), sortOptions[sortIndex], MaterialSymbols.Rounded.SortByAlpha, sortOptions) { index ->
                                val order = when (index) {
                                    0 -> if (ascending) FollowSortOrder.ADDED_ASC else FollowSortOrder.ADDED_DESC
                                    1 -> if (ascending) FollowSortOrder.NAME_ASC else FollowSortOrder.NAME_DESC
                                    else -> FollowSortOrder.RANDOM
                                }
                                store.setSortOrder(order)
                                randomSeed++
                            }
                            if (sortIndex != 2) {
                                val directions = listOf(stringResource(MR.strings.follow_sort_ascending), stringResource(MR.strings.follow_sort_descending))
                                Selector(stringResource(MR.strings.follow_direction_setting), directions[if (ascending) 0 else 1], MaterialSymbols.Rounded.SortByAlpha, directions) { index ->
                                    store.setSortOrder(
                                        if (sortIndex == 0) {
                                            if (index == 0) FollowSortOrder.ADDED_ASC else FollowSortOrder.ADDED_DESC
                                        } else {
                                            if (index == 0) FollowSortOrder.NAME_ASC else FollowSortOrder.NAME_DESC
                                        },
                                    )
                                }
                            }
                            Selector(stringResource(MR.strings.follow_cover_count_setting), state.coverCount.toString(), MaterialSymbols.Rounded.Image, (1..8).map { it.toString() }) { store.setCoverCount(it + 1) }
                            SettingsSection(stringResource(MR.strings.follow_title_mode_setting))
                            val titleModes = listOf(stringResource(MR.strings.follow_title_mode_in_cover), stringResource(MR.strings.follow_title_mode_below), stringResource(MR.strings.follow_title_mode_hidden))
                            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                items(titleModes.size) { index ->
                                    FilterChip(selected = state.titleMode == FollowTitleMode.entries[index], onClick = { store.setTitleMode(FollowTitleMode.entries[index]) }, label = { Text(titleModes[index]) })
                                }
                            }
                            SettingsSection(stringResource(MR.strings.follow_refresh_settings))
                            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(MaterialSymbols.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(22.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(stringResource(MR.strings.follow_auto_refresh), modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
                                Switch(checked = state.autoRefresh, onCheckedChange = store::setAutoRefresh)
                            }
                            SettingsSection(stringResource(MR.strings.follow_data_management))
                            SettingsRow(stringResource(MR.strings.follow_clear_cache), MaterialSymbols.Rounded.Storage, onClick = { settings = false; confirmClearCache = true })
                            SettingsRow(stringResource(MR.strings.follow_add_import), MaterialSymbols.Rounded.Add, onClick = { settings = false; input = ""; dialog = true })
                            SettingsRow(stringResource(MR.strings.follow_delete_title), MaterialSymbols.Rounded.Delete, destructive = true, onClick = { settings = false; selecting = true; selected = emptySet() })
                        }
                        Button(onClick = { settings = false }, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                            Text(stringResource(MR.strings.follow_done))
                        }
                    }
                }
            }
        }
        if (confirmClearCache) {
            AlertDialog(
                onDismissRequest = { confirmClearCache = false },
                title = { Text(stringResource(MR.strings.follow_clear_cache)) },
                text = { Text(stringResource(MR.strings.follow_clear_cache_confirmation)) },
                confirmButton = { TextButton(onClick = { model.clearCache(); confirmClearCache = false }) { Text(stringResource(MR.strings.follow_delete)) } },
                dismissButton = { TextButton(onClick = { confirmClearCache = false }) { Text(stringResource(MR.strings.follow_cancel)) } },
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
private fun SettingsSection(title: String) {
    Text(title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 20.dp, bottom = 4.dp))
}

@Composable
private fun SettingsRow(label: String, icon: ImageVector, value: String? = null, destructive: Boolean = false, onClick: () -> Unit) {
    val color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).clickable(onClick = onClick),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp), tint = if (destructive) color else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, modifier = Modifier.weight(1f).padding(horizontal = 12.dp), color = color)
        if (value != null) {
            Text(value, modifier = Modifier.weight(1f, fill = false), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Icon(MaterialSymbols.Rounded.KeyboardArrowRight, contentDescription = null, tint = if (destructive) color else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Selector(label: String, value: String, icon: ImageVector, options: List<String>, onSelect: (Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        SettingsRow(label, icon, value, onClick = { expanded = true })
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }, modifier = Modifier.heightIn(max = 320.dp)) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(text = { Text(option) }, onClick = { onSelect(index); expanded = false })
            }
        }
    }
}
