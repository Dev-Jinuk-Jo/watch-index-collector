package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class JaegerLeCoultreCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
    private val detail = collectors.single {
        it.definition.key == "jaeger-lecoultre.official.detail"
    }
    private val root = "https://www.jaeger-lecoultre.com/us-en/watches"
    private val datePowerReserve =
        URI("$root/master-control/master-control-chronometre-date-power-reserve-q4168120")
    private val perpetualCalendar =
        URI("$root/master-control/master-control-chronometre-perpetual-calendar-q417216j")

    @Test
    fun `cached listing separates seven product addresses from continuation links`() {
        val collector = collectors.single { it.definition.key == "jaeger-lecoultre.official" }
        val page = collector.extract(url = URI(root), body = fixture(path = "captured/19.html"))
        val details = page.details.map { it.url }
        assertEquals(7, details.size)
        assertEquals(7, details.toSet().size)
        assertTrue(datePowerReserve.toString() in details)
        assertTrue(perpetualCalendar.toString() in details)
        assertTrue("$root/all-watches" in page.links)
        assertFalse(root in page.links)
        assertTrue(page.links.intersect(other = details.toSet()).isEmpty())
        page.details.forEach {
            assertEquals(detail.definition.key, it.collectorKey)
            detail.validate(url = URI(it.url), config = emptyMap())
        }
        assertThrows<IllegalArgumentException> {
            detail.validate(url = URI("$root/master-control"), config = emptyMap())
        }
        val evidence = page.payload["discoveryEvidence"] as Map<*, *>
        assertEquals(false, evidence["coverageVerified"])
    }

    @Test
    fun `detail retains the source reference specifications image locations and offer`() {
        val page =
            detail.extract(
                url = datePowerReserve,
                body = fixture(path = "stages/jaeger-lecoultre-q4168120.html"),
            )
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("Q4168120", page.payload["displayReference"])
        assertEquals(
            "script[type=application/ld+json] Product.sku",
            page.payload["displayReferenceLocation"],
        )
        val facts = specifications(payload = page.payload)
        assertEquals("Stainless steel Diameter: 39 mm Thickness: 9.2mm", facts["Case"])
        assertEquals("5 bar", facts["Water resistance"])
        assertEquals("Jaeger-LeCoultre Calibre 738", facts["Calibre"])
        assertEquals("70 hours", facts["Power reserve"])
        assertEquals("Type of material: Stainless steel", facts["Strap"])
        val images = page.payload["productImageEvidence"] as List<*>
        assertEquals(3, images.size)
        assertTrue(images.map { it as Map<*, *> }.all { it["location"].toString().isNotBlank() })
        val product = (page.payload["matchedProducts"] as List<*>).single() as Map<*, *>
        val offer = product["offers"] as Map<*, *>
        assertEquals(17000, offer["price"])
        assertEquals("USD", offer["priceCurrency"])
    }

    @Test
    fun `detail identifies a product without an offer and rejects the same HTML for another URL`() {
        val body = fixture(path = "stages/jaeger-lecoultre-q417216j.html")
        val page = detail.extract(url = perpetualCalendar, body = body)
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals("Q417216J", page.payload["displayReference"])
        assertEquals(
            "Jaeger-LeCoultre Calibre 868",
            specifications(payload = page.payload)["Calibre"],
        )
        val product = (page.payload["matchedProducts"] as List<*>).single() as Map<*, *>
        assertFalse(product.containsKey(key = "offers"))

        val mismatched = detail.extract(url = datePowerReserve, body = body)
        assertEquals("MISSING_REQUIRED_FIELDS", mismatched.payload["extractionStatus"])
        assertFalse(mismatched.payload.containsKey(key = "displayReference"))
        assertTrue((mismatched.payload["matchedProducts"] as List<*>).isEmpty())
    }

    private fun specifications(
        payload: Map<String, Any>,
    ): Map<Any?, Any?> =
        (payload["specificationEvidence"] as List<*>)
            .map { it as Map<*, *> }
            .associate { it["labelRaw"] to it["valueRaw"] }

    private fun fixture(
        path: String,
    ): ByteArray =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/$path")).use {
            it.readBytes()
        }
}
