package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class RogerDubuisCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val detail = collectors.single { it.definition.key == "roger-dubuis.official.detail" }
    private val url =
        URI(
            "https://www.rogerdubuis.com/gb-en/watches/excalibur/lady-of-the-lake/hawthorn-36mm-rddbex1196"
        )

    @Test
    fun `embedded grid feeds all observed product addresses without claiming pagination complete`() {
        val collector = collectors.single { it.definition.key == "roger-dubuis.official" }
        val page =
            collector.extract(
                url = URI("https://www.rogerdubuis.com/gb-en/collections/excalibur"),
                body = fixture(name = "list").toByteArray(),
            )
        assertEquals("2.1.0", collector.definition.version)
        assertEquals(73, page.details.size)
        assertEquals(73, page.details.map { it.url }.toSet().size)
        page.details.forEach { detail.validate(url = URI(it.url), config = emptyMap()) }
        val evidence = page.payload["discoveryEvidence"] as Map<*, *>
        assertEquals(true, evidence["hasLoadMore"])
        assertEquals(false, evidence["coverageVerified"])
    }

    @Test
    fun `embedded product identifies current reference and retains technical narratives and images`() {
        val page = detail.extract(url = url, body = fixture(name = "detail").toByteArray())
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("RDDBEX1196", page.payload["displayReference"])
        val embedded = page.payload["embeddedProduct"] as Map<*, *>
        assertEquals("DBEX1196", embedded["modelReference"])
        assertEquals("RDDBEX1196", embedded["sapReference"])
        val facts = (page.payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        assertTrue(
            facts.any {
                it["labelRaw"] == "Case Back" &&
                    it["valueRaw"].toString().contains(other = "48 hours")
            }
        )
        assertTrue(
            facts.any {
                it["labelRaw"].toString().contains(other = "Automatic caliber") &&
                    it["valueRaw"].toString().contains(other = "183 components")
            }
        )
        assertTrue((page.payload["productImageEvidence"] as List<*>).isNotEmpty())
    }

    @Test
    fun `mismatching embedded product cannot identify current page`() {
        val html =
            fixture(name = "detail").replace(oldValue = "RDDBEX1196", newValue = "RDDBEX9999")
        val page = detail.extract(url = url, body = html.toByteArray())
        assertEquals("MISSING_REQUIRED_FIELDS", page.payload["extractionStatus"])
        assertFalse(page.payload.containsKey(key = "displayReference"))
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(
                value = javaClass.getResourceAsStream("/ingestion/stages/roger-dubuis-$name.html")
            )
            .bufferedReader()
            .use { it.readText() }
}
