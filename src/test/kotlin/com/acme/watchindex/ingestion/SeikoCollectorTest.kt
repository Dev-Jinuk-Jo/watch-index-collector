package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class SeikoCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val detail = collectors.single { it.definition.key == "seiko.official.detail" }
    private val listing = collectors.single { it.definition.key == "seiko.official" }
    private val url = URI("https://www.seikowatches.com/jp-ja/products/prospex/sbdc197")

    @Test
    fun `category cards feed details and retain observed lineup continuation`() {
        val page =
            listing.extract(
                url = URI("https://www.seikowatches.com/jp-ja/products/prospex"),
                body = fixture(name = "list").toByteArray(),
            )
        assertEquals("2.1.0", listing.definition.version)
        assertEquals(10, page.details.size)
        assertTrue(
            page.links.contains(
                element = "https://www.seikowatches.com/jp-ja/products/prospex/lineup"
            )
        )
        assertFalse(page.details.any { it.url.endsWith(suffix = "/lineup") })
    }

    @Test
    fun `static lineup supplies every observed product card`() {
        val page =
            listing.extract(
                url = URI("https://www.seikowatches.com/jp-ja/products/prospex/lineup"),
                body = fixture(name = "lineup").toByteArray(),
            )
        assertEquals(63, page.details.size)
        page.details.forEach { detail.validate(url = URI(it.url), config = emptyMap()) }
        assertEquals(false, (page.payload["discoveryEvidence"] as Map<*, *>)["coverageVerified"])
    }

    @Test
    fun `detail preserves Japanese specifications price and all product images`() {
        val page = detail.extract(url = url, body = fixture(name = "detail").toByteArray())
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("SBDC197", page.payload["displayReference"])
        val facts = (page.payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        assertEquals(18, facts.size)
        val values = facts.associate { it["labelRaw"] to it["valueRaw"] }
        assertEquals("6R55", values["キャリバーNo"])
        assertEquals("300m空気潜水用防水", values["防水"])
        assertTrue(values["ケースサイズ"].toString().contains(other = "46.4 mm"))
        assertTrue(values["その他特徴"].toString().contains(other = "スクリューバック"))
        assertEquals(8, (page.payload["productImageEvidence"] as List<*>).size)
        assertTrue(
            (page.payload["productPresentationEvidence"] as List<*>).any {
                (it as Map<*, *>)["textRaw"] == "181,500 円（税込）"
            }
        )
    }

    @Test
    fun `related product reference cannot replace missing primary title`() {
        val html =
            fixture(name = "detail")
                .replace(
                    oldValue = "<h1 class=\"_title\">SBDC197</h1>",
                    newValue = "<h1 class=\"_title\"></h1>",
                )
        val page = detail.extract(url = url, body = html.toByteArray())
        assertEquals("MISSING_REQUIRED_FIELDS", page.payload["extractionStatus"])
        assertFalse(page.payload.containsKey(key = "displayReference"))
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/seiko-$name.html"))
            .bufferedReader()
            .use { it.readText() }
}
