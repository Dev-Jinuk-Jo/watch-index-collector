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

class VacheronConstantinCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val listing = collectors.single { it.definition.key == "vacheron-constantin.official" }
    private val detail = collectors.single {
        it.definition.key == "vacheron-constantin.official.detail"
    }
    private val catalog =
        URI("https://www.vacheron-constantin.com/ww/en/watches/all-collections.html")
    private val detailUrl =
        URI("https://www.vacheron-constantin.com/ww/en/collections/overseas/4300v-220g-h119.html")

    @Test
    fun `catalog cards discover observed details and collection navigation without claiming coverage`() {
        val page = listing.extract(url = catalog, body = fixture(name = "list").toByteArray())

        assertEquals("2.1.0", listing.definition.version)
        assertEquals(35, page.details.size)
        assertTrue(page.details.any { it.url == detailUrl.toString() })
        assertTrue(page.details.all { it.collectorKey == detail.definition.key })
        page.details.forEach { detail.validate(url = URI(it.url), config = emptyMap()) }
        assertEquals(8, page.links.size)
        page.links.forEach { listing.validate(url = URI(it), config = emptyMap()) }
        assertEquals(false, (page.payload["discoveryEvidence"] as Map<*, *>)["coverageVerified"])
        assertThrows(IllegalArgumentException::class.java) {
            detail.validate(url = catalog, config = emptyMap())
        }
    }

    @Test
    fun `detail preserves explicit SKU specification groups price metadata and gallery`() {
        val page = detail.extract(url = detailUrl, body = fixture(name = "detail").toByteArray())

        assertEquals("2.1.0", detail.definition.version)
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("4300V/220G-H119", page.payload["displayReference"])
        assertEquals("4300V/220G-H119 41.5 mm White Gold", page.payload["displayReferenceTextRaw"])
        assertEquals("Price on request", page.payload["priceOnDemandLabelRaw"])
        val specs = (page.payload["specificationEvidence"] as List<*>).filterIsInstance<Map<*, *>>()
        assertEquals(22, specs.size)
        assertTrue(
            specs.any {
                it["groupRaw"] == "caliber" &&
                    it["labelRaw"] == "Reference" &&
                    it["valueRaw"] == "1120 QP"
            }
        )
        val metadata =
            (page.payload["productMetadataEvidence"] as List<*>).filterIsInstance<Map<*, *>>()
        assertTrue(metadata.any { it["labelRaw"] == "price" && it["valueRaw"] == "120000.0" })
        assertTrue(metadata.any { it["labelRaw"] == "priceCurrency" && it["valueRaw"] == "CHF" })
        assertTrue(metadata.any { it["labelRaw"] == "description" })
        assertTrue((page.payload["productImageEvidence"] as List<*>).size >= 8)
    }

    @Test
    fun `conflicting explicit SKU cannot identify the current detail`() {
        val html =
            fixture(name = "detail")
                .replace(
                    oldValue = "itemprop=\"sku\" content=\"4300V/220G-H119\"",
                    newValue = "itemprop=\"sku\" content=\"4300V/220G-H999\"",
                )
        val page = detail.extract(url = detailUrl, body = html.toByteArray())

        assertEquals("MISSING_REQUIRED_FIELDS", page.payload["extractionStatus"])
        assertFalse(page.payload.containsKey(key = "displayReference"))
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(
                value =
                    javaClass.getResourceAsStream(
                        "/ingestion/stages/vacheron-constantin-$name.html"
                    )
            )
            .bufferedReader()
            .use { it.readText() }
}
