package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class HamiltonCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val listing = collectors.single { it.definition.key == "hamilton.official" }
    private val detail = collectors.single { it.definition.key == "hamilton.official.detail" }
    private val root = "https://www.hamiltonwatch.com/en-int/collection.html"
    private val url =
        URI(
            "https://www.hamiltonwatch.com/en-int/h36149710-american-classic-cushion-small-second-mechanical.html"
        )

    @Test
    fun `observed pages retain distinct grids and only actual next links`() {
        val first = listing.extract(url = URI(root), body = fixture(name = "list").toByteArray())
        val second =
            listing.extract(url = URI("$root?p=2"), body = fixture(name = "page2").toByteArray())
        assertEquals("2.1.0", listing.definition.version)
        assertEquals(19, first.details.size)
        assertEquals(19, second.details.size)
        assertEquals(listOf(element = "$root?p=2"), first.links)
        assertEquals(listOf(element = "$root?p=3"), second.links)
        first.details.forEach { detail.validate(url = URI(it.url), config = emptyMap()) }
        val one = first.payload["listingCoverage"] as Map<*, *>
        val two = second.payload["listingCoverage"] as Map<*, *>
        assertEquals(19, one["pageSize"])
        assertEquals(1, one["observedPageNumber"])
        assertEquals(2, two["observedPageNumber"])
        assertNotEquals(one["pageFingerprint"], two["pageFingerprint"])
        assertFalse(one.containsKey(key = "declaredProductCount"))
        assertFalse(one.containsKey(key = "declaredPageCount"))
    }

    @Test
    fun `links outside cards are fed but host and query permutations are rejected`() {
        val extra = "https://www.hamiltonwatch.com/en-int/h6000002741-strap.html"
        val html =
            fixture(name = "list") +
                "<a href='$extra'>Strap</a><a href='$root?sort=price'>Sort</a><a href='https://evil.test/en-int/h123.html'>Other</a>"
        val page = listing.extract(url = URI(root), body = html.toByteArray())
        assertTrue(page.details.any { it.url == extra })
        assertEquals(20, page.details.size)
        assertEquals(listOf(element = "$root?p=2"), page.links)
        listOf("$root?sort=price", "$url?p=2", "$root?p=0", "$root?p=2&p=3").forEach {
            assertThrows(IllegalArgumentException::class.java) {
                listing.validate(url = URI(it), config = emptyMap())
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            detail.validate(url = URI(root), config = emptyMap())
        }
    }

    @Test
    fun `detail retains reference technical facts movement description and raw structured values`() {
        val page = detail.extract(url = url, body = fixture(name = "detail").toByteArray())
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("H36149710", page.payload["displayReference"])
        val facts = (page.payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        assertEquals(24, facts.size)
        val values = facts.associate { it["labelRaw"] to it["valueRaw"] }
        assertEquals("H-42", values["Caliber"])
        assertEquals("34mm x 34mm", values["Case size"])
        assertEquals("H6000002741", values["Strap reference"])
        assertEquals("Current collection", values["Status"])
        assertTrue(
            page.payload["movementDescriptionEvidence"].toString().contains(other = "ETA 7001")
        )
        val product = (page.payload["products"] as List<*>).single() as Map<*, *>
        assertEquals("7630458806942", product["gtin13"])
        assertEquals(6, (product["image"] as List<*>).size)
        assertEquals("945.00", (product["offers"] as Map<*, *>)["price"])
        assertEquals("CHF", (product["offers"] as Map<*, *>)["priceCurrency"])
    }

    @Test
    fun `unrelated specification rows and mismatching reference cannot supply display identity`() {
        val html =
            fixture(name = "detail")
                .replace(oldValue = ">H36149710</span>", newValue = ">WRONG</span>") +
                "<div><span class='attribute-label'>Reference</span><span class='attribute-value'>BAIT</span></div>"
        val page = detail.extract(url = url, body = html.toByteArray())
        assertFalse(page.payload.containsKey(key = "displayReference"))
        assertFalse(page.payload["specificationEvidence"].toString().contains(other = "BAIT"))
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(
                value = javaClass.getResourceAsStream("/ingestion/stages/hamilton-$name.html")
            )
            .bufferedReader()
            .use { it.readText() }
}
