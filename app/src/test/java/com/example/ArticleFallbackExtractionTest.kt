package com.example

import com.example.data.parser.ArticleContentParser
import com.example.data.parser.ParsedArticle
import org.jsoup.Jsoup
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticleFallbackExtractionTest {

    private val parser = ArticleContentParser()

    @Test
    fun `extractFromHtml falls back to semantic entry-content container`() {
        val html = """
            <html>
              <head><title>Sample Post</title></head>
              <body>
                <div class="entry-content">
                  <p>This is the opening paragraph of a server-rendered article explaining Linux desktop updates in detail for readers everywhere.</p>
                  <p>This second paragraph adds technical benchmarks, hardware compatibility notes, and upgrade guidance for the release.</p>
                </div>
              </body>
            </html>
        """.trimIndent()

        val parsed = parser.extractFromHtml(html, "https://example.com/post", "Sample Post")
        assertTrue(parsed.plainText.contains("opening paragraph"))
        assertTrue(parsed.plainText.contains("technical benchmarks"))
        assertFalse(parsed.isRemoteContent)
    }

    @Test
    fun `extractJsonLdArticleBody decodes escaped paragraphs from structured data`() {
        val html = """
            <html>
              <head>
                <script type="application/ld+json">
                  {"@type":"NewsArticle","headline":"Story","articleBody":"First paragraph with enough detail to clearly exceed the minimum extracted text threshold for fallback parsing.\n\nSecond paragraph with quoted \"text\" and more context."}
                </script>
              </head>
              <body><div id="app">Loading...</div></body>
            </html>
        """.trimIndent()

        val body = ArticleContentParser.extractJsonLdArticleBody(Jsoup.parse(html))
        assertTrue(body!!.contains("First paragraph"))
        assertTrue(body.contains("quoted \"text\""))

        val parsed = parser.extractFromHtml(html, "https://example.com/story", "Story")
        assertTrue(parsed.plainText.contains("First paragraph"))
        assertTrue(parsed.plainText.contains("Second paragraph"))
    }

    @Test
    fun `parseRetryAfterMillis clamps valid values and defaults invalid headers`() {
        assertEquals(1_500L, ArticleContentParser.parseRetryAfterMillis(null))
        assertEquals(1_500L, ArticleContentParser.parseRetryAfterMillis("abc"))
        assertEquals(1_000L, ArticleContentParser.parseRetryAfterMillis("0"))
        assertEquals(5_000L, ArticleContentParser.parseRetryAfterMillis("5"))
        assertEquals(15_000L, ArticleContentParser.parseRetryAfterMillis("120"))
    }

    @Test
    fun `ParsedArticle defaults isRemoteContent to false`() {
        val article = ParsedArticle(emptyList(), "", null)
        assertFalse(article.isRemoteContent)
    }
}
