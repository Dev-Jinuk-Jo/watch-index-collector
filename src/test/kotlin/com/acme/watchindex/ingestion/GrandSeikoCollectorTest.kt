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

class GrandSeikoCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val addressCollector = collectors.single { it.definition.key == "grand-seiko.official" }
    private val detailCollector = collectors.single {
        it.definition.key == "grand-seiko.official.detail"
    }
    private val base = "https://www.grand-seiko.com/jp-ja/collections"
    private val detailUrl = URI("$base/sbgd228")

    @Test
    fun `listing keeps primary product cards and official collection links`() {
        val html =
            fixture(name = "grand-seiko-masterpiece.html")
                .replaceFirst(
                    oldValue = "</header>",
                    newValue =
                        """<a class="l-megamenu-collections-card" href="/jp-ja/collections/sbga211">SBGA211</a>
                        <a href="/jp-ja/collections/movement/springdrive/9r01">9R01</a></header>""",
                )
        val page =
            addressCollector.extract(url = URI("$base/masterpiece"), body = html.toByteArray())
        val evidence = page.payload["discoveryEvidence"] as Map<*, *>

        assertEquals("2.1.0", addressCollector.definition.version)
        assertEquals(listOf(element = "$base/all"), page.links)
        assertEquals(
            setOf("sbgd228", "sbgz011", "sbgz003", "sbgd202", "sbgd201")
                .map { "$base/$it" }
                .toSet(),
            page.details.map { it.url }.toSet(),
        )
        assertTrue(page.details.all { it.collectorKey == detailCollector.definition.key })
        assertEquals(5, evidence["observedProductCardLinkCount"])
        assertEquals(false, evidence["coverageVerified"])
        assertEquals(null, evidence["expectedProductCount"])
        assertThrows(IllegalArgumentException::class.java) {
            detailCollector.validate(url = URI("$base/masterpiece"), config = emptyMap())
        }
        detailCollector.validate(url = detailUrl, config = emptyMap())
    }

    @Test
    fun `watchfinder application shell yields no invented products or pages`() {
        val page =
            addressCollector.extract(
                url = URI("$base/all"),
                body = fixture(name = "grand-seiko-watchfinder-shell.html").toByteArray(),
            )
        val evidence = page.payload["discoveryEvidence"] as Map<*, *>

        assertTrue(page.details.isEmpty())
        assertTrue(page.links.isEmpty())
        assertEquals(true, evidence["watchFinderShellPresent"])
        assertEquals(false, evidence["coverageVerified"])
    }

    @Test
    fun `detail uses displayed model code and raw Japanese specifications from the product table`() {
        val html =
            fixture(name = "grand-seiko-detail.html")
                .replaceFirst(
                    oldValue = "</main>",
                    newValue =
                        "<aside><h2>SBGZ011</h2><table><tr><th>ケースサイズ:</th>" +
                            "<td>横 38.5mm</td></tr></table></aside></main>",
                )
        val page = detailCollector.extract(url = detailUrl, body = html.toByteArray())
        val evidence = page.payload["specificationEvidence"] as List<*>
        val fields = evidence.map { it as Map<*, *> }

        assertEquals("2.1.0", detailCollector.definition.version)
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals(detailUrl.toString(), page.payload["candidateUrl"])
        assertEquals("SBGD228", page.payload["displayReference"])
        val presentation = page.payload["productPresentationEvidence"] as List<*>
        assertTrue(presentation.any { (it as Map<*, *>)["textRaw"] == "38,500,000 円（税込）" })
        assertTrue(presentation.any { (it as Map<*, *>)["textRaw"] == "世界限定：8本（うち国内：6本）" })
        val images = page.payload["productImageEvidence"] as List<*>
        assertEquals(
            "https://www.grand-seiko.com/jp-ja/-/media/Images/Product--Image/All/GrandSeiko/" +
                "2026/02/02/21/02/SBGD228/SBGD228.png",
            (images.single() as Map<*, *>)["url"],
        )
        val identity = page.payload["htmlIdentityEvidence"] as Map<*, *>
        assertEquals("SBGD228", identity["name"])
        assertEquals("SBGD228", identity["reference"])
        assertTrue(identity["referenceLocation"].toString().contains(other = "productMain-data"))
        assertEquals(15, fields.size)
        val byLabel = fields.associate { it["labelRaw"] to it["valueRaw"] }
        assertEquals("横 44.5mm 縦 52.0mm 厚さ 14.4mm", byLabel["ケースサイズ:"])
        assertEquals("9R01 Instructions", byLabel["キャリバーNo.:"])
        assertEquals("日常生活用強化防水（10気圧）", byLabel["防水:"])
        assertTrue(byLabel["その他:"].toString().contains(other = "石数 56石"))
        assertTrue(fields.all { it["location"].toString().contains(other = "productSpec-data") })
    }

    @Test
    fun `URL and page title alone cannot confirm a missing or different displayed model code`() {
        val html = fixture(name = "grand-seiko-detail.html")
        for (reference in listOf("", "SBGZ011")) {
            val body =
                html
                    .replaceFirst(
                        oldValue = "<h1 class=\"_title\">SBGD228</h1>",
                        newValue = "<h1 class=\"_title\">$reference</h1>",
                    )
                    .toByteArray()
            val page = detailCollector.extract(url = detailUrl, body = body)
            assertEquals("MISSING_REQUIRED_FIELDS", page.payload["extractionStatus"])
            assertFalse(page.payload.containsKey(key = "displayReference"))
            assertFalse(page.payload.containsKey(key = "htmlIdentityEvidence"))
            assertTrue(addressCollector.extract(url = detailUrl, body = body).details.isEmpty())
        }
        assertEquals(
            detailUrl.toString(),
            addressCollector
                .extract(url = detailUrl, body = html.toByteArray())
                .details
                .single()
                .url,
        )
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name"))
            .bufferedReader()
            .use { it.readText() }
}
