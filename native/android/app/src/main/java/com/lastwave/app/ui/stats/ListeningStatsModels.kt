package com.lastwave.app.ui.stats

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.lastwave.app.R

enum class StatsTimeRange(
    @StringRes val label: Int,
    @StringRes val description: Int,
    @StringRes val progression: Int,
    @StringRes val grouping: Int,
) {
    ALL_TIME(R.string.stats_all_time, R.string.stats_timeline_all, R.string.stats_progression_all, R.string.stats_group_year),
    WEEK(R.string.stats_week, R.string.stats_timeline_week, R.string.stats_progression_week, R.string.stats_group_day),
    MONTH_TO_DATE(R.string.stats_month, R.string.stats_timeline_month, R.string.stats_progression_month, R.string.stats_group_day),
    YEAR_TO_DATE(R.string.stats_year, R.string.stats_timeline_year, R.string.stats_progression_year, R.string.stats_group_month),
}

enum class TimelineMetric(@StringRes val label: Int) {
    LISTENING_TIME(R.string.stats_listening_time),
    PLAY_COUNT(R.string.stats_play_count),
    AVG_SESSION(R.string.stats_average_session),
}

enum class CategoryFilter(
    @StringRes val label: Int,
    @StringRes val heading: Int,
    @StringRes val emptyMessage: Int,
) {
    SONG(R.string.stats_song, R.string.stats_by_song, R.string.stats_no_song_plays),
    ALBUM(R.string.stats_album, R.string.stats_by_album, R.string.stats_no_album_plays),
    ARTIST(R.string.stats_artist, R.string.stats_by_artist, R.string.stats_no_artist_plays),
    GENRE(R.string.details_genre, R.string.stats_by_genre, R.string.stats_no_genre_plays),
}

@Immutable
data class TimelineBar(
    val period: Int,
    val value: Float,
    val listeningMs: Long,
    val playCount: Int,
    val averageSessionMinutes: Int,
    val isPeak: Boolean = false,
)

@Immutable
data class RankedCategoryItem(
    val rank: Int,
    val title: String,
    val playCount: Long,
    val durationMs: Long,
    val progress: Float,
    val artworkUrl: String? = null,
    val artist: String? = null,
    val trackCount: Int? = null,
    @StringRes val titleFallback: Int = R.string.stats_unknown_title,
)

@Immutable
data class ListeningHabitsData(
    val totalSessions: Int,
    val avgSessionMinutes: Long,
    val longestSessionMs: Long,
    val sessionsPerDay: Float,
    val mostActiveWeekday: Int?,
    val mostActiveDayMs: Long,
    val peakTimelineYear: Int?,
    val peakTimelineMs: Long,
)

@Immutable
data class TrackConcentrationData(
    val top3SharePercent: Int,
    val avgPlaysPerTrack: Float,
    val uniqueTracksCount: Int,
    val top1Percent: Int,
    val top1DurationMs: Long,
    val top2To3Percent: Int,
    val top2To3DurationMs: Long,
    val othersPercent: Int,
    val othersDurationMs: Long,
)

@Immutable
data class RankedTrackItem(
    val rank: Int,
    val title: String,
    val artist: String,
    val artworkUrl: String?,
    val playCount: Int,
    val durationMs: Long,
    val progress: Float,
)

@Immutable
data class PersonalRecordsData(
    val bestDayPlays: Int,
    val bestDayDurationMs: Long,
    val bestDayDateMs: Long?,
    val bestWeekPlays: Int,
    val bestWeekDurationMs: Long,
    val bestMonthPlays: Int,
    val bestMonthDurationMs: Long,
    val longestStreakDays: Int,
)

@Immutable
data class WeeklyRhythmData(
    val weekdayAvgMs: Long,
    val weekendAvgMs: Long,
)

@Immutable
data class MonthComparisonData(
    val thisMonthMs: Long,
    val lastMonthMs: Long,
    val progress: Float,
)

@Immutable
data class HourlyRhythmBar(
    val hour: Int,
    val count: Int,
    val fraction: Float,
    val isPeak: Boolean = false,
)

@Immutable
data class HeatmapDay(
    val dateMs: Long,
    val dayOfWeek: Int,
    val weekIndex: Int,
    val intensity: Int,
    val durationMs: Long,
)

@Immutable
data class ConsistencyScoreData(
    val score: Int,
    @StringRes val rating: Int,
    val avgSessionMinutes: Int,
    val activeDaysThisWeek: Int,
    val streakDays: Int,
)

@Immutable
data class ListeningStage(
    val percent: Int,
    val durationMs: Long,
)

@Immutable
data class ListeningStagesData(
    val deepFocus: ListeningStage,
    val flowState: ListeningStage,
    val discovery: ListeningStage,
)

@Immutable
data class ListeningStatsUiState(
    val isLoading: Boolean = true,
    val isRefreshing: Boolean = false,
    val selectedRange: StatsTimeRange = StatsTimeRange.ALL_TIME,
    val selectedTimelineMetric: TimelineMetric = TimelineMetric.LISTENING_TIME,
    val selectedCategory: CategoryFilter = CategoryFilter.SONG,
    val totalListeningMs: Long = 0L,
    val totalPlays: Int = 0,
    val timelineBars: List<TimelineBar> = emptyList(),
    val peakSegment: TimelineBar? = null,
    val categoryItems: List<RankedCategoryItem> = emptyList(),
    val habits: ListeningHabitsData? = null,
    val concentration: TrackConcentrationData? = null,
    val tracksInRange: List<RankedTrackItem> = emptyList(),
    val records: PersonalRecordsData? = null,
    val weeklyRhythm: WeeklyRhythmData? = null,
    val monthComparison: MonthComparisonData? = null,
    val hourlyRhythm: List<HourlyRhythmBar> = emptyList(),
    val activityHeatmap: List<HeatmapDay> = emptyList(),
    val consistency: ConsistencyScoreData? = null,
    val stages: ListeningStagesData? = null,
)
