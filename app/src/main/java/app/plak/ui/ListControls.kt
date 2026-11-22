package app.plak.ui

import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.plak.R
import app.plak.sorting.AlbumSort
import app.plak.sorting.AlbumSortKey
import app.plak.sorting.ArtistSort
import app.plak.sorting.ArtistSortKey
import app.plak.sorting.PlaylistSort
import app.plak.sorting.PlaylistSortKey
import app.plak.sorting.SongListId
import app.plak.sorting.SongSort
import app.plak.sorting.SongSortKey

/*
 * The controls the library's lists share: the sort button with its menu, and a top bar whose
 * title turns into a search field.
 */

@StringRes
fun SongSortKey.labelRes(): Int = when (this) {
    SongSortKey.CUSTOM -> R.string.sort_custom
    SongSortKey.ADDED -> R.string.sort_added
    SongSortKey.TITLE -> R.string.sort_title
    SongSortKey.ARTIST -> R.string.sort_artist
    SongSortKey.ALBUM -> R.string.sort_album
    SongSortKey.DURATION -> R.string.sort_duration
    SongSortKey.PLAY_COUNT -> R.string.sort_play_count
    SongSortKey.LAST_PLAYED -> R.string.sort_last_played
    SongSortKey.SIZE -> R.string.sort_size
}

/** What the direction of [SongSort] means for its key; null for the custom order, which has none. */
@StringRes
fun SongSort.directionRes(): Int? = when (key) {
    SongSortKey.CUSTOM -> null
    SongSortKey.TITLE, SongSortKey.ARTIST, SongSortKey.ALBUM -> alphabetical(descending)
    SongSortKey.ADDED, SongSortKey.LAST_PLAYED -> if (descending) R.string.sort_dir_newest else R.string.sort_dir_oldest
    SongSortKey.DURATION -> if (descending) R.string.sort_dir_longest else R.string.sort_dir_shortest
    SongSortKey.PLAY_COUNT -> if (descending) R.string.sort_dir_most else R.string.sort_dir_fewest
    SongSortKey.SIZE -> if (descending) R.string.sort_dir_largest else R.string.sort_dir_smallest
}

@StringRes
fun PlaylistSortKey.labelRes(): Int = when (this) {
    PlaylistSortKey.UPDATED -> R.string.sort_updated
    PlaylistSortKey.CREATED -> R.string.sort_created
    PlaylistSortKey.NAME -> R.string.sort_name
    PlaylistSortKey.SONG_COUNT -> R.string.sort_song_count
}

@StringRes
fun PlaylistSort.directionRes(): Int = when (key) {
    PlaylistSortKey.UPDATED, PlaylistSortKey.CREATED -> if (descending) R.string.sort_dir_newest else R.string.sort_dir_oldest
    PlaylistSortKey.NAME -> alphabetical(descending)
    PlaylistSortKey.SONG_COUNT -> if (descending) R.string.sort_dir_most else R.string.sort_dir_fewest
}

private fun alphabetical(descending: Boolean) = if (descending) R.string.sort_dir_z_a else R.string.sort_dir_a_z

/** The sort button of a song list: its menu offers [list]'s keys in their order. */
@Composable
fun SongSortButton(list: SongListId, sort: SongSort, onSelect: (SongSortKey) -> Unit) {
    SortButton(
        options = list.keys.map { key ->
            val current = key == sort.key
            SortOption(
                label = stringResource(key.labelRes()),
                direction = if (current) sort.directionRes()?.let { stringResource(it) } else null,
                selected = current,
            )
        },
        onSelect = { onSelect(list.keys[it]) },
    )
}

/** The sort button of the list of playlists. */
@Composable
fun PlaylistSortButton(sort: PlaylistSort, onSelect: (PlaylistSortKey) -> Unit) {
    val keys = PlaylistSortKey.entries
    SortButton(
        options = keys.map { key ->
            val current = key == sort.key
            SortOption(
                label = stringResource(key.labelRes()),
                direction = if (current) stringResource(sort.directionRes()) else null,
                selected = current,
            )
        },
        onSelect = { onSelect(keys[it]) },
    )
}

/** The sort button of the saved albums. */
@Composable
fun AlbumSortButton(sort: AlbumSort, onSelect: (AlbumSortKey) -> Unit) {
    val keys = AlbumSortKey.entries
    SortButton(
        options = keys.map { key ->
            val current = key == sort.key
            val label = when (key) {
                AlbumSortKey.ADDED -> R.string.sort_added
                AlbumSortKey.TITLE -> R.string.sort_title
                AlbumSortKey.ARTIST -> R.string.sort_artist
            }
            val direction = when (key) {
                AlbumSortKey.ADDED -> if (sort.descending) R.string.sort_dir_newest else R.string.sort_dir_oldest
                AlbumSortKey.TITLE, AlbumSortKey.ARTIST -> alphabetical(sort.descending)
            }
            SortOption(stringResource(label), if (current) stringResource(direction) else null, current)
        },
        onSelect = { onSelect(keys[it]) },
    )
}

/** The sort button of the followed artists. */
@Composable
fun ArtistSortButton(sort: ArtistSort, onSelect: (ArtistSortKey) -> Unit) {
    val keys = ArtistSortKey.entries
    SortButton(
        options = keys.map { key ->
            val current = key == sort.key
            val label = when (key) {
                ArtistSortKey.FOLLOWED -> R.string.sort_followed
                ArtistSortKey.NAME -> R.string.sort_name
            }
            val direction = when (key) {
                ArtistSortKey.FOLLOWED -> if (sort.descending) R.string.sort_dir_newest else R.string.sort_dir_oldest
                ArtistSortKey.NAME -> alphabetical(sort.descending)
            }
            SortOption(stringResource(label), if (current) stringResource(direction) else null, current)
        },
        onSelect = { onSelect(keys[it]) },
    )
}

private class SortOption(val label: String, val direction: String?, val selected: Boolean)

/** An icon button whose menu lists [options]; the current one is checked and says its direction. */
@Composable
private fun SortButton(options: List<SortOption>, onSelect: (index: Int) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val current = options.firstOrNull { it.selected }
    val currentText = when {
        current == null -> ""
        current.direction == null -> current.label
        else -> stringResource(R.string.sort_key_direction, current.label, current.direction)
    }
    Box {
        IconButton(onClick = { expanded = true }) {
            Icon(painterResource(R.drawable.ic_sort), stringResource(R.string.sort_button_description, currentText))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEachIndexed { index, option ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(option.label)
                            if (option.direction != null) {
                                Text(
                                    option.direction,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    },
                    onClick = {
                        expanded = false
                        onSelect(index)
                    },
                    trailingIcon = if (option.selected) {
                        { Icon(painterResource(R.drawable.ic_check), contentDescription = null) }
                    } else {
                        null
                    },
                    modifier = Modifier.semantics { selected = option.selected },
                )
            }
        }
    }
}

/**
 * The search text of a list screen. Lives in the screen's view model ([SortedSongList.query]),
 * so it survives a rotation but not leaving the screen; this mirrors it for the text field,
 * which must be updated synchronously while typing.
 */
@Stable
class ListSearch internal constructor(private val list: SortedSongList<*>) {
    /** Null when not searching. */
    var text by mutableStateOf(list.query.value)
        private set

    /** Set when search was opened by the user, so the field takes the focus once. */
    internal var focusPending = false

    fun open() {
        if (text != null) return
        focusPending = true
        update("")
    }

    fun update(value: String?) {
        text = value
        list.setQuery(value)
    }

    fun close() = update(null)
}

@Composable
fun rememberListSearch(list: SortedSongList<*>): ListSearch = remember(list) { ListSearch(list) }

/**
 * True while the full player covers the screens. A screen's back handler is registered after
 * the player's (the screen is composed later), so it must stand aside while the player is open.
 */
val LocalCoveredByPlayer = compositionLocalOf { false }

/**
 * A library list's top bar. With [controls], it has the sort button and (with [search]) a
 * search button that turns the title into a search field; while searching, back and the close
 * button leave search, and [actions] give way to the field.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListTopBar(
    title: String?,
    onBack: () -> Unit,
    search: ListSearch?,
    controls: Boolean,
    sortButton: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val searching = search?.text != null
    BackHandler(enabled = searching && !LocalCoveredByPlayer.current) { search?.close() }
    TopAppBar(
        title = {
            if (search != null && searching) {
                ListSearchField(search)
            } else if (title != null) {
                Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        navigationIcon = { BackButton(if (search != null && searching) search::close else onBack) },
        actions = {
            if (search != null && searching) {
                IconButton(onClick = search::close) {
                    Icon(painterResource(R.drawable.ic_close), stringResource(R.string.close_search))
                }
            } else if (search != null && controls) {
                IconButton(onClick = search::open) {
                    Icon(painterResource(R.drawable.ic_search), stringResource(R.string.search_in_list))
                }
            }
            if (controls || searching) sortButton()
            if (!searching) actions()
        },
    )
}

@Composable
private fun ListSearchField(search: ListSearch) {
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val text = search.text.orEmpty()
    val label = stringResource(R.string.search_in_list)
    val style = MaterialTheme.typography.titleMedium
    // A bare field rather than a TextField: the top bar has a fixed height, which a TextField's
    // padding would overflow at large font sizes.
    BasicTextField(
        value = text,
        onValueChange = search::update,
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .semantics { contentDescription = label },
        textStyle = style.copy(color = MaterialTheme.colorScheme.onSurface),
        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
        singleLine = true,
        // The list filters while typing; the key only puts the keyboard away.
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        decorationBox = { field ->
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
                if (text.isEmpty()) {
                    Text(
                        stringResource(R.string.search_in_list_hint),
                        style = style,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                field()
            }
        },
    )
    LaunchedEffect(search) {
        if (search.focusPending) {
            search.focusPending = false
            focusRequester.requestFocus()
        }
    }
}

/** "No songs match …", in place of the rows when searching finds nothing. */
@Composable
fun NoMatchesMessage(query: String?) {
    Text(
        stringResource(R.string.list_no_matches, query.orEmpty().trim()),
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 24.dp),
    )
}

/**
 * Brings the list back to its top when [key] (the order and the search text) changes, but not
 * when the screen is composed again with the same key (back from another screen, rotation).
 */
@Composable
fun ScrollToTopOnChange(listState: LazyListState, key: Any?) {
    var last by remember { mutableStateOf(key) }
    LaunchedEffect(key) {
        if (key != last) {
            last = key
            listState.scrollToItem(0)
        }
    }
}
