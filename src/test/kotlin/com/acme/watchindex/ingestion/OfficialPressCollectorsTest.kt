package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.CollectorRegistry
import com.acme.watchindex.application.ingestion.OfficialPressCollectors
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class OfficialPressCollectorsTest {
    private val beans = OfficialPressCollectors()
    private val registry =
        CollectorRegistry(
            collectors =
                listOf(
                    beans.langePressListing(),
                    beans.langePressDetail(),
                    beans.jaegerLeCoultrePressListing(),
                    beans.jaegerLeCoultrePressDetail(),
                )
        )
    private val langeRoot = URI("https://press.alange-soehne.com/")
    private val langeArticle = langeRoot.resolve("/odysseus-in-platinum/")
    private val jlcRoot = URI("https://press.jaeger-lecoultre.com/")
    private val jlcArticle =
        jlcRoot.resolve("/introducing-reverso-classic-monoface-small-seconds-in-pink-gold/")

    @Test
    fun `article cards feed only local public article addresses without filtering events`() {
        val foreignLinks =
            """
            <a class="pp-block-item-container" href="https://example.org/an-article/">Foreign</a>
            <a class="pp-block-item-container" href="/log-in/">Sign in</a>
            <a class="pp-block-item-container" href="/asset/file/">Asset</a>
            """
                .trimIndent()
        val listing = registry.get(key = "lange.press")
        val page =
            listing.extract(
                url = langeRoot,
                body = (fixture(name = "lange-press-list") + foreignLinks).toByteArray(),
            )
        assertEquals(6, page.details.size)
        assertEquals(false, page.payload["coverageVerified"])
        assertTrue(page.links.isEmpty())
        assertTrue(page.details.any { it.url == langeArticle.toString() })
        assertTrue(
            page.details.any {
                it.url.endsWith(suffix = "/a-new-chapter-for-the-audrain-concours/")
            }
        )
        page.details.forEach {
            assertEquals("lange.press.detail", it.collectorKey)
            registry.get(key = it.collectorKey).validate(url = URI(it.url), config = emptyMap())
        }
        val jlc =
            registry
                .get(key = "jaeger-lecoultre.press")
                .extract(
                    url = jlcRoot,
                    body = fixture(name = "jlc-press-list").toByteArray(),
                )
        assertEquals(13, jlc.details.size)
        assertTrue(jlc.details.any { it.url == jlcArticle.toString() })
    }

    @Test
    fun `manufacturer article evidence keeps prose image date and only explicit references`() {
        val lange =
            registry
                .get(key = "lange.press.detail")
                .extract(
                    url = langeArticle,
                    body = fixture(name = "lange-press-article").toByteArray(),
                )
        assertEquals("SUCCEEDED", lange.payload["extractionStatus"])
        assertEquals("PRESS_ARTICLE", lange.payload["documentKind"])
        assertEquals("ODYSSEUS in platinum", lange.payload["articleTitle"])
        assertTrue(lange.payload["articleTextEvidence"].toString().contains(other = "950 platinum"))
        assertTrue(lange.payload["articleImageEvidence"].toString().contains(other = "als-363-025"))
        assertTrue(
            lange.payload["publishedAtEvidence"].toString().contains(other = "December 2026")
        )
        assertEquals(emptyList<Any>(), lange.payload["referenceEvidence"])
        assertFalse(lange.payload.containsKey(key = "htmlIdentityEvidence"))

        val jlc =
            registry
                .get(key = "jaeger-lecoultre.press.detail")
                .extract(
                    url = jlcArticle,
                    body = fixture(name = "jlc-press-article").toByteArray(),
                )
        assertEquals("SUCCEEDED", jlc.payload["extractionStatus"])
        val references = (jlc.payload["referenceEvidence"] as List<*>).filterIsInstance<Map<*, *>>()
        assertEquals("Q3862520", references.single()["valueRaw"])
    }

    @Test
    fun `article stage rejects a login route and mismatching canonical document`() {
        val detail = registry.get(key = "lange.press.detail")
        assertThrows(IllegalArgumentException::class.java) {
            detail.validate(url = langeRoot.resolve("/log-in/"), config = emptyMap())
        }
        val page =
            detail.extract(
                url = langeRoot.resolve("/another-article/"),
                body = fixture(name = "lange-press-article").toByteArray(),
            )
        assertEquals("UNSUPPORTED_STRUCTURE", page.payload["extractionStatus"])
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(
                value = javaClass.getResourceAsStream("/ingestion/stages/$name.html"),
            )
            .bufferedReader()
            .use { it.readText() }
}
