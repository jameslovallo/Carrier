package com.example.ui.util

import android.content.Context
import com.example.R
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.util.Locale

object DateHeaderFormatter {

    private val monthDayFormatter = DateTimeFormatter.ofPattern("MMM d", Locale.getDefault())
    private val timeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.getDefault())

    /**
     * Formats the sticky header title for an article's publish timestamp:
     * "Today", "Yesterday", "Last Thursday", or "Dec 4" for older dates.
     */
    fun headerTitle(
        context: Context,
        timestampMillis: Long?,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        if (timestampMillis == null || timestampMillis <= 0L) {
            return context.getString(R.string.header_todays_news)
        }
        val today = LocalDate.now(zoneId)
        val date = Instant.ofEpochMilli(timestampMillis).atZone(zoneId).toLocalDate()
        val daysAgo = ChronoUnit.DAYS.between(date, today)
        return when {
            daysAgo <= 0L -> context.getString(R.string.header_todays_news)
            daysAgo == 1L -> context.getString(R.string.header_yesterdays_news)
            daysAgo in 2L..6L -> {
                val weekday = date.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.getDefault())
                context.getString(R.string.header_weekday_news, weekday)
            }

            else -> {
                context.getString(R.string.header_date_news, date.format(monthDayFormatter))
            }
        }
    }

    /**
     * Compact relative or clock time for the small secondary line under each article title.
     */
    fun compactTime(
        context: Context,
        timestampMillis: Long,
        nowMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): String {
        val diffMillis = (nowMillis - timestampMillis).coerceAtLeast(0L)
        val minutes = diffMillis / 60_000L
        val hours = minutes / 60L

        return when {
            minutes < 1L -> context.getString(R.string.feed_read_time_just_now)
            minutes < 60L -> context.getString(R.string.feed_read_time_mins, minutes.toInt())
            hours < 6L -> context.getString(R.string.feed_read_time_hours, hours.toInt())
            else -> {
                val today = Instant.ofEpochMilli(nowMillis).atZone(zoneId).toLocalDate()
                val dateTime = Instant.ofEpochMilli(timestampMillis).atZone(zoneId)
                val date = dateTime.toLocalDate()
                when {
                    date == today -> dateTime.format(timeFormatter)
                    ChronoUnit.DAYS.between(date, today) in 1L..6L -> {
                        date.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()) +
                            ", " + dateTime.format(timeFormatter)
                    }

                    else -> date.format(monthDayFormatter)
                }
            }
        }
    }

    /**
     * Returns true when [timestampMillis] falls on a calendar day strictly before [today].
     */
    fun isOlderThanToday(
        timestampMillis: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        today: LocalDate = LocalDate.now(zoneId),
    ): Boolean {
        if (timestampMillis <= 0L) return false
        val date = Instant.ofEpochMilli(timestampMillis).atZone(zoneId).toLocalDate()
        return date.isBefore(today)
    }
}
