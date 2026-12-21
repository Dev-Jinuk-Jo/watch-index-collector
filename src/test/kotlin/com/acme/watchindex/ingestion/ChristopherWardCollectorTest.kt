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

class ChristopherWardCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val listing = collectors.single { it.definition.key == "christopher-ward.official" }
    private val detail = collectors.single {
        it.definition.key == "christopher-ward.official.detail"
    }
    private val nextUrl =
        "https://www.christopherward.com/on/demandware.store/" +
            "Sites-cwnet-Site/en_GB/Search-UpdateGrid?cgid=new-watches&start=12&sz=12"

    @Test
    fun `listing follows observed load more and accepts both product path shapes`() {
        val page =
            listing.extract(
                url = URI("https://www.christopherward.com/int/new-watches"),
                body = fixture(name = "christopher-ward-list.html").toByteArray(),
            )
        assertEquals("2.1.0", listing.definition.version)
        assertEquals(12, page.details.size)
        assertTrue(
            page.details.any {
                it.url.endsWith(suffix = "/int/C63-Sealander-GMT/C63-44AGM4-S00W0-B0.html")
            }
        )
        page.details.forEach { detail.validate(url = URI(it.url), config = emptyMap()) }
        assertTrue(page.links.contains(element = nextUrl))
        listing.validate(url = URI(nextUrl), config = emptyMap())
        val coverage = page.payload["listingCoverage"] as Map<*, *>
        assertEquals("new-watches", coverage["listingKey"])
        assertEquals(75, coverage["declaredProductCount"])
        assertEquals(7, coverage["declaredPageCount"])
        assertEquals(1, coverage["requestedPageNumber"])
        assertEquals(1, coverage["observedPageNumber"])
        assertEquals(12, coverage["pageSize"])
    }

    @Test
    fun `actual second HTML grid continues without repeating the first page`() {
        val first =
            listing.extract(
                url = URI("https://www.christopherward.com/int/new-watches"),
                body = fixture(name = "christopher-ward-list.html").toByteArray(),
            )
        val second =
            listing.extract(
                url = URI(nextUrl),
                body = fixture(name = "christopher-ward-page2.html").toByteArray(),
            )
        assertEquals(12, second.details.size)
        assertTrue(
            second.links.contains(
                element = nextUrl.replace(oldValue = "start=12", newValue = "start=24")
            )
        )
        val coverage = second.payload["listingCoverage"] as Map<*, *>
        assertEquals(2, coverage["requestedPageNumber"])
        assertEquals(2, coverage["observedPageNumber"])
        assertNotEquals(
            (first.payload["listingCoverage"] as Map<*, *>)["pageFingerprint"],
            coverage["pageFingerprint"],
        )
    }

    @Test
    fun `sort permutations and external hosts are not accepted`() {
        for (url in
            listOf(
                nextUrl + "&srule=most-popular",
                nextUrl.replace(oldValue = "www.christopherward.com", newValue = "example.com"),
            )) {
            assertThrows(IllegalArgumentException::class.java) {
                listing.validate(url = URI(url), config = emptyMap())
            }
        }
    }

    @Test
    fun `detail retains reference all technical facts images and raw structured price`() {
        val bait =
            "<aside><li><span class='product-technical-label'>Fake</span>" +
                "<span class='product-technical-value'>recommendation</span></li></aside>"
        val page =
            detail.extract(
                url =
                    URI(
                        "https://www.christopherward.com/int/titanium-watches/" +
                            "C1-Bel-Canto-Classic/C01-41APT3-T00A0-B1.html"
                    ),
                body = (fixture(name = "christopher-ward-detail.html") + bait).toByteArray(),
            )
        assertEquals("2.1.0", detail.definition.version)
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("C01-41APT3-T00A0-B1", page.payload["displayReference"])
        val facts = (page.payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        assertEquals(21, facts.size)
        val values = facts.associate { it["labelRaw"] to it["valueRaw"] }
        assertEquals("Sellita SW200-1 with FS01 module", values["Movement"])
        assertEquals("41 hours", values["Power Reserve"])
        assertEquals("3 ATM (30m)", values["Water Resistance"])
        assertFalse(values.containsKey(key = "Fake"))
        assertTrue((page.payload["productImageEvidence"] as List<*>).isNotEmpty())
        assertTrue((page.payload["featureEvidence"] as List<*>).isNotEmpty())
        val product = (page.payload["products"] as List<*>).single() as Map<*, *>
        assertEquals("C01-41APT3-T00A0-B1", product["sku"])
        assertEquals("C01-41APT3-T00A0-B1", product["mpn"])
        val offer = product["offers"] as Map<*, *>
        assertEquals("KRW", offer["priceCurrency"])
        assertEquals("5966665", offer["price"])
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name"))
            .bufferedReader()
            .use { it.readText() }
}
