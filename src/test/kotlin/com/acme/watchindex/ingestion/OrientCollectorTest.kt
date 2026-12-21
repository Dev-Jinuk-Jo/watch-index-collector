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

class OrientCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val orientUrl =
        URI(
            "https://orient-watch.com/en/orient/collection/classic/classic-and-simple-style-38/RA-AC0M14L/"
        )
    private val starUrl =
        URI(
            "https://orient-watch.com/en/orientstar/collection/contemporary/mechanical-moon-phase/RE-AY0005A/"
        )
    private val nextQuery =
        "rt_bn_products_list_chip_def_skip=&rt_bn_products_list_expensive_def_skip=" +
            "&rt_bn_products_list_release_def_skip=&rt_bn_products_list_def_skip=12"

    @Test
    fun `search results retain unique product links and follow the observed default next page`() {
        assertSearch(brand = "orient", section = "orient", addressCount = 27, resultCount = "317")
        assertSearch(
            brand = "orient-star",
            section = "orientstar",
            addressCount = 26,
            resultCount = "125",
        )
    }

    private fun assertSearch(
        brand: String,
        section: String,
        addressCount: Int,
        resultCount: String,
    ) {
        val listing = collectors.single { it.definition.key == "$brand.official" }
        val detail = collectors.single { it.definition.key == "$brand.official.detail" }
        val url = URI("https://orient-watch.com/en/$section/search/")
        val html = fixture(name = "$brand-list.html")
        val page = listing.extract(url = url, body = html.toByteArray())
        assertEquals("2.1.0", listing.definition.version)
        assertEquals("2.1.0", detail.definition.version)
        assertEquals(addressCount, page.details.size)
        assertEquals(addressCount, page.details.map { it.url }.distinct().size)
        page.details.forEach {
            assertEquals(detail.definition.key, it.collectorKey)
            detail.validate(url = URI(it.url), config = emptyMap())
        }
        val next = URI(page.links.single())
        assertEquals("$url?$nextQuery", next.toString())
        listing.validate(url = next, config = emptyMap())
        assertTrue(listing.extract(url = next, body = html.toByteArray()).links.isEmpty())
        val counts = page.payload["discoveryEvidence"] as Map<*, *>
        assertEquals(resultCount, counts["reportedResultCountRaw"])
        assertEquals(false, counts["coverageVerified"])
    }

    @Test
    fun `listing keeps official detail links outside product cards`() {
        val listing = collectors.single { it.definition.key == "orient.official" }
        val search = URI("https://orient-watch.com/en/orient/search/")
        val html =
            """<main>
                <aside><a href="$orientUrl">Featured watch</a></aside>
                <aside><a href="$starUrl">Other brand</a></aside>
                <a href="$orientUrl" class="rt_product_detail_href">Duplicate link</a>
                </main>
            """
        val page = listing.extract(url = search, body = html.toByteArray())
        assertEquals(orientUrl.toString(), page.details.single().url)
    }

    @Test
    fun `listing rejects arbitrary queries and details reject pagination and other brands`() {
        val listing = collectors.single { it.definition.key == "orient.official" }
        val detail = collectors.single { it.definition.key == "orient.official.detail" }
        val search = "https://orient-watch.com/en/orient/search/"
        assertThrows(IllegalArgumentException::class.java) {
            listing.validate(url = URI("$search?$nextQuery&redirect=other"), config = emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            listing.validate(url = URI("$orientUrl?$nextQuery"), config = emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            detail.validate(url = starUrl, config = emptyMap())
        }
    }

    @Test
    fun `detail tables retain source references specifications and gallery images`() {
        assertDetail(
            brand = "orient",
            url = orientUrl,
            rows = 29,
            caliber = "F6724",
            width = "38.4 mm",
        )
        assertDetail(
            brand = "orient-star",
            url = starUrl,
            rows = 30,
            caliber = "F7M63",
            width = "41.0 mm",
        )
    }

    private fun assertDetail(
        brand: String,
        url: URI,
        rows: Int,
        caliber: String,
        width: String,
    ) {
        val detail = collectors.single { it.definition.key == "$brand.official.detail" }
        val page =
            detail.extract(url = url, body = fixture(name = "$brand-detail.html").toByteArray())
        val payload = page.payload
        val reference = url.path.trimEnd('/').substringAfterLast(delimiter = '/')
        assertEquals("SUCCEEDED", payload["extractionStatus"])
        assertEquals(reference, payload["displayReference"])
        val evidence = (payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        assertEquals(rows, evidence.size)
        val values = evidence.associate { it["labelRaw"] to it["valueRaw"] }
        assertEquals(caliber, values["Calibre Code"])
        assertEquals(width, values["Case Size (Width)"])
        assertFalse(values.containsKey(key = "Power Reserve (Quartz)"))
        val images = (payload["productImageEvidence"] as List<*>).map { it as Map<*, *> }
        assertTrue(images.isNotEmpty())
        assertEquals(images.size, images.map { it["url"] }.distinct().size)
        assertTrue(images.all { it["urlRaw"].toString().contains(other = reference) })
    }

    @Test
    fun `mismatching detail heading cannot borrow identity from recommendations or unscoped JSON LD`() {
        val detail = collectors.single { it.definition.key == "orient-star.official.detail" }
        val html =
            fixture(name = "orient-star-detail.html")
                .replace(oldValue = ">RE-AY0005A</h1>", newValue = ">RE-AY9999Z</h1>") +
                """<aside><h1>RE-AY0005A</h1></aside>
                    <script type="application/ld+json">
                    {"@type":"Product","name":"Recommended watch","sku":"RE-AY0005A"}
                    </script>
                """
        val payload = detail.extract(url = starUrl, body = html.toByteArray()).payload
        assertEquals("MISSING_REQUIRED_FIELDS", payload["extractionStatus"])
        assertFalse(payload.containsKey(key = "displayReference"))
        assertTrue((payload["matchedProducts"] as List<*>).isEmpty())
        assertEquals(1, (payload["products"] as List<*>).size)
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name"))
            .bufferedReader()
            .use { it.readText() }
}
