package com.lastwave.app.ui.stats

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.lastwave.app.R
import com.lastwave.app.ui.common.adaptiveContentWidth
import com.lastwave.app.ui.common.safeHorizontalContentPadding
import com.lastwave.app.ui.shell.FloatingNavDefaults
import com.lastwave.app.ui.theme.LayerBackdrop
import com.lastwave.app.ui.theme.headerLiquidGlass
import com.lastwave.app.ui.theme.isLiquidGlassBackdropSupported
import com.lastwave.app.ui.theme.liquidGlass
import com.lastwave.app.ui.theme.liquidGlassSource
import com.lastwave.app.ui.theme.rememberLayerBackdrop

private val SummaryShape = RoundedCornerShape(24.dp)
private val StatsRowShape = RoundedCornerShape(16.dp)

@Composable
fun ListeningStatsScreen(
    onBack: (() -> Unit)? = null,
    viewModel: ListeningStatsViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val format = rememberListeningStatsFormat()
    val headerBackdrop = if (isLiquidGlassBackdropSupported()) rememberLayerBackdrop() else null
    val colors = MaterialTheme.colorScheme
    var headerHeightPx by remember { mutableIntStateOf(0) }
    val headerHeight = with(LocalDensity.current) { headerHeightPx.toDp() }

    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Box(Modifier.fillMaxSize().adaptiveContentWidth(maxWidth = 860.dp)) {
            LazyColumn(
                modifier = Modifier.fillMaxSize()
                    .then(
                        if (headerBackdrop == null) Modifier.padding(top = headerHeight)
                        else Modifier.liquidGlassSource(headerBackdrop).background(colors.background),
                    )
                    .safeHorizontalContentPadding(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = (if (headerBackdrop == null) 0.dp else headerHeight) + 10.dp,
                    bottom = FloatingNavDefaults.contentBottomPadding() + 16.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                when (val state = uiState) {
                    ListeningStatsUiState.Loading -> item(key = "loading") {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    ListeningStatsUiState.Failed -> item(key = "error") {
                        StatsStatusCard(title = stringResource(R.string.stats_local_error)) {
                            Button(onClick = viewModel::retry, modifier = Modifier.heightIn(min = 48.dp)) {
                                Text(stringResource(R.string.feed_retry))
                            }
                        }
                    }
                    is ListeningStatsUiState.Ready -> {
                        val stats = state.stats
                        if (stats.trackCount == 0) {
                            item(key = "empty") {
                                StatsStatusCard(title = stringResource(R.string.stats_local_empty_title)) {
                                    Text(
                                        stringResource(R.string.stats_local_empty_hint),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = colors.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            item(key = "summary") { RecordedStatsSummary(stats, format) }
                            if (stats.topTracks.isNotEmpty()) {
                                item(key = "top_tracks") { StatsSectionTitle(R.string.stats_local_most_listened) }
                                items(stats.topTracks, key = { "top_${it.trackKey}" }) { track ->
                                    RecordedStatsRow(
                                        title = track.title.ifBlank { stringResource(R.string.stats_unknown_title) },
                                        detail = stringResource(
                                            R.string.stats_list_detail,
                                            statsArtistLabel(track.artist),
                                            format.recordedDuration(track.totalPlayTimeMs),
                                        ),
                                    )
                                }
                            }
                            if (stats.topArtists.isNotEmpty()) {
                                item(key = "top_artists") { StatsSectionTitle(R.string.stats_local_most_listened_artists) }
                                items(stats.topArtists, key = { "artist_${it.name}" }) { artist ->
                                    RecordedStatsRow(
                                        title = statsArtistLabel(artist.name),
                                        detail = format.recordedDuration(artist.durationMs),
                                    )
                                }
                            }
                            if (stats.recentTracks.isNotEmpty()) {
                                item(key = "recent_tracks") { StatsSectionTitle(R.string.stats_local_recent) }
                                items(stats.recentTracks, key = { "recent_${it.trackKey}" }) { track ->
                                    RecordedStatsRow(
                                        title = track.title.ifBlank { stringResource(R.string.stats_unknown_title) },
                                        detail = stringResource(
                                            R.string.stats_list_detail,
                                            statsArtistLabel(track.artist),
                                            format.dateTime(track.lastPlayedAtMillis),
                                        ),
                                    )
                                }
                            }
                        }
                    }
                }
            }
            ListeningStatsHeader(
                backdrop = headerBackdrop,
                onBack = onBack,
                modifier = Modifier.align(Alignment.TopCenter).onSizeChanged { headerHeightPx = it.height },
            )
        }
    }
}

@Composable
private fun ListeningStatsHeader(backdrop: LayerBackdrop?, onBack: (() -> Unit)?, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val ink = colors.onSurface
    val chrome = if (backdrop == null) Modifier.background(colors.surfaceContainerHigh, CircleShape)
    else Modifier.headerLiquidGlass(backdrop, CircleShape)
    Row(
        modifier = modifier.fillMaxWidth()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .then(chrome)
            .heightIn(min = 60.dp)
            .padding(start = if (onBack == null) 20.dp else 8.dp, end = 20.dp, top = 6.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.pd_back_cd), tint = ink)
            }
        }
        Text(
            stringResource(R.string.stats_title),
            modifier = Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = ink,
        )
    }
}

@Composable
private fun RecordedStatsSummary(stats: RecordedListeningStats, format: ListeningStatsFormat) {
    val colors = MaterialTheme.colorScheme
    val backdrop = if (isLiquidGlassBackdropSupported()) rememberLayerBackdrop() else null
    val ink = colors.onSurface
    val tints = listOf(colors.primaryContainer, colors.surfaceContainerHigh, colors.tertiaryContainer)
    Box(Modifier.fillMaxWidth().clip(SummaryShape).background(colors.surfaceContainerHigh)) {
        if (backdrop != null) {
            Box(Modifier.matchParentSize().liquidGlassSource(backdrop).background(Brush.linearGradient(tints)))
        }
        Column(
            modifier = Modifier.fillMaxWidth()
                .then(
                    if (backdrop == null) Modifier else Modifier.liquidGlass(
                        backdrop = backdrop,
                        luminanceAnimation = 0.5f,
                        shape = SummaryShape,
                        interactive = false,
                        minScrim = 0.56f,
                    ),
                )
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StatsMetric(
                label = stringResource(R.string.stats_local_recorded_duration),
                value = format.recordedDuration(stats.totalListeningMs),
                ink = ink,
                prominent = true,
            )
            HorizontalDivider(color = ink.copy(alpha = 0.14f))
            val playsLabel = stringResource(R.string.stats_local_completed_plays)
            val tracksLabel = stringResource(R.string.stats_local_distinct_songs)
            if (LocalDensity.current.fontScale >= 1.5f) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    StatsMetric(playsLabel, format.number(stats.completedPlays), ink)
                    StatsMetric(tracksLabel, format.number(stats.trackCount), ink)
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    StatsMetric(playsLabel, format.number(stats.completedPlays), ink, Modifier.weight(1f))
                    StatsMetric(tracksLabel, format.number(stats.trackCount), ink, Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun StatsMetric(
    label: String,
    value: String,
    ink: Color,
    modifier: Modifier = Modifier,
    prominent: Boolean = false,
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = ink.copy(alpha = 0.88f))
        Text(
            value,
            style = if (prominent) MaterialTheme.typography.displaySmall else MaterialTheme.typography.titleLarge,
            color = ink,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun StatsSectionTitle(@StringRes title: Int) {
    Text(
        stringResource(title),
        modifier = Modifier.padding(start = 4.dp, top = 12.dp).semantics { heading() },
        style = MaterialTheme.typography.titleMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.onSurface,
    )
}

@Composable
private fun RecordedStatsRow(title: String, detail: String) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = StatsRowShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(
                detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatsStatusCard(title: String, content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = SummaryShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}
