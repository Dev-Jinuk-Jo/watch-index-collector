package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class RichardMilleCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val listing = collectors.single { it.definition.key == "richard-mille.official" }
    private val detail = collectors.single { it.definition.key == "richard-mille.official.detail" }
    private val tourbillonUrl =
        URI("https://www.richardmille.com/collections/rm-75-01-flying-tourbillon-sapphire")

    @Test
    fun `saved official list feeds separate detail tasks`() {
        val page =
            listing.extract(
                url = URI("https://www.richardmille.com/collections"),
                body = fixture(name = "richard-mille-list.html").toByteArray(),
            )
        assertEquals("2.1.0", listing.definition.version)
        assertEquals(33, page.details.size)
        assertTrue(page.details.any { it.url == tourbillonUrl.toString() })
        assertTrue(page.details.any { it.url.endsWith(suffix = "/rm-hj-02") })
        assertEquals(page.details.size, page.details.map { it.url }.toSet().size)
        page.details.forEach { detail.validate(url = URI(it.url), config = emptyMap()) }
    }

    @Test
    fun `HTML identifies model and retains technical sections including malformed nested paragraphs`() {
        val page =
            detail.extract(
                url = tourbillonUrl,
                body = fixture(name = "richard-mille-7501.html").toByteArray(),
            )
        assertEquals("2.1.0", detail.definition.version)
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("RM 75-01", page.payload["displayReference"])
        val facts = (page.payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        val values = facts.associate { it["labelRaw"] to it["valueRaw"].toString() }
        assertEquals("Around 65 hours (± 10%).", values["POWER RESERVE"])
        assertTrue(
            values
                .getValue(key = "CALIBRE RM75-01")
                .contains(other = "Manual winding flying tourbillon")
        )
        assertTrue(
            values.getValue(key = "MOVEMENT CHARACTERISTICS").contains(other = "29.71 x 20.78 mm")
        )
        assertTrue(values.getValue(key = "MOVEMENT CHARACTERISTICS").contains(other = "21,600 vph"))
        assertTrue(values.getValue(key = "CRYSTAL").contains(other = "Thickness: 2.30 mm"))
        assertTrue(values.getValue(key = "CASE").contains(other = "sapphire"))
        assertTrue((page.payload["productImageEvidence"] as List<*>).isNotEmpty())
        assertTrue((page.payload["descriptionEvidence"] as List<*>).isNotEmpty())
        assertTrue((page.payload["products"] as List<*>).isEmpty())
    }

    @Test
    fun `high jewellery detail remains eligible and preserves displayed model punctuation`() {
        val page =
            detail.extract(
                url = URI("https://www.richardmille.com/collections/rm-hj-02"),
                body = fixture(name = "richard-mille-hj02.html").toByteArray(),
            )
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("RM HJ-02", page.payload["displayReference"])
        val facts = (page.payload["specificationEvidence"] as List<*>).map { it as Map<*, *> }
        val values = facts.associate { it["labelRaw"] to it["valueRaw"].toString() }
        assertEquals("Around 50 hours (± 10%)", values["POWER RESERVE"])
        assertTrue(
            values
                .getValue(key = "IN-HOUSE CALIBRE CRMT2")
                .contains(other = "Skeletonised automatic winding tourbillon")
        )
        assertTrue(values.getValue(key = "CASE").contains(other = "1,399"))
    }

    @Test
    fun `missing or conflicting primary identity is not supplied from URL or recommendation`() {
        val original = fixture(name = "richard-mille-7501.html")
        for (reference in listOf("", "RM 99-99")) {
            val body =
                original.replace(oldValue = ">RM 75-01</h1>", newValue = ">$reference</h1>") +
                    "<aside><h1 class='hero__title'>RM 75-01</h1></aside>"
            val page = detail.extract(url = tourbillonUrl, body = body.toByteArray())
            assertEquals("MISSING_REQUIRED_FIELDS", page.payload["extractionStatus"])
            assertFalse(page.payload.containsKey(key = "displayReference"))
        }
    }

    @Test
    fun `model without internal hyphen is accepted when observed heading matches the URL`() {
        val body =
            fixture(name = "richard-mille-7501.html")
                .replace(
                    oldValue = ">RM 75-01</h1>",
                    newValue = ">RM 032</h1>",
                )
        val page =
            detail.extract(
                url = URI("https://www.richardmille.com/collections/rm-032"),
                body = body.toByteArray(),
            )
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("RM 032", page.payload["displayReference"])
    }

    private fun fixture(
        name: String,
    ): String =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name"))
            .bufferedReader()
            .use { it.readText() }
}
