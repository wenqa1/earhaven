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
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.earhaven.rebuild.audio.AudioState
import com.earhaven.rebuild.audio.loadEmbeddedCover
import java.util.Locale
import kotlinx.coroutines.delay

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

    if (preset != PlayerLayoutPreset.Immersive) {
        PlayerAmbientField(palette, tuning, style)
        return
    }
    Box(Modifier.fillMaxSize()) {
        PlayerArtwork(track, palette, Modifier.fillMaxSize())
        // Leave the middle of the sleeve clear. Allow the header shade to grow
        // with the system inset and the user's text scale on short screens.
        val header = with(LocalDensity.current) {
            WindowInsets.safeDrawing.getTop(this) + (72.dp * fontScale.coerceAtLeast(1f)).toPx()
        }
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(alpha = .66f),
            .6f to Color.Black.copy(alpha = .66f),
            1f to Color.Transparent,
            endY = header / .6f,
        )).background(Brush.verticalGradient(
            0f to Color.Transparent,
            .45f to Color.Transparent,
            .76f to Color(0x7002051A),
            1f to Color(0xFA02040E),
        )))
    }
}

/**
 * A still, palette-coloured backdrop with no album lookup, media read or render effect.
 * Turning glass off leaves a dim, opaque gradient and removes both the light and sheen.
 */
@Composable
private fun PlayerAmbientField(palette: Palette, tuning: GlassTuning, style: ThemeStyle) {
    val finish = tuning.finish(style)
    Canvas(Modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val deep = lerp(Color(0xFF07101D), palette.seed, .12f)
        val middle = lerp(Color(0xFF0F1B2D), palette.seed, .22f)
        drawRect(Brush.verticalGradient(0f to deep, .57f to middle, 1f to deep))
        if (!tuning.enabled || style == ThemeStyle.Minimal) return@Canvas

        val reach = size.maxDimension
        val cool = palette.haze.copy(alpha = .084f + .14f * (1f - finish.opacity))
        val warm = palette.sun.copy(alpha = .048f + .072f * finish.edge)
        drawRect(Brush.radialGradient(listOf(cool, cool.copy(alpha = 0f)), Offset(w * .21f, h * .37f),
            reach * .54f))
        drawRect(Brush.radialGradient(listOf(warm, warm.copy(alpha = 0f)), Offset(w * .88f, h * .79f),
            reach * .47f))

        fun Path.startCurl() {
            moveTo(-w * .06f, h * .78f)
            cubicTo(w * .30f, h * .90f, w * .56f, h * .33f, w * 1.06f, h * .42f)
        }
        val curl = Path().apply { startCurl() }
        val ribbon = Path().apply {
            startCurl()
            cubicTo(w * .59f, h * .51f, w * .39f, h * 1.02f, -w * .06f, h * .87f)
            close()
        }
        drawPath(ribbon, Brush.linearGradient(listOf(
            palette.seed.copy(alpha = .045f), palette.haze.copy(alpha = .08f), Color.Transparent,
        ), start = Offset(0f, h * .74f), end = Offset(w, h * .47f)))
        val sheen = palette.haze.copy(alpha = .04f + .065f * finish.edge)
        drawPath(curl, Brush.linearGradient(
            listOf(sheen.copy(alpha = 0f), sheen, sheen.copy(alpha = 0f)),
            start = Offset(0f, h * .77f), end = Offset(w, h * .42f),
        ), style = Stroke(width = 1.dp.toPx()))
    }
}

@Composable
private fun PlayerArtwork(track: Track, palette: Palette, modifier: Modifier) {
    val context = LocalContext.current.applicationContext
    // A new identity discards the previous image before the next decoder starts.
    key(track.id) {
        val cover by produceState<ImageBitmap?>(initialValue = null) {
            value = loadEmbeddedCover(context, track.uri)?.asImageBitmap()
        }
        val art = cover
        if (art == null) Moonlight(palette, modifier)
        else Image(bitmap = art, contentDescription = null, contentScale = ContentScale.Crop, modifier = modifier)
    }
}

@Composable
private fun Moonlight(palette: Palette, modifier: Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0 || h <= 0) return@Canvas
        val sky = lerp(Color(0xFF68769F), palette.haze, .20f)
        val midnight = lerp(Color(0xFF070B28), palette.seed, .09f)
        drawRect(Brush.verticalGradient(listOf(lerp(sky, midnight, .22f), sky, midnight, midnight)))
        val radius = size.minDimension * .14f
        val moon = Offset(w * .70f, h * .19f)
        val light = lerp(Color(0xFFE1DAFF), palette.sun, .25f)
        drawCircle(Brush.radialGradient(listOf(light.copy(alpha = .23f), light.copy(alpha = 0f)),
            moon, radius * 2.6f), radius * 2.6f, moon)
        drawCircle(light, radius, moon)

        fun ridge(start: Float, left: Float, right: Float, end: Float, depth: Float) {
            val path = Path().apply {
                moveTo(0f, h * start)
                cubicTo(w * .33f, h * left, w * .65f, h * right, w, h * end)
                lineTo(w, h)
                lineTo(0f, h)
                close()
            }
            drawPath(path, lerp(sky, midnight, depth))
        }
        ridge(.345f, .38f, .246f, .306f, .30f)
        ridge(.38f, .417f, .313f, .406f, .46f)
        ridge(.435f, .364f, .461f, .475f, .58f)
        ridge(.467f, .400f, .531f, .524f, .73f)
        ridge(.54f, .465f, .648f, .532f, .88f)
    }
}

@Composable
internal fun EmptyPlayer(palette: Palette, pick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Moonlight(palette, Modifier.widthIn(max = 400.dp).fillMaxWidth().height(188.dp)
            .clip(MaterialTheme.shapes.extraLarge))
        Text(
            stringResource(R.string.empty_title), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
        )
        Text(
            stringResource(R.string.open_hint), textAlign = TextAlign.Center,
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HomeGlassAction(onClick = pick, primary = true, modifier = Modifier.heightIn(min = 50.dp)) {
            Icon(Icons.Default.Add, null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.add_file))
        }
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
    val glass = lerp(Color(0xFF080C17), model.palette.seed, .16f)
        .copy(alpha = if (model.glass.enabled && preset != PlayerLayoutPreset.Compact) .18f + .36f * finish.opacity else 1f)
    val rim = BorderStroke(1.dp, Color.White.copy(alpha = .10f + .36f * finish.edge))
    val deckColor = lerp(Color(0xFF101A2A), model.palette.seed, .16f)
        .copy(alpha = if (model.glass.enabled) .75f + .18f * finish.opacity else 1f)
    val deckRim = if (model.glass.enabled) BorderStroke(1.dp, Brush.linearGradient(listOf(
        Color.White.copy(alpha = .13f + .23f * finish.edge),
        Color.White.copy(alpha = .07f),
        model.palette.haze.copy(alpha = .09f + .13f * finish.edge),
    ))) else BorderStroke(1.dp, Color.White.copy(alpha = .10f))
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

    val heading: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (preset != PlayerLayoutPreset.Immersive) {
                BoxWithConstraints {
                    val thumb = if (maxWidth < 340.dp || LocalDensity.current.fontScale > 1.35f ||
                        preset == PlayerLayoutPreset.LyricsFirst) 48.dp else 78.dp
                    PlayerArtwork(track, model.palette, Modifier.size(thumb).clip(MaterialTheme.shapes.large))
                }
            }
            Column(Modifier.weight(1f)) { TrackHeading(track, model.tagsFor(track)) }
            FavoriteButton(track, model.isFavorite(track), onToggle = { model.toggleFavorite(track) },
                modifier = Modifier.background(glass, CircleShape).border(rim, CircleShape),
                tint = Color.White, title = model.displayTitle(track))
        }
        if (picture != null) {
            TextButton(onClick = { watching = true }, modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp)
                .background(glass, CircleShape).border(rim, CircleShape)) {
                Text(stringResource(R.string.video_watch), color = Color.White)
            }
        }
    }
    val actions: @Composable () -> Unit = {
        if (state.error || state.resumeRejected) {
            Text(stringResource(if (state.resumeRejected) R.string.resume_changed else R.string.error_read),
                Modifier.padding(vertical = 12.dp), color = Color.White, style = MaterialTheme.typography.bodyMedium)
            if (state.error && track.source is LocalAudioSource.TreeChild) {
                TextButton(onClick = pickFolder, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.folder_restore), color = Color.White)
                }
            }
        }
        if (preset != PlayerLayoutPreset.Compact && !state.error && !state.resumeRejected) SeekBar(track, state, model::seek)
        Spacer(Modifier.height(if (preset == PlayerLayoutPreset.Immersive) 20.dp else 8.dp))
        Transport(model, state, toggle, glass, rim)
        if (preset == PlayerLayoutPreset.Compact && !state.error && !state.resumeRejected) SeekBar(track, state, model::seek)
    }
    val utilities: @Composable () -> Unit = {
        QueueEntry(model, track)
        PlayerUtilities(model, state, glass, rim, !track.isLocalVideo && model.localVideo == null, showLyrics)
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
            val roomy = viewport >= 540.dp && maxWidth >= 340.dp && fontScale <= 1.35f
            val wide = usePlayerLayoutColumns(maxWidth.value, maxHeight.value, fontScale,
                LocalLayoutDirection.current == LayoutDirection.Ltr)
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = viewport),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = when {
                    preset == PlayerLayoutPreset.Immersive -> Arrangement.Bottom
                    // Scroll content taller than the viewport still begins at the top.
                    roomy -> Arrangement.Center
                    else -> Arrangement.Top
                },
            ) {
                if (preset == PlayerLayoutPreset.Immersive) {
                    val fade = if (viewport < 370.dp || fontScale > 1.4f) 48.dp else 68.dp
                    val shade = Color(0xFF060914).copy(alpha = .72f)
                    Column(
                        Modifier.fillMaxWidth().background(Brush.verticalGradient(
                            colors = listOf(Color.Transparent, shade),
                            endY = with(LocalDensity.current) { fade.toPx() },
                        )).padding(top = fade, bottom = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = 22.dp)) {
                            heading()
                            actions()
                            utilities()
                        }
                    }
                } else {
                    val gutter = if (roomy) 18.dp else 10.dp
                    val inset = if (roomy) 20.dp else 10.dp
                    val contentPadding = Modifier.fillMaxWidth().padding(horizontal = inset, vertical = inset)
                    Surface(
                        modifier = Modifier.widthIn(max = if (wide) 1_100.dp else 640.dp)
                            .fillMaxWidth().padding(horizontal = gutter, vertical = 12.dp),
                        shape = MaterialTheme.shapes.extraLarge,
                        color = deckColor,
                        contentColor = Color.White,
                        border = deckRim,
                        shadowElevation = if (model.glass.enabled) 6.dp else 0.dp,
                    ) {
                        if (wide) {
                            Row(contentPadding, horizontalArrangement = Arrangement.spacedBy(26.dp)) {
                                Column(Modifier.weight(1.1f), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                    heading()
                                    if (preset == PlayerLayoutPreset.LyricsFirst) spotlight() else actions()
                                }
                                Column(Modifier.weight(.9f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (preset == PlayerLayoutPreset.LyricsFirst) actions()
                                    utilities()
                                }
                            }
                        } else {
                            Column(contentPadding, verticalArrangement = Arrangement.spacedBy(if (roomy) 12.dp else 8.dp)) {
                                heading()
                                if (preset == PlayerLayoutPreset.LyricsFirst) spotlight()
                                actions()
                                utilities()
                            }
                        }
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
    model: ListeningModel, state: AudioState, glass: Color, rim: BorderStroke,
    allowEqualizer: Boolean, showLyrics: () -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val label = stringResource(R.string.playback_mode_title)
    val mode = model.playbackMode
    val status = stringResource(mode.titleRes())
    val chip = Modifier.heightIn(min = 48.dp).background(glass, CircleShape).border(rim, CircleShape)
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(onClick = showLyrics, modifier = chip) {
            Text(stringResource(R.string.local_lyrics_title), color = Color.White)
        }
        TextButton(onClick = { open = true }, modifier = chip.semantics {
            contentDescription = label
            stateDescription = status
        }) {
            Text(status, color = Color.White)
        }
        SleepTimerControls(model, state, chip)
        AppVolumeButton(model, chip, Color.White)
        if (allowEqualizer && state.generation > 0L && !state.error && !state.resumeRejected) {
            PlayerEqualizerButton(model.audio, state.generation, chip, Color.White)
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
private fun SleepTimerControls(model: ListeningModel, state: AudioState, modifier: Modifier) {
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
    TextButton(
        onClick = { open = true },
        modifier = modifier.semantics {
            contentDescription = label
            if (plan != null) stateDescription = status
        },
    ) {
        Text(if (plan == null) label else status, color = Color.White, textAlign = TextAlign.Center)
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
        Column(Modifier.weight(1f).padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                stringResource(status), color = Color.White, textAlign = TextAlign.Center,
                style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
            )
            Text(
                stringResource(R.string.app_name), color = Color.White.copy(alpha = .94f),
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Box {
            GlassIcon(Icons.Default.MoreVert, R.string.player_options, glass, rim) { expanded = true }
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
private fun TrackHeading(track: Track, tags: LocalTrackTags?) {
    val format = audioFileSuffix(track.title)
    val title = audioDisplayTitle(track.title, tags)
    Text(
        title, Modifier.semantics { heading() }, color = Color.White,
        style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
        maxLines = 3, overflow = TextOverflow.Ellipsis,
    )
    tags?.credits?.let {
        Text(it, Modifier.padding(top = 5.dp), color = Color.White.copy(alpha = .90f),
            style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    val source = stringResource(track.sourceLabel)
    Text(
        if (format == null) source else "$source  ·  $format", Modifier.padding(top = 5.dp),
        color = Color.White.copy(alpha = .80f), style = MaterialTheme.typography.bodyLarge,
    )
}

@Composable
private fun Transport(
    model: ListeningModel, state: AudioState, toggle: () -> Unit,
    glass: Color, rim: BorderStroke,
) {
    val (symbol, action) = when {
        state.resumeRejected -> Icons.Default.Refresh to R.string.resume_beginning
        state.error -> Icons.Default.Refresh to R.string.retry
        state.isPlaying -> Icons.Default.Pause to R.string.pause
        else -> Icons.Default.PlayArrow to R.string.play
    }
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val roomForLabel = maxWidth >= 148.dp + 96.dp * LocalDensity.current.fontScale
        Row(
            Modifier.widthIn(max = 420.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassIcon(Icons.Default.SkipPrevious, R.string.previous, glass, rim, model.previous != null) {
                model.step(-1)
            }
            Button(
                onClick = toggle, modifier = Modifier.weight(1f).heightIn(min = 54.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = lerp(model.palette.haze, Color.White, .72f),
                    contentColor = Color(0xFF101521),
                ),
                shape = CircleShape, border = rim, contentPadding = PaddingValues(horizontal = 8.dp),
            ) {
                Icon(symbol, if (roomForLabel) null else stringResource(action), Modifier.size(27.dp))
                if (roomForLabel) {
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(action), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
            }
            GlassIcon(Icons.Default.SkipNext, R.string.next, glass, rim, model.next != null) {
                model.step(1)
            }
        }
    }
}

@Composable
private fun GlassIcon(
    symbol: ImageVector,
    description: Int,
    glass: Color,
    rim: BorderStroke,
    enabled: Boolean = true,
    click: () -> Unit,
) {
    IconButton(
        onClick = click, enabled = enabled,
        modifier = Modifier.size(50.dp).background(glass, CircleShape).border(rim, CircleShape),
    ) {
        Icon(
            symbol, stringResource(description), Modifier.size(25.dp),
            tint = Color.White.copy(alpha = if (enabled) 1f else .36f),
        )
    }
}

@Composable
internal fun SeekBar(track: Track, state: AudioState, seek: (Long) -> Unit) {
    val duration = state.durationMs
    var drag by remember(track.id, duration) { mutableStateOf<Float?>(null) }
    val current = drag?.let { (it * duration).toLong() } ?: state.positionMs
    val value = if (duration > 0) current.toFloat() / duration else 0f
    val position = timeLabel(current)
    val remaining = if (duration > 0) "−" + timeLabel(duration - current) else "–:––"
    val description = stringResource(R.string.seek)
    Column(Modifier.padding(top = 8.dp)) {
        Slider(
            value = value.coerceIn(0f, 1f),
            enabled = duration > 0,
            colors = SliderDefaults.colors(
                thumbColor = Color.White, activeTrackColor = Color.White,
                inactiveTrackColor = Color.White.copy(alpha = .40f),
            ),
            onValueChange = { drag = it },
            onValueChangeFinished = {
                drag?.let { seek((it * duration).toLong()) }
                drag = null
            },
            modifier = Modifier.heightIn(min = 48.dp).semantics {
                contentDescription = description
                stateDescription = if (duration > 0) "$position / " + timeLabel(duration) else position
            },
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(position, style = MaterialTheme.typography.labelMedium, color = Color.White)
            Text(remaining, style = MaterialTheme.typography.labelMedium, color = Color.White)
        }
    }
}
