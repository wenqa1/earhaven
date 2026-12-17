package com.earhaven.rebuild

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earhaven.rebuild.audio.AudioState
import java.util.Locale
import kotlin.math.roundToInt

private enum class Section(val title: Int, val icon: ImageVector) {
    Listen(R.string.listen, Icons.Default.Headphones),
    Library(R.string.library, Icons.Default.LibraryMusic),
    Settings(R.string.settings, Icons.Default.Tune),
}

private enum class LibraryView(val label: Int) {
    All(R.string.library_all), Favorites(R.string.favorites), Playlists(R.string.playlists_heading),
}

@Composable
internal fun EarHaven(model: ListeningModel, pickFolder: () -> Unit, pick: () -> Unit) {
    var section by rememberSaveable { mutableStateOf(Section.Listen) }
    var importOptions by remember { mutableStateOf(false) }
    var libraryView by rememberSaveable { mutableStateOf(LibraryView.All) }
    var playlistKey by rememberSaveable { mutableStateOf<String?>(null) }
    var sortingPlaylist by rememberSaveable { mutableStateOf(false) }
    val playlistId = playlistKey?.let { LocalPlaylistId.parse(it) }
    var playlistDialog by remember { mutableStateOf<LocalPlaylistDialog?>(null) }
    var removal by remember { mutableStateOf<Track?>(null) }
    var tagTrack by remember { mutableStateOf<Track?>(null) }
    var tagFilterKey by rememberSaveable { mutableStateOf<String?>(null) }
    val selectedTag = remember(tagFilterKey) { tagFilterKey?.let { LocalUserTagId.parse(it) } }
    val canBrowseTags = section == Section.Library && libraryView != LibraryView.Playlists
    LaunchedEffect(canBrowseTags) {
        if (canBrowseTags) model.loadUserTags()
    }
    var query by rememberSaveable { mutableStateOf("") }
    val search = remember(query) { LibrarySearch(query) }
    val state by model.audio.state.collectAsStateWithLifecycle()
    val selected = model.selected
    val tagCandidates = when {
        section == Section.Library && model.importProgress == null -> model.tracks.toList()
        selected != null -> listOf(selected)
        else -> emptyList()
    }
    val tagRevision = model.metadataRevision
    LaunchedEffect(tagCandidates, tagRevision) { model.enrichTags(tagCandidates, tagRevision) }
    val playingPage = selected?.takeIf { section == Section.Listen }
    val openLibrary: () -> Unit = {
        model.activePlaylistOrigin?.let {
            libraryView = LibraryView.Playlists
            playlistKey = it.value
        }
        section = Section.Library
    }
    val snack = remember { SnackbarHostState() }
    val notice = model.notice?.let { stringResource(it) }
    val listState = rememberLazyListState()
    val importAnnouncement = model.importAnnouncement
    val importDone = stringResource(if (model.importReport?.stopped == true) R.string.import_stopped else R.string.import_done)
    val importReview = stringResource(R.string.import_review)
    LaunchedEffect(importAnnouncement) {
        if (importAnnouncement != null) {
            val result = snack.showSnackbar(importDone, actionLabel = importReview, withDismissAction = true,
                duration = SnackbarDuration.Long)
            model.consumeImportAnnouncement(importAnnouncement)
            if (result == SnackbarResult.ActionPerformed) {
                libraryView = LibraryView.All
                query = ""
                tagFilterKey = null
                section = Section.Library
            }
        }
    }
    LaunchedEffect(notice) {
        if (notice != null) {
            snack.showSnackbar(notice)
            model.notice = null
        }
    }
    BackHandler(enabled = section != Section.Listen || playingPage != null) {
        when {
            section == Section.Listen -> openLibrary()
            section == Section.Library && libraryView == LibraryView.Playlists && sortingPlaylist -> sortingPlaylist = false
            section == Section.Library && libraryView == LibraryView.Playlists && playlistId != null -> playlistKey = null
            else -> section = Section.Listen
        }
    }
    val pickVideo = rememberLocalVideoPicker(model)
    val addVideo = rememberSavedVideoPicker(model)
    val toggle = model::toggle
    val playerLayout = rememberPlayerLayoutPreference()
    val moonlitCove = rememberMoonlitCovePreference()
    val previewContext = playingPage != null || model.localVideo != null
    LaunchedEffect(previewContext) { if (!previewContext) playerLayout.cancel() }

    ListeningTheme(
        model.palette, model.style, model.glass, moonlitCove = moonlitCove.applied,
        editorial = section != Section.Settings && playingPage == null,
        workshop = section == Section.Settings,
    ) {
        // Behind the transparent scaffold, including the status and navigation bars.
        if (playingPage != null) {
            PlayerBackdrop(playingPage, model.palette, playerLayout.visible, model.glass, model.style)
        }
        Scaffold(
            containerColor = Color.Transparent,
            contentWindowInsets = WindowInsets.safeDrawing.only(
                if (playingPage != null) WindowInsetsSides.Top + WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal
                else WindowInsetsSides.Top + WindowInsetsSides.Horizontal,
            ),
            snackbarHost = { SnackbarHost(snack) { data -> ListeningSnackbar(data) } },
            bottomBar = {
                if (playingPage == null) {
                    ListeningNavigation(
                        section, selected?.let(model::displayTitle), state,
                        toggle = toggle, change = { section = it },
                    )
                }
            },
        ) { bars ->
            if (playingPage != null) {
                NowPlaying(
                    model = model, track = playingPage, state = state, toggle = toggle, pick = pick, pickFolder = pickFolder,
                    library = openLibrary, settings = { section = Section.Settings }, layout = playerLayout,
                    modifier = Modifier.fillMaxSize().padding(bars),
                )
                return@Scaffold
            }
            BoxWithConstraints(Modifier.fillMaxSize().padding(bars), contentAlignment = Alignment.TopCenter) {
                if (section == Section.Listen) {
                    EditorialHome(model, pick, pickFolder, pickVideo, openLibrary = {
                        libraryView = LibraryView.All
                        query = ""
                        tagFilterKey = null
                        section = Section.Library
                    })
                    return@BoxWithConstraints
                }
                val window = ListeningWindow(maxWidth.value, maxHeight.value, LocalDensity.current.fontScale)
                val showPlaybackPreview = window.expanded && section == Section.Library
                val splitSettings = window.splitSettings && section == Section.Settings
                val tracks = model.tracks
                val browsingPlaylists = section == Section.Library && libraryView == LibraryView.Playlists
                val favorites = section == Section.Library && libraryView == LibraryView.Favorites
                val scope = if (favorites) tracks.filter(model::isFavorite) else tracks
                val tags = model.userTagSnapshot
                val taggedScope = if (canBrowseTags && selectedTag != null) {
                    scope.filter { tags?.matchesLibraryFilter(selectedTag, it.id) == true }
                } else scope
                val feed = when {
                    search.isEmpty -> taggedScope
                    else -> taggedScope.filter { search.matches(it.title, model.tagsFor(it)) }
                }
                val scroll = when {
                    browsingPlaylists -> key(playlistKey) { rememberLazyListState() }
                    section == Section.Library -> listState
                    else -> key(section, selected?.id) { rememberLazyListState() }
                }
                Row(Modifier.widthIn(max = if (showPlaybackPreview || splitSettings) 1_120.dp else 640.dp)
                    .fillMaxSize()) {
                    LazyColumn(
                        state = scroll,
                        contentPadding = PaddingValues(horizontal = if (window.narrow) 12.dp else 20.dp,
                            vertical = if (window.compactHeight) 8.dp else 14.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    ) {
                        item("header") {
                            if (section == Section.Settings) {
                                SectionMasthead(stringResource(section.title))
                                return@item
                            }
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                SectionMasthead(stringResource(section.title), Modifier.weight(1f))
                                if (section == Section.Library) {
                                    Box {
                                        FilledIconButton(onClick = { importOptions = true }, modifier = Modifier.size(48.dp)) {
                                            Icon(Icons.Default.Add, stringResource(R.string.add_more), Modifier.size(26.dp))
                                        }
                                        DropdownMenu(expanded = importOptions, onDismissRequest = { importOptions = false }) {
                                            DropdownMenuItem(text = { Text(stringResource(R.string.folder_choose_files)) },
                                                onClick = { importOptions = false; pick() })
                                            DropdownMenuItem(text = { Text(stringResource(R.string.video_add)) },
                                                enabled = !model.checkingVideo && model.importProgress == null &&
                                                    model.libraryNotice == null && !model.folderCommitting,
                                                onClick = { importOptions = false; addVideo() })
                                            DropdownMenuItem(text = { Text(stringResource(R.string.video_open)) },
                                                onClick = { importOptions = false; pickVideo() })
                                            DropdownMenuItem(text = { Text(stringResource(R.string.folder_choose)) },
                                                enabled = model.importProgress == null && model.libraryNotice == null && !model.folderCommitting,
                                                onClick = { importOptions = false; pickFolder() })
                                        }
                                    }
                                }
                            }
                        }
                        if (section == Section.Library && model.checkingVideo) {
                            item("checking-video") { Hint(stringResource(R.string.video_checking)) }
                        }
                        if (section != Section.Settings) model.importProgress?.let { progress ->
                            item("import-progress") {
                                ImportBatchProgress(model, progress)
                            }
                        }
                        if (section == Section.Library) model.importReport?.let { report ->
                            item("import-report") {
                                LocalImportSummary(report) { model.clearImportReport() }
                            }
                        }
                        if (section == Section.Library) item("library-filter") {
                            LibraryFilter(libraryView) { view ->
                                if (libraryView != view) {
                                    libraryView = view
                                    query = ""
                                }
                            }
                        }
                        if (section == Section.Settings) {
                            item("settings") { Preferences(model, playerLayout, moonlitCove, splitSettings) }
                        } else if (browsingPlaylists) {
                            localPlaylistItems(
                                model, playlistId, sortingPlaylist,
                                open = { playlistKey = it.value; sortingPlaylist = false },
                                back = { playlistKey = null; sortingPlaylist = false },
                                sort = { sortingPlaylist = it }, dialog = { playlistDialog = it },
                                play = { id, from -> if (model.startPlaylist(id, from) && !showPlaybackPreview) section = Section.Listen },
                            )
                        } else if (model.libraryNotice != null && tracks.isEmpty()) {
                            model.libraryNotice?.let { problem ->
                                item("library-notice") { Hint(stringResource(problem)) }
                            }
                        } else {
                            if (section == Section.Library) {
                                if (tracks.isNotEmpty() && (!favorites || scope.isNotEmpty())) {
                                    item("search") { LibrarySearchBar(query, onChange = { query = it }) }
                                }
                                if (tags?.tags?.isNotEmpty() == true || selectedTag != null || model.userTagsUnavailable) {
                                    item("tag-filter") {
                                        LibraryTagFilter(
                                            snapshot = tags, selection = selectedTag,
                                            unavailable = model.userTagsUnavailable,
                                            choose = { tagFilterKey = it?.value?.toString() },
                                        )
                                    }
                                }
                                when {
                                    favorites && scope.isEmpty() -> item("empty-favorites") {
                                        EmptyFavorites { libraryView = LibraryView.All; query = ""; tagFilterKey = null }
                                    }
                                    tracks.isEmpty() -> item("empty") { EmptyLibrary(pick) }
                                    selectedTag != null && tags != null && taggedScope.isEmpty() ->
                                        item("no-tag-matches") { Hint(stringResource(R.string.library_tag_filter_no_matches)) }
                                    selectedTag != null && tags == null -> Unit // The filter row explains loading or failure.
                                    !search.isEmpty && feed.isEmpty() -> if (model.hasPendingTags(taggedScope)) {
                                        item("reading-track-tags") { Hint(stringResource(R.string.library_reading_tags)) }
                                    } else {
                                        item("no-matches") { NoSearchMatches { query = "" } }
                                    }
                                    else -> Unit
                                }
                            }
                            if (feed.isNotEmpty()) {
                                item("summary") {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Box(Modifier.size(24.dp, 2.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                                        Text(
                                            text = if (feed.size == 1) stringResource(R.string.one_track)
                                                else stringResource(R.string.count, feed.size),
                                            modifier = Modifier.weight(1f).semantics { heading() },
                                            style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                    }
                                }
                            }
                            items(feed, key = { it.id.value }) { track ->
                                TrackRow(
                                    track, track == selected, state.isPlaying, tags = model.tagsFor(track),
                                    play = {
                                        val accepted = model.start(track, feed)
                                        if (accepted && track != selected && !showPlaybackPreview) section = Section.Listen
                                    },
                                    favorite = model.isFavorite(track),
                                    onFavorite = { model.toggleFavorite(track) },
                                    place = if (section == Section.Library && model.canPlaceUpcoming(track)) {
                                        { position -> model.placeUpcoming(track, position) }
                                    } else null,
                                    editTags = if (section == Section.Library && track.retained) ({ tagTrack = track }) else null,
                                    remove = if (section == Section.Library && !favorites) ({ removal = track }) else null,
                                )
                            }
                            if (section == Section.Library && !favorites && tracks.isNotEmpty()) {
                                item("info") { Hint(stringResource(R.string.local_hint)) }
                            }
                        }
                    }
                    if (showPlaybackPreview) {
                        LibraryPlaybackPreview(model, selected, onOpen = { section = Section.Listen },
                            modifier = Modifier.width(280.dp).padding(end = 18.dp, top = 18.dp))
                    }
                }
            }
        }

        model.localVideo?.let { clip ->
            key(clip) { LocalVideoDialog(model, clip, playerLayout, model::dismissLocalVideo) }
        }
        FolderImportDialogs(model)
        LocalPlaylistDialogs(model, playlistDialog, close = { playlistDialog = null },
            created = { playlistKey = it.value },
            deleted = { id ->
                if (playlistKey == id.value) { playlistKey = null; sortingPlaylist = false }
            })
        tagTrack?.let { track -> LocalUserTagsDialog(model, track) { tagTrack = null } }
        removal?.let { track ->
            AlertDialog(
                onDismissRequest = { removal = null },
                title = { Text(stringResource(R.string.remove_title)) },
                text = { Text(stringResource(if (track.isLocalVideo) R.string.video_remove_hint else R.string.remove_hint)) },
                confirmButton = {
                    TextButton(onClick = { model.remove(track); removal = null }) {
                        Text(stringResource(R.string.remove_confirm))
                    }
                },
                dismissButton = {
                    TextButton(onClick = { removal = null }) { Text(stringResource(R.string.cancel)) }
                },
            )
        }
    }
}

@Composable
private fun LibraryPlaybackPreview(model: ListeningModel, track: Track?, onOpen: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier.verticalScroll(rememberScrollState()).padding(start = 12.dp, bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.GraphicEq, null, Modifier.size(18.dp), tint = colors.primary)
            Text(
                stringResource(R.string.library_playback_preview), Modifier.semantics { heading() },
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                letterSpacing = .5.sp, color = colors.primary,
            )
        }
        if (track == null) {
            HorizontalDivider(color = colors.outlineVariant)
            Hint(stringResource(R.string.library_playback_empty))
        } else {
            val sleeveRatio = if (LocalDensity.current.fontScale > 1.25f) 1.65f else 1.40f
            Box(
                Modifier.fillMaxWidth().aspectRatio(sleeveRatio).clip(MaterialTheme.shapes.large)
                    .background(colors.surface),
                contentAlignment = Alignment.Center,
            ) {
                // Look up one selected audio cover. A private video never needs to open
                // or decode a frame just to occupy the Library preview.
                if (track.isLocalVideo) {
                    Icon(Icons.Default.Movie, null, Modifier.size(36.dp), tint = colors.primary)
                } else {
                    PlayerArtwork(track, Modifier.matchParentSize())
                }
            }
            Text(
                model.displayTitle(track), style = MaterialTheme.typography.headlineSmall,
                fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium,
                maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
            Button(onClick = onOpen, modifier = Modifier.heightIn(min = 48.dp)) {
                Icon(Icons.Default.OpenInFull, null, Modifier.size(17.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.library_open_player))
            }
            val upcoming = model.upcoming.firstOrNull()
            if (upcoming != null) {
                HorizontalDivider(color = colors.outlineVariant)
                Text(stringResource(R.string.queue_next_title, model.displayTitle(upcoming)),
                    style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ListeningSnackbar(data: SnackbarData) {
    val scheme = MaterialTheme.colorScheme
    val container = scheme.inverseSurface
    val foreground = scheme.inverseOnSurface
    // Screen accents are paired with the normal surface, not the inverse notice.
    val tintedAction = lerp(foreground, scheme.primary, .42f)
    val a = tintedAction.luminance() + .05f
    val b = container.luminance() + .05f
    val action = if (maxOf(a, b) / minOf(a, b) >= 4.5f) tintedAction else foreground
    Snackbar(
        snackbarData = data,
        actionOnNewLine = data.visuals.actionLabel != null && LocalDensity.current.fontScale >= 1.35f,
        containerColor = container,
        contentColor = foreground,
        actionColor = action,
        actionContentColor = action,
        dismissActionContentColor = foreground,
    )
}

@Composable
private fun ListeningNavigation(
    section: Section, title: String?, state: AudioState, toggle: () -> Unit, change: (Section) -> Unit,
) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().windowInsetsPadding(
            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
        ).padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val density = LocalDensity.current
        // A keyboard on a very shallow window must leave room for the focused field.
        if (maxHeight < 208.dp && WindowInsets.ime.getBottom(density) > 0) return@BoxWithConstraints
        val dock = listeningDock(maxWidth.value, maxHeight.value, density.fontScale)
        val inline = title != null && dock.inline
        val line = MaterialTheme.colorScheme.primary.copy(alpha = .12f)
        NavigationSurface(maxWidth = if (inline) 960.dp else 600.dp) {
            if (inline) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(.42f)) {
                        MiniPlayerShortcut(title, state, { change(Section.Listen) }, toggle, dock.iconShortcut)
                    }
                    VerticalDivider(Modifier.height(28.dp), color = line)
                    Box(Modifier.weight(.58f)) { SectionTabs(section, dock.iconTabs, change) }
                }
            } else {
                Column {
                    if (title != null) {
                        MiniPlayerShortcut(title, state, { change(Section.Listen) }, toggle, dock.iconShortcut)
                        HorizontalDivider(color = line)
                    }
                    SectionTabs(section, dock.iconTabs, change)
                }
            }
        }
    }
}

@Composable
private fun SectionTabs(section: Section, iconsOnly: Boolean, change: (Section) -> Unit) {
    val tabs = Section.entries
    val labels = tabs.map { stringResource(it.title) }
    val style = MaterialTheme.typography.labelMedium
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val minimums = remember(labels, style, measurer, density) {
        labels.map { label ->
            val textWidth = measurer.measure(AnnotatedString(label), style = style,
                softWrap = false, maxLines = 1).size.width
            with(density) { maxOf(48.dp.roundToPx(), textWidth + 4.dp.roundToPx()) }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(6.dp)) {
        // Unequal widths only when they prevent wrapping without making the other tabs too small.
        val widths = if (!iconsOnly && constraints.hasBoundedWidth)
            fittedNavigationWidths(constraints.maxWidth, minimums) else null
        Row(Modifier.fillMaxWidth().selectableGroup().height(IntrinsicSize.Min)) {
            tabs.forEachIndexed { index, tab ->
                val active = section == tab
                val colors = MaterialTheme.colorScheme
                val color = when {
                    active && !LocalHomeGlass.current.translucent -> colors.onSecondaryContainer
                    active -> colors.primary
                    else -> colors.onSurfaceVariant
                }
                val width = if (widths == null) Modifier.weight(1f)
                    else Modifier.width(with(density) { widths[index].toDp() })
                Column(
                    modifier = width.homeGlassTab(active)
                        .selectable(active, role = Role.Tab, onClick = { change(tab) })
                        .fillMaxHeight().heightIn(min = if (iconsOnly) 48.dp else 58.dp).padding(vertical = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                ) {
                    Icon(tab.icon, if (iconsOnly) labels[index] else null, tint = color, modifier = Modifier.size(22.dp))
                    if (!iconsOnly) Text(labels[index], color = color, style = style, textAlign = TextAlign.Center)
                }
            }
        }
    }
}

@Composable
private fun MiniPlayerShortcut(
    title: String, state: AudioState, open: () -> Unit, toggle: () -> Unit, iconOnly: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val openLabel = stringResource(R.string.library_open_player)
    val largeText = LocalDensity.current.fontScale >= 1.5f
    Row(
        Modifier.fillMaxWidth().padding(end = 8.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // The shortcut and the transport are separate buttons, not nested click targets.
        Row(
            Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = openLabel, onClick = open)
                .semantics { contentDescription = title }
                .heightIn(min = 48.dp).padding(start = if (iconOnly) 8.dp else 18.dp,
                    end = 8.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (iconOnly) Arrangement.Center else Arrangement.spacedBy(10.dp),
        ) {
            if (iconOnly || !largeText) {
                Icon(Icons.Default.GraphicEq, null, Modifier.size(22.dp), tint = colors.primary)
            }
            if (!iconOnly) {
                Text(
                    title, Modifier.weight(1f).clearAndSetSemantics { },
                    color = colors.onSurface, maxLines = if (largeText) 2 else 1, overflow = TextOverflow.Ellipsis,
                )
                Icon(Icons.Default.NorthEast, null, Modifier.size(16.dp), tint = colors.onSurfaceVariant)
            }
        }
        VerticalDivider(Modifier.height(24.dp), color = colors.onSurfaceVariant.copy(alpha = .22f))
        IconButton(onClick = toggle, modifier = Modifier.size(48.dp)) { PlaybackIcon(state) }
    }
}

@Composable
private fun NavigationSurface(maxWidth: Dp, content: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val glass = LocalHomeGlass.current
    val shape = MaterialTheme.shapes.extraLarge
    val alpha = if (glass.translucent) .82f + glass.finish.opacity * .17f else 1f
    val line = colors.onSurface.copy(alpha = if (glass.translucent) .07f + glass.finish.edge * .14f else .16f)
    Surface(
        modifier = Modifier.widthIn(max = maxWidth).fillMaxWidth().border(1.dp, line, shape),
        shape = shape, color = colors.surface.copy(alpha = alpha), contentColor = colors.onSurface,
        content = content,
    )
}

@Composable
internal fun ImportBatchProgress(model: ListeningModel, progress: LocalImportProgress) {
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.import_progress, progress.processed, progress.total))
            Hint(stringResource(R.string.import_remaining, progress.total - progress.processed))
            if (progress.total > 0) {
                LinearProgressIndicator(
                    progress = { progress.processed.toFloat() / progress.total.toFloat() },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            if (model.stoppingImport) Hint(stringResource(R.string.import_stopping))
            else TextButton(onClick = model::stopImport, enabled = progress.processed < progress.total,
                modifier = Modifier.heightIn(min = 48.dp)) {
                Text(stringResource(R.string.import_stop))
            }
        }
    }
}

@Composable
private fun LocalImportSummary(report: LocalImportReport, close: () -> Unit) {
    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(stringResource(if (report.stopped) R.string.import_stopped else R.string.import_results),
                Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            Hint(stringResource(R.string.import_counts, report.added, report.existing, report.failed))
            if (report.sessionOnly > 0) Hint(stringResource(R.string.import_session_count, report.sessionOnly))
            if (report.capacity > 0) Hint(stringResource(R.string.import_limit_count, report.capacity))
            if (report.notProcessed > 0) Hint(stringResource(R.string.import_unprocessed_count, report.notProcessed))
            if (report.failed > 0 && !report.storageBlocked) Hint(stringResource(R.string.import_retry_hint))
            if (report.storageBlocked) Hint(stringResource(R.string.error_library_storage))
            TextButton(onClick = close) { Text(stringResource(R.string.import_close)) }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun LibraryFilter(view: LibraryView, change: (LibraryView) -> Unit) {
    val tabs = LibraryView.entries
    val labels = tabs.map { stringResource(it.label) }
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.titleSmall
    val density = LocalDensity.current
    val gap = 4.dp
    val horizontalPadding = 4.dp
    val minimums = labels.map { label ->
        // Selection must not move or wrap the tabs. Account for both actual
        // weights, fallback fonts, and system (including nonlinear) text scale.
        val text = AnnotatedString(label)
        val ink = listOf(FontWeight.Medium, FontWeight.Bold).maxOf { weight ->
            measurer.measure(text, style = style.copy(fontWeight = weight), softWrap = false, maxLines = 1).size.width
        }
        with(density) {
            maxOf(48.dp.roundToPx(), ink + 2 * horizontalPadding.roundToPx() + 2.dp.roundToPx())
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val lines = libraryFilterLines(constraints.maxWidth, with(density) { gap.roundToPx() }, minimums)
        val stacked = lines.size == tabs.size
        Column(Modifier.fillMaxWidth().selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(if (stacked) 0.dp else gap)) {
            lines.forEach { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    line.widths.forEachIndexed { offset, width ->
                        val index = line.first + offset
                        LibraryTab(tabs[index], labels[index], view,
                            Modifier.width(with(density) { width.toDp() }), stacked, change)
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryTab(
    tab: LibraryView, label: String, view: LibraryView, modifier: Modifier, stacked: Boolean,
    change: (LibraryView) -> Unit,
) {
    val active = tab == view
    val colors = MaterialTheme.colorScheme
    val ink = when {
        !active -> colors.onSurfaceVariant
        stacked -> colors.primary
        LocalHomeGlass.current.translucent -> colors.onSurface
        else -> colors.onSecondaryContainer
    }
    val surface = if (stacked) modifier else modifier.homeGlassTab(active)
    Box(
        surface.selectable(active, role = Role.Tab, onClick = { change(tab) }).heightIn(min = 48.dp),
        contentAlignment = if (stacked) Alignment.CenterStart else Alignment.Center,
    ) {
        Text(
            label,
            Modifier.padding(horizontal = if (stacked) 14.dp else 4.dp, vertical = 10.dp),
            color = ink,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
            textAlign = if (stacked) TextAlign.Start else TextAlign.Center,
        )
        if (active) {
            val mark = if (stacked) Modifier.size(3.dp, 26.dp)
                else Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp).size(24.dp, 2.dp)
            Box(mark.background(ink, CircleShape))
        }
    }
}

@Composable
private fun EmptyFavorites(showAll: () -> Unit) {
    LibraryBlank(
        Icons.Default.FavoriteBorder, stringResource(R.string.empty_favorites),
        stringResource(R.string.favorites_hint),
    ) {
        TextButton(onClick = showAll, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.all_tracks))
        }
    }
}

@Composable
private fun LibrarySearchBar(query: String, onChange: (String) -> Unit) {
    val focus = LocalFocusManager.current
    OutlinedTextField(
        value = query,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.library_search)) },
        singleLine = true,
        shape = MaterialTheme.shapes.large,
        colors = OutlinedTextFieldDefaults.colors(
            unfocusedContainerColor = MaterialTheme.colorScheme.surface,
            focusedContainerColor = MaterialTheme.colorScheme.surface,
            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
            focusedBorderColor = MaterialTheme.colorScheme.primary,
        ),
        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = { onChange("") }) {
                    Icon(Icons.Default.Clear, contentDescription = stringResource(R.string.library_clear_search))
                }
            }
        } else null,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
    )
}

@Composable
private fun LibraryTagFilter(
    snapshot: LocalTagSnapshot?, selection: LocalUserTagId?, unavailable: Boolean,
    choose: (LocalUserTagId?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val current = snapshot?.tags?.firstOrNull { it.id == selection }
    val status = current?.name ?: stringResource(R.string.library_tag_filter_all)
    if (unavailable || snapshot == null) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val detail = when {
                !unavailable -> R.string.library_tag_filter_loading
                selection == null -> R.string.library_tag_filter_unavailable
                snapshot != null -> R.string.library_tag_filter_previous
                else -> R.string.library_tag_filter_pending
            }
            Hint(stringResource(detail))
            current?.let { Text(it.name, style = MaterialTheme.typography.titleSmall) }
            if (selection != null) {
                TextButton(onClick = { choose(null) }, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.library_tag_filter_clear))
                }
            }
        }
        return
    }
    Box(Modifier.fillMaxWidth()) {
        TextButton(
            onClick = { expanded = true },
            modifier = Modifier.heightIn(min = 48.dp).semantics { stateDescription = status },
            colors = ButtonDefaults.textButtonColors(
                contentColor = if (current == null) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.primary,
            ),
        ) {
            Icon(Icons.AutoMirrored.Filled.Label, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            val title = if (current == null) stringResource(R.string.library_tag_filter)
                else stringResource(R.string.library_tag_filter_selected, current.name)
            Text(title, modifier = Modifier.weight(1f, fill = false), maxLines = 2, overflow = TextOverflow.Ellipsis)
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(
            expanded = expanded, onDismissRequest = { expanded = false },
            modifier = Modifier.widthIn(max = 320.dp).heightIn(max = 420.dp),
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.library_tag_filter_clear)) },
                modifier = Modifier.semantics { selected = selection == null },
                onClick = { expanded = false; choose(null) },
            )
            snapshot.tags.forEach { tag ->
                val active = selection == tag.id
                DropdownMenuItem(
                    text = { Text(tag.name, maxLines = 3, overflow = TextOverflow.Ellipsis) },
                    trailingIcon = if (active) ({ Icon(Icons.Default.Check, contentDescription = null) }) else null,
                    modifier = Modifier.semantics { selected = active },
                    onClick = { expanded = false; choose(tag.id) },
                )
            }
        }
    }
}

@Composable
private fun NoSearchMatches(onClear: () -> Unit) {
    LibraryBlank(
        Icons.Default.Search, stringResource(R.string.library_no_matches),
        stringResource(R.string.library_search_hint),
    ) {
        TextButton(onClick = onClear, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.library_clear_search))
        }
    }
}

@Composable
private fun EmptyLibrary(pick: () -> Unit) {
    LibraryBlank(
        Icons.Default.LibraryMusic, stringResource(R.string.empty_library), stringResource(R.string.local_hint),
    ) {
        Button(onClick = pick, modifier = Modifier.heightIn(min = 48.dp)) {
            Icon(Icons.Default.Add, contentDescription = null)
            Spacer(Modifier.width(6.dp))
            Text(stringResource(R.string.add_file))
        }
    }
}

@Composable
internal fun FavoriteButton(
    track: Track, favorite: Boolean, onToggle: () -> Unit,
    modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.primary,
    title: String = track.title,
) {
    IconToggleButton(
        checked = favorite,
        onCheckedChange = { onToggle() },
        modifier = modifier.size(48.dp),
    ) {
        Icon(
            if (favorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
            stringResource(if (favorite) R.string.favorite_remove else R.string.favorite_add, title),
            tint = tint,
        )
    }
}

@Composable
private fun TrackRow(
    track: Track, selected: Boolean, playing: Boolean, tags: LocalTrackTags?, play: () -> Unit,
    favorite: Boolean, onFavorite: () -> Unit, remove: (() -> Unit)?, editTags: (() -> Unit)?,
    place: ((QueuePlacement) -> Unit)?,
) {
    val title = audioDisplayTitle(track.title, tags)
    val colors = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    val largeText = fontScale >= 1.5f
    val active = playing && selected
    val menu = place != null || remove != null
    val controls = 1 + (if (editTags != null) 1 else 0) + (if (menu) 1 else 0)
    val actions: @Composable (Boolean) -> Unit = { tagsInMenu ->
        FavoriteButton(
            track, favorite, onFavorite, title = title,
            tint = if (favorite) colors.primary else colors.onSurfaceVariant,
        )
        if (editTags != null && !tagsInMenu) {
            IconButton(onClick = editTags, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.Label, stringResource(R.string.user_tags_edit_track, title), Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (menu) {
            var expanded by remember(track.id, place != null, remove != null, tagsInMenu) { mutableStateOf(false) }
            Box {
                IconButton(onClick = { expanded = true }, modifier = Modifier.size(48.dp)) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.queue_track_actions, title), tint = colors.onSurfaceVariant)
                }
                DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                    if (editTags != null && tagsInMenu) {
                        val label = stringResource(R.string.user_tags_edit_track, title)
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.user_tags_title), Modifier.clearAndSetSemantics {}) },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.Label, null, Modifier.size(20.dp)) },
                            modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = label },
                            onClick = { expanded = false; editTags() },
                        )
                    }
                    if (place != null) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.queue_add_next)) },
                            onClick = { expanded = false; place(QueuePlacement.Next) },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.queue_add_end)) },
                            onClick = { expanded = false; place(QueuePlacement.End) },
                        )
                    }
                    if (remove != null) {
                        if (place != null || tagsInMenu) HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.remove)) },
                            onClick = { expanded = false; remove() },
                        )
                    }
                }
            }
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Reserve 60dp for the sleeve and gap, 48dp per action. At 360dp an
        // existing overflow can give the title 164dp instead of just 116dp.
        val tagsInMenu = editTags != null && menu && !largeText &&
            maxWidth >= (60 + 48 * 2 + 144 * fontScale).dp &&
            maxWidth < (60 + 48 * 3 + 168 * fontScale).dp
        val inlineControls = if (tagsInMenu) controls - 1 else controls
        val stacked = largeText || maxWidth < (60 + 48 * inlineControls + 112 * fontScale).dp
        Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).semantics { this.selected = selected }
                        .clickable(onClick = play, role = Role.Button)
                        .heightIn(min = 64.dp).padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    LibrarySleeve(
                        if (active) Icons.Default.Pause else Icons.Default.PlayArrow,
                        stringResource(if (active) R.string.pause else R.string.play),
                        seed = track.id.hashCode(), selected = selected,
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            title, style = MaterialTheme.typography.titleMedium,
                            color = if (selected) colors.primary else colors.onSurface,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = if (largeText) 4 else if (tagsInMenu) 3 else 2, overflow = TextOverflow.Ellipsis,
                        )
                        val credits = tags?.credits
                        if (credits != null) {
                            Text(credits, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                                maxLines = if (largeText) 3 else 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (credits == null || !track.retained || track.isLocalVideo) {
                            Hint(stringResource(track.sourceLabel))
                        }
                    }
                }
                if (!stacked) actions(tagsInMenu)
            }
            if (stacked) Row(Modifier.align(Alignment.End)) { actions(false) }
            HorizontalDivider(Modifier.padding(start = 60.dp), color = colors.outlineVariant.copy(alpha = .55f))
        }
    }
}

@Composable
private fun PlaybackIcon(state: AudioState) {
    when {
        state.error -> Icon(Icons.Default.Refresh, stringResource(R.string.retry))
        state.isPlaying -> Icon(Icons.Default.Pause, stringResource(R.string.pause))
        else -> Icon(Icons.Default.PlayArrow, stringResource(R.string.play))
    }
}

internal fun timeLabel(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1000
    return if (seconds >= 3600) {
        String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    } else {
        String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
    }
}

@Composable
private fun SectionMasthead(title: String, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().padding(top = 4.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Default.GraphicEq, null, Modifier.size(18.dp), tint = colors.primary)
            Text(stringResource(R.string.app_name), color = colors.primary, style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold, letterSpacing = 1.25.sp)
        }
        Text(title, Modifier.semantics { heading() },
            color = colors.onBackground, fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium,
            fontSize = 38.sp, lineHeight = 44.sp)
    }
}

@Composable
private fun Preferences(
    model: ListeningModel, playerLayout: PlayerLayoutPreference, moonlitCove: MoonlitCovePreference,
    split: Boolean,
) {
    DisposableEffect(model) {
        onDispose { model.saveGlass() }
    }
    // Keep both groups at the same composition sites when changing column count.
    // In particular, don't recreate the Files launcher or discard extension drafts.
    // Use explicit widths, not weights: ChoiceGrid contains a BoxWithConstraints
    // and cannot answer FlowRow's intrinsic-size queries for weighted children.
    val pane = Modifier.fillMaxWidth(if (split) .48f else 1f)
    FlowRow(
        Modifier.fillMaxWidth(), maxItemsInEachRow = if (split) 2 else 1,
        horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(pane, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            AppearancePreferences(model)
        }
        Column(pane, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            ListeningPreferences(model, playerLayout, moonlitCove)
        }
    }
}

@Composable
private fun AppearancePreferences(model: ListeningModel) {
    val compactLabels = LocalConfiguration.current.locales[0].language == "zh"
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingTitle(stringResource(R.string.theme_style))
        ChoiceGrid(ThemeStyle.entries, if (compactLabels) 84.dp else 100.dp, maxColumns = 3) { option ->
            val active = option == model.style
            val name = stringResource(when (option) {
                ThemeStyle.Mist -> R.string.style_mist
                ThemeStyle.RecordRoom -> R.string.style_record_room
                ThemeStyle.Minimal -> R.string.style_minimal
            })
            val colors = MaterialTheme.colorScheme
            Column(
                Modifier.fillMaxWidth().option(active) { model.choose(option) }.padding(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(7.dp),
            ) {
                Box(Modifier.fillMaxWidth().height(54.dp).clip(MaterialTheme.shapes.medium)
                    .background(colors.background), contentAlignment = Alignment.Center) {
                    StylePreview(option, model.palette, Modifier.size(width = 74.dp, height = 45.dp))
                    if (active) SettingCheck(Modifier.align(Alignment.TopEnd).padding(4.dp))
                }
                Text(name, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center,
                    color = if (active) colors.primary else colors.onSurface,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingTitle(stringResource(R.string.palette))
        ChoiceGrid(Palette.entries, if (compactLabels) 98.dp else 147.dp, maxColumns = 3) { option ->
            val active = option == model.palette
            Row(
                Modifier.fillMaxWidth().option(active) { model.choose(option) }
                    .heightIn(min = 52.dp).padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(width = 34.dp, height = 28.dp), contentAlignment = Alignment.Center) {
                    PaletteSwatch(option, Modifier.matchParentSize())
                    if (active) SettingCheck(Modifier.align(Alignment.BottomEnd))
                }
                Text(stringResource(option.label), style = MaterialTheme.typography.labelLarge,
                    color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }

    Panel(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 9.dp)) {
            val tuning = model.glass
            Row(
                Modifier.fillMaxWidth().toggleable(tuning.enabled, role = Role.Switch, onValueChange = model::setTranslucent)
                    .heightIn(min = 56.dp).padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(stringResource(R.string.glass), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold)
                    Hint(stringResource(R.string.glass_hint))
                }
                Switch(checked = tuning.enabled, onCheckedChange = null)
            }
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 10.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = .13f),
            )
            if (LocalDensity.current.fontScale < 1.5f && !moonlitSystemHighContrast()) {
                GlassFinishSample(Modifier.padding(bottom = 10.dp))
            }
            EffectControl(stringResource(R.string.glass_frost), tuning.frost, tuning.enabled,
                model::previewFrost, model::saveGlass)
            EffectControl(stringResource(R.string.glass_highlight), tuning.highlight, tuning.enabled,
                model::previewHighlight, model::saveGlass)
            TextButton(onClick = model::resetGlass, modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                Icon(Icons.Default.RestartAlt, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.glass_reset))
            }
        }
    }
}

@Composable
private fun ListeningPreferences(
    model: ListeningModel, playerLayout: PlayerLayoutPreference, moonlitCove: MoonlitCovePreference,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SettingTitle(stringResource(R.string.language))
        Column(Modifier.fillMaxWidth().selectableGroup().padding(top = 2.dp)) {
            Language.entries.forEach { option ->
                val name = option.autonym ?: stringResource(R.string.system_language)
                Choice(name, option == model.language, { model.choose(option) })
            }
        }
    }
    Surface(shape = MaterialTheme.shapes.large, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) { AppVolumeControl(model) }
    }
    Hint(stringResource(R.string.playback_hint))
    BuiltInExtensionsSetting(playerLayout, moonlitCove)
    WebDavAddressPreview()
    SettingTitle(stringResource(R.string.backup_preview_title))
    PortableBackupPreviewCard()
}

@Composable
private fun PaletteSwatch(palette: Palette, modifier: Modifier) {
    Canvas(modifier.clip(RoundedCornerShape(6.dp))) {
        drawRect(palette.seed)
        drawRect(palette.haze, Offset(size.width * .46f, 0f), Size(size.width * .32f, size.height))
        drawRect(palette.sun, Offset(size.width * .78f, 0f), Size(size.width * .22f, size.height))
    }
}

@Composable
private fun SettingCheck(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Icon(Icons.Default.Check, null,
        modifier.size(18.dp).background(colors.primary, CircleShape).padding(2.dp), tint = colors.onPrimary)
}


@Composable
private fun AppVolumeControl(model: ListeningModel) {
    DisposableEffect(model) { onDispose { model.saveAppVolume() } }
    EffectControl(
        stringResource(R.string.app_volume), model.appVolume / 100f, true,
        model::previewAppVolume, model::saveAppVolume, steps = 0,
    )
    AppVolumeFineControls(model)
    Hint(stringResource(R.string.app_volume_hint))
}

@Composable
private fun AppVolumeFineControls(model: ListeningModel) {
    val lower = stringResource(R.string.volume_fine_decrease)
    val higher = stringResource(R.string.volume_fine_increase)
    fun step(delta: Int) {
        val current = model.appVolume
        val next = (current + delta).coerceIn(0, 100)
        if (next == current) return
        model.previewAppVolume(next / 100f)
        model.saveAppVolume()
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(
            onClick = { step(-1) }, enabled = model.appVolume > 0,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = lower },
        ) { Text("−1%", Modifier.clearAndSetSemantics {}) }
        OutlinedButton(
            onClick = { step(1) }, enabled = model.appVolume < 100,
            modifier = Modifier.weight(1f).heightIn(min = 48.dp).semantics { contentDescription = higher },
        ) { Text("+1%", Modifier.clearAndSetSemantics {}) }
    }
}

// Player overlays share the transport's night colours, not the Settings volume row.
private fun playerSoundColors(highContrast: Boolean): ColorScheme {
    val panel = if (highContrast) Color.Black else lerp(Color.Black, PlayerInk, .8f)
    val accent = if (highContrast) Color.White else PlayerAmber
    return darkColorScheme(
        surface = panel, surfaceContainerHigh = panel, surfaceTint = panel,
        onSurface = Color.White, onSurfaceVariant = if (highContrast) Color.White else PlayerIvory,
        primary = accent, onPrimary = panel, secondaryContainer = lerp(PlayerInk, PlayerMuted, .6f),
        outlineVariant = if (highContrast) Color.White else PlayerMuted.copy(alpha = .56f),
    )
}

@Composable
internal fun PlayerSoundDialog(
    onDismissRequest: () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    title: (@Composable () -> Unit)? = null,
    dismissButton: (@Composable () -> Unit)? = null,
) {
    val highContrast = moonlitSystemHighContrast()
    val colors = remember(highContrast) { playerSoundColors(highContrast) }
    MaterialTheme(colorScheme = colors) {
        val edge = colors.outlineVariant
        val rim = Brush.verticalGradient(listOf(colors.primary.copy(alpha = edge.alpha), edge))
        AlertDialog(
            modifier = Modifier.border(1.dp, rim, AlertDialogDefaults.shape),
            onDismissRequest = onDismissRequest, title = title, text = text,
            confirmButton = confirmButton, dismissButton = dismissButton,
        )
    }
}

@Composable
internal fun AppVolumeButton(
    model: ListeningModel, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current,
) {
    var open by remember { mutableStateOf(false) }
    val percent = stringResource(R.string.glass_percent, model.appVolume)
    val symbol = when (model.appVolume) {
        0 -> Icons.Default.VolumeOff
        in 1..49 -> Icons.Default.VolumeDown
        else -> Icons.Default.VolumeUp
    }
    IconButton(
        onClick = { open = true },
        modifier = modifier.size(48.dp).semantics { stateDescription = percent },
    ) { Icon(symbol, stringResource(R.string.app_volume), tint = tint) }
    if (open) {
        PlayerSoundDialog(
            onDismissRequest = { open = false },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) { AppVolumeControl(model) }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text(stringResource(R.string.playlists_done)) }
            },
        )
    }
}

@Composable
private fun SettingTitle(title: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(2f, fill = false).semantics { heading() },
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurface.copy(alpha = .18f))
    }
}

@Composable
private fun <T> ChoiceGrid(
    choices: List<T>,
    minCellWidth: Dp,
    maxColumns: Int,
    item: @Composable (T) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = 8.dp
        val width = minCellWidth * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val columns = ((maxWidth + gap) / (width + gap)).toInt().coerceIn(1, maxColumns)
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(gap)) {
            choices.chunked(columns).forEach { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    line.forEach { entry ->
                        Box(Modifier.weight(1f)) { item(entry) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Modifier.option(active: Boolean, select: () -> Unit): Modifier {
    val shape = MaterialTheme.shapes.large
    val colors = MaterialTheme.colorScheme
    return clip(shape)
        .background(if (active) colors.primary.copy(alpha = .11f) else colors.surface)
        .border(1.dp, if (active) colors.primary.copy(alpha = .68f) else colors.onSurface.copy(alpha = .12f), shape)
        .selectable(active, role = Role.RadioButton, onClick = select)
}

@Composable
private fun EffectControl(
    title: String,
    value: Float,
    enabled: Boolean,
    preview: (Float) -> Unit,
    save: () -> Unit,
    steps: Int = EFFECT_INTERVALS - 1,
) {
    val percent = stringResource(R.string.glass_percent, (value * 100).roundToInt())
    Row(Modifier.fillMaxWidth().clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(percent, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
    }
    Slider(
        value = value,
        onValueChange = preview,
        onValueChangeFinished = save,
        enabled = enabled,
        valueRange = 0f..1f,
        steps = steps,
        modifier = Modifier.semantics {
            contentDescription = title
            stateDescription = percent
        },
    )
}

@Composable
private fun Choice(title: String, active: Boolean, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth()) {
        HorizontalDivider(color = colors.onSurface.copy(alpha = .13f))
        Row(
            Modifier.fillMaxWidth()
                .background(if (active) colors.primary.copy(alpha = .085f) else Color.Transparent)
                .selectable(active, role = Role.RadioButton, onClick = choose)
                .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, Modifier.weight(1f), color = if (active) colors.primary else colors.onSurface,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal)
            RadioButton(selected = active, onClick = null)
        }
    }
}
