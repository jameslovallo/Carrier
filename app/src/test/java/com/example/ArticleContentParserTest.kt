package com.example

import com.example.data.parser.ArticleBlock
import com.example.data.parser.ArticleContentParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArticleContentParserTest {

    private val parser = ArticleContentParser()

    @Test
    fun `strips affiliate disclosure, duplicate headline, dateline, and duplicate resized hero image`() {
        val title = "Google Wallet could soon let Gemini help you add new loyalty cards, gift cards, and passes"
        val html = """
            <html>
              <head>
                <meta property="og:image" content="https://cdn.example.com/images/wallet-pass-1200x675.jpg?quality=85" />
              </head>
              <body>
                <article>
                  <p>Affiliate links on Android Authority may earn us a commission. Learn more.</p>
                  <h1>$title</h1>
                  <p>Google Wallet continues to flesh out its Gemini connectivity.</p>
                  <p>Dec 18, 2026 — 12:58 PM ET</p>
                  <figure>
                    <img src="https://cdn.example.com/images/wallet-pass-840w.jpg?w=840" alt="Phone showing pass" />
                  </figure>
                  <p>A newly spotted code string suggests Gemini will soon scan loyalty cards and gift cards directly into Google Wallet.</p>
                  <p>Users will simply snap a photo or paste confirmation text, and the assistant handles the formatting automatically.</p>
                </article>
              </body>
            </html>
        """.trimIndent()

        val result = parser.extractFromHtml(
            html = html,
            baseUrl = "https://www.androidauthority.com/google-wallet-gemini-passes/",
            articleTitle = title,
            existingHeroImageUrl = null,
        )

        assertTrue(
            "Affiliate disclosure should be removed",
            result.plainText.noneLineContains("earn us a commission")
        )
        assertTrue(
            "Duplicate headline should be removed",
            result.blocks.none { it.type == ArticleBlock.TYPE_HEADING && it.text == title }
        )
        assertTrue(
            "Leading dateline should be removed",
            result.plainText.noneLineContains("12:58 PM ET")
        )
        assertTrue(
            "Duplicate resized hero image should be deduplicated",
            result.blocks.none { it.type == ArticleBlock.TYPE_IMAGE }
        )
        assertTrue(
            "Real article prose should remain",
            result.plainText.contains("scan loyalty cards and gift cards")
        )
    }

    @Test
    fun `canonicalImageKey normalizes Guardian width query params`() {
        val a = parser.canonicalImageKey("https://i.guim.co.uk/img/media/abc/master/4000.jpg?width=1200&quality=85")
        val b = parser.canonicalImageKey("https://i.guim.co.uk/img/media/abc/master/4000.jpg?width=620&dpr=2")
        assertEquals(a, b)
    }

    @Test
    fun `canonicalImageKey normalizes stacked size suffixes and extensions`() {
        val og = parser.canonicalImageKey("https://cdn.mos.cms.futurecdn.net/abcXYZ-1200-80.jpg")
        val body = parser.canonicalImageKey("https://cdn.mos.cms.futurecdn.net/abcXYZ-970-80.jpg")
        assertEquals(og, body)

        val plain = parser.canonicalImageKey("https://cdn.mos.cms.futurecdn.net/abcXYZ.jpg")
        assertEquals(og, plain)

        assertEquals(
            parser.canonicalImageKey("https://example.com/uploads/photo-1024x576.jpg"),
            parser.canonicalImageKey("https://www.example.com/uploads/photo-scaled.jpg"),
        )
        assertEquals(
            parser.canonicalImageKey("https://example.com/uploads/photo.jpg"),
            parser.canonicalImageKey("https://example.com/uploads/photo.jpg.webp"),
        )
    }

    @Test
    fun `deduplicates resized body image against hero and repeated body images`() {
        val title = "Xbox Free Play Days batch"
        val html = """
            <html>
              <head>
                <meta property="og:image" content="https://cdn.mos.cms.futurecdn.net/freePlay-1200-80.jpg" />
              </head>
              <body>
                <article>
                  <h1>$title</h1>
                  <p>Xbox Free Play Days is stacked this week with several major titles.</p>
                  <figure>
                    <img src="https://cdn.mos.cms.futurecdn.net/freePlay-970-80.jpg" alt="Free Play Days" />
                  </figure>
                  <p>Other games join the promotion later in the week across console and PC.</p>
                  <figure>
                    <img src="https://cdn.mos.cms.futurecdn.net/freePlay-1200-80.jpg" alt="Free Play Days" />
                  </figure>
                  <p>Players can try the full games during the limited weekend window.</p>
                </article>
              </body>
            </html>
        """.trimIndent()

        val result = parser.extractFromHtml(
            html = html,
            baseUrl = "https://www.windowscentral.com/gaming/xbox/free-play-days",
            articleTitle = title,
            existingHeroImageUrl = null,
        )

        assertTrue(result.blocks.none { it.type == ArticleBlock.TYPE_IMAGE })
        assertTrue(result.plainText.contains("stacked this week"))
    }

    @Test
    fun `deserializeCached rejects older unversioned JSON cache`() {
        val oldCache = """[{"type":"paragraph","text":"old broken content","level":0}]"""
        assertNull(parser.deserializeCached(oldCache))

        val newCache = parser.serializeCached(
            blocks = listOf(ArticleBlock(type = ArticleBlock.TYPE_PARAGRAPH, text = "Clean prose.")),
            heroImageUrl = "https://example.com/hero.jpg",
        )
        val restored = parser.deserializeCached(newCache)
        assertEquals(1, restored?.first?.size)
        assertEquals("https://example.com/hero.jpg", restored?.second)
        assertFalse(restored?.first?.first()?.text.isNullOrBlank())
    }

    @Test
    fun `extractHeroImageFromHtml finds JSON-LD, picture srcset, lazy attributes, and relative URLs`() {
        val jsonLdHtml = """
            <html>
              <head>
                <script type="application/ld+json">
                  {"@context":"https://schema.org","@type":"NewsArticle","image":[{"url":"https:\/\/i.guim.co.uk\/img\/media\/abc\/master\/2000.jpg?width=1200\u0026s=xyz"}]}
                </script>
              </head>
              <body><p>Body without images</p></body>
            </html>
        """.trimIndent()
        assertEquals(
            "https://i.guim.co.uk/img/media/abc/master/2000.jpg?width=1200&s=xyz",
            ArticleContentParser.extractHeroImageFromHtml(jsonLdHtml, "https://www.theguardian.com/film/test"),
        )

        val pictureHtml = """
            <picture>
              <source data-srcset="/img/small.jpg 400w, /img/large.jpg 1200w" />
              <img src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==" />
            </picture>
        """.trimIndent()
        assertEquals(
            "https://example.com/img/large.jpg",
            ArticleContentParser.extractHeroImageFromHtml(pictureHtml, "https://example.com/post/1"),
        )

        val lazyImgHtml = """
            <div>
              <img width="32" height="32" src="//cdn.example.com/tiny.png" />
              <img data-lazy-src="//cdn.example.com/hero.webp" />
            </div>
        """.trimIndent()
        assertEquals(
            "https://cdn.example.com/hero.webp",
            ArticleContentParser.extractHeroImageFromHtml(lazyImgHtml, "https://example.com/post/2"),
        )

        val linkMetaHtml = """
            <html>
              <head>
                <link rel="image_src" href="/assets/share-card.jpg" />
              </head>
            </html>
        """.trimIndent()
        assertEquals(
            "https://example.com/assets/share-card.jpg",
            ArticleContentParser.extractHeroImageFromHtml(linkMetaHtml, "https://example.com/post/3"),
        )
    }

    private fun String.noneLineContains(needle: String): Boolean {
        return !this.contains(needle, ignoreCase = true)
    }
}
