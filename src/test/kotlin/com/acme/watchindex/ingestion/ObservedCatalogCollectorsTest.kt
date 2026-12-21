package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class ObservedCatalogCollectorsTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val go = "glash-tte-original.official"
    private val hublot = "hublot.official"
    private val goRoot = URI("https://www.glashuette-original.com/en/watches")
    private val hublotRoot = URI("https://www.hublot.com/en-int/watches")
    private val goDetail =
        goRoot
            .resolve("/en/watches/senator/")
            .resolve("senator-excellence-panorama-date-moon-phase-1-36-24-06-02-61")
    private val hublotDetail =
        URI(
            "https://www.hublot.com/en-int/watches/big-bang/big-bang-original-unico-titanium-ceramic-43-mm"
        )

    @Test
    fun `Glashutte Original preserves observed 26 and separately declared catalog total 145`() {
        val source = collectors.single { it.definition.key == go }
        val detail = collectors.single { it.definition.key == "$go.detail" }
        val page = source.extract(url = goRoot, body = fixture(name = "glashutte-original-list"))

        assertEquals(26, page.details.size)
        assertTrue(page.details.any { it.url == goDetail.toString() })
        assertTrue(page.details.all { it.collectorKey == detail.definition.key })
        page.details.forEach { detail.validate(url = URI(it.url), config = emptyMap()) }
        val evidence = page.payload["discoveryEvidence"] as Map<*, *>
        assertEquals(26, evidence["observedDetailCandidateCount"])
        assertEquals(26, evidence["declaredPageProductCount"])
        assertEquals(145, evidence["declaredProductCount"])
        assertEquals(true, evidence["hasLoadMore"])
        assertEquals(false, evidence["coverageVerified"])
    }

    @Test
    fun `Hublot records all observed detail tiles without catalog completion`() {
        val source = collectors.single { it.definition.key == hublot }
        val detail = collectors.single { it.definition.key == "$hublot.detail" }
        val page = source.extract(url = hublotRoot, body = fixture(name = "hublot-list"))

        assertEquals(13, page.details.size)
        assertTrue(page.details.any { it.url == hublotDetail.toString() })
        page.details.forEach { detail.validate(url = URI(it.url), config = emptyMap()) }
        assertEquals(false, (page.payload["discoveryEvidence"] as Map<*, *>)["coverageVerified"])
    }

    @Test
    fun `Glashutte Original detail matches explicit JSON-LD and keeps definition-list facts`() {
        val detail = collectors.single { it.definition.key == "$go.detail" }
        val page =
            detail.extract(url = goDetail, body = fixture(name = "glashutte-original-detail"))

        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        val products = (page.payload["matchedProducts"] as List<*>).filterIsInstance<Map<*, *>>()
        assertEquals("1-36-24-06-02-61", products.single()["sku"])
        val facts = (page.payload["specificationEvidence"] as List<*>).filterIsInstance<Map<*, *>>()
        assertTrue(facts.any { it["labelRaw"] == "Power reserve:" && it["valueRaw"] == "100 h" })
    }

    @Test
    fun `Hublot detail preserves canonical reference grouped raw specs and structured price`() {
        val detail = collectors.single { it.definition.key == "$hublot.detail" }
        val page = detail.extract(url = hublotDetail, body = fixture(name = "hublot-detail"))

        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("431.NM.1370.RX", page.payload["displayReference"])
        val facts = (page.payload["specificationEvidence"] as List<*>).filterIsInstance<Map<*, *>>()
        assertEquals(11, facts.size)
        assertTrue(
            facts.any {
                it["groupRaw"] == "movement" &&
                    it["labelRaw"] == "power reserve" &&
                    it["valueRaw"] == "Approx. 72 Hours"
            }
        )
        val products = (page.payload["products"] as List<*>).filterIsInstance<Map<*, *>>()
        val offer = products.single()["offers"] as Map<*, *>
        assertEquals("31200000", offer["price"])
        assertEquals("KRW", offer["priceCurrency"])

        val other = hublotRoot.resolve("/en-int/watches/big-bang/another-watch")
        val mismatch = detail.extract(url = other, body = fixture(name = "hublot-detail"))
        assertEquals("MISSING_REQUIRED_FIELDS", mismatch.payload["extractionStatus"])
        assertFalse(mismatch.payload.containsKey(key = "displayReference"))
    }

    private fun fixture(
        name: String,
    ): ByteArray =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name.html")).use {
            it.readAllBytes()
        }
}
