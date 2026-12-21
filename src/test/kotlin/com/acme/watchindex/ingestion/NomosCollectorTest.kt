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

class NomosCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collectors = OfficialSiteCollectors(mapper = mapper).collectors()

    @Test
    fun `family cards discover only observed product URL shapes and retain model navigation`() {
        val collector = collectors.single { it.definition.key == "nomos-glash-tte.official" }
        val page =
            collector.extract(
                url = URI("https://nomos-glashuette.com/en/watches/families/tangente"),
                body = fixture(name = "nomos-family-list.html"),
            )
        val evidence = page.payload["discoveryEvidence"] as Map<*, *>

        assertEquals("2.1.0", collector.definition.version)
        assertEquals(3, page.details.size)
        assertEquals(
            setOf(
                "https://nomos-glashuette.com/en/tangente/tangente-33-noir-152",
                "https://nomos-glashuette.com/en/tangente/tangente-2date-135",
                "https://nomos-glashuette.com/en/minimatik/minimatik-39-date-1250",
            ),
            page.details.map { it.url }.toSet(),
        )
        assertTrue(
            page.links.contains(
                element =
                    "https://nomos-glashuette.com/en/watches/families/tangente/all-tangente-models"
            )
        )
        assertTrue(
            (evidence["observedFamilyAndModelUrls"] as List<*>).contains(
                element = "https://nomos-glashuette.com/en/watches/families/metro"
            )
        )
        assertEquals(3, evidence["observedProductCardLinkCount"])
        assertEquals(3, evidence["observedDetailCandidateCount"])
        assertEquals(false, evidence["coverageVerified"])

        collector.validate(
            url = URI("https://nomos-glashuette.com/en/tangente/tangente-33-noir-152"),
            config = emptyMap(),
        )
        for (url in
            listOf(
                "https://nomos-glashuette.com/en/caliber/duw-4001-duw-4001",
                "https://nomos-glashuette.com/en/store/other-product-152",
                "https://nomos-glashuette.com/en/tangente/tangente-33-noir-152?variant=one",
            )) {
            assertThrows(IllegalArgumentException::class.java) {
                collector.validate(url = URI(url), config = emptyMap())
            }
        }
    }

    @Test
    fun `detail retains display reference and scoped specifications without recommendation data`() {
        val collector = collectors.single { it.definition.key == "nomos-glash-tte.official.detail" }
        val detailUrl = URI("https://nomos-glashuette.com/en/tangente/tangente-33-noir-152")
        val page = collector.extract(url = detailUrl, body = fixture(name = "nomos-detail.html"))
        val evidence = page.payload["specificationEvidence"] as List<*>
        val fields = evidence.map { it as Map<*, *> }

        assertEquals("152", page.payload["displayReference"])
        assertTrue(
            page.payload["displayReferenceLocation"]
                .toString()
                .contains(other = "product-specs__header")
        )
        assertEquals("SUCCEEDED", page.payload["extractionStatus"])
        assertEquals(detailUrl.toString(), page.payload["candidateUrl"])
        assertTrue((page.payload["products"] as List<*>).isEmpty())
        val identityEvidence = page.payload["htmlIdentityEvidence"] as Map<*, *>
        assertEquals("Tangente 33 noir", identityEvidence["name"])
        assertEquals("152", identityEvidence["reference"])
        assertTrue(identityEvidence["referenceLocation"].toString().contains(other = "#specs"))
        assertEquals(
            mapOf(
                "Case" to "stainless steel sapphire crystal glass back",
                "Glass" to "sapphire crystal glass",
                "Winding" to "manual",
                "Dimensions" to "diameter 32.8 mm height 6.6 mm lug-to-lug 42.2 mm",
                "Water resistance" to "5 atm (splash-proof)",
                "Dial" to "galvanized, black",
                "Hands" to "in gold",
                "Strap" to "Vegan velour remborde anthracite lug width 17 mm",
                "Caliber" to "DUW 4001 manual",
                "movement height" to "2.6 mm",
                "diameter" to "10 ½ lines (23.3 mm)",
                "Power reserve" to "up to 53 hours",
                "Jewels" to "17",
            ),
            fields.associate { it["labelRaw"].toString() to it["valueRaw"].toString() },
        )
        assertFalse(fields.any { it["valueRaw"] == "Recommended caliber" })
        assertTrue(
            fields.all {
                it["location"].toString().contains(other = "#specs") ||
                    it["location"].toString().contains(other = "#caliber")
            }
        )

        val missingReference =
            collector.extract(
                url = detailUrl,
                body =
                    fixture(name = "nomos-detail.html")
                        .toString(charset = Charsets.UTF_8)
                        .replaceFirst(
                            oldValue = "<dt>Ref.</dt><dd>152</dd>",
                            newValue = "<dt>Ref.</dt><dd></dd>",
                        )
                        .toByteArray(),
            )
        assertEquals("MISSING_REQUIRED_FIELDS", missingReference.payload["extractionStatus"])
        assertFalse(missingReference.payload.containsKey(key = "htmlIdentityEvidence"))
        assertFalse(missingReference.payload.containsKey(key = "displayReference"))
    }

    private fun fixture(
        name: String,
    ): ByteArray =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name")).use {
            it.readBytes()
        }
}
