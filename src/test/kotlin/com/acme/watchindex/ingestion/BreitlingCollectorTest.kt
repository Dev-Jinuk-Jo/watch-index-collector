package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class BreitlingCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val listing = collectors.single { it.definition.key == "breitling.official" }
    private val detail = collectors.single { it.definition.key == "breitling.official.detail" }
    private val url =
        URI(
            "https://www.breitling.com/us-en/watches/navitimer/navitimer-b01-chronograph-46-my22/AB0137241L1P1/"
        )

    @Test
    fun `observed product addresses and collection links are separated without hiding oversized routes`() {
        val page =
            listing.extract(
                url = URI("https://www.breitling.com/us-en/watches/brand-icons/"),
                body = fixture(name = "list").toByteArray(),
            )
        assertEquals("2.1.0", listing.definition.version)
        assertEquals(22, page.details.size)
        page.details.forEach { detail.validate(url = URI(it.url), config = emptyMap()) }
        assertTrue(
            page.links.contains(element = "https://www.breitling.com/us-en/watches/novelties/")
        )
        assertTrue(
            page.links.contains(element = "https://www.breitling.com/us-en/collections/navitimer/")
        )
        assertEquals(false, (page.payload["discoveryEvidence"] as Map<*, *>)["coverageVerified"])
    }

    @Test
    fun `technical data is deduplicated across responsive layouts and full product JSON is retained`() {
        val page = detail.extract(url = url, body = fixture(name = "detail").toByteArray())
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("AB0137241L1P1", page.payload["displayReference"])
        val facts = (page.payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        assertEquals(24, facts.size)
        val values = facts.associate { it["labelRaw"] to it["valueRaw"] }
        assertEquals("Breitling 01 (Manufacture)", values["Caliber"])
        assertEquals("Approx. 70 hrs", values["Power reserve"])
        assertEquals("13.95 mm", values["Thickness"])
        assertEquals("Folding clasp", values["Buckle type"])
        assertEquals(6, (page.payload["productImageEvidence"] as List<*>).size)
        val variant = page.payload["embeddedVariantEvidence"] as Map<*, *>
        assertEquals("AB0137241L1P1", variant["sku"])
        assertTrue((variant["product"] as Map<*, *>).containsKey(key = "manualUrl"))
        val product = (page.payload["products"] as List<*>).single() as Map<*, *>
        assertEquals("AB0137241L1P1", product["mpn"])
        val offer = (product["offers"] as List<*>).single() as Map<*, *>
        assertEquals(10300, offer["price"])
        assertEquals("USD", offer["priceCurrency"])
    }

    @Test
    fun `mismatched embedded variant is not merged into the current product`() {
        val html =
            fixture(name = "detail")
                .replace(oldValue = "\"sku\":\"AB0137241L1P1\"", newValue = "\"sku\":\"OTHER\"")
        val page = detail.extract(url = url, body = html.toByteArray())
        assertFalse(page.payload.containsKey(key = "embeddedVariantEvidence"))
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(
                value = javaClass.getResourceAsStream("/ingestion/stages/breitling-$name.html")
            )
            .bufferedReader()
            .use { it.readText() }
}
