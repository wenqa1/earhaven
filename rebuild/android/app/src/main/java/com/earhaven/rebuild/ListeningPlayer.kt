package com.earhaven.rebuild

import android.os.SystemClock
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistPlay
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earhaven.rebuild.audio.AudioState
import com.earhaven.rebuild.audio.loadEmbeddedCover
import java.util.Locale
import kotlinx.coroutines.delay

internal val PlayerInk = Color(0xFF0B111C)
internal val PlayerIvory = Color(0xFFFFF8EB)
internal val PlayerAmber = Color(0xFFFFCC8B)
internal val PlayerMuted = Color(0xFFB5C1D0)

/** The backdrop includes the bars, the foreground does not. Both need the same split. */
@Composable
private fun splitSleeve(): Boolean {
    val window = LocalWindowInfo.current.containerSize
    return with(LocalDensity.current) {
        window.width.toDp() >= 600.dp && window.width > window.height && fontScale <= 1.35f &&
            LocalLayoutDirection.current == LayoutDirection.Ltr
    }
}

@Composable
internal fun PlayerBackdrop(
    track: Track, palette: Palette, preset: PlayerLayoutPreset, tuning: GlassTuning, style: ThemeStyle,
) {
    val window = LocalActivity.current?.window
    val view = LocalView.current
    DisposableEffect(window, view) {
        val bars = window?.let { WindowCompat.getInsetsController(it, view) }
        val statusWasLight = bars?.isAppearanceLightStatusBars ?: false
        val navWasLight = bars?.isAppearanceLightNavigationBars ?: false
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            bars?.isAppearanceLightStatusBars = statusWasLight
            bars?.isAppearanceLightNavigationBars = navWasLight
        }
    }

    val split = splitSleeve()
    val immersive = preset == PlayerLayoutPreset.Immersive
    val cover = if (immersive) rememberPlayerCover(track) else null
    val windowSize = LocalWindowInfo.current.containerSize
    // A long, large-type title moves the controls up over the cabin. For the bundled
    // 3:2 landscape only, show the full horizon in the space below the header.
    val panorama = immersive && cover == null && with(LocalDensity.current) {
        fontScale in 1.5f..2f && windowSize.width.toDp() in 320.dp..480.dp && windowSize.height > windowSize.width
    }
    val tint = lerp(PlayerInk, palette.seed, .15f)
    val finish = tuning.finish(style)
    Box(Modifier.fillMaxSize().background(PlayerInk)) {
        if (immersive) {
            // The photograph and its reflection breathe right to the edges. In landscape
            // the sleeve and control rail stay side by side instead of cropping the horizon.
            val height = with(LocalDensity.current) { windowSize.height.toDp() }
            // Keep the focal point above the controls even on a shorter phone.
            val sleeve = if (panorama) with(LocalDensity.current) { windowSize.width.toDp() * (2f / 3f) }
                else (height - 296.dp).coerceIn(height * .48f, height * .81f)
            Box(if (split) Modifier.fillMaxHeight().fillMaxWidth(.56f)
                else Modifier.fillMaxWidth().height(sleeve)) {
                PlayerArtworkImage(cover, Modifier.matchParentSize())
                val fade = if (split) Brush.horizontalGradient(
                    .60f to Color.Transparent, .89f to PlayerInk,
                ) else Brush.verticalGradient(
                    .61f to Color.Transparent, 1f to PlayerInk,
                )
                Box(Modifier.matchParentSize().background(fade))
            }
        } else if (style != ThemeStyle.Minimal) {
            // Static tint only. No second cover decoder or full-screen blur pass.
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to tint, .72f to PlayerInk,
            )))
            if (tuning.enabled) {
                Canvas(Modifier.matchParentSize()) {
                    if (size.minDimension <= 0f) return@Canvas
                    val glow = palette.haze.copy(alpha = .04f + .10f * (1f - finish.opacity))
                    drawRect(Brush.radialGradient(
                        listOf(glow, glow.copy(alpha = 0f)), Offset(size.width * .38f, size.height * .27f),
                        size.maxDimension * .61f,
                    ))
                }
            }
        }
        // Protect status icons and text even over white artwork, at every text scale.
        val scrim = with(LocalDensity.current) {
            val inset = WindowInsets.safeDrawing.getTop(this)
            if (panorama) Brush.verticalGradient(
                listOf(PlayerInk.copy(alpha = .82f), Color.Transparent),
                startY = inset + 72.dp.toPx(), endY = inset + 112.dp.toPx(),
            ) else Brush.verticalGradient(
                0f to PlayerInk.copy(alpha = .80f),
                .48f to PlayerInk.copy(alpha = .70f),
                1f to Color.Transparent,
                endY = (inset + (72.dp * fontScale.coerceAtLeast(1f)).toPx()) / .48f,
            )
        }
        Box(Modifier.matchParentSize().background(scrim))
    }
}

@Composable
private fun rememberPlayerCover(track: Track?): ImageBitmap? {
    val context = LocalContext.current.applicationContext
    // Discard the old image before the next decoder starts, including a URI re-grant.
    return key(track?.id, track?.uri) {
        val cover by produceState<ImageBitmap?>(initialValue = null) {
            if (track != null) value = loadEmbeddedCover(context, track.uri)?.asImageBitmap()
        }
        cover
    }
}

/** Shared with Listen. Only the bundled 3:2 photograph uses its off-centre focal point. */
@Composable
internal fun PlayerArtwork(track: Track?, modifier: Modifier) {
    PlayerArtworkImage(rememberPlayerCover(track), modifier)
}

@Composable
private fun PlayerArtworkImage(art: ImageBitmap?, modifier: Modifier) {
    if (art == null) {
        Image(painterResource(R.drawable.editorial_dusk), contentDescription = null,
            alignment = BiasAlignment(.45f, 0f), contentScale = ContentScale.Crop, modifier = modifier)
    } else {
        Image(bitmap = art, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
    }
}

@Composable
internal fun NowPlaying(
    model: ListeningModel,
    track: Track,
    state: AudioState,
    toggle: () -> Unit,
    pick: () -> Unit,
    pickFolder: () -> Unit,
    library: () -> Unit,
    settings: () -> Unit,
    layout: PlayerLayoutPreference,
    modifier: Modifier = Modifier,
) {
    val preset = layout.visible
    val finish = model.glass.finish(model.style)
    val translucent = model.glass.enabled && model.style != ThemeStyle.Minimal
    val glass = lerp(PlayerInk, model.palette.haze, .14f)
        .copy(alpha = if (translucent) .30f + .46f * finish.opacity else 1f)
    val rim = BorderStroke(1.dp, Brush.linearGradient(listOf(
        PlayerIvory.copy(alpha = if (translucent) .13f + .25f * finish.edge else .08f),
        PlayerIvory.copy(alpha = .04f),
    )))
    // Never restore visible video after rotation, navigation or switching tracks.
    var watching by remember(track.id, state.generation) { mutableStateOf(false) }
    var choosingLayout by remember { mutableStateOf(false) }
    var showingLyrics by rememberSaveable { mutableStateOf(false) }
    var lyricsRevision by remember(track.id) { mutableIntStateOf(0) }
    val showLyrics: () -> Unit = { showingLyrics = true }
    val observedState by model.audio.state.collectAsStateWithLifecycle()
    val picture = state.pictureRatio?.takeIf {
        track.isLocalVideo && !state.preparing && !state.error && !state.resumeRejected &&
            model.localVideo == null && observedState.generation == state.generation
    }
    if (picture != null && watching) {
        SavedVideoDialog(model, track, state, picture, toggle, layout, lyricsRevision, showLyrics) { watching = false }
    }
    if (showingLyrics) {
        LocalLyricsDialog(model = model, track = track, actualPositionMs = state.confirmedPositionMs) {
            showingLyrics = false
            lyricsRevision++
        }
    }
    if (choosingLayout) PlayerLayoutPicker(layout) { choosingLayout = false }

    val immersive = preset == PlayerLayoutPreset.Immersive
    val compact = preset == PlayerLayoutPreset.Compact
    val split = immersive && splitSleeve()
    val heading: @Composable () -> Unit = {
        val favorite = model.isFavorite(track)
        val save: @Composable (Modifier) -> Unit = { modifier ->
            FavoriteButton(track, favorite, onToggle = { model.toggleFavorite(track) },
                modifier = modifier, tint = if (favorite) PlayerAmber else PlayerIvory, title = model.displayTitle(track))
        }
        if (immersive && !split) {
            // Keep the title as wide as the scrubber. The heart belongs to the short source line.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (LocalDensity.current.fontScale <= 1.35f) {
                    Box(Modifier.size(24.dp, 2.dp).background(PlayerAmber, CircleShape))
                }
                TrackSource(track, Modifier.weight(1f))
                save(Modifier.background(glass, CircleShape).border(rim, CircleShape))
            }
            TrackHeading(track, model.tagsFor(track), immersive, fullWidth = true)
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (preset == PlayerLayoutPreset.LyricsFirst && LocalDensity.current.fontScale <= 1.35f) {
                    PlayerArtwork(track, Modifier.size(60.dp).clip(MaterialTheme.shapes.medium))
                }
                Column(Modifier.weight(1f)) {
                    TrackSource(track)
                    TrackHeading(track, model.tagsFor(track), immersive)
                }
                save(Modifier)
            }
        }
        if (picture != null) {
            TextButton(onClick = { watching = true }, modifier = Modifier.padding(top = 6.dp).heightIn(min = 48.dp)
                .background(glass, CircleShape).border(rim, CircleShape)) {
                Icon(Icons.Default.OndemandVideo, null, Modifier.size(20.dp), tint = PlayerAmber)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.video_watch), color = PlayerIvory)
            }
        }
    }
    val controls: @Composable () -> Unit = {
        val fault = state.error || state.resumeRejected
        if (fault) {
            Text(stringResource(if (state.resumeRejected) R.string.resume_changed else R.string.error_read),
                Modifier.padding(vertical = 12.dp), color = PlayerIvory, style = MaterialTheme.typography.bodyMedium)
            if (state.error && track.source is LocalAudioSource.TreeChild) {
                TextButton(onClick = pickFolder, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.folder_restore), color = PlayerAmber)
                }
            }
        }
        if (!compact && !fault) SeekBar(track, state, model::seek)
        Spacer(Modifier.height(if (compact) 16.dp else 12.dp))
        Transport(model, state, toggle, compact)
        if (compact && !fault) SeekBar(track, state, model::seek)
        Spacer(Modifier.height(if (compact) 6.dp else 14.dp))
        PlayerUtilities(model, state, !track.isLocalVideo && model.localVideo == null, showLyrics)
        Spacer(Modifier.height(8.dp))
        HorizontalDivider(color = PlayerIvory.copy(alpha = .12f))
        QueueEntry(model, track)
        model.importProgress?.let { ImportBatchProgress(model, it) }
    }
    val spotlight: @Composable () -> Unit = {
        PlayerLyricsSpotlight(model, track, state.confirmedPositionMs, lyricsRevision, showLyrics)
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        PlayerHeader(state, glass, rim, library, pick, settings) { choosingLayout = true }
        PlayerLayoutPreviewBanner(layout)
        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val viewport = maxHeight
            val fontScale = LocalDensity.current.fontScale
            val wide = usePlayerLayoutColumns(maxWidth.value, maxHeight.value, fontScale,
                LocalLayoutDirection.current == LayoutDirection.Ltr)
            val gutter = when {
                maxWidth < 360.dp || fontScale > 1.4f -> 16.dp
                maxWidth < 480.dp -> 24.dp
                else -> 32.dp
            }
            val scroll = key(preset, track.id) { rememberScrollState() }
            val linerNotes = preset == PlayerLayoutPreset.LyricsFirst && !wide &&
                viewport >= 640.dp && fontScale <= 1.35f
            val roomyCover = compact && maxWidth >= 400.dp && viewport >= 680.dp && fontScale <= 1.35f
            val coverSide = (if (roomyCover) minOf(maxWidth * .64f, viewport * .37f, 304.dp)
                else minOf(maxWidth * .60f, viewport * .31f, 252.dp)).coerceAtLeast(64.dp)
            Column(
                Modifier.fillMaxWidth().verticalScroll(scroll).heightIn(min = viewport),
                horizontalAlignment = if (split) Alignment.End else Alignment.CenterHorizontally,
                verticalArrangement = if (immersive && !split) Arrangement.Bottom else Arrangement.Center,
            ) {
                if (immersive) {
                    val fade = if (split) 0.dp else (viewport * .16f).coerceIn(34.dp, 144.dp)
                    // This protective wash follows the measured content, not a fixed display
                    // fraction: a wrapped title or accessibility font never lands on bright art.
                    val wrap = if (split) Modifier.fillMaxWidth(.49f).background(PlayerInk)
                    else Modifier.fillMaxWidth().background(Brush.verticalGradient(
                        0f to Color.Transparent, .87f to PlayerInk.copy(alpha = .93f), 1f to PlayerInk,
                        endY = with(LocalDensity.current) { (fade * 1.23f).toPx() },
                    ))
                    Column(wrap.padding(top = fade, bottom = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Column(Modifier.widthIn(max = 624.dp).fillMaxWidth().padding(horizontal = gutter)) {
                            heading()
                            controls()
                        }
                    }
                } else if (wide) {
                    Row(
                        Modifier.widthIn(max = 1_080.dp).fillMaxWidth().padding(horizontal = 36.dp, vertical = 18.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(48.dp),
                    ) {
                        if (compact) {
                            PlayerArtwork(track, Modifier.weight(1f).aspectRatio(1f).clip(MaterialTheme.shapes.extraLarge))
                        } else {
                            Column(Modifier.weight(1f)) {
                                heading()
                                Spacer(Modifier.height(20.dp))
                                spotlight()
                            }
                        }
                        Column(Modifier.weight(1.08f)) {
                            if (compact) heading()
                            controls()
                        }
                    }
                } else if (linerNotes) {
                    // A short file should look like liner notes, not a group of controls
                    // floating in the centre. Taller text still scrolls at natural height.
                    Column(
                        Modifier.widthIn(max = 568.dp).fillMaxWidth().heightIn(min = viewport)
                            .padding(start = gutter, end = gutter, top = 24.dp, bottom = 8.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(Modifier.fillMaxWidth()) { heading() }
                        Box(Modifier.fillMaxWidth().padding(vertical = 20.dp)) { spotlight() }
                        Column(Modifier.fillMaxWidth()) { controls() }
                    }
                } else {
                    Column(
                        Modifier.widthIn(max = 568.dp).fillMaxWidth().padding(horizontal = gutter, vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (compact) {
                            PlayerArtwork(track, Modifier.size(coverSide).clip(MaterialTheme.shapes.large))
                            Spacer(Modifier.height(22.dp))
                        }
                        heading()
                        if (!compact) {
                            Spacer(Modifier.height(24.dp))
                            spotlight()
                        }
                        controls()
                    }
                }
            }
        }
    }
}

private fun PlaybackMode.titleRes(): Int = when (this) {
    PlaybackMode.InOrder -> R.string.playback_mode_order
    PlaybackMode.RepeatOne -> R.string.playback_mode_one
    PlaybackMode.RepeatQueue -> R.string.playback_mode_queue
    PlaybackMode.Shuffle -> R.string.playback_mode_shuffle
}

private fun PlaybackMode.hintRes(): Int = when (this) {
    PlaybackMode.InOrder -> R.string.playback_mode_order_hint
    PlaybackMode.RepeatOne -> R.string.playback_mode_one_hint
    PlaybackMode.RepeatQueue -> R.string.playback_mode_queue_hint
    PlaybackMode.Shuffle -> R.string.playback_mode_shuffle_hint
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerUtilities(
    model: ListeningModel, state: AudioState, allowEqualizer: Boolean, showLyrics: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val label = stringResource(R.string.playback_mode_title)
    val mode = model.playbackMode
    val status = stringResource(mode.titleRes())
    val icon = when (mode) {
        PlaybackMode.InOrder -> Icons.AutoMirrored.Filled.PlaylistPlay
        PlaybackMode.RepeatOne -> Icons.Default.RepeatOne
        PlaybackMode.RepeatQueue -> Icons.Default.Repeat
        PlaybackMode.Shuffle -> Icons.Default.Shuffle
    }
    val equalizer = allowEqualizer && state.generation > 0L && !state.error && !state.resumeRejected
    val button = Modifier.size(48.dp)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // If the text can't fit alongside the tools, give it its own line rather
        // than orphaning one unlabeled icon or shrinking touch targets.
        val icons = if (equalizer) 192.dp else 144.dp
        val tight = maxWidth < icons + 164.dp * LocalDensity.current.fontScale
        val wrap = tight && (model.sleepTimer != null || maxWidth < icons + 48.dp)
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            IconButton(onClick = { open = true }, modifier = button.semantics {
                contentDescription = label
                stateDescription = status
            }) {
                Icon(icon, null, tint = if (mode == PlaybackMode.InOrder) PlayerMuted else PlayerAmber)
            }
            IconButton(onClick = showLyrics, modifier = button) {
                Icon(Icons.Default.Lyrics, stringResource(R.string.local_lyrics_title), tint = PlayerMuted)
            }
            AppVolumeButton(model, button, PlayerMuted)
            if (equalizer) PlayerEqualizerButton(model.audio, state.generation, button, PlayerMuted)
            // Keep the timer at one composition site. Expiry or choosing a preset
            // must not drop an open dialog or its draft when this wraps.
            SleepTimerControls(
                model, state, (if (wrap) Modifier.fillMaxWidth() else Modifier).heightIn(min = 48.dp),
                iconOnly = tight && !wrap,
            )
        }
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(label) },
            text = {
                Column(Modifier.selectableGroup().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PlaybackMode.entries.forEach { choice ->
                        val checked = choice == mode
                        Row(Modifier.fillMaxWidth().heightIn(min = 55.dp).selectable(
                            selected = checked, role = Role.RadioButton, onClick = {
                                model.choosePlaybackMode(choice)
                                open = false
                            }
                        ).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = checked, onClick = null)
                            Column(Modifier.padding(start = 12.dp).weight(1f)) {
                                Text(stringResource(choice.titleRes()), style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(choice.hintRes()), style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { open = false }) { Text(stringResource(R.string.playlists_done)) }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SleepTimerControls(
    model: ListeningModel, state: AudioState, modifier: Modifier, iconOnly: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    val plan = model.sleepTimer
    var now by remember(plan) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(plan) {
        while (plan is SleepTimerPlan.Countdown && model.sleepTimer === plan) {
            now = SystemClock.elapsedRealtime()
            if (now >= plan.deadlineMs) break
            delay(1_000)
        }
    }
    val status = when (plan) {
        is SleepTimerPlan.Countdown -> {
            val seconds = (SleepTimerReducer.remainingMs(plan, now) + 999L) / 1_000L
            stringResource(R.string.sleep_timer_remaining, String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60))
        }
        is SleepTimerPlan.FinishTrack -> stringResource(R.string.sleep_timer_end_track)
        is SleepTimerPlan.FinishQueue -> stringResource(R.string.sleep_timer_end_queue)
        null -> stringResource(R.string.sleep_timer_none)
    }
    val label = stringResource(R.string.sleep_timer_title)
    if (iconOnly) {
        IconButton(onClick = { open = true }, modifier = modifier.size(48.dp)) {
            Icon(Icons.Default.Bedtime, label, tint = PlayerMuted)
        }
    } else {
        TextButton(
            onClick = { open = true },
            modifier = modifier.semantics {
                contentDescription = label
                if (plan != null) stateDescription = status
            },
        ) {
            val tint = if (plan == null) PlayerMuted else PlayerAmber
            Icon(Icons.Default.Bedtime, null, Modifier.size(18.dp), tint = tint)
            Spacer(Modifier.width(7.dp))
            Text(if (plan == null) label else status, color = tint, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"))
        }
    }
    if (open) {
        var draft by remember { mutableStateOf("") }
        var startFailed by remember { mutableStateOf(false) }
        val custom = parseCustomSleepTimerMinutes(draft)
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(label) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(status, style = MaterialTheme.typography.titleMedium)
                    if (plan is SleepTimerPlan.Countdown) Text(stringResource(R.string.sleep_timer_countdown_hint))
                    if (plan is SleepTimerPlan.FinishTrack) Text(stringResource(R.string.sleep_timer_end_track_hint))
                    if (plan is SleepTimerPlan.FinishQueue) Text(stringResource(R.string.sleep_timer_end_queue_hint))
                    Text(stringResource(R.string.sleep_timer_minutes), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (minutes in SLEEP_TIMER_PRESETS) {
                            OutlinedButton(onClick = { model.setSleepCountdown(minutes) }, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.sleep_timer_preset, minutes))
                            }
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { model.setFinishThisTrack() }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(stringResource(R.string.sleep_timer_end_track))
                        }
                        OutlinedButton(
                            onClick = { if (model.setFinishQueue()) open = false else startFailed = true },
                            enabled = model.canArmQueueSleep(state),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) { Text(stringResource(R.string.sleep_timer_end_queue)) }
                    }
                    Text(stringResource(R.string.sleep_timer_custom), style = MaterialTheme.typography.labelLarge)
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it.take(65); startFailed = false },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text(stringResource(R.string.sleep_timer_minutes)) },
                        supportingText = { Text(stringResource(R.string.sleep_timer_custom_hint)) },
                        isError = draft.isNotEmpty() && custom == null,
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                    )
                    Button(
                        onClick = {
                            parseCustomSleepTimerMinutes(draft)?.let { minutes ->
                                if (model.setSleepCountdown(minutes)) open = false else startFailed = true
                            }
                        },
                        enabled = custom != null,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.sleep_timer_start)) }
                    if (startFailed) {
                        Text(stringResource(R.string.sleep_timer_start_failed), color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text(stringResource(R.string.playlists_done)) } },
            dismissButton = if (plan != null) ({
                TextButton(onClick = { model.cancelSleepTimer() }) { Text(stringResource(R.string.sleep_timer_cancel)) }
            }) else null,
        )
    }
}

@Composable
private fun PlayerHeader(
    state: AudioState,
    glass: Color,
    rim: BorderStroke,
    library: () -> Unit,
    pick: () -> Unit,
    settings: () -> Unit,
    chooseLayout: () -> Unit,
) {
    val status = when {
        state.error -> R.string.local_audio
        state.isPlaying -> R.string.current
        state.durationMs == 0L -> R.string.loading
        state.positionMs == 0L -> R.string.ready
        else -> R.string.paused
    }
    var expanded by remember { mutableStateOf(false) }
    Row(
        Modifier.widthIn(max = 720.dp).fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        GlassIcon(Icons.Default.KeyboardArrowDown, R.string.player_minimize, glass, rim, click = library)
        Row(Modifier.weight(1f).padding(horizontal = 8.dp), horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically) {
            if (state.isPlaying) {
                Icon(Icons.Default.GraphicEq, null, Modifier.size(18.dp), tint = PlayerAmber)
                Spacer(Modifier.width(7.dp))
            }
            Text(
                stringResource(status), color = PlayerIvory, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Medium,
                letterSpacing = .7.sp,
            )
        }
        Box {
            GlassIcon(Icons.Default.MoreHoriz, R.string.player_options, glass, rim) { expanded = true }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.player_layout_title)) },
                    onClick = { expanded = false; chooseLayout() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.add_more)) },
                    onClick = { expanded = false; pick() },
                )
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.settings)) },
                    onClick = { expanded = false; settings() },
                )
            }
        }
    }
}

@Composable
private fun TrackSource(track: Track, modifier: Modifier = Modifier) {
    val format = audioFileSuffix(track.title)
    val source = stringResource(track.sourceLabel)
    Text(
        if (format == null) source else "$source  ·  $format", modifier,
        color = PlayerAmber, style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Medium, letterSpacing = .9.sp,
    )
}

@Composable
private fun TrackHeading(track: Track, tags: LocalTrackTags?, immersive: Boolean, fullWidth: Boolean = false) {
    val style = if (immersive) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.headlineSmall
    Text(
        audioDisplayTitle(track.title, tags),
        Modifier.padding(top = if (fullWidth) 0.dp else 5.dp).semantics { heading() },
        color = PlayerIvory, fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold,
        style = if (fullWidth) style.copy(lineBreak = LineBreak.Heading) else style,
        maxLines = if (fullWidth && LocalDensity.current.fontScale > 1.35f) Int.MAX_VALUE else 3,
        overflow = TextOverflow.Ellipsis,
    )
    tags?.credits?.let {
        Text(it, Modifier.padding(top = 4.dp), color = PlayerMuted, style = MaterialTheme.typography.bodyLarge,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Transport(model: ListeningModel, state: AudioState, toggle: () -> Unit, compact: Boolean) {
    val (symbol, action) = when {
        state.resumeRejected -> Icons.Default.Refresh to R.string.resume_beginning
        state.error -> Icons.Default.Refresh to R.string.retry
        state.isPlaying -> Icons.Default.Pause to R.string.pause
        else -> Icons.Default.PlayArrow to R.string.play
    }
    val active = stringResource(action)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            Modifier.widthIn(max = if (compact) 294.dp else 340.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SkipButton(Icons.Default.SkipPrevious, R.string.previous, model.previous != null) { model.step(-1) }
            FilledIconButton(
                onClick = toggle, modifier = Modifier.size(if (compact) 62.dp else 76.dp),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = PlayerAmber, contentColor = PlayerInk),
            ) {
                Icon(symbol, active, Modifier.size(if (compact) 34.dp else 40.dp))
            }
            SkipButton(Icons.Default.SkipNext, R.string.next, model.next != null) { model.step(1) }
        }
        if (state.resumeRejected || state.error) {
            Text(active, color = PlayerIvory, style = MaterialTheme.typography.labelLarge,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

@Composable
private fun SkipButton(icon: ImageVector, label: Int, enabled: Boolean, action: () -> Unit) {
    IconButton(onClick = action, enabled = enabled, modifier = Modifier.size(52.dp)) {
        Icon(icon, stringResource(label), Modifier.size(32.dp),
            tint = if (enabled) PlayerIvory else PlayerMuted.copy(alpha = .50f))
    }
}

@Composable
private fun GlassIcon(
    symbol: ImageVector,
    description: Int,
    glass: Color,
    rim: BorderStroke,
    click: () -> Unit,
) {
    IconButton(
        onClick = click, modifier = Modifier.size(48.dp).background(glass, CircleShape).border(rim, CircleShape),
    ) {
        Icon(symbol, stringResource(description), Modifier.size(24.dp), tint = PlayerIvory)
    }
}

/** Use Material for pointer, keyboard and TalkBack. Only the paint changes. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlayerScrubber(
    value: Float,
    enabled: Boolean,
    modifier: Modifier,
    onValueChange: (Float) -> Unit,
    onValueChangeFinished: () -> Unit,
) {
    Slider(
        value = value, onValueChange = onValueChange, onValueChangeFinished = onValueChangeFinished,
        enabled = enabled, modifier = modifier.heightIn(min = 48.dp),
        thumb = {
            Box(Modifier.size(width = 12.dp, height = 48.dp), contentAlignment = Alignment.Center) {
                Box(Modifier.size(12.dp).background(if (enabled) PlayerIvory else PlayerMuted, CircleShape))
            }
        },
        track = { slider ->
            Canvas(Modifier.fillMaxWidth().height(4.dp)) {
                val rtl = layoutDirection == LayoutDirection.Rtl
                val from = if (rtl) size.width else 0f
                val to = if (rtl) 0f else size.width
                val end = from + (to - from) * slider.value.coerceIn(0f, 1f)
                drawLine(Color(0xFF73849B), Offset(from, center.y), Offset(to, center.y), size.height, StrokeCap.Round)
                if (enabled) drawLine(PlayerAmber, Offset(from, center.y), Offset(end, center.y),
                    size.height, StrokeCap.Round)
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SeekBar(track: Track, state: AudioState, seek: (Long) -> Unit) {
    val duration = state.durationMs
    var drag by remember(track.id, duration) { mutableStateOf<Float?>(null) }
    val current = drag?.let { (it * duration).toLong() } ?: state.positionMs
    val value = if (duration > 0) current.toFloat() / duration else 0f
    val position = timeLabel(current)
    val remaining = if (duration > 0) "−" + timeLabel(duration - current) else "–:––"
    val description = stringResource(R.string.seek)
    Column(Modifier.fillMaxWidth()) {
        PlayerScrubber(
            value = value.coerceIn(0f, 1f),
            enabled = duration > 0,
            onValueChange = { drag = it },
            onValueChangeFinished = {
                drag?.let { seek((it * duration).toLong()) }
                drag = null
            },
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = description
                stateDescription = if (duration > 0) "$position / " + timeLabel(duration) else position
            },
        )
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val clock = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
            Text(position, style = clock, color = PlayerIvory)
            Text(remaining, style = clock, color = PlayerMuted)
        }
    }
}
