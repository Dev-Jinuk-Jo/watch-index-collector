package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class MidoCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val listing = collectors.single { it.definition.key == "mido.official" }
    private val detail = collectors.single { it.definition.key == "mido.official.detail" }
    private val catalog = "https://www.midowatches.com/en/watches/collections.html"
    private val detailUrl =
        URI("https://www.midowatches.com/en/multifort-tv-big-date-m0495261108100.html")

    @Test
    fun `observed catalog pages yield product addresses and advance through next links`() {
        val first =
            listing.extract(
                url = URI(catalog),
                body = fixture(name = "mido-list-latest.html").toByteArray(),
            )
        val next = URI(first.links.single())
        assertEquals("$catalog?p=2", next.toString())
        listing.validate(url = next, config = emptyMap())
        val second =
            listing.extract(url = next, body = fixture(name = "mido-list-page2.html").toByteArray())

        assertEquals("2.1.0", listing.definition.version)
        assertEquals("2.1.0", detail.definition.version)
        assertEquals(24, first.details.size)
        assertEquals(24, second.details.size)
        assertTrue(first.details != second.details)
        assertTrue(first.details.any { it.url == detailUrl.toString() })
        assertTrue(
            first.details.any { it.url.endsWith(suffix = "/commander-1959-m842932213.html") }
        )
        assertEquals(listOf(element = "$catalog?p=3"), second.links)
        (first.details + second.details).forEach {
            assertEquals(detail.definition.key, it.collectorKey)
            detail.validate(url = URI(it.url), config = emptyMap())
        }
    }

    @Test
    fun `addresses outside the grid are collected and card statistics stay independent`() {
        val strap = "https://www.midowatches.com/en/blue-strap-m605018740.html"
        val html =
            """<main>
              <aside><a href="$detailUrl">Recommendations</a></aside>
              <a href="https://www.midowatches.com/en/news-winter-campaign-2026.html">News</a>
              <div class="products-grid">
                <a class="product-item-link" href="$strap">Replacement accessory</a>
                <a class="product-item-link" href="$strap">Duplicate entry</a>
                <a class="product-item-link" href="https://example.org/en/similar-product.html">External</a>
              </div>
              <nav class="pages"><ul class="pager">
                <li class="pager__item--next -hide"><a href="$catalog?p=3">Disabled</a></li>
              </ul></nav>
            </main>"""
        val page = listing.extract(url = URI("$catalog?p=2"), body = html.toByteArray())
        assertEquals(setOf(strap, detailUrl.toString()), page.details.map { it.url }.toSet())
        val evidence = page.payload["discoveryEvidence"] as Map<*, *>
        assertEquals(3, evidence["observedCardCount"])
        assertEquals(2, evidence["observedDetailCandidateCount"])
        assertTrue(page.links.isEmpty())
    }

    @Test
    fun `listing and detail validate their own paths and reject non pagination queries`() {
        assertThrows(IllegalArgumentException::class.java) {
            listing.validate(url = detailUrl, config = emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            listing.validate(url = URI("$catalog?p=2&sort=price"), config = emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            detail.validate(url = URI("$catalog?p=2"), config = emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            detail.validate(url = URI("$detailUrl?p=2"), config = emptyMap())
        }
    }

    @Test
    fun `detail keeps the dotted reference and raw specification and image evidence`() {
        val payload =
            detail
                .extract(url = detailUrl, body = fixture(name = "mido-detail.html").toByteArray())
                .payload
        assertEquals("SUCCEEDED", payload["extractionStatus"])
        assertEquals("M049.526.11.081.00", payload["displayReference"])
        assertEquals(emptyList<Any>(), payload["products"])
        val specifications = (payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        val values = specifications.associate { it["labelRaw"] to it["valueRaw"] }
        assertEquals("39.2", values["Case length (mm)"])
        assertEquals("40", values["Width (mm)"])
        assertEquals("Power reserve up to 80 hours", values["Power reserve"])
        assertEquals("M605018740", values["Strap/Chain reference"])
        val images = (payload["productImageEvidence"] as List<*>).map { it as Map<*, *> }
        assertEquals(3, images.size)
        assertTrue(images.all { it["urlRaw"].toString().contains(other = "M049.526.11.081.00") })
    }

    @Test
    fun `JSON LD retains its own SKU and cannot substitute for mismatched page identity`() {
        val original = fixture(name = "mido-detail.html")
        val jsonLd =
            """<script type="application/ld+json">
            {"@type":"Product","name":"Multifort TV Big Date","sku":"M0495261108100","url":"$detailUrl"}
            </script>"""
        val body = original.replace(oldValue = "</head>", newValue = "$jsonLd</head>")
        val confirmed = detail.extract(url = detailUrl, body = body.toByteArray()).payload
        val matched = (confirmed["matchedProducts"] as List<*>).single() as Map<*, *>
        assertEquals("M0495261108100", matched["sku"])
        assertEquals("M049.526.11.081.00", confirmed["displayReference"])

        val wrong = body.replace(oldValue = "M049.526.11.081.00", newValue = "M000.000.00.000.00")
        val unconfirmed = detail.extract(url = detailUrl, body = wrong.toByteArray()).payload
        assertEquals("MISSING_REQUIRED_FIELDS", unconfirmed["extractionStatus"])
        assertEquals(emptyList<Any>(), unconfirmed["matchedProducts"])
        assertEquals(1, (unconfirmed["products"] as List<*>).size)
        assertFalse(unconfirmed.containsKey(key = "displayReference"))
        assertFalse(unconfirmed.containsKey(key = "specificationEvidence"))
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name"))
            .bufferedReader()
            .use { it.readText() }
}
