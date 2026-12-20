package com.example

import com.example.data.parser.GoogleNewsUrlResolver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class GoogleNewsUrlResolverTest {

    @Test
    fun `extractArticleId handles rss, articles, and read paths`() {
        assertEquals(
            "CBMiABC123",
            GoogleNewsUrlResolver.extractArticleId("https://news.google.com/rss/articles/CBMiABC123?oc=5"),
        )
        assertEquals(
            "CBMiXYZ789",
            GoogleNewsUrlResolver.extractArticleId("https://news.google.com/articles/CBMiXYZ789"),
        )
        assertEquals(
            "CBMiREAD42",
            GoogleNewsUrlResolver.extractArticleId("https://news.google.com/read/CBMiREAD42?hl=en-US"),
        )
        assertNull(GoogleNewsUrlResolver.extractArticleId("https://news.google.com/rss/search?q=ai"))
        assertNull(GoogleNewsUrlResolver.extractArticleId("https://example.com/articles/123"))
        assertFalse(GoogleNewsUrlResolver.isGoogleNewsArticleUrl("https://example.com/articles/123"))
        assertTrue(GoogleNewsUrlResolver.isGoogleNewsArticleUrl("https://news.google.com/rss/articles/CBMiABC123"))
    }

    @Test
    fun `extractBatchExecuteParams reads signature, timestamp, and optional id`() {
        val html = """
            <html>
              <body>
                <c-wiz>
                  <div data-n-a-id="ID_FROM_ATTR" data-n-a-ts="1734700000" data-n-a-sg="SIG_TOKEN_ABC"></div>
                </c-wiz>
              </body>
            </html>
        """.trimIndent()

        val params = GoogleNewsUrlResolver.extractBatchExecuteParams(html, "FALLBACK_ID")
        assertEquals("ID_FROM_ATTR", params?.articleId)
        assertEquals("1734700000", params?.timestamp)
        assertEquals("SIG_TOKEN_ABC", params?.signature)
    }

    @Test
    fun `extractBatchExecuteParams extracts attributes located past 600KB`() {
        val padding = "x".repeat(650 * 1024)
        val html = "<html><body>$padding<div data-n-a-ts=\"1797802443\" data-n-a-sg=\"SIG_END\"></div></body></html>"

        val params = GoogleNewsUrlResolver.extractBatchExecuteParams(html, "FALLBACK_END_ID")
        assertEquals("FALLBACK_END_ID", params?.articleId)
        assertEquals("1797802443", params?.timestamp)
        assertEquals("SIG_END", params?.signature)
    }

    @Test
    fun `buildBatchExecutePayload emits Fbv4je garturlreq JSON structure`() {
        val payload = GoogleNewsUrlResolver.buildBatchExecutePayload(
            GoogleNewsUrlResolver.BatchExecuteParams(
                articleId = "CBMiTEST",
                timestamp = "1734700000",
                signature = "SIG_123",
            )
        )
        assertTrue(payload.contains("\"Fbv4je\""))
        assertTrue(payload.contains("garturlreq"))
        assertTrue(payload.contains("CBMiTEST"))
        assertTrue(payload.contains("1734700000"))
        assertTrue(payload.contains("SIG_123"))
    }

    @Test
    fun `parseBatchExecuteUrl extracts publisher url from wrb fr envelope`() {
        val response = """
            )]}'

            210
            [["wrb.fr","Fbv4je","[\"garturlres\",\"https://www.reuters.com/technology/example-story-2026/\",1]",null,null,null,"generic"],["di",32],["af.httprm",31,"999",1]]
        """.trimIndent()

        assertEquals(
            "https://www.reuters.com/technology/example-story-2026/",
            GoogleNewsUrlResolver.parseBatchExecuteUrl(response),
        )
    }

    @Test
    fun `parseBatchExecuteUrl ignores unsafe or google news urls`() {
        val googleNewsLoop = """
            )]}'

            [["wrb.fr","Fbv4je","[\"garturlres\",\"https://news.google.com/articles/ABC\",1]",null,null,null,"generic"]]
        """.trimIndent()
        assertNull(GoogleNewsUrlResolver.parseBatchExecuteUrl(googleNewsLoop))

        val javascriptUrl = """
            )]}'

            [["wrb.fr","Fbv4je","[\"garturlres\",\"javascript:alert(1)\",1]",null,null,null,"generic"]]
        """.trimIndent()
        assertNull(GoogleNewsUrlResolver.parseBatchExecuteUrl(javascriptUrl))
    }

    @Test
    fun `decodeLegacyBase64Url extracts embedded publisher url`() {
        val raw = byteArrayOf(0x08, 0x13, 0x22, 0x26) +
            "https://example.org/news/story-42".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(0xD2.toByte(), 0x01, 0x00)
        val encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(raw)

        assertEquals(
            "https://example.org/news/story-42",
            GoogleNewsUrlResolver.decodeLegacyBase64Url(encoded),
        )
    }
}
