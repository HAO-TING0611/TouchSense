package edu.saihs.touchsense.ui

import edu.saihs.touchsense.model.Alert
import edu.saihs.touchsense.model.Severity
import edu.saihs.touchsense.model.Side
import edu.saihs.touchsense.ui.components.DateTexts
import edu.saihs.touchsense.ui.components.dayLabel
import edu.saihs.touchsense.ui.components.fullTimestamp
import edu.saihs.touchsense.ui.components.groupByDay
import edu.saihs.touchsense.ui.components.shortTimestamp
import edu.saihs.touchsense.ui.components.shortWhen
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.Locale

class TimeFormatTest {
    private val zone = ZoneOffset.UTC
    private val today = LocalDate.of(2026, 12, 13)
    private fun at(day: Int, h: Int, m: Int, s: Int = 0) =
        LocalDateTime.of(2026, 12, day, h, m, s).toInstant(zone).toEpochMilli()
    private fun alert(id: Long, ts: Long) = Alert(id, Severity.CAUTION, Side.LEFT, 55f, ts)

    /** Same values as res/values-zh-rTW/strings.xml */
    private val zhTw = DateTexts("今天", "昨天", "M月d日", "yyyy年M月d日", "a h:mm", "M月d日 a h:mm:ss", Locale.TAIWAN)

    @Test
    fun groupsNewestFirst() {
        val sections = groupByDay(
            listOf(alert(1, at(11, 9, 0)), alert(2, at(12, 17, 25)), alert(3, at(13, 8, 0)), alert(4, at(12, 18, 0))),
            zone,
        )
        assertEquals(listOf("Today", "Yesterday", "Dec 11"), sections.map { dayLabel(it.date, today) })
        assertEquals(listOf(4L, 2L), sections[1].alerts.map { it.id })
    }

    @Test
    fun englishMatchesFigma() {
        assertEquals("Yesterday 5:25 PM", shortTimestamp(at(12, 17, 25), today = today, zone = zone))
        assertEquals("December 12, 5:25:25 PM", fullTimestamp(at(12, 17, 25, 25), zone = zone))
    }

    @Test
    fun traditionalChinese() {
        assertEquals("昨天 下午 5:25", shortTimestamp(at(12, 17, 25), zhTw, today, zone))
        assertEquals("12月11日", dayLabel(LocalDate.of(2026, 12, 11), today, zhTw))
        assertEquals("2025年3月1日", dayLabel(LocalDate.of(2025, 3, 1), today, zhTw))
        assertEquals("12月12日 下午 5:25:25", fullTimestamp(at(12, 17, 25, 25), zhTw, zone))
    }

    @Test
    fun shortInARow() {
        assertEquals("today only the time", "8:00 AM", shortWhen(at(13, 8, 0), today = today, zone = zone))
        assertEquals("the day already stands above the list", "5:25 PM", shortWhen(at(11, 17, 25), dayKnown = true, today = today, zone = zone))
        assertEquals("昨天 下午 5:25", shortWhen(at(12, 17, 25), zhTw, today = today, zone = zone))
        assertEquals("12月11日 下午 5:25", shortWhen(at(11, 17, 25), zhTw, today = today, zone = zone))
    }
}
