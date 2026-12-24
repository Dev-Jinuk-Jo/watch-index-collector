package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.CollectorRegistry
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class ReferenceCatalogTest {
    private val registry =
        CollectorRegistry.standard(
            mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
        )

    @Test
    fun `Rolex prioritizes Air King and skips oversized collections without losing variants`() {
        val source = registry.get(key = "rolex.official")
        val start = "https://www.rolex.com/watches"
        val body =
            """
            <a href="/watches/datejust"></a>
            <a href="/watches/land-dweller"></a>
            <a href="/watches/day-date"></a>
            <a href="/watches/sky-dweller"></a>
            <a href="/watches/air-king"></a>
            <a href="/watches/air-king"></a>
            <a href="/watches/datejust/m126234-0001"></a>
            <a href="https://example.org/watches/air-king"></a>
            <a href="/watches"></a>
            """
                .toByteArray()
        val page = source.extract(url = URI(start), body = body)
        assertEquals(listOf("$start/air-king", "$start/sky-dweller"), page.links)
        assertEquals(page.links, page.payload["links"])
        assertEquals("$start/datejust/m126234-0001", page.details.single().url)
        val empty = source.extract(url = URI(start), body = byteArrayOf())
        assertTrue(empty.links.isEmpty() && empty.details.isEmpty())
    }

    @Test
    fun `Air King links to the exact Rolex variant`() {
        verify(
            brand = "rolex",
            listing = "https://www.rolex.com/watches/air-king",
            code = "m126900-0001",
            count = 1,
            fact = "Approximately 70 hours",
        )
    }

    @Test
    fun `Black Bay links to Tudor products and excludes the configurator`() {
        verify(
            brand = "tudor",
            listing = "https://www.tudorwatch.com/en/watches/black-bay",
            code = "m7941a1acnu-0001",
            count = 11,
            fact = "Waterproof to 200m (660 ft)",
        )
    }

    @Test
    fun `IWC reads embedded grids and matches the specification table reference`() {
        verify(
            brand = "iwc",
            listing = "https://www.iwc.com/ww-en/watches/pilot-watches",
            code = "iw388121",
            count = 84,
            fact = "46 hours",
        )
    }

    @Test
    fun `Blancpain selects the matching variant in a product group`() {
        verify(
            brand = "blancpain",
            listing = "https://www.blancpain.com/en",
            code = "66222s-0000-55b",
            count = 3,
            fact = "100 hrs",
        )
    }

    @Test
    fun `Cartier matches the relative offer and retains multiple watch functions`() {
        verify(
            brand = "cartier",
            listing = "https://www.cartier.com/en-us/watches/collections/",
            code = "CRWSRD0020",
            count = 24,
            fact = "Small seconds sub-dial",
        )
    }

    @Test
    fun `Frederique Constant preserves the store query and checks the canonical product path`() {
        verify(
            brand = "frederique-constant",
            listing = "https://frederiqueconstant.com/?v=dcf0d7d2cd12",
            code = "fc-235br2c6",
            count = 8,
            fact = "FC-235 (Base Ronda 1064)",
        )
    }

    @Test
    fun `Lange keeps the displayed reference separate from the commercial SKU`() {
        val source = registry.get(key = "a-lange-s-hne.official")
        val page =
            source.extract(
                url = URI("https://www.alange-soehne.com/gb-en/timepieces/lange-1"),
                body = fixture(name = "a-lange-listing-cards"),
            )
        val target = page.details.single { it.url.endsWith(suffix = "191-032") }
        val detail = registry.get(key = target.collectorKey)
        val url = URI(target.url)
        detail.validate(url = url, config = emptyMap())
        val body = fixture(name = "a-lange-detail")
        val payload = detail.extract(url = url, body = body).payload
        assertEquals("SUCCEEDED", payload["extractionStatus"])
        assertEquals("191.032", payload["displayReference"])
        val product = (payload["matchedProducts"] as List<*>).single() as Map<*, *>
        assertEquals("LS1914AD", product["sku"])
        val specs = payload["specificationEvidence"] as List<*>
        assertTrue(specs.any { (it as Map<*, *>)["valueRaw"] == "72 hours" })
        val other = page.details.single { it.url.endsWith(suffix = "191-039") }
        val mismatch = detail.extract(url = URI(other.url), body = body)
        assertNotEquals("SUCCEEDED", mismatch.payload["extractionStatus"])
    }

    @Test
    fun `Omega Korea keeps its own listing and Korean technical data`() {
        verify(
            brand = "omega-kr",
            listing = "https://www.omegawatches.co.kr/watches",
            code = "22010382003003",
            count = 24,
            fact = "55시간",
        )
    }

    @Test
    fun `Patek links the watch to its movement facts`() {
        val source = registry.get(key = "patek.catalog")
        val page =
            source.extract(
                url = URI("https://www.patek.com/en/collection/grand-complications"),
                body = fixture(name = "patek-list"),
            )
        val target = page.details.single { it.url.endsWith(suffix = "5327g-001") }
        val detail = registry.get(key = target.collectorKey)
        val url = URI(target.url)
        detail.validate(url = url, config = emptyMap())
        val body = fixture(name = "patek-detail")
        val payload = detail.extract(url = url, body = body).payload
        assertEquals("SUCCEEDED", payload["extractionStatus"])
        val specs = payload["specificationEvidence"] as List<*>
        assertTrue(specs.any { (it as Map<*, *>)["valueRaw"] == "min. 38 hours – max. 48 hours." })
        val other = page.details.single { it.url.endsWith(suffix = "27000m-001") }
        val mismatch = detail.extract(url = URI(other.url), body = body)
        assertNotEquals("SUCCEEDED", mismatch.payload["extractionStatus"])
    }

    private fun verify(
        brand: String,
        listing: String,
        code: String,
        count: Int,
        fact: String,
    ) {
        val source = registry.get(key = "$brand.official")
        val detail = registry.get(key = "$brand.official.detail")
        val base = URI(listing)
        source.validate(url = base, config = emptyMap())
        val page = source.extract(url = base, body = fixture(name = "$brand-list"))
        assertEquals(count, page.details.distinct().size)
        assertEquals(count, page.details.size)
        assertTrue(page.links.isNotEmpty())
        assertTrue(page.links.none { it.contains(other = "configur") })
        page.links.forEach { source.validate(url = URI(it), config = emptyMap()) }
        page.details.forEach {
            assertEquals(detail.definition.key, it.collectorKey)
            detail.validate(url = URI(it.url), config = emptyMap())
        }
        val url =
            URI(
                page.details
                    .single {
                        brand == "iwc" && it.url.contains(other = "/$code-") ||
                            URI(it.url)
                                .path
                                .trimEnd('/')
                                .removeSuffix(suffix = ".html")
                                .endsWith(suffix = code)
                    }
                    .url
            )
        assertThrows(IllegalArgumentException::class.java) {
            source.validate(url = url, config = emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            detail.validate(url = base, config = emptyMap())
        }
        val body = fixture(name = "$brand-detail")
        val payload = detail.extract(url = url, body = body).payload
        assertEquals(base.rawQuery, url.rawQuery)
        assertEquals("SUCCEEDED", payload["extractionStatus"])
        val specs = payload["specificationEvidence"] as List<*>
        assertTrue(specs.any { (it as Map<*, *>)["valueRaw"].toString().contains(other = fact) })
        val wrong = URI(url.toString().replace(oldValue = code, newValue = code + "9"))
        val mismatch = detail.extract(url = wrong, body = body).payload
        assertNotEquals("SUCCEEDED", mismatch["extractionStatus"])
        assertTrue(mismatch["specificationEvidence"] == null)
    }

    private fun fixture(
        name: String,
    ): ByteArray =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name.html")).use {
            it.readBytes()
        }
}
