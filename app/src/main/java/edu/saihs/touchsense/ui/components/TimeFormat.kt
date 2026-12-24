package edu.saihs.touchsense.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import edu.saihs.touchsense.R
import edu.saihs.touchsense.model.Alert
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.time.delay

/** A day of the alert list; its title ("Today", "昨天", "Dec 11") is made in the UI. */
data class AlertSection(val date: LocalDate, val alerts: List<Alert>)

/** Localized words and formats for dates; the patterns are those of java.time. */
class DateTexts(val today: String, val yesterday: String, dayPattern: String, dayYearPattern: String, timePattern: String, fullPattern: String, locale: Locale) {
    val day: DateTimeFormatter = DateTimeFormatter.ofPattern(dayPattern, locale)
    val dayYear: DateTimeFormatter = DateTimeFormatter.ofPattern(dayYearPattern, locale)
    val time: DateTimeFormatter = DateTimeFormatter.ofPattern(timePattern, locale)
    val full: DateTimeFormatter = DateTimeFormatter.ofPattern(fullPattern, locale)
}

/** For a whole list, not for each of its rows: reading the patterns is the slow part of writing a date. */
@Composable
fun rememberDateTexts(): DateTexts {
    val r = LocalResources.current
    val locale = LocalConfiguration.current.locales[0]
    return remember(r, locale) {
        DateTexts(
            r.getString(R.string.today), r.getString(R.string.yesterday),
            r.getString(R.string.pattern_day), r.getString(R.string.pattern_day_year), r.getString(R.string.pattern_time), r.getString(R.string.pattern_full), locale,
        )
    }
}

/** The date, and the next one as soon as that day begins. */
internal fun days(now: () -> ZonedDateTime = { ZonedDateTime.now() }): Flow<LocalDate> = flow {
    while (true) {
        val t = now()
        val today = t.toLocalDate()
        emit(today)
        delay(Duration.between(t, today.plusDays(1).atStartOfDay(t.zone)))
    }
}

/** The day that "Today" means, also after midnight or a night in the background: a list of alerts that stays the same is not drawn again by itself. */
@Composable
fun rememberToday(): LocalDate = remember { days() }.collectAsStateWithLifecycle(LocalDate.now()).value

fun dayLabel(date: LocalDate, today: LocalDate, t: DateTexts): String =
    when (ChronoUnit.DAYS.between(date, today)) {
        0L -> t.today
        1L -> t.yesterday
        else -> date.format(if (date.year == today.year) t.day else t.dayYear)
    }

/** Groups alerts (any order) into newest-first day sections. */
fun groupByDay(alerts: List<Alert>, zone: ZoneId = ZoneId.systemDefault()): List<AlertSection> =
    alerts.sortedByDescending { it.timestampMillis }
        .groupBy { Instant.ofEpochMilli(it.timestampMillis).atZone(zone).toLocalDate() }
        .map { (date, list) -> AlertSection(date, list) }

/** "Yesterday 5:25 PM" / "昨天 下午 5:25" */
fun shortTimestamp(millis: Long, t: DateTexts, today: LocalDate, zone: ZoneId = ZoneId.systemDefault()): String {
    val z = Instant.ofEpochMilli(millis).atZone(zone)
    return "${dayLabel(z.toLocalDate(), today, t)} ${z.format(t.time)}"
}

/** As short as it is still clear: the time alone for today, or when [dayKnown] because the day stands above the list. */
fun shortWhen(millis: Long, t: DateTexts, today: LocalDate, dayKnown: Boolean = false, zone: ZoneId = ZoneId.systemDefault()): String {
    val z = Instant.ofEpochMilli(millis).atZone(zone)
    return if (dayKnown || z.toLocalDate() == today) z.format(t.time) else shortTimestamp(millis, t, today, zone)
}

/** "December 12, 5:25:25 PM" / "12月12日 下午 5:25:25" */
fun fullTimestamp(millis: Long, t: DateTexts, zone: ZoneId = ZoneId.systemDefault()): String =
    Instant.ofEpochMilli(millis).atZone(zone).format(t.full)
