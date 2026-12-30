package com.example

import com.example.ai.buildSummaryPrompt
import com.example.ai.cleanSummaryOutput
import com.example.ai.isTransientServerErrorMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiApiSummarizerTest {

    @Test
    fun buildSummaryPrompt_returnsNullForShortInput() {
        assertNull(buildSummaryPrompt("Short", "Too little article body."))
    }

    @Test
    fun buildSummaryPrompt_formatsTitleAndNormalizesWhitespace() {
        val body = "This is a detailed article explaining new developments in renewable energy storage and grid reliability across multiple regions."
        val prompt = buildSummaryPrompt("  Grid Update  ", "  $body\n\nSecond   line.  ")
        assertNotNull(prompt)
        assertTrue(prompt!!.startsWith("Title: Grid Update\n\nArticle:\n"))
        assertFalse(prompt.contains("Second   line"))
    }

    @Test
    fun cleanSummaryOutput_stripsPrefixAndCollapsesWhitespace() {
        val cleaned = cleanSummaryOutput("  Summary: First sentence.\nSecond   sentence.  ")
        assertEquals("First sentence. Second sentence.", cleaned)
    }

    @Test
    fun isTransientServerErrorMessage_allowsTransientAndRejects403AppCheck() {
        assertTrue(isTransientServerErrorMessage("Service unavailable (503)"))
        assertTrue(isTransientServerErrorMessage("HTTP 429 rate limit exceeded"))
        assertTrue(isTransientServerErrorMessage("Deadline exceeded (504)"))
        assertFalse(isTransientServerErrorMessage("HTTP 403 App Check token rejected"))
        assertFalse(isTransientServerErrorMessage("HTTP 400 Invalid argument"))
    }

    @Test
    fun buildSummaryPrompt_truncatesLongBodyAtWordBoundary() {
        val sentence = "Renewable grid storage improves energy reliability across cities. "
        val longBody = sentence.repeat(200)
        val prompt = buildSummaryPrompt("Energy", longBody)
        assertNotNull(prompt)
        val bodyPart = prompt!!.substringAfter("Article:\n")
        assertTrue(bodyPart.length <= com.example.ai.MAX_ARTICLE_CHARS)
        assertFalse(bodyPart.endsWith(" "))
    }
}
