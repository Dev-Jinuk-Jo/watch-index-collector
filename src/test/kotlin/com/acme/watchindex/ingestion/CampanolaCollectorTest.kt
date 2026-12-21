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

class CampanolaCollectorTest {
    private val collectors =
        OfficialSiteCollectors(
                mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
            )
            .collectors()
    private val root = "https://campanola.jp"
    private val listingUrl = URI("$root/collection/mechanical-collection/")
    private val detailUrl = URI("$root/collection/NZ0004-57E.html")

    @Test
    fun `listing discovers same site detail addresses and retains card text`() {
        val collector = collectors.single { it.definition.key == "campanola.official" }
        val page = collector.extract(url = listingUrl, body = fixture(name = "campanola-list.html"))

        assertEquals(
            listOf(detailUrl.toString(), "$root/collection/NZ0000-58L.html"),
            page.details.map { it.url },
        )
        assertTrue(page.details.all { it.collectorKey == "campanola.official.detail" })
        assertEquals(listOf(element = "$root/collection/small-second-mechanical/"), page.links)
        val card = (page.payload["productCardEvidence"] as List<*>).single() as Map<*, *>
        assertTrue(card["textRaw"].toString().contains(other = "CAL.Y513"))
        assertTrue(card["nameRaw"].toString().contains(other = "星響"))
    }

    @Test
    fun `detail preserves Japanese feature copy and image evidence when runtime specs are absent`() {
        val collector = collectors.single { it.definition.key == "campanola.official.detail" }
        collector.validate(url = detailUrl, config = emptyMap())
        assertThrows(IllegalArgumentException::class.java) {
            collector.validate(url = listingUrl, config = emptyMap())
        }
        val page =
            collector.extract(url = detailUrl, body = fixture(name = "campanola-detail.html"))

        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals(detailUrl.toString(), page.payload["candidateUrl"])
        assertEquals("NZ0004-57E", page.payload["displayReference"])
        assertEquals("RUNTIME_SPECIFICATION_UNAVAILABLE", page.payload["specificationCoverage"])
        assertFalse(page.payload.containsKey(key = "specificationEvidence"))
        val features = (page.payload["featureEvidence"] as List<*>).map { it as Map<*, *> }
        assertEquals(3, features.size)
        assertTrue(features.any { it["headingRaw"] == "漆塗り文字板" })
        val images = (page.payload["productImageEvidence"] as List<*>).map { it as Map<*, *> }
        assertEquals(3, images.size)
        assertEquals(
            "$root/cms/campanola/images/collection/NZ0004-57E/images.png",
            images.first()["url"],
        )
    }

    private fun fixture(
        name: String,
    ): ByteArray =
        checkNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name")).use {
            it.readBytes()
        }
}
