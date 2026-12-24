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

class RadoCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val listing = collectors.single { it.definition.key == "rado.official" }
    private val detail = collectors.single { it.definition.key == "rado.official.detail" }
    private val detailUrl = URI("https://www.rado.com/captain-cook-automatic-r32505313.html")
    private val collectionUrl =
        URI("https://www.rado.com/watches/all-our-collections/captain-cook.html")

    @Test
    fun `collection href continues discovery and dynamic templates report incomplete coverage`() {
        val collections =
            listing.extract(
                url = URI("https://www.rado.com/collections.html"),
                body = fixture(name = "collections").toByteArray(),
            )
        assertEquals("2.1.0", listing.definition.version)
        assertEquals(listOf(element = collectionUrl.toString()), collections.links)
        assertTrue(collections.details.isEmpty())
        listing.validate(url = collectionUrl, config = emptyMap())

        val page = listing.extract(url = collectionUrl, body = fixture(name = "list").toByteArray())
        assertTrue(page.details.isEmpty())
        val evidence = page.payload["discoveryEvidence"] as Map<*, *>
        assertEquals(true, evidence["clientRenderedProductGrid"])
        assertEquals(false, evidence["coverageVerified"])
    }

    @Test
    fun `observed product addresses are accepted independently of product classification`() {
        detail.validate(url = detailUrl, config = emptyMap())
        detail.validate(
            url = URI("https://www.rado.com/black-textile-strap-r070913501.html"),
            config = emptyMap(),
        )
        assertThrows(IllegalArgumentException::class.java) {
            detail.validate(url = collectionUrl, config = emptyMap())
        }
    }

    @Test
    fun `canonical product retains explicit reference and raw specification and gallery evidence`() {
        val page = detail.extract(url = detailUrl, body = fixture(name = "detail").toByteArray())
        assertEquals("2.2.0", detail.definition.version)
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("R32505313", page.payload["displayReference"])
        val values = page.payload["specificationEvidence"] as List<*>
        assertEquals(22, values.size)
        assertTrue(
            values.filterIsInstance<Map<*, *>>().any {
                it["groupRaw"] == "Movement" &&
                    it["labelRaw"] == "Power reserve" &&
                    it["valueRaw"] == "80 hours"
            }
        )
        val images = (page.payload["productImageEvidence"] as List<*>).filterIsInstance<Map<*, *>>()
        assertEquals(5, images.size)
        assertEquals("Main image", images.first()["label"])
        assertTrue(images.first()["srcset"].toString().contains(other = "1300w"))
    }

    @Test
    fun `product reference from another address cannot identify current product`() {
        val html =
            fixture(name = "detail")
                .replace(oldValue = ">R32505313</span>", newValue = ">R32505314</span>")
        val page = detail.extract(url = detailUrl, body = html.toByteArray())
        assertEquals("MISSING_REQUIRED_FIELDS", page.payload["extractionStatus"])
        assertFalse(page.payload.containsKey(key = "displayReference"))
    }

    @Test
    fun `conflicting product headings cannot identify the watch`() {
        val html =
            fixture(name = "detail")
                .replace(
                    oldValue = "</h1>",
                    newValue =
                        """</h1><h1><span>Other</span><span class="sr-only">R32505314</span></h1>""",
                )
        val page = detail.extract(url = detailUrl, body = html.toByteArray())
        assertFalse(page.payload.containsKey(key = "displayReference"))
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/rado-$name.html"))
            .bufferedReader()
            .use { it.readText() }
}
