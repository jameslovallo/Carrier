package com.example

import com.example.data.remote.FeedDiscoveryClient
import com.example.data.remote.appendGoogleNewsRecencyFilter
import com.example.data.remote.isGoogleNewsUrl
import com.example.data.repository.GOOGLE_NEWS_MAX_AGE_MILLIS
import com.example.data.repository.shouldKeepForGoogleNewsRecency
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedDiscoveryClientTest {

    private val client = FeedDiscoveryClient()

    @Test
    fun `looksLikeUrlOrDomain distinguishes URLs and domains from search phrases`() {
        assertTrue(client.looksLikeUrlOrDomain("theverge.com"))
        assertTrue(client.looksLikeUrlOrDomain("https://www.theguardian.com/world/rss"))
        assertTrue(client.looksLikeUrlOrDomain("daringfireball.net/feeds/main"))
        assertTrue(client.looksLikeUrlOrDomain("feed://example.com/rss.xml"))

        assertFalse(client.looksLikeUrlOrDomain("the verge"))
        assertFalse(client.looksLikeUrlOrDomain("technology news"))
        assertFalse(client.looksLikeUrlOrDomain("recipes"))
    }

    @Test
    fun `discoverFeedsFromHtml extracts RSS and Atom alternate links`() {
        val html = """
            <html>
              <head>
                <title>Example Tech</title>
                <link rel="icon" href="/assets/favicon.png" />
                <link rel="alternate" type="application/rss+xml" title="Example Tech RSS" href="/rss.xml" />
                <link rel="alternate" type="application/atom+xml" title="Atom" href="https://example.com/atom.xml" />
              </head>
            </html>
        """.trimIndent()

        val feeds = client.discoverFeedsFromHtml(html, "https://example.com/")
        assertEquals(2, feeds.size)
        assertEquals("https://example.com/rss.xml", feeds[0].feedUrl)
        assertEquals("Example Tech RSS", feeds[0].title)
        assertEquals("https://example.com/assets/favicon.png", feeds[0].iconUrl)
        assertEquals("https://example.com/atom.xml", feeds[1].feedUrl)
        assertEquals("Example Tech — Atom", feeds[1].title)
    }

    @Test
    fun `parseFeedMetadata extracts title, description, site URL, and icon`() {
        val rss = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>Nightly Notes</title>
                <link>https://notes.example.org/</link>
                <description>Short essays on software and craft.</description>
                <image>
                  <url>https://notes.example.org/logo.png</url>
                </image>
              </channel>
            </rss>
        """.trimIndent()

        assertTrue(client.isFeedDocument("application/rss+xml", rss))
        val parsed = client.parseFeedMetadata(rss, "https://notes.example.org/feed.xml")
        assertEquals("Nightly Notes", parsed.title)
        assertEquals("https://notes.example.org/", parsed.siteUrl)
        assertEquals("Short essays on software and craft.", parsed.description)
        assertEquals("https://notes.example.org/logo.png", parsed.iconUrl)
    }

    @Test
    fun `buildGoogleNewsSearchFeed builds localized topic RSS feed`() {
        val feed = client.buildGoogleNewsSearchFeed("electric vehicles", java.util.Locale.US)
        assertEquals("Google News — electric vehicles", feed?.title)
        assertEquals(
            "https://news.google.com/rss/search?q=electric%20vehicles%20when%3A30d&hl=en-US&gl=US&ceid=US%3Aen",
            feed?.feedUrl,
        )
        assertEquals("Google News topic feed for \"electric vehicles\" (past 30 days)", feed?.description)
        assertEquals(null, client.buildGoogleNewsSearchFeed("   ", java.util.Locale.US))
        assertEquals(null, client.buildGoogleNewsSearchFeed("https://example.com", java.util.Locale.US))
    }

    @Test
    fun `rewriteGoogleNewsTopicUrl rewrites browser topic and search URLs to RSS`() {
        val topic = client.rewriteGoogleNewsTopicUrl(
            "https://news.google.com/topics/CAAqJggKIiBDQkFTRWdvSUwyMHZNRGRqTVhZU0FtVnVHZ0pWVXlnQVAB",
            java.util.Locale.US,
        )
        assertEquals(
            "https://news.google.com/rss/topics/CAAqJggKIiBDQkFTRWdvSUwyMHZNRGRqTVhZU0FtVnVHZ0pWVXlnQVAB?hl=en-US&gl=US&ceid=US%3Aen",
            topic,
        )

        val search = client.rewriteGoogleNewsTopicUrl(
            "https://news.google.com/search?q=AI+agents",
            java.util.Locale.US,
        )
        assertEquals(
            "https://news.google.com/rss/search?q=AI%20agents%20when%3A30d&hl=en-US&gl=US&ceid=US%3Aen",
            search,
        )

        assertEquals(null, client.rewriteGoogleNewsTopicUrl("https://example.com/topics/123"))
    }

    @Test
    fun `appendGoogleNewsRecencyFilter preserves existing date operators`() {
        assertEquals("robotics when:30d", appendGoogleNewsRecencyFilter("robotics"))
        assertEquals("robotics when:7d", appendGoogleNewsRecencyFilter("robotics when:7d"))
        assertEquals("robotics after:2026-12-01", appendGoogleNewsRecencyFilter("robotics after:2026-12-01"))
    }

    @Test
    fun `shouldKeepForGoogleNewsRecency filters only unsaved old google news items`() {
        val now = 1_800_000_000_000L
        val recent = now - (5L * 24L * 60L * 60L * 1000L)
        val stale = now - GOOGLE_NEWS_MAX_AGE_MILLIS - 1_000L
        val gNewsUrl = "https://news.google.com/rss/articles/CBMiABC123"
        val normalUrl = "https://example.com/article"

        assertTrue(shouldKeepForGoogleNewsRecency(gNewsUrl, recent, isSaved = false, nowMillis = now))
        assertFalse(shouldKeepForGoogleNewsRecency(gNewsUrl, stale, isSaved = false, nowMillis = now))
        assertTrue(shouldKeepForGoogleNewsRecency(gNewsUrl, stale, isSaved = true, nowMillis = now))
        assertTrue(shouldKeepForGoogleNewsRecency(normalUrl, stale, isSaved = false, nowMillis = now))
    }

    @Test
    fun `isGoogleNewsUrl matches only news google com host`() {
        assertTrue(isGoogleNewsUrl("https://news.google.com/rss/search?q=space"))
        assertTrue(isGoogleNewsUrl("https://NEWS.GOOGLE.COM/favicon.ico"))
        assertFalse(isGoogleNewsUrl("https://www.google.com/"))
        assertFalse(isGoogleNewsUrl("https://example.com/news.google.com"))
        assertFalse(isGoogleNewsUrl(null))
        assertFalse(isGoogleNewsUrl(""))
    }
}
