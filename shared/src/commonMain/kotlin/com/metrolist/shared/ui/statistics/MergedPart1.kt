package com.metrolist.shared.ui.statistics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalLocale
import com.metrolist.shared.db.HistoryAlbumStatistic
import com.metrolist.shared.db.HistoryArtistStatistic
import com.metrolist.shared.model.AlbumItem
import com.metrolist.shared.model.ArtistItem
import com.metrolist.shared.model.SearchFilter
import com.metrolist.shared.settings.Settings
import com.metrolist.shared.state.GlobalYouTube
import com.metrolist.shared.state.GlobalYouTubeRepository
import com.metrolist.shared.ui.screens.StatisticsPeriod
import com.metrolist.shared.ui.theme.currentAppLocaleList
import kotlin.time.Clock
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import kotlinx.datetime.todayIn
import kotlinx.serialization.Serializable

internal fun listeningCountTicks(maxCount: Int): List<Long> {
    val maximum = maxCount.coerceAtLeast(1).toLong()
    val roughStep = (maximum + 3) / 4
    var magnitude = 1L
    while (magnitude * 10 <= roughStep) magnitude *= 10
    val step = listOf(1L, 2L, 5L, 10L).first { it * magnitude >= roughStep } * magnitude
    val intervals = (maximum + step - 1) / step
    return (0..intervals).map { it * step }
}

internal fun listeningBarFraction(
    count: Int,
    ceiling: Long,
    minimumFraction: Float,
): Float = if (count <= 0) 0f else (count.toFloat() / ceiling.coerceAtLeast(1)).coerceIn(minimumFraction.coerceIn(0f, 1f), 1f)

internal fun listeningCountBuckets(maxCount: Int): List<IntRange> {
    val maximum = maxCount.coerceAtLeast(0)
    val bucketCount = maximum.coerceAtMost(4)
    return listOf(0..0) +
        (0 until bucketCount).map { index ->
            val start = (maximum.toLong() * index / bucketCount + 1).toInt()
            val end = (maximum.toLong() * (index + 1) / bucketCount).toInt()
            start..end
        }
}

internal data class StatisticsDay(
    val date: LocalDate,
    val count: Int,
)

internal fun listeningActivityWeeks(
    today: LocalDate,
    counts: Map<String, Int>,
    firstDate: LocalDate? = null,
    showFullRange: Boolean = false,
): List<List<StatisticsDay?>> {
    val start =
        if (showFullRange && firstDate != null) {
            firstDate.plus(-firstDate.dayOfWeek.ordinal, DateTimeUnit.DAY)
        } else {
            today.plus(-(today.dayOfWeek.ordinal + 14 * 7), DateTimeUnit.DAY)
        }
    val dayCount = start.daysUntil(today) + 7 - today.dayOfWeek.ordinal
    return (0 until dayCount)
        .map { offset ->
            val date = start.plus(offset, DateTimeUnit.DAY)
            if (date <= today &&
                (firstDate == null || date >= firstDate)
            ) {
                StatisticsDay(date, counts[date.toString()]?.coerceAtLeast(0) ?: 0)
            } else {
                null
            }
        }.chunked(7)
        .dropWhile { week -> week.all { it == null } }
}

@Serializable
data class StatisticsDateRange(
    val start: LocalDate,
    val end: LocalDate,
) {
    init {
        require(start <= end)
    }

    // History queries include both bounds; the next local midnight handles DST correctly.
    fun epochRange(zone: TimeZone = TimeZone.currentSystemDefault()): Pair<Long, Long> =
        start.atStartOfDayIn(zone).toEpochMilliseconds() to
            (end.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds() - 1)
}

internal enum class StatisticsCalendarPeriod {
    MONDAY_WEEK,
    FRIDAY_WEEK,
    MONTH,
    YEAR,
    ;

    fun containing(date: LocalDate): StatisticsDateRange {
        val start =
            when (this) {
                MONDAY_WEEK -> date.minus(date.dayOfWeek.ordinal, DateTimeUnit.DAY)
                FRIDAY_WEEK -> date.minus((date.dayOfWeek.ordinal + 3) % 7, DateTimeUnit.DAY)
                MONTH -> LocalDate(date.year, date.month, 1)
                YEAR -> LocalDate(date.year, 1, 1)
            }
        val unit =
            when (this) {
                MONDAY_WEEK, FRIDAY_WEEK -> DateTimeUnit.WEEK
                MONTH -> DateTimeUnit.MONTH
                YEAR -> DateTimeUnit.YEAR
            }
        return StatisticsDateRange(start, start.plus(1, unit).minus(1, DateTimeUnit.DAY))
    }
}

@Serializable
enum class StatisticsPeriodMode {
    CONTINUOUS,
    CALENDAR,
}

internal expect fun statisticsFirstDayOfWeek(): DayOfWeek

fun StatisticsPeriod.calendarRange(
    clock: Clock = Clock.System,
    zone: TimeZone = TimeZone.currentSystemDefault(),
    firstDayOfWeek: DayOfWeek = statisticsFirstDayOfWeek(),
): StatisticsDateRange? {
    val today = clock.todayIn(zone)
    val start =
        when (this) {
            StatisticsPeriod.WEEK -> today.minus((today.dayOfWeek.ordinal - firstDayOfWeek.ordinal + 7) % 7, DateTimeUnit.DAY)
            StatisticsPeriod.MONTH -> LocalDate(today.year, today.month, 1)
            StatisticsPeriod.THREE_MONTHS -> LocalDate(today.year, ((today.month.ordinal / 3) * 3) + 1, 1)
            StatisticsPeriod.SIX_MONTHS -> LocalDate(today.year, ((today.month.ordinal / 6) * 6) + 1, 1)
            StatisticsPeriod.YEAR -> LocalDate(today.year, 1, 1)
            StatisticsPeriod.ALL -> return null
        }
    return StatisticsDateRange(start, today)
}

fun StatisticsPeriod.epochRange(
    dateRange: StatisticsDateRange? = null,
    clock: Clock = Clock.System,
    zone: TimeZone = TimeZone.currentSystemDefault(),
    mode: StatisticsPeriodMode = StatisticsPeriodMode.CONTINUOUS,
    firstDayOfWeek: DayOfWeek = statisticsFirstDayOfWeek(),
): Pair<Long, Long> {
    if (dateRange != null) return dateRange.epochRange(zone)
    val now = clock.now()
    val start =
        if (mode == StatisticsPeriodMode.CALENDAR) {
            calendarRange(clock, zone, firstDayOfWeek)?.start?.atStartOfDayIn(zone)
        } else {
            val days =
                when (this) {
                    StatisticsPeriod.WEEK -> 7
                    StatisticsPeriod.MONTH -> 30
                    StatisticsPeriod.THREE_MONTHS -> 90
                    StatisticsPeriod.SIX_MONTHS -> 180
                    StatisticsPeriod.YEAR -> 365
                    StatisticsPeriod.ALL -> null
                }
            days?.let { now.minus(it, DateTimeUnit.DAY, zone) }
        }
    return (start?.toEpochMilliseconds() ?: 0L) to now.toEpochMilliseconds()
}

internal expect class StatisticsFormatter(
    languageTag: String? = null,
) {
    fun number(value: Long): String

    fun date(value: LocalDate): String

    fun weekday(value: LocalDate): String

    fun month(value: LocalDate): String

    fun hour(value: Int): String
}

@Composable
internal fun rememberStatisticsFormatter(): StatisticsFormatter {
    val language = Settings.shared.appLanguage
    val languageTag =
        if (language.isBlank() || language.equals(GlobalYouTube.SYSTEM, ignoreCase = true)) {
            null
        } else {
            currentAppLocaleList()[0].toLanguageTag()
        }
    return remember(LocalLocale.current, languageTag) { StatisticsFormatter(languageTag) }
}

fun List<AlbumItem>.matchingStatisticsAlbum(
    name: String,
    artists: String,
): AlbumItem? =
    distinctBy(AlbumItem::id).singleOrNull { candidate ->
        candidate.title.trim().equals(name.trim(), ignoreCase = true) &&
            candidate.artists
                .joinToString(", ") { it.name }
                .trim()
                .equals(artists.trim(), ignoreCase = true)
    }

suspend fun HistoryAlbumStatistic.statisticsMediaItem(): AlbumItem? {
    val repository = GlobalYouTubeRepository.instance
    id?.let { return repository.getAlbum(it)?.album }
    return repository.search("$name $artists".trim()).filterIsInstance<AlbumItem>().matchingStatisticsAlbum(name, artists)
}

suspend fun HistoryArtistStatistic.statisticsMediaItem(): ArtistItem? {
    id?.let { return ArtistItem(it, name, thumbnailUrl) }
    return GlobalYouTubeRepository.instance
        .searchFiltered(name, SearchFilter.ARTIST)
        .items
        .filterIsInstance<ArtistItem>()
        .firstOrNull { it.title.equals(name, ignoreCase = true) }
}
