package eu.kanade.presentation.browse.components

import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import eu.kanade.tachiyomi.ui.follow.FollowStore
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Favorite
import mihon.icons.materialsymbols.roundedfilled.Favorite
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun FollowKeywordButton(query: String?) {
    val context = LocalContext.current
    val store = remember(context) { FollowStore.get(context) }
    val state by store.state.collectAsState()
    val keyword = query.orEmpty().trim()
    val followed = state.keywords.any { it.name.equals(keyword, ignoreCase = true) }

    IconButton(
        enabled = keyword.isNotEmpty(),
        onClick = { if (followed) store.remove(keyword) else store.add(keyword) },
        colors = IconButtonDefaults.iconButtonColors(
            contentColor = if (followed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    ) {
        Icon(
            imageVector = if (followed) MaterialSymbols.RoundedFilled.Favorite else MaterialSymbols.Rounded.Favorite,
            contentDescription = stringResource(if (followed) MR.strings.follow_unfollow_keyword else MR.strings.follow_keyword),
        )
    }
}
