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
}
