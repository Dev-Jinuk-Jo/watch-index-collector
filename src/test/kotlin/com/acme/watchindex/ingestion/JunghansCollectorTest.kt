package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import java.net.URI
import org.jsoup.Jsoup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class JunghansCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()

    @Test
    fun `captured collection records visible watch links without claiming a total`() {
        val collector = collectors.single(predicate = { it.definition.key == "junghans.official" })
        val page =
            collector.extract(
                url = URI("https://junghans.de/en/collections"),
                body = fixture(name = "junghans-list.html"),
            )
        val evidence = page.payload["discoveryEvidence"] as Map<*, *>

        assertEquals("2.1.0", collector.definition.version)
        assertEquals(223, evidence["observedWatchLinkCount"])
        assertEquals(213, evidence["observedDetailCandidateCount"])
        assertNull(evidence["expectedProductCount"])
        assertEquals(false, evidence["coverageVerified"])
        assertEquals(213, page.details.size)
        assertEquals(10, page.links.size)
        assertTrue(page.links.contains(element = "https://junghans.de/en/watches/meister"))
        assertTrue(
            page.links.contains(
                element = "https://junghans.de/en/watches/meister/meister-mega-solar"
            )
        )
        assertFalse(page.payload.containsKey(key = "listingCoverage"))
    }

    @Test
    fun `captured product preserves JSON LD, article number, and scoped technical details`() {
        val collector =
            collectors.single(predicate = { it.definition.key == "junghans.official.detail" })
        val html = fixture(name = "junghans-detail.html").toString(charset = Charsets.UTF_8)
        val detailUrl =
            URI(
                "https://junghans.de/en/watches/sport/1972-chronoscope/" +
                    "1972-chronoscope-sports-edition-2026-4"
            )
        val bait =
            """
            <aside class="recommendations">
              <h2>Recommended watch</h2><h3>Article no.: 99/9999.99</h3>
              <div>Technology</div><p>Recommendation only</p>
            </aside>
            """
                .trimIndent()
        val page =
            collector.extract(
                url = detailUrl,
                body = html.replace(oldValue = "</body>", newValue = "$bait</body>").toByteArray(),
            )
        val product = (page.payload["matchedProducts"] as List<*>).single() as Map<*, *>
        val offer = product["offers"] as Map<*, *>
        val evidence =
            (page.payload["specificationEvidence"] as List<*>).map(transform = { it as Map<*, *> })

        assertEquals("2.1.0", collector.definition.version)
        assertEquals("41/4558.00", page.payload["displayReference"])
        val referenceLocation = page.payload["displayReferenceLocation"] as String
        val source = Jsoup.parse(html).select(referenceLocation).single().text()
        assertEquals("Article no.: 41/4558.00", source)
        assertFalse(page.payload.containsKey(key = "modelReferenceRaw"))
        assertEquals("41455800", product["sku"])
        assertEquals("41455800", product["mpn"])
        assertEquals("4000897397227", product["gtin13"])
        assertEquals(4, (product["image"] as List<*>).size)
        assertEquals("EUR", offer["priceCurrency"])
        assertEquals("890.00", offer["price"])
        assertCapturedSpecifications(evidence = evidence)
        assertTrue(
            evidence.all(
                predicate = {
                    it["location"].toString().contains(other = "technische-details")
                }
            )
        )
        assertFalse(evidence.any(predicate = { it["valueRaw"] == "Recommendation only" }))
        assertFalse(evidence.any(predicate = { it["labelRaw"] == "Article no." }))
    }

    private fun assertCapturedSpecifications(
        evidence: List<Map<*, *>>,
    ) {
        assertEquals(7, evidence.size)
        val values = evidence.associate(transform = { it["labelRaw"] to it["valueRaw"] })
        assertEquals(
            setOf("Technology", "Case", "Dial", "Strap", "Function", "Crystal", "Water resistance"),
            values.keys,
        )
        assertEquals("Quartz movement J645.83", values["Technology"])
        assertEquals(
            "Stainless steel Ø 43.3 mm, height 11.3 mm, unidirectional lockable bezel, " +
                "screwed stainless steel case back with edition engraving",
            values["Case"],
        )
        assertEquals(
            "Matt turquoise with black vertical double stripe, historical Junghans lettering, " +
                "black totalisers, black small second with number \"6\", minute track with white " +
                "luminous substance, hour and minute hands with white luminous substance",
            values["Dial"],
        )
        assertEquals(
            "Turquoise leather strap with three circular cut-outs and black lining, white stitching, " +
                "stainless steel buckle, Quick Release function for quick and easy strap replacement",
            values["Strap"],
        )
        assertEquals(
            "Date, small second and 24-hour display, 1/5 stop second, 60-minute counter",
            values["Function"],
        )
        assertEquals("Sapphire Crystal", values["Crystal"])
        assertEquals("up to 10 bar", values["Water resistance"])
    }

    private fun fixture(
        name: String,
    ): ByteArray =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name"))
            .use(
                block = {
                    it.readBytes()
                }
            )
}
