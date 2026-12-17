package com.earhaven.rebuild

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** No queue is selected here. Tapping a track builds the same small, visible queue as before. */
@Composable
internal fun EditorialHome(
    model: ListeningModel,
    pick: () -> Unit,
    pickFolder: () -> Unit,
    pickVideo: () -> Unit,
    openLibrary: () -> Unit,
) {
    val feed = model.tracks.take(3)
    val issue = model.libraryNotice
    val blockingNotice = issue?.takeIf { feed.isEmpty() }
    val checkpoint = model.checkpointOffer != null || model.checkpointIssue != null
    val featured = if (checkpoint || blockingNotice != null) null else feed.firstOrNull()
    val rows = if (featured == null) feed else feed.drop(1)
    val importing = model.importProgress
    val canImport = importing == null && issue == null && !model.folderCommitting
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.widthIn(max = 1_120.dp).fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val scale = LocalDensity.current.fontScale
        val room = ListeningWindow(maxWidth.value, maxHeight.value, scale)
        val split = room.splitHome
        val rowWidth = if (split) maxWidth else minOf(maxWidth, 760.dp)
        val feedWidth = if (split) rowWidth * .56f else rowWidth
        val stacked = feedWidth < 400.dp || scale > 1.16f
        val gutter = when {
            feedWidth < 360.dp -> 16.dp
            feedWidth < 380.dp -> 20.dp
            else -> 26.dp
        }
        val inset = Modifier.fillMaxWidth().padding(horizontal = gutter)
        val baseSceneHeight = minOf(rowWidth * 1.27f, maxHeight * when {
            checkpoint || importing != null -> .34f
            scale > 1.35f -> .40f
            feed.isNotEmpty() -> if (stacked) .39f else .44f
            stacked -> .54f
            else -> .63f
        }).coerceIn(if (room.compactHeight) 96.dp else 164.dp, 670.dp)
        // Spend surplus on the photograph and the two section breaks, never on larger buttons.
        // Budget for a three-line lead, controls, summary, imports and regular preview rows.
        // Long credits still wrap in the scrolling feed.
        val air = if (!split && featured != null && importing == null && !stacked && scale <= 1f) {
            val reserve = 408.dp + 96.dp * rows.size.toFloat()
            ((maxHeight - baseSceneHeight - reserve) / 6f).coerceIn(0.dp, 24.dp)
        } else 0.dp
        val sceneHeight = minOf(baseSceneHeight + air * 4f, rowWidth * 1.27f, 670.dp)
            .coerceAtLeast(baseSceneHeight)
        Row(Modifier.width(rowWidth).fillMaxHeight()) {
            if (split) {
                val margin = if (room.compactHeight) 8.dp else 18.dp
                HomeScene(featured, 0.dp, 18.dp, canImport, pickFolder,
                    modifier = Modifier.weight(.44f).fillMaxHeight()
                        .padding(start = margin, top = margin, bottom = margin)
                        .clip(MaterialTheme.shapes.extraLarge), framed = true)
            }
            // One feed, one set of actions, one scroll state when the window changes.
            LazyColumn(
                Modifier.weight(if (split) .56f else 1f).fillMaxHeight(),
                contentPadding = if (split) PaddingValues(vertical = 18.dp) else PaddingValues(bottom = 28.dp),
                verticalArrangement = if (split) Arrangement.Center else Arrangement.Top,
            ) {
                if (!split) item("scene") {
                    HomeScene(featured, sceneHeight, gutter, canImport, pickFolder)
                }
                importing?.let { progress ->
                    item("import-progress") { Box(inset.padding(bottom = 16.dp)) { ImportBatchProgress(model, progress) } }
                }
                if (blockingNotice != null) {
                    item("library-notice") { Text(stringResource(blockingNotice), inset, color = colors.onSurfaceVariant) }
                    return@LazyColumn
                }
                when {
                    checkpoint -> item("last-listening") { Box(inset) { ResumeCheckpointCard(model) } }
                    featured != null -> item("featured") {
                        FeaturedTrack(model, featured, inset, compact = stacked) {
                            model.start(featured, feed)
                        }
                    }
                    else -> item("welcome") {
                        Column(inset, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            HomeTitle(stringResource(R.string.empty_title), compact = stacked)
                            Text(stringResource(R.string.local_hint), style = MaterialTheme.typography.bodyLarge,
                                color = colors.onSurfaceVariant)
                        }
                    }
                }
                if (feed.isNotEmpty()) {
                    item("summary") {
                        HomeSummary(inset.padding(top = 20.dp + air), rows.isEmpty(),
                            stacked = feedWidth < 480.dp && scale >= 1.5f, openLibrary = openLibrary)
                    }
                    items(rows, key = { it.id.value }) { track ->
                        HomeTrackRow(model, track, inset) { model.start(track, feed) }
                    }
                }
                item("actions") {
                    // Once there is a lead track, Play is the only primary action.
                    val actions = inset.padding(top = 24.dp + air)
                    val audio: @Composable (Modifier) -> Unit = { modifier ->
                        HomeAction(stringResource(R.string.add_file), Icons.Default.MusicNote, pick,
                            modifier, primary = featured == null && !checkpoint)
                    }
                    val video: @Composable (Modifier) -> Unit = { modifier ->
                        HomeAction(stringResource(R.string.video_open), Icons.Default.Movie, pickVideo, modifier)
                    }
                    if (stacked) {
                        Column(actions, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            audio(Modifier.fillMaxWidth())
                            video(Modifier.fillMaxWidth())
                        }
                    } else {
                        // Keep the two controls level when one localized label wraps.
                        Row(actions.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            audio(Modifier.weight(1f).fillMaxHeight())
                            video(Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                }
                if (model.checkingVideo) {
                    item("checking-video") {
                        Text(stringResource(R.string.video_checking), inset.padding(top = 8.dp), color = colors.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeSummary(modifier: Modifier, single: Boolean, stacked: Boolean, openLibrary: () -> Unit) {
    val title: @Composable (Modifier) -> Unit = { target ->
        Text(stringResource(if (single) R.string.one_track else R.string.up_next),
            target.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
            fontFamily = FontFamily.Serif, fontWeight = FontWeight.SemiBold)
    }
    val action: @Composable () -> Unit = {
        TextButton(onClick = openLibrary, modifier = Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.all_tracks))
        }
    }
    if (stacked) {
        Column(modifier) {
            title(Modifier.fillMaxWidth())
            action()
        }
    } else {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            title(Modifier.weight(1f))
            action()
        }
    }
}

// Fade into the page rather than floating text on arbitrary cover bytes. The image
// owns its own space; a wrapped title can never cover the cabin or the header.
@Composable
private fun HomeScene(
    track: Track?, height: Dp, gutter: Dp, canImport: Boolean, pickFolder: () -> Unit,
    modifier: Modifier = Modifier, framed: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val canvas = colors.background
    val light = canvas.luminance() > .45f
    val mark = if (light) Color(0xFFFFD49A) else colors.primary
    val header = with(LocalDensity.current) { (76.dp + 24.dp * (fontScale - 1f).coerceAtLeast(0f)).toPx() }
    Box(modifier.fillMaxWidth().heightIn(min = height)) {
        PlayerArtwork(track, Modifier.matchParentSize())
        Box(Modifier.matchParentSize().background(Brush.verticalGradient(
            0f to Color.Black.copy(alpha = .72f),
            .70f to Color.Black.copy(alpha = .63f),
            1f to Color.Transparent,
            endY = header / .70f,
        )).then(if (framed) Modifier else Modifier.background(Brush.verticalGradient(
            .58f to canvas.copy(alpha = 0f), .86f to canvas.copy(alpha = .72f), 1f to canvas,
        ))))
        Row(
            Modifier.fillMaxWidth().padding(start = gutter, end = gutter, top = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Canvas(Modifier.size(28.dp)) {
                val bars = floatArrayOf(.22f, .52f, .88f, .62f, .31f)
                bars.forEachIndexed { index, amplitude ->
                    val x = size.width * (.1f + .2f * index)
                    val half = size.height * amplitude / 2
                    drawLine(mark, Offset(x, center.y - half), Offset(x, center.y + half),
                        strokeWidth = size.width * .105f, cap = StrokeCap.Round)
                }
            }
            Text(stringResource(R.string.app_name), Modifier.weight(1f), color = Color(0xFFF7ECDD),
                style = if (LocalDensity.current.fontScale > 1.35f) MaterialTheme.typography.titleMedium
                    else MaterialTheme.typography.titleLarge,
                fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
            if (canImport) {
                val glass = LocalHomeGlass.current
                val tint = if (glass.translucent) Color.White.copy(alpha = .13f) else Color(0xFF172231)
                IconButton(onClick = pickFolder, modifier = Modifier.size(48.dp)
                    .background(tint, CircleShape).border(1.dp, Color.White.copy(alpha = .24f), CircleShape)) {
                    Icon(Icons.Default.FolderOpen, stringResource(R.string.folder_choose), tint = Color.White)
                }
            }
        }
    }
}

@Composable
private fun HomeTitle(title: String, compact: Boolean, limit: Int = Int.MAX_VALUE) {
    Text(title, modifier = Modifier.semantics { heading() }, color = MaterialTheme.colorScheme.onBackground,
        fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium,
        style = MaterialTheme.typography.headlineLarge.copy(lineBreak = LineBreak.Heading),
        fontSize = if (compact) 31.sp else 35.sp, lineHeight = if (compact) 38.sp else 43.sp,
        letterSpacing = (-.5).sp, maxLines = limit, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun FeaturedTrack(
    model: ListeningModel, track: Track, modifier: Modifier, compact: Boolean, play: () -> Unit,
) {
    val title = model.displayTitle(track)
    val colors = MaterialTheme.colorScheme
    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.size(24.dp, 2.dp).background(colors.primary, CircleShape))
            TrackCredit(model, track, featured = true)
        }
        Spacer(Modifier.height(8.dp))
        HomeTitle(title, compact, limit = if (compact) 4 else 3)
        Row(
            Modifier.padding(top = 18.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            HomeAction(stringResource(R.string.play), Icons.Default.PlayArrow, play,
                Modifier.weight(1f, fill = false).widthIn(min = 132.dp), primary = true)
            FavoriteButton(track, model.isFavorite(track), { model.toggleFavorite(track) },
                modifier = Modifier.size(52.dp).homeFinish(primary = false, shape = CircleShape), title = title)
        }
    }
}

@Composable
private fun TrackCredit(model: ListeningModel, track: Track, featured: Boolean = false) {
    val credit = if (track.retained && !track.isLocalVideo) model.tagsFor(track)?.credits else null
    val colors = MaterialTheme.colorScheme
    Text(credit ?: stringResource(track.sourceLabel),
        style = if (featured) MaterialTheme.typography.labelLarge else MaterialTheme.typography.bodyMedium,
        color = if (featured) colors.primary else colors.onSurfaceVariant,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun HomeTrackRow(model: ListeningModel, track: Track, modifier: Modifier, play: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val title = model.displayTitle(track)
    Column(modifier) {
        HorizontalDivider(color = colors.onSurface.copy(alpha = .12f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clickable(role = Role.Button, onClickLabel = stringResource(R.string.play),
                    onClick = play).heightIn(min = 72.dp).padding(vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LibrarySleeve(if (track.isLocalVideo) Icons.Default.Movie else Icons.Default.MusicNote,
                    seed = track.id.hashCode())
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    // In accessibility sizes keep the complete title in the scrolling list.
                    val titleLines = if (LocalDensity.current.fontScale > 1.35f) Int.MAX_VALUE else 2
                    Text(
                        title, style = MaterialTheme.typography.titleMedium,
                        maxLines = titleLines, overflow = TextOverflow.Ellipsis,
                    )
                    TrackCredit(model, track)
                }
            }
            val favorite = model.isFavorite(track)
            FavoriteButton(track, favorite, { model.toggleFavorite(track) }, title = title,
                tint = if (favorite) colors.primary else colors.onSurfaceVariant)
        }
    }
}

@Composable
private fun Modifier.homeFinish(primary: Boolean, shape: Shape): Modifier {
    val colors = MaterialTheme.colorScheme
    val glass = LocalHomeGlass.current
    val base = if (primary) colors.primary else colors.surface
    val text = if (primary) colors.onPrimary else colors.onSurface
    // Tint towards white only on dark canvases. A light plug-in theme can pair
    // white lettering with a deep accent, so its highlight must instead darken.
    val shine = if (text.luminance() > .5f && primary) Color.Black else Color.White
    val strength = if (primary) .14f else .065f
    val skin = if (!glass.translucent) {
        Modifier.background(base, shape).border(1.dp, text.copy(alpha = .26f), shape)
    } else {
        val top = lerp(base, shine, strength + glass.finish.edge * .08f)
        val opacity = (.82f + glass.finish.opacity * .18f).coerceAtMost(1f)
        Modifier.background(Brush.verticalGradient(listOf(top.copy(alpha = opacity), base)), shape)
            .border(1.dp, Brush.linearGradient(listOf(Color.White.copy(alpha = .16f + glass.finish.edge * .42f),
                text.copy(alpha = .10f), text.copy(alpha = .26f))), shape)
    }
    return clip(shape).then(skin)
}

@Composable
private fun HomeAction(
    label: String, icon: ImageVector, onClick: () -> Unit, modifier: Modifier, primary: Boolean = false,
) {
    val shape = MaterialTheme.shapes.extraLarge
    val colors = MaterialTheme.colorScheme
    val text = if (primary) colors.onPrimary else colors.onSurface
    Button(
        onClick = onClick, modifier = modifier.heightIn(min = 56.dp).homeFinish(primary, shape),
        shape = shape, colors = ButtonDefaults.buttonColors(containerColor = Color.Transparent, contentColor = text),
        elevation = null, contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Icon(icon, null, Modifier.size(if (primary) 24.dp else 20.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, textAlign = TextAlign.Center,
            style = if (primary) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleSmall)
    }
}
