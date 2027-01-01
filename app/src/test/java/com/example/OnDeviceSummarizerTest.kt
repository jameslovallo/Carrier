package com.example

import com.example.ai.MAX_ON_DEVICE_INPUT_CHARS
import com.example.ai.formatGenAiErrorMessage
import com.example.ai.parseOnDeviceBullets
import com.example.ai.prepareOnDeviceInput
import com.example.ai.resolveSummarizerLanguage
import com.google.mlkit.genai.common.GenAiException
import com.google.mlkit.genai.summarization.SummarizerOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class OnDeviceSummarizerTest {

    @Test
    fun prepareOnDeviceInput_returnsNullForShortInput() {
        assertNull(prepareOnDeviceInput("Short", "Too little body text."))
    }

    @Test
    fun prepareOnDeviceInput_includesTitleAndNormalizesWhitespace() {
        val body = "This detailed report outlines new grid battery installations designed to reduce peak electricity costs across multiple western utilities."
        val prepared = prepareOnDeviceInput("  Battery Report  ", "  $body\n\n\n\nSecond   paragraph.  ")
        assertNotNull(prepared)
        assertTrue(prepared!!.startsWith("Battery Report\n\n"))
        assertFalse(prepared.contains("\n\n\n"))
        assertFalse(prepared.contains("Second   paragraph"))
    }

    @Test
    fun prepareOnDeviceInput_truncatesAtCleanBoundaryWithinBudget() {
        val sentence = "Municipal utilities are expanding renewable battery storage to improve grid stability during extreme weather. "
        val longBody = sentence.repeat(200)
        val prepared = prepareOnDeviceInput("Grid Update", longBody, maxChars = 600)
        assertNotNull(prepared)
        assertTrue(prepared!!.length <= 600)
        assertTrue(prepared.endsWith("."))
    }

    @Test
    fun parseOnDeviceBullets_stripsMarkdownMarkersAndBlankLines() {
        val raw = """
            * First key takeaway from the article.
            
            - Summary: Second important detail.
            • Third point here.
        """.trimIndent()
        assertEquals(
            listOf(
                "First key takeaway from the article.",
                "Second important detail.",
                "Third point here.",
            ),
            parseOnDeviceBullets(raw),
        )
    }

    @Test
    fun resolveSummarizerLanguage_mapsSupportedLocalesAndDefaultsToEnglish() {
        assertEquals(SummarizerOptions.Language.JAPANESE, resolveSummarizerLanguage(Locale.JAPAN))
        assertEquals(SummarizerOptions.Language.KOREAN, resolveSummarizerLanguage(Locale.KOREA))
        assertEquals(SummarizerOptions.Language.ENGLISH, resolveSummarizerLanguage(Locale.US))
        assertEquals(SummarizerOptions.Language.ENGLISH, resolveSummarizerLanguage(Locale.FRANCE))
    }

    @Test
    fun formatGenAiErrorMessage_mapsCommonErrorCodes() {
        val busy = GenAiException("busy", null, GenAiException.ErrorCode.BUSY)
        val disk = GenAiException("disk", null, GenAiException.ErrorCode.NOT_ENOUGH_DISK_SPACE)
        assertTrue(formatGenAiErrorMessage(busy).contains("busy", ignoreCase = true))
        assertTrue(formatGenAiErrorMessage(disk).contains("storage", ignoreCase = true))
        assertTrue(MAX_ON_DEVICE_INPUT_CHARS > 0)
    }
}
