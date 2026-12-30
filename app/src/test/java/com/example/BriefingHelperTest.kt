package com.example

import com.example.ai.buildBriefingQueue
import com.example.ai.buildBriefingSpeechDocument
import com.example.ai.formatBriefingSummary
import com.example.data.local.ArticleEntity
import com.example.ui.util.DateHeaderFormatter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class BriefingHelperTest {

    private val utc = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 30)

    private fun article(
        id: String,
        title: String = "Title $id",
        isRead: Boolean = false,
        publishedAtMillis: Long = 1_000L,
    ) = ArticleEntity(
        id = id,
        title = title,
        url = "https://example.com/$id",
        imageUrl = null,
        publisher = "Daily Paper",
        publishedAtMillis = publishedAtMillis,
        rawContentHtml = "<p>Body</p>",
        isRead = isRead,
        isSaved = false,
        summaryBulletsJson = null,
    )

    @Test
    fun isOlderThanToday_handlesPastTodayFutureAndZero() {
        val yesterdayLate = today.minusDays(1).atTime(23, 59).atZone(utc).toInstant().toEpochMilli()
        val todayStart = today.atStartOfDay(utc).toInstant().toEpochMilli()
        val tomorrowStart = today.plusDays(1).atStartOfDay(utc).toInstant().toEpochMilli()

        assertTrue(DateHeaderFormatter.isOlderThanToday(yesterdayLate, zoneId = utc, today = today))
        assertFalse(DateHeaderFormatter.isOlderThanToday(todayStart, zoneId = utc, today = today))
        assertFalse(DateHeaderFormatter.isOlderThanToday(tomorrowStart, zoneId = utc, today = today))
        assertFalse(DateHeaderFormatter.isOlderThanToday(0L, zoneId = utc, today = today))
    }

    @Test
    fun buildBriefingQueue_prefersUnreadInOrderAndFallsBackToAll() {
        val a1 = article("1", isRead = true)
        val a2 = article("2", isRead = false)
        val a3 = article("3", isRead = false)

        assertEquals(listOf("2", "3"), buildBriefingQueue(listOf(a1, a2, a3)).map { it.id })
        assertEquals(listOf("1"), buildBriefingQueue(listOf(a1)).map { it.id })
        assertTrue(buildBriefingQueue(emptyList()).isEmpty())
    }

    @Test
    fun formatBriefingSummary_trimsFiltersAndEnsuresPunctuation() {
        val formatted = formatBriefingSummary(
            listOf("  First point ", "", "Second point!", "Third point?"),
        )
        assertEquals("First point. Second point! Third point?", formatted)
    }

    @Test
    fun buildBriefingSpeechDocument_includesTitleAndOptionalSummary() {
        val withSummary = buildBriefingSpeechDocument("Headline", "Short summary.")
        assertEquals(2, withSummary.segments.size)
        assertTrue(withSummary.segments[0].isTitle)
        assertEquals("Headline", withSummary.segments[0].text)
        assertFalse(withSummary.segments[1].isTitle)
        assertEquals("Short summary.", withSummary.segments[1].text)

        val titleOnly = buildBriefingSpeechDocument("Headline", "   ")
        assertEquals(1, titleOnly.segments.size)
        assertTrue(titleOnly.segments[0].isTitle)
    }
}
