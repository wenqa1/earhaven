package com.pcxx.earhaven.nativeapp.features

import android.Manifest
import android.animation.ValueAnimator
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import com.pcxx.earhaven.nativeapp.domain.AudioItem
import com.pcxx.earhaven.nativeapp.domain.ImportStage
import com.pcxx.earhaven.nativeapp.domain.playNextDestination
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Locale

private val Paper = Color(0xFF171615)
private val Ink = Color(0xFFF5F1E9)
private val MutedInk = Color(0xFFBEB9B0)
private val Ember = Color(0xFFE89569)
private val SoftLine = Color(0xFF38342F)
private val CardSurface = Color(0xFF24211F)
private val RaisedSurface = Color(0xFF302A25)
private val SelectedSurface = Color(0xFF3A2D25)
private val ImportTaskIndicatorSize = 6.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EarhavenScreen(model: PlayerPresentation, launcherIcon: Int) {
    val playback by model.state.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var homeFeed by rememberSaveable { mutableIntStateOf(0) }
    var libraryQuery by rememberSaveable { mutableStateOf("") }
    var focusLibrarySearch by rememberSaveable { mutableStateOf(false) }
    val searchFocusRequester = remember { FocusRequester() }
    var showPlayer by rememberSaveable { mutableStateOf(false) }
    var showQueue by rememberSaveable { mutableStateOf(false) }
    val homeScroll = rememberLazyListState()
    val recentScroll = rememberLazyListState()
    val coverScroll = rememberLazyListState()
    val libraryScroll = rememberLazyListState()
    val playTrack: (AudioItem) -> Unit = { track ->
        model.play(track.id)
        showPlayer = true
    }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var pickerOpen by rememberSaveable { mutableStateOf(false) }
    var pickerLaunchFailed by rememberSaveable { mutableStateOf(false) }
    var refreshingLibrary by rememberSaveable { mutableStateOf(false) }
    var showVideoImports by rememberSaveable { mutableStateOf(false) }
    var newestSeenVideoId by rememberSaveable { mutableStateOf<String?>(null) }
    val videoImports by model.videoImports.collectAsState()
    val newestVideoJob = videoImports.maxByOrNull { it.job.createdAt }?.job
    val pendingVideoCount = videoImports.count {
        when (it.job.stage) {
            ImportStage.DONE, ImportStage.CANCELED -> false
            ImportStage.FAILED -> it.canRetry
            else -> true
        }
    }
    LaunchedEffect(newestVideoJob?.id) {
        val job = newestVideoJob ?: return@LaunchedEffect
        if (job.id != newestSeenVideoId) {
            newestSeenVideoId = job.id
            if (job.stage != ImportStage.DONE && job.stage != ImportStage.CANCELED) showVideoImports = true
        }
    }
    val sourceTrashRequest by model.sourceTrashRequest.collectAsState()
    var launchedTrashId by rememberSaveable { mutableStateOf<String?>(null) }
    val trashLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        launchedTrashId?.let { model.finishSourceTrash(it, result.resultCode == Activity.RESULT_OK) }
    }
    LaunchedEffect(sourceTrashRequest?.id) {
        val request = sourceTrashRequest ?: return@LaunchedEffect
        if (request.id == launchedTrashId) return@LaunchedEffect
        launchedTrashId = request.id
        try {
            trashLauncher.launch(request.request)
        } catch (_: RuntimeException) {
            model.finishSourceTrash(request.id, false)
        }
    }
    val pickerUnavailable = stringResource(R.string.import_picker_unavailable)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        pickerOpen = false
        if (uris.isNotEmpty()) {
            refreshingLibrary = false
            model.importFiles(uris)
        }
    }
    fun chooseMedia(showErrorInSheet: Boolean) {
        if (pickerOpen || model.isImporting) return
        pickerOpen = true
        pickerLaunchFailed = false
        try {
            picker.launch(arrayOf("audio/*", "video/*"))
        } catch (_: RuntimeException) {
            pickerOpen = false
            if (showErrorInSheet) pickerLaunchFailed = true
            else scope.launch { snackbar.showSnackbar(pickerUnavailable) }
        }
    }
    val pickMedia: () -> Unit = { chooseMedia(showErrorInSheet = false) }
    val importStatus = when {
        model.isImporting && refreshingLibrary -> stringResource(R.string.import_refresh_in_progress)
        model.isImporting -> stringResource(R.string.import_in_progress)
        model.busy -> stringResource(R.string.import_processing)
        else -> null
    }
    val canPickAudio = importStatus == null && !pickerOpen
    val videoWorkActive = videoImports.any {
        it.isSaving || when (it.job.stage) {
            ImportStage.QUEUED, ImportStage.PROBING, ImportStage.EXTRACTING, ImportStage.COVERING -> true
            else -> false
        }
    }
    RequestVideoNotificationPermission(videoWorkActive && !pickerOpen && sourceTrashRequest == null)
    val importReport = model.importReport.takeUnless { model.isImporting }
    val hasModalSheet = showQueue || importReport != null || showVideoImports
    val current = playback.current
    val fullPlayer = showPlayer && current != null
    val view = LocalView.current
    SideEffect {
        val activity = view.context as? Activity ?: return@SideEffect
        val insetsController = WindowCompat.getInsetsController(activity.window, view)
        insetsController.isAppearanceLightStatusBars = false
        insetsController.isAppearanceLightNavigationBars = false
    }
    BackHandler(enabled = fullPlayer && !hasModalSheet) { showPlayer = false }
    BackHandler(enabled = !fullPlayer && !hasModalSheet && tab != 0) { tab = 0 }
    BackHandler(enabled = !fullPlayer && !hasModalSheet && tab == 0 && homeFeed == 1 && model.tracks.isNotEmpty()) {
        homeFeed = 0
    }
    val notice = playback.notice ?: model.notice
    LaunchedEffect(notice) {
        val message = notice ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        if ((model.state.value.notice ?: model.notice) == message) model.clearNotice()
    }
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Ember,
            onPrimary = Color(0xFF211A16),
            background = Paper,
            surface = Paper,
            onBackground = Ink,
            onSurface = Ink,
            onSurfaceVariant = MutedInk,
            outlineVariant = SoftLine,
            secondaryContainer = RaisedSurface,
        ),
    ) {
        AnimatedContent(
            targetState = fullPlayer,
            modifier = Modifier.fillMaxSize().background(Paper),
            transitionSpec = {
                if (!ValueAnimator.areAnimatorsEnabled()) {
                    fadeIn(snap()) togetherWith fadeOut(snap())
                } else if (targetState) {
                    (slideInVertically(tween(220)) { it / 12 } + fadeIn(tween(180))) togetherWith
                        (slideOutVertically(tween(160)) { -it / 20 } + fadeOut(tween(140)))
                } else {
                    (slideInVertically(tween(220)) { -it / 18 } + fadeIn(tween(180))) togetherWith
                        (slideOutVertically(tween(160)) { it / 16 } + fadeOut(tween(140)))
                }
            },
            label = "Home and player transition",
        ) { showNowPlaying ->
            if (showNowPlaying && current != null) {
                Scaffold(
                    containerColor = Paper,
                    contentWindowInsets = WindowInsets(0, 0, 0, 0),
                    snackbarHost = {
                        SnackbarHost(
                            hostState = snackbar,
                            modifier = Modifier.windowInsetsPadding(
                                WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal),
                            ),
                        )
                    },
                ) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding)) {
                        NowPlaying(track = current, model = model, onClose = { showPlayer = false }, onQueue = { showQueue = true })
                    }
                }
            } else {
                Scaffold(
                    containerColor = Paper,
                    contentWindowInsets = WindowInsets.safeDrawing,
                    snackbarHost = { SnackbarHost(snackbar) },
                    topBar = {
                        ScreenHeader(
                            launcherIcon = launcherIcon,
                            title = if (tab == 0) "耳畔" else "资料库",
                            selectedTab = tab,
                            importStatus = importStatus,
                            canPickAudio = canPickAudio,
                            pendingVideoCount = pendingVideoCount,
                            onImport = {
                                if (videoImports.isEmpty()) pickMedia()
                                else showVideoImports = true
                            },
                            onSearch = {
                                focusLibrarySearch = true
                                tab = 1
                            },
                        )
                    },
                    bottomBar = {
                        BottomControls(
                            current = current,
                            playing = playback.playing,
                            selectedTab = tab,
                            positionMs = playback.positionMs,
                            durationMs = playback.durationMs,
                            onTab = { tab = it },
                            onPlayer = { showPlayer = true },
                            onToggle = model::toggle,
                            onQueue = { showQueue = true },
                        )
                    },
                ) { padding ->
                    Box(
                        modifier = Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding),
                        contentAlignment = Alignment.TopCenter,
                    ) {
                        if (tab == 0) {
                            ListeningHome(
                                model = model,
                                feed = homeFeed,
                                onFeed = { homeFeed = it },
                                homeScroll = homeScroll,
                                recentScroll = recentScroll,
                                coverScroll = coverScroll,
                                importStatus = importStatus,
                                canPickAudio = canPickAudio,
                                onImport = pickMedia,
                                onTrack = playTrack,
                                onOpenPlayer = { showPlayer = true },
                            )
                        } else {
                            AudioLibraryScreen(
                                libraryQuery = libraryQuery,
                                searchFocusRequester = searchFocusRequester,
                                requestSearchFocus = focusLibrarySearch,
                                onSearchFocusConsumed = { focusLibrarySearch = false },
                                onLibraryQueryChange = { libraryQuery = it },
                                tracks = model.tracks,
                                currentId = current?.id,
                                listState = libraryScroll,
                                importStatus = importStatus,
                                canPickAudio = canPickAudio,
                                onImport = pickMedia,
                                onTrack = playTrack,
                            )
                        }
                    }
                }
            }
        }
        if (showQueue) {
            ModalBottomSheet(
                onDismissRequest = { showQueue = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = Paper,
            ) {
                QueueContents(model, onClose = { showQueue = false })
            }
        } else if (importReport != null) {
            ImportResultSheet(
                report = importReport,
                actionsEnabled = !pickerOpen,
                pickerError = pickerUnavailable.takeIf { pickerLaunchFailed },
                onRetry = { chooseMedia(showErrorInSheet = true) },
                onRefreshLibrary = {
                    if (!pickerOpen && !model.isImporting) {
                        refreshingLibrary = true
                        model.retryLibraryRefresh()
                    }
                },
                onClose = {
                    pickerLaunchFailed = false
                    model.clearImportReport()
                },
            )
        } else if (showVideoImports) {
            VideoImportSheet(
                entries = videoImports,
                snackbar = snackbar,
                model = model,
                canPickFiles = canPickAudio,
                pickerError = pickerUnavailable.takeIf { pickerLaunchFailed },
                onPickFiles = { chooseMedia(showErrorInSheet = true) },
                onClose = {
                    pickerLaunchFailed = false
                    showVideoImports = false
                },
            )
        }
    }
}

@Composable
private fun RequestVideoNotificationPermission(videoWorkActive: Boolean) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { context.getSharedPreferences("video_import_options", Context.MODE_PRIVATE) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(videoWorkActive) {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        val requestedKey = "requested_notification_permission"
        if (!videoWorkActive || preferences.getBoolean(requestedKey, false) ||
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        ) return@LaunchedEffect

        try {
            launcher.launch(permission)
            preferences.edit { putBoolean(requestedKey, true) }
        } catch (_: IllegalStateException) {
            // A later import can request the permission when a launcher is available.
        }
    }
}

@Composable
private fun ScreenHeader(
    launcherIcon: Int,
    title: String,
    selectedTab: Int,
    importStatus: String?,
    canPickAudio: Boolean,
    pendingVideoCount: Int,
    onImport: () -> Unit,
    onSearch: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 20.dp, vertical = 4.dp)
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Image(
            painter = painterResource(launcherIcon),
            contentDescription = null,
            modifier = Modifier.size(32.dp).clip(RoundedCornerShape(9.dp)),
        )
        Spacer(Modifier.width(10.dp))
        Text(
            title,
            modifier = Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (selectedTab == 0) SymbolButton(PlayerSymbol.Search, "搜索资料库", onSearch)
        if (importStatus != null) {
            Row(
                modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(Modifier.size(18.dp), color = Ember, strokeWidth = 2.dp)
                Text(importStatus, color = Ember, style = MaterialTheme.typography.labelLarge)
            }
        } else {
            val pendingLabel = stringResource(R.string.video_import_pending, pendingVideoCount)
            Surface(
                onClick = onImport,
                enabled = canPickAudio,
                modifier = Modifier.heightIn(min = 48.dp).semantics {
                    if (pendingVideoCount > 0) stateDescription = pendingLabel
                },
                shape = CircleShape,
                color = RaisedSurface,
                contentColor = Ember,
            ) {
                Row(
                    Modifier.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    PlayerGlyph(PlayerSymbol.Import, Ember, Modifier.size(18.dp))
                    Text("导入", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                    if (pendingVideoCount > 0) {
                        Box(Modifier.size(ImportTaskIndicatorSize).background(Ember, CircleShape))
                    }
                }
            }
        }
    }
}

@Composable
private fun ListeningHome(
    model: PlayerPresentation,
    feed: Int,
    onFeed: (Int) -> Unit,
    homeScroll: LazyListState,
    recentScroll: LazyListState,
    coverScroll: LazyListState,
    importStatus: String?,
    canPickAudio: Boolean,
    onImport: () -> Unit,
    onTrack: (AudioItem) -> Unit,
    onOpenPlayer: () -> Unit,
) {
    val playback by model.state.collectAsState()
    val tracks = model.tracks
    val current = playback.current
    val motion = ValueAnimator.areAnimatorsEnabled()
    val recentCovers = remember(tracks) { tracks.take(8) }
    BoxWithConstraints(Modifier.widthIn(max = 1000.dp).fillMaxSize()) {
        val gutter = if (maxWidth >= 600.dp) 32.dp else 18.dp
        val coverWidth = ((maxWidth - gutter * 2 - 24.dp) / 3f).coerceIn(88.dp, 152.dp)
        val overview = feed == 0 || tracks.isEmpty()
        LazyColumn(
            state = if (overview) homeScroll else recentScroll,
            contentPadding = PaddingValues(start = gutter, end = gutter, top = 4.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (tracks.isEmpty()) {
                item(key = "empty-home") { EmptyLibraryCard(importStatus, canPickAudio, onImport) }
            } else {
                item(key = "home-feed-tabs") { HomeFeedTabs(selected = feed, onSelect = onFeed) }
                if (overview) {
                    if (current != null) {
                        item(key = "continue-listening") {
                            ContinueListeningCard(track = current, model = model, onOpenPlayer = onOpenPlayer)
                        }
                    }
                    item(key = "recent-section-title") {
                        SectionHeading(
                            "最近加入",
                            action = if (tracks.size > 1) "查看全部" else null,
                            onAction = { onFeed(1) },
                        )
                    }
                    item(key = "recent-covers") {
                        LazyRow(
                            modifier = Modifier.fillMaxWidth(),
                            state = coverScroll,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(recentCovers, key = { it.id }) { track ->
                                val rowMotion = if (motion) {
                                    Modifier.animateItem(fadeInSpec = tween(140), placementSpec = null, fadeOutSpec = null)
                                } else {
                                    Modifier
                                }
                                RecentCoverCard(
                                    track = track,
                                    current = current?.id == track.id,
                                    onClick = { onTrack(track) },
                                    modifier = rowMotion.width(coverWidth),
                                )
                            }
                        }
                    }
                } else {
                    item(key = "all-recent-heading") { SectionHeading("最近加入", count = tracks.size) }
                    items(tracks, key = { it.id }) { track ->
                        AudioRow(track, current = current?.id == track.id, onClick = { onTrack(track) })
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioLibraryScreen(
    libraryQuery: String,
    searchFocusRequester: FocusRequester,
    requestSearchFocus: Boolean,
    onSearchFocusConsumed: () -> Unit,
    onLibraryQueryChange: (String) -> Unit,
    tracks: List<AudioItem>,
    currentId: String?,
    listState: LazyListState,
    importStatus: String?,
    canPickAudio: Boolean,
    onImport: () -> Unit,
    onTrack: (AudioItem) -> Unit,
) {
    LaunchedEffect(requestSearchFocus) {
        if (requestSearchFocus) {
            listState.scrollToItem(1)
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == "library-search" } }.first { it }
            if (searchFocusRequester.requestFocus()) onSearchFocusConsumed()
        }
    }
    val query = libraryQuery.trim()
    val visibleTracks = remember(tracks, query) {
        if (query.isEmpty()) tracks else tracks.filter { track ->
            track.title.contains(query, ignoreCase = true) || track.artist.contains(query, ignoreCase = true)
        }
    }
    val motion = ValueAnimator.areAnimatorsEnabled()
    LazyColumn(
        state = listState,
        modifier = Modifier.widthIn(max = 1000.dp).fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(key = "library-heading") {
            SectionHeading(if (query.isEmpty()) "全部音频" else "搜索结果", count = visibleTracks.size)
        }
        item(key = "library-search") {
            OutlinedTextField(
                value = libraryQuery,
                onValueChange = onLibraryQueryChange,
                modifier = Modifier.fillMaxWidth().focusRequester(searchFocusRequester),
                singleLine = true,
                shape = RoundedCornerShape(16.dp),
                label = { Text("搜索标题或作者") },
                trailingIcon = if (libraryQuery.isBlank()) null else {
                    { SymbolButton(PlayerSymbol.Close, "清除搜索", { onLibraryQueryChange("") }) }
                },
            )
        }
        if (tracks.isEmpty() && query.isEmpty()) {
            item(key = "empty-library") { EmptyLibraryCard(importStatus, canPickAudio, onImport) }
        } else if (visibleTracks.isEmpty()) {
            item(key = "no-search-results") { NoSearchResults(onClear = { onLibraryQueryChange("") }) }
        } else {
            items(visibleTracks, key = { it.id }) { track ->
                val rowMotion = if (motion) Modifier.animateItem(fadeInSpec = tween(140), placementSpec = null, fadeOutSpec = null) else Modifier
                AudioRow(track, current = track.id == currentId, onClick = { onTrack(track) }, modifier = rowMotion)
            }
        }
    }
}

@Composable
private fun NoSearchResults(onClear: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 36.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("没有匹配的音频", color = Ink, style = MaterialTheme.typography.titleMedium)
        Text("试试标题或作者的其他关键词。", color = MutedInk, style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = onClear) { Text("清除搜索", color = Ember) }
    }
}

@Composable
private fun HomeFeedTabs(selected: Int, onSelect: (Int) -> Unit) {
    val animationsEnabled = ValueAnimator.areAnimatorsEnabled()
    val tabWidth = 72.dp
    val gap = 18.dp
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        val tabOffset by animateDpAsState(
            (tabWidth + gap) * selected,
            animationSpec = if (animationsEnabled) tween(190) else snap(),
            label = "Feed indicator",
        )
        Box(
            Modifier.align(Alignment.BottomStart)
                .offset { IntOffset(tabOffset.roundToPx(), 0) }
                .padding(start = 23.dp)
                .width(26.dp)
                .height(3.dp)
                .clip(CircleShape)
                .background(Ember),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
            listOf("收听", "最近").forEachIndexed { index, label ->
                val active = selected == index
                val targetColor = if (active) Ink else MutedInk
                val textColor by animateColorAsState(
                    targetColor,
                    animationSpec = if (animationsEnabled) tween(130) else snap(),
                    label = "Feed text color",
                )
                Box(
                    Modifier.width(tabWidth).heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .selectable(selected = active, role = Role.Tab, onClick = { onSelect(index) })
                        .padding(bottom = 3.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        color = textColor,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        fontSize = 15.sp,
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionHeading(
    title: String,
    action: String? = null,
    count: Int? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, fontSize = 19.sp, fontWeight = FontWeight.SemiBold, color = Ink)
        if (count != null) Text("$count 段", color = MutedInk, style = MaterialTheme.typography.bodySmall)
        if (action != null && onAction != null) TextButton(onClick = onAction, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
            Text(action, color = MutedInk, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun EmptyLibraryCard(importStatus: String?, canPickAudio: Boolean, onImport: () -> Unit) {
    Surface(color = CardSurface, shape = RoundedCornerShape(22.dp)) {
        Row(
            Modifier.fillMaxWidth().padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerArtwork(null, Modifier.size(92.dp).clip(RoundedCornerShape(16.dp)), maximumPixels = 192)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("资料库还是空的", color = Ink, style = MaterialTheme.typography.titleMedium)
                Text(stringResource(R.string.import_supported_media), color = MutedInk, style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onImport, enabled = canPickAudio, contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp)) {
                    if (importStatus != null) CircularProgressIndicator(Modifier.size(18.dp), color = Ember, strokeWidth = 2.dp)
                    else PlayerGlyph(PlayerSymbol.Import, Ember, Modifier.size(20.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(importStatus ?: "选择音频", color = Ember)
                }
            }
        }
    }
}

@Composable
private fun ContinueListeningCard(track: AudioItem, model: PlayerPresentation, onOpenPlayer: () -> Unit) {
    val playback by model.state.collectAsState()
    val playing = playback.playing
    val preparing = playback.preparing
    val duration = playback.durationMs
    val position = playback.positionMs.coerceIn(0L, duration.coerceAtLeast(0L))
    val fraction = if (duration > 0L) (position.toDouble() / duration).toFloat() else 0f
    val status = when {
        preparing -> "正在准备"
        playing -> "正在收听"
        position > 0L -> "继续收听"
        else -> "上次收听"
    }
    val shape = RoundedCornerShape(20.dp)
    Surface(shape = shape, color = CardSurface) {
        Box {
            val glow = Brush.horizontalGradient(listOf(SelectedSurface, CardSurface))
            Box(Modifier.matchParentSize().background(glow))
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button, onClickLabel = "打开播放器", onClick = onOpenPlayer)
                        .padding(end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    PlayerArtwork(
                        track.artworkPath,
                        Modifier.size(66.dp).clip(RoundedCornerShape(13.dp)),
                        maximumPixels = 256,
                        fallbackSeed = track.id,
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(status, color = Ember, style = MaterialTheme.typography.labelMedium)
                        Text(
                            track.title, color = Ink, style = MaterialTheme.typography.titleMedium,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
                        )
                        if (track.artist.isNotBlank()) {
                            Text(track.artist, color = MutedInk, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (duration > 0L) {
                            Box(Modifier.fillMaxWidth().padding(top = 3.dp).height(3.dp).clip(CircleShape).background(SoftLine)) {
                                Box(Modifier.fillMaxWidth(fraction).height(3.dp).background(Ember))
                            }
                            Text("${formatTime(position)} / ${formatTime(duration)}", color = MutedInk, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                if (preparing) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(Modifier.size(22.dp), color = Ember, strokeWidth = 2.dp)
                    }
                } else {
                    PlayerControl(
                        if (playing) PlayerSymbol.Pause else PlayerSymbol.Play,
                        if (playing) "暂停当前音频" else "继续播放当前音频",
                        onClick = model::toggle,
                        tint = Ember,
                        fill = RaisedSurface,
                    )
                }
            }
        }
    }
}

@Composable
private fun RecentCoverCard(track: AudioItem, current: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val tileShape = RoundedCornerShape(12.dp)
    Column(
        modifier.clip(tileShape)
            .clickable(role = Role.Button, onClickLabel = "播放 ${track.title}", onClick = onClick)
            .semantics { selected = current }
            .padding(bottom = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        PlayerArtwork(
            track.artworkPath,
            Modifier.fillMaxWidth().aspectRatio(1f).clip(tileShape),
            maximumPixels = 512,
            fallbackSeed = track.id,
        )
        Text(
            track.title, color = if (current) Ember else Ink, style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 3.dp), maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        if (track.artist.isNotBlank()) {
            Text(track.artist, color = MutedInk, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AudioRow(
    track: AudioItem,
    current: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClickLabel = "播放${track.title}", onClick = onClick)
            .semantics { selected = current }
            .padding(vertical = 10.dp, horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        PlayerArtwork(
            track.artworkPath,
            Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)),
            maximumPixels = 160,
            fallbackSeed = track.id,
        )
        Column(Modifier.weight(1f)) {
            Text(track.title, color = if (current) Ember else Ink, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (track.artist.isNotBlank()) Text(track.artist, color = MutedInk, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (track.durationMs > 0) Text(formatTime(track.durationMs), color = MutedInk, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
private fun BottomControls(
    current: AudioItem?,
    playing: Boolean,
    positionMs: Long,
    durationMs: Long,
    selectedTab: Int,
    onTab: (Int) -> Unit,
    onPlayer: () -> Unit,
    onToggle: () -> Unit,
    onQueue: () -> Unit,
) {
    Surface(color = Paper) {
        Column(
            Modifier.fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)),
        ) {
            if (current != null) {
                val progress = if (durationMs > 0) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                    color = CardSurface,
                    shape = RoundedCornerShape(17.dp),
                    tonalElevation = 1.dp,
                ) {
                    Column {
                        Box(Modifier.fillMaxWidth().height(2.dp).background(SoftLine)) {
                            Box(Modifier.fillMaxWidth(progress).height(2.dp).background(Ember))
                        }
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(start = 10.dp, end = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                Modifier.weight(1f).heightIn(min = 56.dp)
                                    .clickable(role = Role.Button, onClickLabel = "打开播放器", onClick = onPlayer)
                                    .padding(end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                PlayerArtwork(
                                    current.artworkPath,
                                    Modifier.size(42.dp).clip(RoundedCornerShape(11.dp)),
                                    maximumPixels = 160,
                                    fallbackSeed = current.id,
                                )
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(current.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                                    Text(
                                        current.artist.ifBlank { if (playing) "正在播放" else "已暂停" },
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        color = MutedInk,
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                            MiniTransportButton(playing, onToggle)
                            SymbolButton(PlayerSymbol.Queue, "播放队列", onQueue)
                        }
                    }
                }
            } else {
                HorizontalDivider(color = SoftLine)
            }
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                NavigationItem(PlayerSymbol.Home, "首页", selectedTab == 0, Modifier.weight(1f)) { onTab(0) }
                NavigationItem(PlayerSymbol.Library, "资料库", selectedTab == 1, Modifier.weight(1f)) { onTab(1) }
            }
        }
    }
}

@Composable
private fun NavigationItem(
    symbol: PlayerSymbol,
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    Column(
        modifier.selectable(selected, role = Role.Tab, onClick = onClick)
            .heightIn(min = 60.dp)
            .semantics { this.selected = selected },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            Modifier.width(58.dp).height(30.dp).clip(CircleShape)
                .background(if (selected) SelectedSurface else Color.Transparent),
            contentAlignment = Alignment.Center,
        ) {
            PlayerGlyph(symbol, if (selected) Ember else MutedInk, Modifier.size(20.dp))
        }
        Text(
            label,
            color = if (selected) Ink else MutedInk,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}

@Composable
private fun MiniTransportButton(playing: Boolean, onToggle: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    IconButton(
        onClick = {
            haptics.performHapticFeedback(HapticFeedbackType.VirtualKey)
            onToggle()
        },
        modifier = Modifier.size(48.dp).semantics { contentDescription = if (playing) "暂停" else "播放" },
    ) {
        if (ValueAnimator.areAnimatorsEnabled()) {
            AnimatedContent(
                targetState = playing,
                transitionSpec = { fadeIn(tween(110)) togetherWith fadeOut(tween(80)) },
                label = "Mini player transport",
            ) { active ->
                PlayerGlyph(if (active) PlayerSymbol.Pause else PlayerSymbol.Play, Ink)
            }
        } else {
            PlayerGlyph(if (playing) PlayerSymbol.Pause else PlayerSymbol.Play, Ink)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FullPlayer(track: AudioItem, model: PlayerPresentation) {
    var showSleepTimer by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val sideBySide = maxWidth > 700.dp && maxWidth > maxHeight
        val content = Modifier.widthIn(max = 1100.dp).fillMaxWidth()
            .verticalScroll(rememberScrollState()).padding(horizontal = 28.dp, vertical = 24.dp)
        if (sideBySide) {
            Row(content, horizontalArrangement = Arrangement.spacedBy(40.dp), verticalAlignment = Alignment.CenterVertically) {
                PlayerArtwork(track.artworkPath, Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(24.dp)))
                Column(Modifier.weight(1f)) {
                    PlayerDetails(track, model, onSleepTimer = { showSleepTimer = true })
                }
            }
        } else {
            Column(content, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(28.dp)) {
                PlayerArtwork(track.artworkPath, Modifier.widthIn(max = 420.dp).fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(24.dp)))
                Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                    PlayerDetails(track, model, onSleepTimer = { showSleepTimer = true })
                }
            }
        }
    }
    if (showSleepTimer) {
        ModalBottomSheet(
            onDismissRequest = { showSleepTimer = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = Paper,
        ) {
            SleepTimerSheet(model, onDismiss = { showSleepTimer = false })
        }
    }
}

@Composable
private fun PlayerDetails(track: AudioItem, model: PlayerPresentation, onSleepTimer: () -> Unit) {
    val playback by model.state.collectAsState()
    var dragPosition by remember(playback.sessionId, playback.canSeek) { mutableStateOf<Float?>(null) }
    val duration = playback.durationMs.coerceAtLeast(0L)
    val position = dragPosition?.toLong() ?: playback.positionMs.coerceIn(0L, duration)
    Text(track.title, fontFamily = FontFamily.Serif, fontSize = 29.sp, lineHeight = 38.sp, fontWeight = FontWeight.SemiBold)
    if (track.artist.isNotBlank()) {
        Spacer(Modifier.height(8.dp))
        Text(track.artist, color = MutedInk, style = MaterialTheme.typography.bodyLarge)
    }
    Spacer(Modifier.height(26.dp))
    Slider(
        value = position.toFloat().coerceIn(0f, duration.coerceAtLeast(1L).toFloat()),
        valueRange = 0f..duration.coerceAtLeast(1L).toFloat(),
        enabled = playback.canSeek && duration > 0,
        onValueChange = { dragPosition = it },
        onValueChangeFinished = {
            if (playback.canSeek) dragPosition?.let { model.seek(it.toLong()) }
            dragPosition = null
        },
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "播放进度" },
    )
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(formatTime(position), color = MutedInk, fontFamily = FontFamily.Monospace)
        Text(formatTime(duration), color = MutedInk, fontFamily = FontFamily.Monospace)
    }
    Spacer(Modifier.height(28.dp))
    val index = model.tracks.indexOfFirst { it.id == track.id }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        SymbolButton(PlayerSymbol.Previous, "上一条", model::previous, enabled = index > 0)
        Surface(
            onClick = model::toggle,
            modifier = Modifier.size(80.dp).semantics { contentDescription = if (playback.playing) "暂停" else "播放" },
            shape = CircleShape,
            color = Ember,
            contentColor = Color.White,
        ) {
            Box(contentAlignment = Alignment.Center) {
                PlayerGlyph(if (playback.playing) PlayerSymbol.Pause else PlayerSymbol.Play, Color.White, Modifier.size(32.dp))
            }
        }
        SymbolButton(PlayerSymbol.Next, "下一条", model::next, enabled = index >= 0 && index < model.tracks.lastIndex)
    }
    SleepTimerControl(
        timer = playback.sleepTimer,
        onClick = onSleepTimer,
        modifier = Modifier.padding(top = 14.dp),
    )
    Spacer(Modifier.height(20.dp))
}

@Composable
private fun QueueContents(model: PlayerPresentation, onClose: () -> Unit) {
    val playback by model.state.collectAsState()
    val queue = playback.queue
    val currentId = playback.current?.id
    val currentIndex = queue.indexOfFirst { it.id == currentId }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentIndex.coerceAtLeast(0))
    var locatedCurrent by rememberSaveable { mutableStateOf(currentIndex >= 0) }
    LaunchedEffect(currentIndex) {
        if (!locatedCurrent && currentIndex >= 0) {
            listState.scrollToItem(currentIndex)
            locatedCurrent = true
        }
    }
    Column(
        Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.8f).dp)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "播放队列",
                modifier = Modifier.weight(1f).semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            Text("${queue.size} 条", color = MutedInk, style = MaterialTheme.typography.labelMedium, maxLines = 1)
            SymbolButton(PlayerSymbol.Close, "关闭队列", onClose)
        }
        HorizontalDivider(color = SoftLine)
        if (queue.isEmpty()) {
            Text("暂无播放队列。", Modifier.padding(vertical = 24.dp), color = MutedInk)
        } else {
            LazyColumn(
                Modifier.weight(1f, fill = false).fillMaxWidth(),
                state = listState,
                contentPadding = PaddingValues(top = 6.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                itemsIndexed(queue, key = { _, track -> track.id }) { index, track ->
                    val current = index == currentIndex
                    val hasPlayerDetails = current && track.id == playback.current?.id
                    val status = when {
                        hasPlayerDetails && playback.preparing -> "正在准备"
                        current && playback.playing -> "正在播放"
                        current -> "已暂停"
                        currentIndex >= 0 && index == currentIndex + 1 -> "下一条"
                        else -> null
                    }
                    val canMoveNext = playback.canEditQueue && playNextDestination(currentIndex, index, queue.size) != null
                    QueueTrackRow(
                        track = track,
                        current = current,
                        status = status,
                        durationMs = if (hasPlayerDetails && playback.durationMs > 0) playback.durationMs else track.durationMs,
                        onPlay = {
                            model.playFromQueue(track.id)
                            onClose()
                        },
                        onMoveNext = if (canMoveNext) ({ model.moveQueueItemNext(track.id) }) else null,
                    )
                }
            }
        }
    }
}

@Composable
private fun QueueTrackRow(
    track: AudioItem,
    current: Boolean,
    status: String?,
    durationMs: Long,
    onPlay: () -> Unit,
    onMoveNext: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
            .background(if (current) SelectedSurface else Color.Transparent),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f).heightIn(min = 56.dp)
                .clickable(role = Role.Button, onClickLabel = "播放", onClick = onPlay)
                .semantics { selected = current }
                .padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerArtwork(
                track.artworkPath,
                Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)),
                maximumPixels = 160,
                fallbackSeed = track.id,
            )
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    track.title,
                    color = if (current) Ember else Ink,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (status != null) {
                    Text(
                        status,
                        color = if (current) Ember else MutedInk,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (track.artist.isNotBlank()) {
                        Text(
                            track.artist,
                            modifier = Modifier.weight(1f, fill = false),
                            color = MutedInk,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        if (durationMs > 0) formatTime(durationMs) else "时长未知",
                        color = MutedInk,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                    )
                }
            }
        }
        if (onMoveNext != null) {
            Box {
                var expanded by remember { mutableStateOf(false) }
                SymbolButton(PlayerSymbol.More, "${track.title}的队列操作", onClick = { expanded = true })
                DropdownMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    containerColor = RaisedSurface,
                ) {
                    DropdownMenuItem(
                        text = { Text("设为下一条") },
                        onClick = {
                            expanded = false
                            onMoveNext()
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun SymbolButton(symbol: PlayerSymbol, label: String, onClick: () -> Unit, enabled: Boolean = true) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp).semantics { contentDescription = label }) {
        PlayerGlyph(symbol, if (enabled) Ink else MutedInk.copy(alpha = 0.45f))
    }
}

internal fun formatTime(milliseconds: Long): String {
    val totalSeconds = milliseconds.coerceAtLeast(0) / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return if (minutes >= 60) {
        String.format(Locale.ROOT, "%d:%02d:%02d", minutes / 60, minutes % 60, seconds)
    } else {
        String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
    }
}
