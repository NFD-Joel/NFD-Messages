package com.xaytag.app.ui

import android.content.Context
import android.text.format.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val TWENTYFOUR = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH)
private val TWELVE = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
private val WEEKDAY = DateTimeFormatter.ofPattern("EEEE", Locale.ENGLISH)
private val SHORTDAY = DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH)
private val MONTHDAY = DateTimeFormatter.ofPattern("MMMM d", Locale.ENGLISH)
private val SHORT = DateTimeFormatter.ofPattern("MMM d", Locale.ENGLISH)
private val FULL = DateTimeFormatter.ofPattern("MMMM d, yyyy", Locale.ENGLISH)
private val YEAR = DateTimeFormatter.ofPattern("MMM yyyy", Locale.ENGLISH)

fun dayOf(time: Long): LocalDate = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate()
fun millis(t: LocalDateTime): Long = t.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
fun clock(c: Context, time: Long): String = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).format(if (DateFormat.is24HourFormat(c)) TWENTYFOUR else TWELVE)

fun dayName(day: LocalDate, today: LocalDate = LocalDate.now()): String = when {
    day == today -> "Today"
    day == today.minusDays(1) -> "Yesterday"
    day == today.plusDays(1) -> "Tomorrow"
    day < today && day > today.minusDays(7) || day > today && day < today.plusDays(7) -> day.format(WEEKDAY)
    day.year == today.year -> day.format(MONTHDAY)
    else -> day.format(FULL)
}
fun dayTime(c: Context, time: Long) = "${dayName(dayOf(time))}, ${clock(c, time)}"

/** Heute die Uhrzeit, sonst der Tag. */
fun shortTime(c: Context, time: Long, today: LocalDate = LocalDate.now()): String = dayOf(time).let { d -> when { d == today -> clock(c, time); d > today.minusDays(7) -> d.format(SHORTDAY); d.year == today.year -> d.format(SHORT); else -> d.format(YEAR) } }

/** Vorschläge fürs Erinnern und spätere Senden. */
fun laterTimes(c: Context, now: LocalDateTime = LocalDateTime.now()): List<Pair<Long, String>> {
    val evening = now.toLocalDate().atTime(LocalTime.of(18, 0))
    val morning = now.toLocalDate().plusDays(1).atTime(LocalTime.of(8, 0))
    return listOfNotNull(
        millis(now.plusHours(1)) to "In 1 hour", millis(now.plusHours(3)) to "In 3 hours",
        if (now.plusHours(1) < evening) millis(evening) to "This evening, ${clock(c, millis(evening))}" else null, millis(morning) to "Tomorrow, ${clock(c, millis(morning))}", 0L to "Choose date and time…",
    )
}
