package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class PiagetCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val detail = collectors.single { it.definition.key == "piaget.official.detail" }
    private val url =
        URI(
            "https://www.piaget.com/ww-en/watches/sixtie/rose-gold-turquoise-jewelry-watch-g0a50305"
        )

    @Test
    fun `embedded grid supplies product URLs without claiming complete pagination`() {
        val collector = collectors.single { it.definition.key == "piaget.official" }
        val page =
            collector.extract(
                url = URI("https://www.piaget.com/ww-en/watches/all-watches"),
                body = fixture(name = "piaget-list.html").toByteArray(),
            )
        assertEquals("2.1.0", collector.definition.version)
        assertEquals(112, page.details.size)
        assertEquals(page.details.size, page.details.map { it.url }.toSet().size)
        page.details.forEach { detail.validate(url = URI(it.url), config = emptyMap()) }
        val evidence = page.payload["discoveryEvidence"] as Map<*, *>
        assertEquals(true, evidence["hasLoadMore"])
        assertEquals(false, evidence["coverageVerified"])
    }

    @Test
    fun `technical description identifies the product and preserves complete characteristics`() {
        val page =
            detail.extract(url = url, body = fixture(name = "piaget-detail.html").toByteArray())
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("G0A50305", page.payload["displayReference"])
        assertEquals("Sixtie watch", (page.payload["htmlIdentityEvidence"] as Map<*, *>)["name"])
        val facts = (page.payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        assertEquals(12, facts.size)
        val values = facts.associate { it["labelRaw"] to it["valueRaw"] }
        assertEquals("Rose gold", values["Metal"])
        assertEquals("6.5 mm", values["CASE THICKNESS"])
        assertEquals("5 bar", values["Waterproofness"])
        val prices = page.payload["priceEvidence"] as List<*>
        assertEquals("Price available upon request", (prices.single() as Map<*, *>)["textRaw"])
        assertTrue((page.payload["productImageEvidence"] as List<*>).isNotEmpty())
    }

    @Test
    fun `missing or mismatching reference is not replaced by a recommendation`() {
        for (reference in listOf("Watch", "Watch G0A99999")) {
            val html =
                fixture(name = "piaget-detail.html")
                    .replace(oldValue = "Watch G0A50305", newValue = reference)
                    .replace(
                        oldValue = "</main>",
                        newValue = "<aside>Watch G0A50305</aside></main>",
                    )
            val page = detail.extract(url = url, body = html.toByteArray())
            assertEquals("MISSING_REQUIRED_FIELDS", page.payload["extractionStatus"])
            assertFalse(page.payload.containsKey(key = "displayReference"))
        }
    }

    @Test
    fun `embedded JSON is retained as data only for the current product`() {
        val json =
            mapper.writeValueAsString(
                mapOf("url" to url.toString(), "modelReference" to "G0A50305", "inStock" to false)
            )
        val html = fixture(name = "piaget-detail.html") + "<script>new Product($json);</script>"
        val page = detail.extract(url = url, body = html.toByteArray())
        assertEquals(false, (page.payload["embeddedProduct"] as Map<*, *>)["inStock"])
        assertTrue((page.payload["products"] as List<*>).isEmpty())
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name"))
            .bufferedReader()
            .use { it.readText() }
}
