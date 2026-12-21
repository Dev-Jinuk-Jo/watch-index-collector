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

class AudemarsPiguetCollectorTest {
    private val collectors =
        OfficialSiteCollectors(
                mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
            )
            .collectors()
    private val root = "https://www.audemarspiguet.com"
    private val detailUrl = URI("$root/en/watch-collection/royal-oak/26585XT.OO.1220XT.01")

    @Test
    fun `Royal Oak listing discovers the observed official reference link and keeps navigation`() {
        val collector = collectors.single { it.definition.key == "audemars-piguet.official" }
        val page =
            collector.extract(
                url = URI("$root/en/collections/royal-oak-collection"),
                body = fixture(name = "audemars-piguet-list.html"),
            )

        assertEquals("2.1.0", collector.definition.version)
        val detail = page.details.single()
        assertEquals(detailUrl.toString(), detail.url)
        assertEquals("audemars-piguet.official.detail", detail.collectorKey)
        assertEquals(
            listOf("$root/en/watch-collection?collection=COL_017", "$root/en/watch/royal-oak-mini"),
            page.links,
        )
    }

    @Test
    fun `product detail retains original reference, model name, case and calibre facts, and image`() {
        val collector = collectors.single { it.definition.key == "audemars-piguet.official.detail" }
        val listingUrl = URI("$root/en/collections/royal-oak-collection")
        collector.validate(url = detailUrl, config = emptyMap())
        assertThrows(IllegalArgumentException::class.java) {
            collector.validate(url = listingUrl, config = emptyMap())
        }
        val page =
            collector.extract(url = detailUrl, body = fixture(name = "audemars-piguet-detail.html"))

        assertEquals("2.1.0", collector.definition.version)
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals(detailUrl.toString(), page.payload["candidateUrl"])
        assertEquals("Ref. 26585XT.OO.1220XT.01", page.payload["displayReference"])
        val identity = page.payload["htmlIdentityEvidence"] as Map<*, *>
        assertEquals("26585XT.OO.1220XT.01", identity["reference"])
        assertEquals("Royal Oak Perpetual Calendar \"150ᵀᴴ Anniversary\"", identity["name"])
        val facts = (page.payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        assertTrue(facts.any { it["labelRaw"] == "Size" && it["valueRaw"] == "41 mm" })
        assertTrue(facts.any { it["labelRaw"] == "Water Resistance" && it["valueRaw"] == "20 m" })
        assertTrue(facts.any { it["section"] == "Case" && it["valueRaw"] == "9.9 mm" })
        assertTrue(facts.any { it["section"] == "Calibre" && it["valueRaw"] == "4.5 mm" })
        assertTrue(facts.any { it["labelRaw"] == "Power reserve" && it["valueRaw"] == "40 h" })
        val images = page.payload["productImageEvidence"] as List<*>
        assertTrue(
            (images.single() as Map<*, *>)["url"]
                .toString()
                .startsWith(
                    prefix =
                        "https://dynamicmedia.audemarspiguet.com/is/image/audemarspiguet/watch-1144?"
                )
        )
    }

    @Test
    fun `rendered reference conflict leaves product identity unconfirmed`() {
        val collector = collectors.single { it.definition.key == "audemars-piguet.official.detail" }
        val body =
            fixture(name = "audemars-piguet-detail.html")
                .decodeToString()
                .replace(
                    oldValue = "Ref. 26585XT.OO.1220XT.01",
                    newValue = "Ref. 12345XT.OO.1220XT.01",
                )
                .encodeToByteArray()
        val page = collector.extract(url = detailUrl, body = body)

        assertFalse(page.payload.containsKey(key = "htmlIdentityEvidence"))
        assertEquals("MISSING_REQUIRED_FIELDS", page.payload["extractionStatus"])
        assertEquals("Ref. 12345XT.OO.1220XT.01", page.payload["displayReference"])
    }

    private fun fixture(
        name: String,
    ): ByteArray =
        checkNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name")).use {
            it.readBytes()
        }
}
