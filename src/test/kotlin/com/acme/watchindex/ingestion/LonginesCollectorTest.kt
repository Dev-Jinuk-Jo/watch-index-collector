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

class LonginesCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val listing = collectors.single { it.definition.key == "longines.official" }
    private val detail = collectors.single { it.definition.key == "longines.official.detail" }

    @Test
    fun `captured catalog retains cards and advances only to its observed next address`() {
        val first =
            listing.extract(url = URI(CATALOG), body = fixture(name = "longines-list-1.html"))
        assertEquals("2.1.0", listing.definition.version)
        assertEquals(24, first.details.size)
        assertTrue(first.details.any { it.url == PRODUCT })
        assertEquals("$CATALOG?page=2", first.links.single())
        first.details.forEach {
            assertEquals(detail.definition.key, it.collectorKey)
            detail.validate(url = URI(it.url), config = emptyMap())
        }
        val coverage = first.payload["listingCoverage"] as Map<*, *>
        assertEquals(809, coverage["declaredProductCount"])
        assertEquals(1, coverage["observedPageNumber"])
        assertEquals(24, coverage["pageSize"])
        assertTrue("L2.950.4.69.2" in (coverage["canonicalGridProductIds"] as List<*>))
        val evidence = first.payload["discoveryEvidence"] as Map<*, *>
        val products = evidence["products"] as List<*>
        assertEquals(24, products.size)
        assertTrue(products.any { (it as Map<*, *>)["sku"] == "L2.950.4.69.2" })

        val second =
            listing.extract(
                url = URI(first.links.single()),
                body = fixture(name = "longines-list-2.html"),
            )
        assertEquals("$CATALOG?page=3", second.links.single())
        assertEquals(24, second.details.size)
        assertEquals(48, (first.details + second.details).map { it.url }.toSet().size)
        assertEquals(2, (second.payload["listingCoverage"] as Map<*, *>)["observedPageNumber"])

        val repeated =
            listing.extract(
                url = URI("$CATALOG?page=2"),
                body = fixture(name = "longines-list-1.html"),
            )
        assertTrue(repeated.links.isEmpty())
    }

    @Test
    fun `any official product slug can feed discovery independently of the grid`() {
        val accessory = "https://www.longines.com/en-us/p/blue-strap"
        val html =
            """<aside>
              <a href="$accessory">Accessory</a>
              <a href="https://www.longines.com/en-gb/p/foreign">Foreign</a>
              <a href="https://other.example/en-us/p/external">External</a>
              <a href="$accessory?page=2">Unobserved product query</a>
              <a href="$CATALOG?page=2">Unscoped paging</a>
            </aside>"""
        val page = listing.extract(url = URI(CATALOG), body = html.toByteArray())
        assertEquals(accessory, page.details.single().url)
        assertTrue(page.links.isEmpty())
    }

    @Test
    fun `detail and listing use distinct routes and allow only catalog page queries`() {
        listing.validate(url = URI("$CATALOG?page=2"), config = emptyMap())
        assertThrows(IllegalArgumentException::class.java) {
            listing.validate(url = URI("$CATALOG?page=2&sort=price"), config = emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            listing.validate(url = URI(PRODUCT), config = emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            detail.validate(url = URI("$CATALOG?page=2"), config = emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            detail.validate(url = URI("$PRODUCT?page=2"), config = emptyMap())
        }
    }

    @Test
    fun `captured detail retains dotted reference descriptions prices images and manufacturer specs`() {
        val payload =
            detail
                .extract(url = URI(PRODUCT), body = fixture(name = "longines-detail.html"))
                .payload
        assertEquals("2.1.0", detail.definition.version)
        assertEquals("SUCCEEDED", payload["extractionStatus"])
        assertEquals("L2.950.4.69.2", payload["displayReference"])
        val products = payload["matchedProducts"] as List<*>
        val product = products.single() as Map<*, *>
        assertEquals("L2.950.4.69.2", product["sku"])
        assertEquals(3100, (product["offers"] as Map<*, *>)["price"])
        assertTrue(product["image"] is Map<*, *>)
        assertTrue(product["description"].toString().contains(other = "72 hours"))
        val specs = (payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        val rawSpecs = specs.associate { it["codeRaw"] to it["valueRaw"] }
        assertEquals("L888.5", rawSpecs["mvt_fct_calibre_name"])
        assertEquals("Water-resistant to 3 bar", rawSpecs["case_water_resistance"])
        assertEquals(6, (payload["productImageEvidence"] as List<*>).size)
    }

    @Test
    fun `a different canonical detail cannot reuse JSON LD or an apparent image reference`() {
        val body =
            fixture(name = "longines-detail.html")
                .decodeToString()
                .replace(
                    oldValue = "rel=\"canonical\" href=\"$PRODUCT\"",
                    newValue = "rel=\"canonical\" href=\"$PRODUCT-other\"",
                )
        val payload = detail.extract(url = URI(PRODUCT), body = body.toByteArray()).payload

        assertEquals("MISSING_REQUIRED_FIELDS", payload["extractionStatus"])
        assertFalse(payload.containsKey(key = "displayReference"))
        assertFalse(payload.containsKey(key = "specificationEvidence"))
        assertFalse(payload.containsKey(key = "productImageEvidence"))
        assertEquals(emptyList<Any>(), payload["matchedProducts"])
    }

    private fun fixture(
        name: String,
    ): ByteArray =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name")).use {
            it.readBytes()
        }

    private companion object {
        const val CATALOG = "https://www.longines.com/en-us/watches"
        const val PRODUCT =
            "https://www.longines.com/en-us/p/watch-the-longines-master-collection-l2-950-4-69-2"
    }
}
