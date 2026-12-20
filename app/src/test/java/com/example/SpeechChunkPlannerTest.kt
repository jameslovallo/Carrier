package com.example

import com.example.ai.SpeechChunkPlanner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechChunkPlannerTest {

    @Test
    fun `splits long text along sentence boundaries preserving offsets`() {
        val text = buildString {
            append("First sentence about news. ")
            append("Second sentence adds more context and detail to the story. ")
            append("Third sentence continues explaining what happened earlier today. ")
            append("Fourth sentence wraps up the final takeaway cleanly.")
        }
        val chunks = SpeechChunkPlanner.split(text, maxChunkLength = 90)
        assertTrue("Expected multiple chunks", chunks.size >= 3)
        chunks.forEach { chunk ->
            assertEquals(
                chunk.text,
                text.substring(chunk.startOffset, chunk.startOffset + chunk.text.length),
            )
            assertTrue(chunk.text.length <= 90)
        }
    }

    @Test
    fun `progressForOffset clamps cleanly between zero and one`() {
        assertEquals(0f, SpeechChunkPlanner.progressForOffset(-10, 100), 0.001f)
        assertEquals(0.5f, SpeechChunkPlanner.progressForOffset(50, 100), 0.001f)
        assertEquals(1f, SpeechChunkPlanner.progressForOffset(150, 100), 0.001f)
        assertEquals(0f, SpeechChunkPlanner.progressForOffset(50, 0), 0.001f)
    }

    @Test
    fun `buildDocument preserves exact segment offsets for title and body blocks`() {
        val doc = SpeechChunkPlanner.buildDocument(
            title = "Headline",
            bodyBlocks = listOf(
                0 to "First paragraph text.",
                2 to "Second paragraph follows.",
            ),
        )
        assertEquals(3, doc.segments.size)
        assertTrue(doc.segments[0].isTitle)
        assertEquals(-1, doc.segments[0].blockIndex)
        assertEquals(0, doc.segments[1].blockIndex)
        assertEquals(2, doc.segments[2].blockIndex)
        doc.segments.forEach { seg ->
            assertEquals(seg.text, doc.fullText.substring(seg.startOffset, seg.endOffset))
        }
    }

    @Test
    fun `wordRanges and expandToWordBounds handle OEM missing end bounds`() {
        val text = "Hello world today."
        val words = SpeechChunkPlanner.wordRanges(text, baseOffset = 10)
        assertEquals(3, words.size)
        assertEquals(10, words[0].start)
        assertEquals(15, words[0].end)
        assertEquals(16, words[1].start)
        assertEquals(21, words[1].end)

        // Simulate an OEM engine passing end <= start inside "world".
        val expanded = SpeechChunkPlanner.expandToWordBounds(text, start = 8, end = 8)
        assertEquals("world", text.substring(expanded.start, expanded.end))

        // First word at/after whitespace lands cleanly at start of next word.
        val seeked = SpeechChunkPlanner.firstWordAtOrAfter(text, offset = 5)
        assertEquals("world", text.substring(seeked!!.start, seeked.end))
    }
}
