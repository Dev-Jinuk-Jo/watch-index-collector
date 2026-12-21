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

class CitizenCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val listing = collectors.single { it.definition.key == "citizen.official" }
    private val detail = collectors.single { it.definition.key == "citizen.official.detail" }
    private val url = URI("https://citizen.jp/shop/one/g/gAQ5025-04N/")

    @Test
    fun `observed pagination preserves total and independent page fingerprints`() {
        val first =
            listing.extract(
                url = URI("https://citizen.jp/shop/goods/search.aspx"),
                body = fixture(name = "list").toByteArray(),
            )
        val second =
            listing.extract(
                url = URI("https://citizen.jp/shop/goods/search.aspx?p=2&ps=40"),
                body = fixture(name = "page2").toByteArray(),
            )
        assertEquals("2.1.0", listing.definition.version)
        assertEquals(40, first.details.size)
        assertEquals(40, second.details.size)
        assertTrue(
            first.links.contains(element = "https://citizen.jp/shop/goods/search.aspx?p=2&ps=40")
        )
        first.details.forEach { detail.validate(url = URI(it.url), config = emptyMap()) }
        val firstCoverage = first.payload["listingCoverage"] as Map<*, *>
        val secondCoverage = second.payload["listingCoverage"] as Map<*, *>
        assertEquals(471, firstCoverage["declaredProductCount"])
        assertEquals(12, firstCoverage["declaredPageCount"])
        assertEquals(1, firstCoverage["observedPageNumber"])
        assertEquals(2, secondCoverage["observedPageNumber"])
        assertNotEquals(firstCoverage["pageFingerprint"], secondCoverage["pageFingerprint"])
        assertThrows(IllegalArgumentException::class.java) {
            listing.validate(
                url = URI("https://citizen.jp/shop/goods/search.aspx?sort=sp"),
                config = emptyMap(),
            )
        }
    }

    @Test
    fun `detail retains display reference hidden specifications images and JSON LD price`() {
        val page = detail.extract(url = url, body = fixture(name = "detail").toByteArray())
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("AQ5025-04N", page.payload["displayReference"])
        val facts = (page.payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        assertEquals(19, facts.size)
        val values = facts.associate { it["labelRaw"] to it["valueRaw"] }
        assertEquals("8845", values["キャリバーNo."])
        assertEquals("4.5mm", values["厚み"])
        assertTrue(values["機能"].toString().contains(other = "クイックスタート機能"))
        assertEquals(8, (page.payload["productImageEvidence"] as List<*>).size)
        val product = (page.payload["products"] as List<*>).single() as Map<*, *>
        assertEquals("AQ5025-04N", product["mpn"])
        assertEquals(363000, (product["offers"] as Map<*, *>)["price"])
    }

    @Test
    fun `mismatching hidden reference is not recorded as display reference`() {
        val html =
            fixture(name = "detail")
                .replace(
                    oldValue = "value=\"AQ5025-04N\" id=\"hidden_goods\"",
                    newValue = "value=\"WRONG\" id=\"hidden_goods\"",
                )
        val page = detail.extract(url = url, body = html.toByteArray())
        assertFalse(page.payload.containsKey(key = "displayReference"))
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(
                value = javaClass.getResourceAsStream("/ingestion/stages/citizen-$name.html")
            )
            .bufferedReader()
            .use { it.readText() }
}
