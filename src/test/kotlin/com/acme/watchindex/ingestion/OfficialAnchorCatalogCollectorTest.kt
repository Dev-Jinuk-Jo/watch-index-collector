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

class OfficialAnchorCatalogCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()

    @Test
    fun `Breguet discovery retains featured references and observed collection links`() {
        assertCatalog(
            brand = "breguet",
            url = "https://www.breguet.com/en/find-a-watch",
            count = 9,
            detailPath = "/en/watches/classique/classique-7155/7155bh5599608",
            continuationPath = "/en/watches/classique",
        )
    }

    @Test
    fun `Panerai discovery retains all observed references and collection links`() {
        assertCatalog(
            brand = "panerai",
            url = "https://www.panerai.com/en/collections/watch-collection.html",
            count = 8,
            detailPath = "/en/collections/watch-collection/luminor/pam01707-luminor-marina.html",
            continuationPath = "/en/collections/watch-collection/luminor.html",
        )
    }

    @Test
    fun `Breguet detail retains displayed punctuation and raw manufacturer facts`() {
        val payload =
            detailPayload(
                brand = "breguet",
                url = "https://www.breguet.com/en/watches/classique/classique-7155/7155bh5599608",
            )
        assertEquals("7155BH/55/996 08", payload["displayReference"])
        val specs = payload["specificationEvidence"] as List<*>
        assertTrue(specs.any { (it as Map<*, *>)["valueRaw"] == "45 hours" })
        val product = (payload["matchedProducts"] as List<*>).single() as Map<*, *>
        assertEquals("7155BH5599608", product["sku"])
        assertEquals(1, (payload["productImageEvidence"] as List<*>).size)
    }

    @Test
    fun `Panerai detail preserves lowercase schema product and visible movement facts`() {
        val payload =
            detailPayload(
                brand = "panerai",
                url =
                    "https://www.panerai.com/en/collections/watch-collection/luminor/pam01707-luminor-marina.html",
            )
        assertEquals("PAM01707", payload["displayReference"])
        val specs = payload["specificationEvidence"] as List<*>
        assertTrue(
            specs.any { (it as Map<*, *>)["valueRaw"].toString().contains(other = "P.9010") }
        )
        val product = (payload["matchedProducts"] as List<*>).single() as Map<*, *>
        assertEquals("product", product["@type"])
        assertEquals("15600.0", (product["offers"] as Map<*, *>)["price"])
        assertEquals(3, (payload["productImageEvidence"] as List<*>).size)
    }

    private fun detailPayload(
        brand: String,
        url: String,
    ): Map<String, Any> {
        val detail = collectors.single { it.definition.key == "$brand.official.detail" }
        val page = detail.extract(url = URI(url), body = fixture(name = "$brand-detail.html"))
        assertEquals("2.1.0", detail.definition.version)
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        return page.payload
    }

    private fun assertCatalog(
        brand: String,
        url: String,
        count: Int,
        detailPath: String,
        continuationPath: String,
    ) {
        val listing = collectors.single { it.definition.key == "$brand.official" }
        val detail = collectors.single { it.definition.key == "$brand.official.detail" }
        val base = URI(url)
        val page = listing.extract(url = base, body = fixture(name = "$brand-list.html"))
        assertEquals("2.1.0", listing.definition.version)
        assertEquals(count, page.details.size)
        assertTrue(page.details.any { it.url == base.resolve(detailPath).toString() })
        assertTrue(base.resolve(continuationPath).toString() in page.links)
        assertFalse(url in page.links)
        assertEquals(false, (page.payload["discoveryEvidence"] as Map<*, *>)["coverageVerified"])
        page.details.forEach {
            val address = URI(it.url)
            assertEquals(detail.definition.key, it.collectorKey)
            detail.validate(url = address, config = emptyMap())
            assertThrows(IllegalArgumentException::class.java) {
                listing.validate(url = address, config = emptyMap())
            }
        }
        page.links.forEach {
            val address = URI(it)
            listing.validate(url = address, config = emptyMap())
            assertThrows(IllegalArgumentException::class.java) {
                detail.validate(url = address, config = emptyMap())
            }
        }
    }

    private fun fixture(
        name: String,
    ): ByteArray =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name")).use {
            it.readBytes()
        }
}
