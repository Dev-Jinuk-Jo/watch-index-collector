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

class CredorDetailCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collector =
        OfficialSiteCollectors(mapper = mapper).collectors().single {
            it.definition.key == "credor.official.detail"
        }
    private val url = URI("https://www.credor.com/lineup/detail/?no=GCCR995")

    @Test
    fun `saved Credor detail retains Japanese values model identity price and images`() {
        val bait = "<aside><dl><dt>FAKE</dt><dd>Recommended watch</dd></dl></aside>"
        val page = collector.extract(url = url, body = (fixture() + bait).toByteArray())
        assertEquals("2.1.0", collector.definition.version)
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("GCCR995", page.payload["displayReference"])
        val facts = (page.payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        assertEquals(14, facts.size)
        val values = facts.associate { it["labelRaw"] to it["valueRaw"] }
        assertEquals("CR01", values["キャリバーNo"])
        assertEquals("日常生活用強化防水（10気圧）", values["防水"])
        assertTrue(values["その他の仕様"].toString().contains(other = "最大巻上持続時間約45時間"))
        assertFalse(values.containsKey(key = "FAKE"))
        assertEquals(5, (page.payload["productImageEvidence"] as List<*>).size)
        assertEquals(3, (page.payload["descriptionEvidence"] as List<*>).size)
        val price = (page.payload["priceEvidence"] as List<*>).single() as Map<*, *>
        assertEquals("1,980,000円（税込）", price["textRaw"])
    }

    @Test
    fun `query alone cannot supply missing or conflicting product identity`() {
        val wrong = URI("https://www.credor.com/lineup/detail/?no=GCCR997")
        val conflicting = collector.extract(url = wrong, body = fixture().toByteArray())
        assertEquals("MISSING_REQUIRED_FIELDS", conflicting.payload["extractionStatus"])
        assertFalse(conflicting.payload.containsKey(key = "displayReference"))
        val missing = fixture().replace(oldValue = "<h1>GCCR995</h1>", newValue = "")
        val page = collector.extract(url = url, body = missing.toByteArray())
        assertEquals("MISSING_REQUIRED_FIELDS", page.payload["extractionStatus"])
        assertFalse(page.payload.containsKey(key = "displayReference"))
    }

    @Test
    fun `detail accepts only observed reference URL shape`() {
        collector.validate(url = url, config = emptyMap())
        for (invalid in
            listOf("https://www.credor.com/lineup/all/", "https://www.credor.com/lineup/detail/")) {
            assertThrows(IllegalArgumentException::class.java) {
                collector.validate(url = URI(invalid), config = emptyMap())
            }
        }
    }

    private fun fixture(): String =
        requireNotNull(
                value = javaClass.getResourceAsStream("/ingestion/stages/credor-detail.html")
            )
            .bufferedReader()
            .use { it.readText() }
}
