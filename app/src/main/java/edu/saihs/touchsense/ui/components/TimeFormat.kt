package edu.saihs.touchsense.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import edu.saihs.touchsense.R
import edu.saihs.touchsense.model.Alert
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** A day of the alert list; its title ("Today", "昨天", "Dec 11") is made in the UI. */
data class AlertSection(val date: LocalDate, val alerts: List<Alert>)

/** Localized words and java.time patterns for dates (from string resources). */
data class DateTexts(
    val today: String,
    val yesterday: String,
    val dayPattern: String,
    val dayYearPattern: String,
    val timePattern: String,
    val fullPattern: String,
    val locale: Locale,
) {
    companion object {
        val English = DateTexts("Today", "Yesterday", "MMM d", "MMM d, yyyy", "h:mm a", "MMMM d, h:mm:ss a", Locale.ENGLISH)
    }
}

@Composable
fun rememberDateTexts(): DateTexts = DateTexts(
    today = stringResource(R.string.today),
    yesterday = stringResource(R.string.yesterday),
    dayPattern = stringResource(R.string.pattern_day),
    dayYearPattern = stringResource(R.string.pattern_day_year),
    timePattern = stringResource(R.string.pattern_time),
    fullPattern = stringResource(R.string.pattern_full),
    locale = LocalConfiguration.current.locales[0],
)

fun dayLabel(date: LocalDate, today: LocalDate, t: DateTexts = DateTexts.English): String =
    when (ChronoUnit.DAYS.between(date, today)) {
        0L -> t.today
        1L -> t.yesterday
        else -> date.format(
            DateTimeFormatter.ofPattern(if (date.year == today.year) t.dayPattern else t.dayYearPattern, t.locale),
        )
    }

/** Groups alerts (any order) into newest-first day sections. */
fun groupByDay(alerts: List<Alert>, zone: ZoneId = ZoneId.systemDefault()): List<AlertSection> =
    alerts.sortedByDescending { it.timestampMillis }
        .groupBy { Instant.ofEpochMilli(it.timestampMillis).atZone(zone).toLocalDate() }
        .map { (date, list) -> AlertSection(date, list) }

/** "Yesterday 5:25 PM" / "昨天 下午 5:25" */
fun shortTimestamp(
    millis: Long,
    t: DateTexts = DateTexts.English,
    today: LocalDate = LocalDate.now(),
    zone: ZoneId = ZoneId.systemDefault(),
): String {
    val z = Instant.ofEpochMilli(millis).atZone(zone)
    return "${dayLabel(z.toLocalDate(), today, t)} ${z.format(DateTimeFormatter.ofPattern(t.timePattern, t.locale))}"
}

/** As short as it is still clear: the time alone for today, or when [dayKnown] because the day stands above the list. */
fun shortWhen(millis: Long, t: DateTexts = DateTexts.English, dayKnown: Boolean = false, today: LocalDate = LocalDate.now(), zone: ZoneId = ZoneId.systemDefault()): String {
    val z = Instant.ofEpochMilli(millis).atZone(zone)
    return if (dayKnown || z.toLocalDate() == today) z.format(DateTimeFormatter.ofPattern(t.timePattern, t.locale)) else shortTimestamp(millis, t, today, zone)
}

/** "December 12, 5:25:25 PM" / "12月12日 下午 5:25:25" */
fun fullTimestamp(millis: Long, t: DateTexts = DateTexts.English, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(millis).atZone(zone).format(DateTimeFormatter.ofPattern(t.fullPattern, t.locale))
