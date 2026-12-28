package com.example

import com.example.data.parser.ArticleContentParser
import com.example.data.remote.FeedPreviewClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedPreviewClientTest {

    private val client = FeedPreviewClient()
    private val fixedNowMillis = 1_766_930_000_000L

    @Test
    fun parseRss2Feed_parsesItemsSortsChronologicallyAndUpgradesPhotonImage() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0"
                 xmlns:content="http://purl.org/rss/1.0/modules/content/"
                 xmlns:media="http://search.yahoo.com/mrss/">
              <channel>
                <title>OMG! Ubuntu</title>
                <item>
                  <title>Older Post</title>
                  <link>https://www.omgubuntu.co.uk/older-post</link>
                  <guid>https://www.omgubuntu.co.uk/?p=1</guid>
                  <pubDate>Mon, 22 Dec 2025 10:00:00 GMT</pubDate>
                  <description><![CDATA[<img src="https://i0.wp.com/www.omgubuntu.co.uk/wp-content/uploads/2025/12/older.webp?resize=406%2C232&amp;ssl=1" /><p>Short teaser.</p>]]></description>
                </item>
                <item>
                  <title>Newer Post</title>
                  <link>https://www.omgubuntu.co.uk/newer-post</link>
                  <guid>https://www.omgubuntu.co.uk/?p=2</guid>
                  <pubDate>Tue, 23 Dec 2025 12:30:00 GMT</pubDate>
                  <media:content url="https://i0.wp.com/www.omgubuntu.co.uk/wp-content/uploads/2025/12/newer.webp?resize=406%2C232&amp;ssl=1" medium="image" />
                  <content:encoded><![CDATA[<p>Full body text here.</p>]]></content:encoded>
                </item>
              </channel>
            </rss>
        """.trimIndent()

        val articles = client.parseFeedXml(
            xml = xml,
            feedUrl = "https://www.omgubuntu.co.uk/feed",
            fallbackPublisher = "Fallback",
            nowMillis = fixedNowMillis,
        )

        assertEquals(2, articles.size)
        assertEquals("Newer Post", articles[0].title)
        assertEquals("Older Post", articles[1].title)
        assertEquals("OMG! Ubuntu", articles[0].publisher)
        assertTrue(articles[0].isLocalOnly)
        assertTrue(articles[0].id.startsWith(FeedPreviewClient.LOCAL_ARTICLE_ID_PREFIX))
        assertEquals(
            "https://i0.wp.com/www.omgubuntu.co.uk/wp-content/uploads/2025/12/newer.webp?ssl=1",
            articles[0].imageUrl,
        )
        assertEquals(
            "https://i0.wp.com/www.omgubuntu.co.uk/wp-content/uploads/2025/12/older.webp?ssl=1",
            articles[1].imageUrl,
        )
    }

    @Test
    fun parseAtomFeed_parsesEntriesAndDeterministicIds() {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Calm Tech</title>
              <entry>
                <id>tag:calmtech.example,2025:101</id>
                <title>Designing Quiet Interfaces</title>
                <link rel="alternate" href="https://calmtech.example/quiet-ui" />
                <published>2025-12-20T09:15:00Z</published>
                <content type="html"><![CDATA[<p>Quiet design respects attention.</p>]]></content>
              </entry>
            </feed>
        """.trimIndent()

        val firstPass = client.parseFeedXml(
            xml = xml,
            feedUrl = "https://calmtech.example/atom.xml",
            fallbackPublisher = "Fallback",
            nowMillis = fixedNowMillis,
        )
        val secondPass = client.parseFeedXml(
            xml = xml,
            feedUrl = "https://calmtech.example/atom.xml",
            fallbackPublisher = "Fallback",
            nowMillis = fixedNowMillis,
        )

        assertEquals(1, firstPass.size)
        assertEquals("Designing Quiet Interfaces", firstPass[0].title)
        assertEquals("https://calmtech.example/quiet-ui", firstPass[0].url)
        assertEquals("Calm Tech", firstPass[0].publisher)
        assertEquals(firstPass[0].id, secondPass[0].id)
        assertTrue(firstPass[0].isLocalOnly)
    }

    @Test
    fun upgradeThumbnailUrl_stripsPhotonResizeParamsAndKeepsSsl() {
        val input = "https://i0.wp.com/www.omgubuntu.co.uk/wp-content/uploads/2026/12/radxa-x5-intel-n150.webp?resize=406%2C232&ssl=1"
        val upgraded = ArticleContentParser.upgradeThumbnailUrl(input)
        assertEquals(
            "https://i0.wp.com/www.omgubuntu.co.uk/wp-content/uploads/2026/12/radxa-x5-intel-n150.webp?ssl=1",
            upgraded,
        )
        assertTrue(ArticleContentParser.isLikelyLowResThumbnail(input))
        assertFalse(ArticleContentParser.isLikelyLowResThumbnail(upgraded))
    }

    @Test
    fun extractHeroImageFromHtml_prefersLargestSrcsetOverSmallSrc() {
        val html = """
            <html>
              <body>
                <img src="https://example.com/photo-small.jpg"
                     srcset="https://example.com/photo-400.jpg 400w, https://example.com/photo-1600.jpg 1600w"
                     width="1200" height="800" />
              </body>
            </html>
        """.trimIndent()

        val result = ArticleContentParser.extractHeroImageFromHtml(html, "https://example.com/post")
        assertNotNull(result)
        assertEquals("https://example.com/photo-1600.jpg", result)
    }
}
