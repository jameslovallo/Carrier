package com.example

import com.example.ai.ExtractiveSummarizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtractiveSummarizerTest {

    @Test
    fun `picks three relevant sentences in original article order`() {
        val title = "Solar battery storage costs drop sharply"
        val body = """
            Solar battery storage costs fell nearly thirty percent this year across major utility grids.
            Analysts say cheaper lithium iron phosphate cells and expanded factory capacity drove the decline.
            Many regional utilities are now pairing large battery banks directly with daytime solar farms.
            Some towns still hold annual summer festivals near their downtown parks.
            Energy regulators expect the falling battery costs to stabilize peak evening electricity prices by 2027.
            Subscribe to our newsletter for more weekly updates.
        """.trimIndent()

        val bullets = ExtractiveSummarizer.summarize(title, body)
        assertEquals(3, bullets.size)
        assertTrue(bullets.none { it.contains("newsletter", ignoreCase = true) })
        assertTrue(bullets.first().contains("Solar battery storage costs fell", ignoreCase = true))
    }

    @Test
    fun `returns empty list when article is too short`() {
        assertTrue(ExtractiveSummarizer.summarize("Short", "Too little text.").isEmpty())
    }
}
