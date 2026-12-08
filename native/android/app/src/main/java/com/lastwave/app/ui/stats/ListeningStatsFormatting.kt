package com.lastwave.app.ui.stats

import android.content.res.Resources
import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.lastwave.app.R
import com.lastwave.app.data.localmusic.LocalMusicLibrary
import java.math.RoundingMode
import java.text.DateFormatSymbols
import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun rememberListeningStatsFormat(): ListeningStatsFormat {
    val resources = LocalResources.current
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ENGLISH
    return remember(resources, locale) { ListeningStatsFormat(resources, locale) }
}

@Composable
internal fun statsArtistLabel(artist: String): String =
    if (artist.isBlank() || artist.equals(LocalMusicLibrary.UNKNOWN_ARTIST, ignoreCase = true)) {
        stringResource(R.string.stats_unknown_artist)
    } else {
        artist
    }

internal class ListeningStatsFormat(
    private val resources: Resources,
    private val locale: Locale,
) {
    private val integerFormat = NumberFormat.getIntegerInstance(locale)
    private val decimalFormat = NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 1
        maximumFractionDigits = 1
        roundingMode = RoundingMode.HALF_UP
    }
    private val percentFormat = NumberFormat.getPercentInstance(locale)
    private val dates = DateFormatSymbols.getInstance(locale)
    private val shortDate = SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "MMMd"), locale)
    private val fullDateTime by lazy {
        SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "yMMMdjm"), locale)
    }

    fun number(value: Int): String = number(value.toLong())

    fun number(value: Long): String = integerFormat.format(value)

    fun decimal(value: Float): String = decimalFormat.format(value.toDouble())

    fun percent(value: Int): String = percentFormat.format(value / 100.0)

    fun date(timeMs: Long): String = shortDate.format(Date(timeMs))

    fun dateTime(timeMs: Long): String = fullDateTime.format(Date(timeMs))

    fun recordedDuration(durationMs: Long): String =
        if (durationMs in 1L..999L) {
            resources.getString(R.string.stats_local_duration_under_second)
        } else {
            DateUtils.formatElapsedTime(durationMs.coerceAtLeast(0L) / 1_000L)
        }

    fun weekday(day: Int): String = dates.weekdays[day]

    fun year(year: Int): String = String.format(locale, "%d", year)

    fun hour(hour: Int): String = String.format(locale, "%02d", hour)

    fun minutes(minutes: Long): String = resources.getString(R.string.stats_duration_minutes, integerFormat.format(minutes))

    fun duration(durationMs: Long): String {
        val totalMinutes = (durationMs / 60_000L).coerceAtLeast(0L)
        val hours = totalMinutes / 60
        return if (hours == 0L) {
            minutes(totalMinutes)
        } else {
            resources.getString(R.string.stats_duration_hours_minutes, integerFormat.format(hours), integerFormat.format(totalMinutes % 60))
        }
    }

    fun plays(plays: Long): String =
        resources.getQuantityString(R.plurals.stats_plays, plays.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), integerFormat.format(plays))

    fun period(range: StatsTimeRange, value: Int): String = when (range) {
        StatsTimeRange.WEEK -> dates.shortWeekdays[value]
        StatsTimeRange.MONTH_TO_DATE -> String.format(locale, "%02d", value)
        StatsTimeRange.YEAR_TO_DATE -> dates.shortMonths[value]
        StatsTimeRange.ALL_TIME -> year(value)
    }

    fun timelineValue(metric: TimelineMetric, bar: TimelineBar): String = when (metric) {
        TimelineMetric.LISTENING_TIME -> duration(bar.listeningMs)
        TimelineMetric.PLAY_COUNT -> plays(bar.playCount.toLong())
        TimelineMetric.AVG_SESSION -> minutes(bar.averageSessionMinutes.toLong())
    }
}
