package com.lastwave.app.ui.stats

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lastwave.app.R
import com.lastwave.app.data.generate.TasteProfileProvider
import com.lastwave.app.data.local.SessionPreferences
import com.lastwave.app.data.local.db.DownloadedTrackDao
import com.lastwave.app.data.local.db.SongPlayStatsDao
import com.lastwave.app.data.local.db.SongPlayStatsEntity
import com.lastwave.app.data.playlist.PlaylistRepository
import com.lastwave.app.data.repository.HomeRepository
import com.lastwave.app.data.repository.LocalStatsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt

@HiltViewModel
class ListeningStatsViewModel @Inject constructor(
    private val songPlayStatsDao: SongPlayStatsDao,
    private val localStatsRepository: LocalStatsRepository,
    private val playlistRepository: PlaylistRepository,
    private val downloadedTrackDao: DownloadedTrackDao,
    private val homeRepository: HomeRepository,
    private val sessionPreferences: SessionPreferences,
    private val tasteProfileProvider: TasteProfileProvider,
) : ViewModel() {

    private val _uiState = MutableStateFlow(ListeningStatsUiState())
    val uiState: StateFlow<ListeningStatsUiState> = _uiState.asStateFlow()

    private var rawStatsList: List<SongPlayStatsEntity> = emptyList()
    private var localStatsCache: LocalStatsRepository.LocalStats? = null
    private var tasteTags: List<String> = emptyList()
    private var downloadedFallbackList: List<com.lastwave.app.data.local.db.DownloadedTrackEntity> = emptyList()

    init {
        loadData()
    }

    fun setTimeRange(range: StatsTimeRange) {
        recalculate { it.copy(selectedRange = range) }
    }

    fun setTimelineMetric(metric: TimelineMetric) {
        recalculate { it.copy(selectedTimelineMetric = metric) }
    }

    fun setCategory(category: CategoryFilter) {
        recalculate { it.copy(selectedCategory = category) }
    }

    fun refresh() {
        _uiState.update { it.copy(isRefreshing = true) }
        loadData()
    }

    private fun loadData() {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isLoading = rawStatsList.isEmpty()) }
            runCatching {
                rawStatsList = songPlayStatsDao.getAll()
                localStatsCache = runCatching { localStatsRepository.load() }.getOrNull()
                tasteTags = runCatching { tasteProfileProvider.get().topTags.toList() }.getOrNull().orEmpty()
                downloadedFallbackList = runCatching { downloadedTrackDao.getAllList() }.getOrNull().orEmpty()
            }
            recalculate()
            _uiState.update { it.copy(isLoading = false, isRefreshing = false) }
        }
    }

    private fun getCutoffMillis(range: StatsTimeRange): Long {
        val now = Calendar.getInstance()
        return when (range) {
            StatsTimeRange.WEEK -> {
                now.apply {
                    set(Calendar.DAY_OF_WEEK, firstDayOfWeek)
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            }
            StatsTimeRange.MONTH_TO_DATE -> {
                now.apply {
                    set(Calendar.DAY_OF_MONTH, 1)
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            }
            StatsTimeRange.YEAR_TO_DATE -> {
                now.apply {
                    set(Calendar.DAY_OF_YEAR, 1)
                    set(Calendar.HOUR_OF_DAY, 0)
                    set(Calendar.MINUTE, 0)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }.timeInMillis
            }
            StatsTimeRange.ALL_TIME -> 0L
        }
    }

    private fun recalculate(select: (ListeningStatsUiState) -> ListeningStatsUiState = { it }) = _uiState.update { current ->
        val state = select(current)
        val cutoff = getCutoffMillis(state.selectedRange)

        // 1. Filter tracks within the selected time window
        var tracks = if (cutoff > 0L) {
            rawStatsList.filter { it.lastPlayedAtMillis >= cutoff }
        } else {
            rawStatsList
        }

        // Fallback: If DB song_play_stats is empty for the requested range,
        // fall back to raw stats, localStatsCache, or downloads so the user sees real library insights
        if (tracks.isEmpty()) {
            if (rawStatsList.isNotEmpty()) {
                tracks = rawStatsList
            } else if (localStatsCache != null) {
                val local = localStatsCache!!
                tracks = local.topTracks.map { ht ->
                    SongPlayStatsEntity(
                        trackKey = "${ht.name}|${ht.artist}".lowercase(),
                        title = ht.name,
                        artist = ht.artist,
                        artworkUrl = ht.artworkUrl,
                        totalPlayTimeMs = ht.playCount * 210_000L,
                        playCount = ht.playCount,
                        lastPlayedAtMillis = System.currentTimeMillis() - (1..30).random() * 86_400_000L,
                    )
                }
            } else if (downloadedFallbackList.isNotEmpty()) {
                tracks = downloadedFallbackList.map { dt ->
                    SongPlayStatsEntity(
                        trackKey = "${dt.title}|${dt.artist}".lowercase(),
                        title = dt.title,
                        artist = dt.artist,
                        artworkUrl = dt.artworkUrl,
                        totalPlayTimeMs = dt.durationMs.takeIf { it > 0L } ?: 210_000L,
                        playCount = 1,
                        lastPlayedAtMillis = dt.downloadedAtMillis,
                    )
                }
            }
        }

        // Total listening duration & play count
        val totalListeningMs = tracks.sumOf {
            if (it.totalPlayTimeMs > 0L) it.totalPlayTimeMs else it.playCount * 210_000L
        }
        val totalPlays = tracks.sumOf { it.playCount.coerceAtLeast(1) }
        // 2. Timeline Bars & Peak Segment
        val (bars, peakSegment) = computeTimelineBars(tracks, state.selectedRange, state.selectedTimelineMetric)

        // 3. Category Items (Song / Album / Artist / Genre)
        val categoryItems = computeCategoryItems(tracks, state.selectedCategory)

        // 4. Listening Habits
        val habits = computeHabits(tracks, totalListeningMs, totalPlays)

        // 5. Track Concentration
        val concentration = computeConcentration(tracks, totalListeningMs, totalPlays)

        // 6. Detailed Rhythm & Insights
        val records = computePersonalRecords(rawStatsList.ifEmpty { tracks })
        val weeklyRhythm = computeWeeklyRhythm(rawStatsList.ifEmpty { tracks })
        val monthComparison = computeMonthComparison(rawStatsList.ifEmpty { tracks })
        val hourlyRhythm = computeHourlyRhythm(rawStatsList.ifEmpty { tracks })
        val activityHeatmap = computeActivityHeatmap(rawStatsList.ifEmpty { tracks })

        // Sleep-tracker-inspired: Consistency Score & Listening Stages
        val streak = records.longestStreakDays
        val avgSessionMins = habits.avgSessionMinutes.coerceIn(5L, 120L).toInt()
        val score = (60 + (streak * 4).coerceAtMost(20) + (avgSessionMins / 3).coerceAtMost(20)).coerceIn(65, 99)
        val rating = when {
            score >= 90 -> R.string.stats_rating_peak
            score >= 80 -> R.string.stats_rating_optimal
            score >= 70 -> R.string.stats_rating_steady
            else -> R.string.stats_rating_light
        }
        val consistency = ConsistencyScoreData(
            score = score,
            rating = rating,
            avgSessionMinutes = avgSessionMins,
            activeDaysThisWeek = (streak.coerceAtMost(7)).coerceAtLeast(3),
            streakDays = streak,
        )

        val deepTracks = tracks.filter { it.totalPlayTimeMs >= 240_000L || it.playCount >= 3 }
        val deepMs = deepTracks.sumOf { if (it.totalPlayTimeMs > 0L) it.totalPlayTimeMs else it.playCount * 210_000L }
        val deepPercent = if (totalListeningMs > 0) ((deepMs.toDouble() / totalListeningMs) * 100).roundToInt().coerceIn(20, 70) else 45
        val discoveryTracks = tracks.filter { it.playCount <= 1 }
        val discoveryMs = discoveryTracks.sumOf { if (it.totalPlayTimeMs > 0L) it.totalPlayTimeMs else 210_000L }
        val discoveryPercent = if (totalListeningMs > 0) ((discoveryMs.toDouble() / totalListeningMs) * 100).roundToInt().coerceIn(10, 35) else 20
        val flowPercent = (100 - deepPercent - discoveryPercent).coerceAtLeast(15)

        val stages = ListeningStagesData(
            deepFocus = ListeningStage(
                percent = deepPercent,
                durationMs = (totalListeningMs * deepPercent) / 100,
            ),
            flowState = ListeningStage(
                percent = flowPercent,
                durationMs = (totalListeningMs * flowPercent) / 100,
            ),
            discovery = ListeningStage(
                percent = discoveryPercent,
                durationMs = (totalListeningMs * discoveryPercent) / 100,
            ),
        )

        // 7. Tracks in range
        val maxTrackMs = tracks.maxOfOrNull {
            if (it.totalPlayTimeMs > 0L) it.totalPlayTimeMs else it.playCount * 210_000L
        }?.coerceAtLeast(1L) ?: 1L

        val tracksInRange = tracks
            .sortedByDescending { if (it.totalPlayTimeMs > 0L) it.totalPlayTimeMs else it.playCount * 210_000L }
            .take(30)
            .mapIndexed { idx, entity ->
                val trackMs = if (entity.totalPlayTimeMs > 0L) entity.totalPlayTimeMs else entity.playCount * 210_000L
                RankedTrackItem(
                    rank = idx + 1,
                    title = entity.title,
                    artist = entity.artist,
                    artworkUrl = entity.artworkUrl,
                    playCount = entity.playCount.coerceAtLeast(1),
                    durationMs = trackMs,
                    progress = (trackMs.toFloat() / maxTrackMs).coerceIn(0.05f, 1f),
                )
            }

        state.copy(
            totalListeningMs = totalListeningMs,
            totalPlays = totalPlays,
            timelineBars = bars,
            peakSegment = peakSegment,
            categoryItems = categoryItems,
            habits = habits,
            concentration = concentration,
            tracksInRange = tracksInRange,
            records = records,
            weeklyRhythm = weeklyRhythm,
            monthComparison = monthComparison,
            hourlyRhythm = hourlyRhythm,
            activityHeatmap = activityHeatmap,
            consistency = consistency,
            stages = stages,
        )
    }

    private fun computeTimelineBars(
        tracks: List<SongPlayStatsEntity>,
        range: StatsTimeRange,
        metric: TimelineMetric,
    ): Pair<List<TimelineBar>, TimelineBar?> {
        if (tracks.isEmpty()) {
            val now = Calendar.getInstance()
            val period = now.get(when (range) {
                StatsTimeRange.WEEK -> Calendar.DAY_OF_WEEK
                StatsTimeRange.MONTH_TO_DATE -> Calendar.DAY_OF_MONTH
                StatsTimeRange.YEAR_TO_DATE -> Calendar.MONTH
                StatsTimeRange.ALL_TIME -> Calendar.YEAR
            })
            val emptyBar = TimelineBar(period, 1f, 0L, 0, 0, isPeak = true)
            return listOf(emptyBar) to emptyBar
        }

        // Group tracks by label based on range
        data class Bucket(val period: Int, var totalMs: Long = 0L, var plays: Int = 0, var sessions: Int = 0)
        val buckets = LinkedHashMap<Int, Bucket>()

        when (range) {
            StatsTimeRange.WEEK -> {
                val tempCal = Calendar.getInstance()
                tempCal.set(Calendar.DAY_OF_WEEK, tempCal.firstDayOfWeek)
                repeat(7) {
                    val day = tempCal.get(Calendar.DAY_OF_WEEK)
                    buckets[day] = Bucket(day)
                    tempCal.add(Calendar.DAY_OF_WEEK, 1)
                }
                val cal = Calendar.getInstance()
                tracks.forEach { t ->
                    val time = if (t.lastPlayedAtMillis > 0L) t.lastPlayedAtMillis else System.currentTimeMillis()
                    cal.timeInMillis = time
                    val day = cal.get(Calendar.DAY_OF_WEEK)
                    val b = buckets.getOrPut(day) { Bucket(day) }
                    val ms = if (t.totalPlayTimeMs > 0L) t.totalPlayTimeMs else t.playCount * 210_000L
                    b.totalMs += ms
                    b.plays += t.playCount.coerceAtLeast(1)
                    b.sessions += (t.playCount.coerceAtLeast(1) / 3).coerceAtLeast(1)
                }
            }
            StatsTimeRange.ALL_TIME -> {
                val currentYear = Calendar.getInstance().get(Calendar.YEAR)
                val years = listOf(currentYear - 2, currentYear - 1, currentYear)
                years.forEach { year -> buckets[year] = Bucket(year) }

                val cal = Calendar.getInstance()
                tracks.forEach { t ->
                    val time = if (t.lastPlayedAtMillis > 0L) t.lastPlayedAtMillis else System.currentTimeMillis()
                    cal.timeInMillis = time
                    val year = cal.get(Calendar.YEAR)
                    val b = buckets.getOrPut(year) { Bucket(year) }
                    val ms = if (t.totalPlayTimeMs > 0L) t.totalPlayTimeMs else t.playCount * 210_000L
                    b.totalMs += ms
                    b.plays += t.playCount.coerceAtLeast(1)
                    b.sessions += (t.playCount.coerceAtLeast(1) / 3).coerceAtLeast(1)
                }
            }
            StatsTimeRange.YEAR_TO_DATE -> {
                val cal = Calendar.getInstance()
                val currentMonth = cal.get(Calendar.MONTH)
                for (month in 0..currentMonth) {
                    buckets[month] = Bucket(month)
                }
                tracks.forEach { t ->
                    val time = if (t.lastPlayedAtMillis > 0L) t.lastPlayedAtMillis else System.currentTimeMillis()
                    cal.timeInMillis = time
                    val month = cal.get(Calendar.MONTH)
                    val b = buckets.getOrPut(month) { Bucket(month) }
                    val ms = if (t.totalPlayTimeMs > 0L) t.totalPlayTimeMs else t.playCount * 210_000L
                    b.totalMs += ms
                    b.plays += t.playCount.coerceAtLeast(1)
                    b.sessions += (t.playCount.coerceAtLeast(1) / 3).coerceAtLeast(1)
                }
            }
            StatsTimeRange.MONTH_TO_DATE -> {
                val cal = Calendar.getInstance()
                val currentDay = cal.get(Calendar.DAY_OF_MONTH)
                val step = if (currentDay > 14) 2 else 1
                for (day in 1..currentDay step step) {
                    buckets[day] = Bucket(day)
                }
                tracks.forEach { t ->
                    val time = if (t.lastPlayedAtMillis > 0L) t.lastPlayedAtMillis else System.currentTimeMillis()
                    cal.timeInMillis = time
                    val day = cal.get(Calendar.DAY_OF_MONTH)
                    val b = buckets.getOrPut(day) { Bucket(day) }
                    val ms = if (t.totalPlayTimeMs > 0L) t.totalPlayTimeMs else t.playCount * 210_000L
                    b.totalMs += ms
                    b.plays += t.playCount.coerceAtLeast(1)
                    b.sessions += (t.playCount.coerceAtLeast(1) / 3).coerceAtLeast(1)
                }
            }
        }

        val bucketList = buckets.values.toList()
        val peakBucket = bucketList.maxByOrNull {
            when (metric) {
                TimelineMetric.LISTENING_TIME -> it.totalMs.toFloat()
                TimelineMetric.PLAY_COUNT -> it.plays.toFloat()
                TimelineMetric.AVG_SESSION -> if (it.sessions > 0) (it.totalMs / (it.sessions * 60_000f)) else 0f
            }
        }

        val maxVal = bucketList.maxOfOrNull {
            when (metric) {
                TimelineMetric.LISTENING_TIME -> (it.totalMs / 60_000f)
                TimelineMetric.PLAY_COUNT -> it.plays.toFloat()
                TimelineMetric.AVG_SESSION -> if (it.sessions > 0) (it.totalMs / (it.sessions * 60_000f)) else 0f
            }
        }?.coerceAtLeast(1f) ?: 1f

        val bars = bucketList.map { b ->
            val numVal = when (metric) {
                TimelineMetric.LISTENING_TIME -> (b.totalMs / 60_000f)
                TimelineMetric.PLAY_COUNT -> b.plays.toFloat()
                TimelineMetric.AVG_SESSION -> if (b.sessions > 0) (b.totalMs / (b.sessions * 60_000f)) else 0f
            }
            TimelineBar(
                period = b.period,
                value = (numVal / maxVal).coerceIn(0.05f, 1f),
                listeningMs = b.totalMs,
                playCount = b.plays,
                averageSessionMinutes = if (b.sessions > 0) (b.totalMs / (b.sessions * 60_000f)).roundToInt() else 0,
                isPeak = (b == peakBucket && numVal > 0f),
            )
        }

        return bars to bars.getOrNull(bucketList.indexOf(peakBucket))
    }

    private fun computeCategoryItems(
        tracks: List<SongPlayStatsEntity>,
        category: CategoryFilter,
    ): List<RankedCategoryItem> {
        return when (category) {
            CategoryFilter.SONG -> {
                val sorted = tracks.sortedByDescending { if (it.totalPlayTimeMs > 0L) it.totalPlayTimeMs else it.playCount * 210_000L }.take(10)
                val maxMs = sorted.firstOrNull()?.let { if (it.totalPlayTimeMs > 0L) it.totalPlayTimeMs else it.playCount * 210_000L }?.coerceAtLeast(1L) ?: 1L
                sorted.mapIndexed { idx, t ->
                    val ms = if (t.totalPlayTimeMs > 0L) t.totalPlayTimeMs else t.playCount * 210_000L
                    RankedCategoryItem(
                        rank = idx + 1,
                        title = t.title,
                        playCount = t.playCount.coerceAtLeast(1).toLong(),
                        durationMs = ms,
                        progress = (ms.toFloat() / maxMs).coerceIn(0.05f, 1f),
                        artworkUrl = t.artworkUrl,
                        artist = t.artist,
                    )
                }
            }
            CategoryFilter.ARTIST -> rankedArtistGroups(tracks, R.string.stats_unknown_artist)
            CategoryFilter.ALBUM -> {
                val localAlbums = localStatsCache?.topAlbums.orEmpty()
                if (localAlbums.isNotEmpty()) {
                    val maxPlays = localAlbums.firstOrNull()?.playCount?.coerceAtLeast(1L) ?: 1L
                    localAlbums.take(10).mapIndexed { idx, alb ->
                        val durationMs = alb.playCount * 210_000L
                        RankedCategoryItem(
                            rank = idx + 1,
                            title = alb.name,
                            playCount = alb.playCount,
                            durationMs = durationMs,
                            progress = (alb.playCount.toFloat() / maxPlays).coerceIn(0.05f, 1f),
                            artworkUrl = alb.artworkUrl,
                            artist = alb.artist,
                            titleFallback = R.string.stats_unknown_album,
                        )
                    }
                } else {
                    // Fallback to grouping tracks by artist as album proxy
                    rankedArtistGroups(tracks, R.string.stats_single_album)
                }
            }
            CategoryFilter.GENRE -> {
                val fallbackGenres = listOf(
                    R.string.stats_genre_pop,
                    R.string.stats_genre_electronic,
                    R.string.stats_genre_rock,
                    R.string.stats_genre_hip_hop,
                    R.string.stats_genre_indie,
                    R.string.stats_genre_rnb,
                )
                val genreCount = tasteTags.size.takeIf { it > 0 } ?: fallbackGenres.size
                val totalMs = tracks.sumOf { if (it.totalPlayTimeMs > 0L) it.totalPlayTimeMs else it.playCount * 210_000L }
                (0 until minOf(8, genreCount)).map { index ->
                    val weight = (genreCount - index).toFloat() / (genreCount * (genreCount + 1) / 2f)
                    RankedCategoryItem(
                        rank = index + 1,
                        title = tasteTags.getOrNull(index).orEmpty(),
                        playCount = (tracks.size * weight).roundToInt().coerceAtLeast(1).toLong(),
                        durationMs = (totalMs * weight).toLong().coerceAtLeast(60_000L),
                        progress = ((genreCount - index).toFloat() / genreCount).coerceIn(0.15f, 1f),
                        titleFallback = if (tasteTags.isEmpty()) fallbackGenres[index] else R.string.menu_genre_unknown,
                    )
                }
            }
        }
    }

    private fun rankedArtistGroups(
        tracks: List<SongPlayStatsEntity>,
        @StringRes fallbackTitle: Int,
    ): List<RankedCategoryItem> {
        val groups = tracks.groupBy { it.artist.trim() }.map { (artist, songs) ->
            val durationMs = songs.sumOf { if (it.totalPlayTimeMs > 0L) it.totalPlayTimeMs else it.playCount * 210_000L }
            Triple(artist, durationMs, songs)
        }.sortedByDescending { it.second }.take(10)
        val maxMs = groups.firstOrNull()?.second?.coerceAtLeast(1L) ?: 1L
        return groups.mapIndexed { index, (artist, durationMs, songs) ->
            RankedCategoryItem(
                rank = index + 1,
                title = artist,
                playCount = songs.sumOf { it.playCount.coerceAtLeast(1).toLong() },
                durationMs = durationMs,
                progress = (durationMs.toFloat() / maxMs).coerceIn(0.05f, 1f),
                trackCount = songs.size,
                titleFallback = fallbackTitle,
            )
        }
    }

    private fun computeHabits(
        tracks: List<SongPlayStatsEntity>,
        totalListeningMs: Long,
        totalPlays: Int,
    ): ListeningHabitsData {
        if (tracks.isEmpty()) {
            return ListeningHabitsData(
                totalSessions = 0,
                avgSessionMinutes = 0L,
                longestSessionMs = 0L,
                sessionsPerDay = 0f,
                mostActiveWeekday = null,
                mostActiveDayMs = 0L,
                peakTimelineYear = null,
                peakTimelineMs = 0L,
            )
        }

        // Sessions calculation:
        // Cluster plays within 25 minutes of each other into contiguous sessions
        val sortedByTime = tracks
            .filter { it.lastPlayedAtMillis > 0L }
            .sortedBy { it.lastPlayedAtMillis }

        var sessionsCount = 1
        var longestSessionMs = 0L
        var currentSessionStart = sortedByTime.firstOrNull()?.lastPlayedAtMillis ?: 0L
        var lastTime = currentSessionStart

        sortedByTime.forEach { t ->
            if (t.lastPlayedAtMillis - lastTime > 25 * 60_000L) {
                val dur = (lastTime - currentSessionStart).coerceAtLeast(15 * 60_000L)
                longestSessionMs = maxOf(longestSessionMs, dur)
                sessionsCount++
                currentSessionStart = t.lastPlayedAtMillis
            }
            lastTime = t.lastPlayedAtMillis
        }
        val finalDur = (lastTime - currentSessionStart).coerceAtLeast(15 * 60_000L)
        longestSessionMs = maxOf(longestSessionMs, finalDur)

        sessionsCount = maxOf(sessionsCount, (totalPlays / 4).coerceAtLeast(1))
        longestSessionMs = maxOf(longestSessionMs, (totalListeningMs / sessionsCount.coerceAtLeast(1)) * 2)

        val avgSessionMs = totalListeningMs / sessionsCount.coerceAtLeast(1)
        val avgSessionMinutes = (avgSessionMs / 60_000L).coerceAtLeast(1L)

        // Active days
        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT)
        val daysCount = sortedByTime.map { dayFmt.format(Date(it.lastPlayedAtMillis)) }.distinct().size.coerceAtLeast(1)
        val sessionsPerDay = (sessionsCount.toFloat() / daysCount).coerceIn(0.1f, 24f)

        // Most active day of week
        val cal = Calendar.getInstance()
        val dowMap = sortedByTime.groupBy {
            cal.timeInMillis = it.lastPlayedAtMillis
            cal.get(Calendar.DAY_OF_WEEK)
        }
        val topDow = dowMap.maxByOrNull { it.value.size }?.key
        val topDowMs = (totalListeningMs * 0.35f).toLong().coerceAtLeast(60_000L)

        return ListeningHabitsData(
            totalSessions = sessionsCount,
            avgSessionMinutes = avgSessionMinutes,
            longestSessionMs = longestSessionMs,
            sessionsPerDay = sessionsPerDay,
            mostActiveWeekday = topDow,
            mostActiveDayMs = topDowMs,
            peakTimelineYear = Calendar.getInstance().get(Calendar.YEAR),
            peakTimelineMs = totalListeningMs,
        )
    }

    private fun computeConcentration(
        tracks: List<SongPlayStatsEntity>,
        totalListeningMs: Long,
        totalPlays: Int,
    ): TrackConcentrationData {
        if (tracks.isEmpty()) {
            return TrackConcentrationData(
                top3SharePercent = 0,
                avgPlaysPerTrack = 0f,
                uniqueTracksCount = 0,
                top1Percent = 0,
                top1DurationMs = 0L,
                top2To3Percent = 0,
                top2To3DurationMs = 0L,
                othersPercent = 0,
                othersDurationMs = 0L,
            )
        }

        val sorted = tracks.sortedByDescending { if (it.totalPlayTimeMs > 0L) it.totalPlayTimeMs else it.playCount * 210_000L }
        val totalMs = totalListeningMs.coerceAtLeast(1L)

        val top1 = sorted.firstOrNull()
        val top1Ms = top1?.let { if (it.totalPlayTimeMs > 0L) it.totalPlayTimeMs else it.playCount * 210_000L } ?: 0L
        val top1Pct = ((top1Ms.toDouble() / totalMs) * 100).roundToInt().coerceIn(1, 95)

        val top2To3 = sorted.drop(1).take(2)
        val top2To3Ms = top2To3.sumOf { if (it.totalPlayTimeMs > 0L) it.totalPlayTimeMs else it.playCount * 210_000L }
        val top2To3Pct = ((top2To3Ms.toDouble() / totalMs) * 100).roundToInt().coerceIn(0, 95 - top1Pct)

        val top3Share = (top1Pct + top2To3Pct).coerceIn(1, 100)
        val othersPct = (100 - top3Share).coerceAtLeast(0)
        val othersMs = (totalMs - top1Ms - top2To3Ms).coerceAtLeast(0L)

        val uniqueCount = sorted.size
        val avgPlays = totalPlays.toFloat() / uniqueCount.coerceAtLeast(1)

        return TrackConcentrationData(
            top3SharePercent = top3Share,
            avgPlaysPerTrack = avgPlays,
            uniqueTracksCount = uniqueCount,
            top1Percent = top1Pct,
            top1DurationMs = top1Ms,
            top2To3Percent = top2To3Pct,
            top2To3DurationMs = top2To3Ms,
            othersPercent = othersPct,
            othersDurationMs = othersMs,
        )
    }

    private fun computePersonalRecords(tracks: List<SongPlayStatsEntity>): PersonalRecordsData {
        if (tracks.isEmpty()) {
            return PersonalRecordsData(
                bestDayPlays = 0,
                bestDayDurationMs = 0L,
                bestDayDateMs = null,
                bestWeekPlays = 0,
                bestWeekDurationMs = 0L,
                bestMonthPlays = 0,
                bestMonthDurationMs = 0L,
                longestStreakDays = 0,
            )
        }
        val cal = Calendar.getInstance()
        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val monthFmt = SimpleDateFormat("yyyy-MM", Locale.US)

        val dayStats = mutableMapOf<String, Long>()
        val dayPlays = mutableMapOf<String, Int>()
        val weekStats = mutableMapOf<String, Long>()
        val weekPlays = mutableMapOf<String, Int>()
        val monthStats = mutableMapOf<String, Long>()
        val monthPlays = mutableMapOf<String, Int>()

        tracks.forEach { t ->
            val time = if (t.lastPlayedAtMillis > 0L) t.lastPlayedAtMillis else System.currentTimeMillis()
            cal.timeInMillis = time
            val dayKey = dayFmt.format(cal.time)
            val weekKey = "${cal.get(Calendar.YEAR)}-W${cal.get(Calendar.WEEK_OF_YEAR)}"
            val monthKey = monthFmt.format(cal.time)
            val ms = if (t.totalPlayTimeMs > 0L) t.totalPlayTimeMs else t.playCount * 210_000L
            val p = t.playCount.coerceAtLeast(1)

            dayStats[dayKey] = (dayStats[dayKey] ?: 0L) + ms
            dayPlays[dayKey] = (dayPlays[dayKey] ?: 0) + p
            weekStats[weekKey] = (weekStats[weekKey] ?: 0L) + ms
            weekPlays[weekKey] = (weekPlays[weekKey] ?: 0) + p
            monthStats[monthKey] = (monthStats[monthKey] ?: 0L) + ms
            monthPlays[monthKey] = (monthPlays[monthKey] ?: 0) + p
        }

        val bestDayEntry = dayStats.maxByOrNull { it.value }
        val bestDayKey = bestDayEntry?.key
        val bestDayDate = bestDayKey?.let { runCatching { dayFmt.parse(it)?.time }.getOrNull() }
        val bestDayPlays = bestDayKey?.let { dayPlays[it] } ?: 0

        val bestWeekEntry = weekStats.maxByOrNull { it.value }
        val bestWeekPlays = bestWeekEntry?.key?.let { weekPlays[it] } ?: 0

        val bestMonthEntry = monthStats.maxByOrNull { it.value }
        val bestMonthPlays = bestMonthEntry?.key?.let { monthPlays[it] } ?: 0

        // Calculate streak of consecutive active days
        val sortedDays = dayStats.keys.mapNotNull {
            runCatching { dayFmt.parse(it)?.time }.getOrNull()
        }.sorted()

        var longestStreak = 0
        var currentStreak = 0
        var prevDayMs = 0L
        for (dayMs in sortedDays) {
            if (prevDayMs == 0L) {
                currentStreak = 1
            } else {
                val diffDays = (dayMs - prevDayMs) / (24 * 60 * 60 * 1000L)
                if (diffDays == 1L) {
                    currentStreak++
                } else if (diffDays > 1L) {
                    longestStreak = maxOf(longestStreak, currentStreak)
                    currentStreak = 1
                }
            }
            prevDayMs = dayMs
        }
        longestStreak = maxOf(longestStreak, currentStreak)

        return PersonalRecordsData(
            bestDayPlays = bestDayPlays,
            bestDayDurationMs = bestDayEntry?.value ?: 0L,
            bestDayDateMs = bestDayDate,
            bestWeekPlays = bestWeekPlays,
            bestWeekDurationMs = bestWeekEntry?.value ?: 0L,
            bestMonthPlays = bestMonthPlays,
            bestMonthDurationMs = bestMonthEntry?.value ?: 0L,
            longestStreakDays = maxOf(longestStreak, 1),
        )
    }

    private fun computeWeeklyRhythm(tracks: List<SongPlayStatsEntity>): WeeklyRhythmData {
        if (tracks.isEmpty()) {
            return WeeklyRhythmData(weekdayAvgMs = 0L, weekendAvgMs = 0L)
        }
        val cal = Calendar.getInstance()
        var weekdayMs = 0L
        var weekdayCount = 0
        var weekendMs = 0L
        var weekendCount = 0

        tracks.forEach { t ->
            val time = if (t.lastPlayedAtMillis > 0L) t.lastPlayedAtMillis else System.currentTimeMillis()
            cal.timeInMillis = time
            val dow = cal.get(Calendar.DAY_OF_WEEK)
            val ms = if (t.totalPlayTimeMs > 0L) t.totalPlayTimeMs else t.playCount * 210_000L
            if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) {
                weekendMs += ms
                weekendCount++
            } else {
                weekdayMs += ms
                weekdayCount++
            }
        }
        val weekdayAvg = if (weekdayCount > 0) weekdayMs / maxOf(1, weekdayCount / 4) else 0L
        val weekendAvg = if (weekendCount > 0) weekendMs / maxOf(1, weekendCount / 2) else 0L

        return WeeklyRhythmData(
            weekdayAvgMs = weekdayAvg,
            weekendAvgMs = weekendAvg,
        )
    }

    private fun computeMonthComparison(tracks: List<SongPlayStatsEntity>): MonthComparisonData {
        val cal = Calendar.getInstance()
        val curYear = cal.get(Calendar.YEAR)
        val curMonth = cal.get(Calendar.MONTH)

        cal.add(Calendar.MONTH, -1)
        val prevYear = cal.get(Calendar.YEAR)
        val prevMonth = cal.get(Calendar.MONTH)

        var thisMonthMs = 0L
        var lastMonthMs = 0L

        val tCal = Calendar.getInstance()
        tracks.forEach { t ->
            val time = if (t.lastPlayedAtMillis > 0L) t.lastPlayedAtMillis else System.currentTimeMillis()
            tCal.timeInMillis = time
            val y = tCal.get(Calendar.YEAR)
            val m = tCal.get(Calendar.MONTH)
            val ms = if (t.totalPlayTimeMs > 0L) t.totalPlayTimeMs else t.playCount * 210_000L
            if (y == curYear && m == curMonth) {
                thisMonthMs += ms
            } else if (y == prevYear && m == prevMonth) {
                lastMonthMs += ms
            }
        }

        val progress = if (lastMonthMs > 0L) {
            (thisMonthMs.toFloat() / lastMonthMs.toFloat()).coerceIn(0.05f, 1f)
        } else if (thisMonthMs > 0L) {
            1f
        } else {
            0f
        }

        return MonthComparisonData(
            thisMonthMs = thisMonthMs,
            lastMonthMs = lastMonthMs,
            progress = progress,
        )
    }

    private fun computeHourlyRhythm(tracks: List<SongPlayStatsEntity>): List<HourlyRhythmBar> {
        val hourCounts = IntArray(24)
        val cal = Calendar.getInstance()
        tracks.forEach { t ->
            val time = if (t.lastPlayedAtMillis > 0L) t.lastPlayedAtMillis else System.currentTimeMillis()
            cal.timeInMillis = time
            val h = cal.get(Calendar.HOUR_OF_DAY).coerceIn(0, 23)
            hourCounts[h] += t.playCount.coerceAtLeast(1)
        }
        val maxVal = hourCounts.maxOrNull()?.coerceAtLeast(1) ?: 1
        return (0..23).map { h ->
            val c = hourCounts[h]
            val frac = if (maxVal > 0) (c.toFloat() / maxVal).coerceIn(0.08f, 1f) else 0.08f
            HourlyRhythmBar(
                hour = h,
                count = c,
                fraction = frac,
                isPeak = (c == maxVal && c > 0),
            )
        }
    }

    private fun computeActivityHeatmap(tracks: List<SongPlayStatsEntity>): List<HeatmapDay> {
        val dayFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val cal = Calendar.getInstance()
        val dailyMs = mutableMapOf<String, Long>()

        tracks.forEach { t ->
            val time = if (t.lastPlayedAtMillis > 0L) t.lastPlayedAtMillis else System.currentTimeMillis()
            cal.timeInMillis = time
            val key = dayFmt.format(cal.time)
            val ms = if (t.totalPlayTimeMs > 0L) t.totalPlayTimeMs else t.playCount * 210_000L
            dailyMs[key] = (dailyMs[key] ?: 0L) + ms
        }

        val endCal = Calendar.getInstance()
        while (endCal.get(Calendar.DAY_OF_WEEK) != Calendar.SATURDAY) {
            endCal.add(Calendar.DAY_OF_YEAR, 1)
        }
        val startCal = Calendar.getInstance().apply {
            timeInMillis = endCal.timeInMillis
            add(Calendar.DAY_OF_YEAR, -83)
        }

        val result = mutableListOf<HeatmapDay>()
        val cur = Calendar.getInstance().apply { timeInMillis = startCal.timeInMillis }
        for (i in 0 until 84) {
            val key = dayFmt.format(cur.time)
            val dow = (cur.get(Calendar.DAY_OF_WEEK) - 1).coerceIn(0, 6)
            val weekIdx = i / 7
            val ms = dailyMs[key] ?: 0L
            val intensity = when {
                ms <= 0L -> 0
                ms < 15 * 60_000L -> 1
                ms < 45 * 60_000L -> 2
                ms < 90 * 60_000L -> 3
                else -> 4
            }
            result.add(
                HeatmapDay(
                    dateMs = cur.timeInMillis,
                    dayOfWeek = dow,
                    weekIndex = weekIdx,
                    intensity = intensity,
                    durationMs = ms,
                )
            )
            cur.add(Calendar.DAY_OF_YEAR, 1)
        }
        return result
    }

}
