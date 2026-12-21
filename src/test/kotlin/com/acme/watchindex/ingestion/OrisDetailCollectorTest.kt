package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import java.net.URI
import org.jsoup.Jsoup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class OrisDetailCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collector =
        OfficialSiteCollectors(mapper = mapper).collectors().single {
            it.definition.key == "oris.official.detail"
        }
    private val url =
        URI("https://www.oris.ch/en-US/product/watch/aquis/aquis-date/01-733-7789-4121-Set")
    private val html =
        requireNotNull(value = javaClass.getResource("/ingestion/stages/oris-detail.html"))
            .readText()

    @Test
    fun `captured Oris product preserves identity and scoped HTML evidence`() {
        val page =
            collector.extract(url = url, body = withRecommendation(html = html).toByteArray())
        val payload = page.payload
        val identity = payload["htmlIdentityEvidence"] as Map<*, *>
        val document = Jsoup.parse(html)

        assertEquals("SUCCEEDED", payload["extractionStatus"])
        assertEquals("Oris Social Club Edition II", identity["name"])
        assertEquals("01 733 7789 4121-Set", identity["reference"])
        assertEquals("01 733 7789 4121-Set", payload["displayReference"])
        assertEquals(url.toString(), identity["canonicalUrlRaw"])
        assertEquals(identity["reference"], identity["retailerItemIdRaw"])
        assertEquals(
            identity["reference"],
            document.select(identity["referenceLocation"] as String).single().text(),
        )
        assertEquals(emptyList<Any>(), payload["products"])
        assertEquals(emptyList<Any>(), payload["matchedProducts"])
        assertFalse(payload.containsKey(key = "modelReferenceRaw"))
        assertSpecifications(payload = payload)
        assertImagesAndPrice(payload = payload)
    }

    @Test
    fun `unrelated recommendations cannot confirm missing or conflicting identity`() {
        val missingReference =
            html.replace(
                oldValue = "<dd data-v-61db984f>01 733 7789 4121-Set</dd>",
                newValue = "<dd data-v-61db984f></dd>",
            )
        val mismatchedRetailerId =
            html.replace(
                oldValue = "content=\"01 733 7789 4121-Set\"",
                newValue = "content=\"01 733 7789 4122-Set\"",
            )
        val mismatchedCanonical =
            html.replace(
                oldValue = "href=\"$url\"",
                newValue = "href=\"$url-other\"",
            )
        for (source in listOf(missingReference, mismatchedRetailerId, mismatchedCanonical)) {
            val payload =
                collector
                    .extract(
                        url = url,
                        body = withRecommendation(html = source).toByteArray(),
                    )
                    .payload

            assertEquals("MISSING_REQUIRED_FIELDS", payload["extractionStatus"])
            assertFalse(payload.containsKey(key = "htmlIdentityEvidence"))
            assertEquals(emptyList<Any>(), payload["matchedProducts"])
        }
    }

    private fun assertSpecifications(
        payload: Map<String, Any?>,
    ) {
        val evidence = (payload["specificationEvidence"] as List<*>).filterIsInstance<Map<*, *>>()
        val values =
            evidence.groupBy(keySelector = { it["labelRaw"] }, valueTransform = { it["valueRaw"] })
        assertTrue(values["Size"].orEmpty().contains(element = "43.50 mm"))
        assertEquals(listOf(element = "30 bar"), values["Water Resistance"])
        assertEquals(listOf(element = "23 mm"), values["Interhorn Width"])
        assertEquals(listOf(element = "41 hrs"), values["Power reserve"])
        assertEquals(listOf(element = "733-1"), values["Caliber"])
        assertEquals(listOf(element = "Automatic winding"), values["Winding"])
        assertEquals(listOf(element = "Grey"), values["Dial"])
        assertEquals(listOf(element = "Textile"), values["Strap"])
        assertEquals(listOf(element = "2 years"), values["Warranty"])
        assertFalse(evidence.any { it["valueRaw"] == "Recommendation only" })
        assertTrue(evidence.all { it["interpretation"] == "UNCONFIRMED" })
    }

    private fun assertImagesAndPrice(
        payload: Map<String, Any?>,
    ) {
        val images = (payload["productImageEvidence"] as List<*>).filterIsInstance<Map<*, *>>()
        val price = (payload["priceEvidence"] as List<*>).single() as Map<*, *>
        assertEquals(
            "https://image.oris.ch/data/37853_0173377894121-Set_horizontale_ds.png",
            images.first()["url"],
        )
        assertTrue(
            images.any { it["altRaw"] == "01 733 7789 4121-Set - Oris Social Club Edition II" }
        )
        assertFalse(images.any { it["url"] == "https://www.oris.ch/recommendation.jpg" })
        assertEquals("USD", price["currencyRaw"])
        assertEquals("2600.00", price["priceRaw"])
        assertEquals("USD2,600.00", price["textRaw"])
    }

    private fun withRecommendation(
        html: String,
    ): String =
        html.replace(
            oldValue = "</div></div>\n</body>",
            newValue =
                """
                <aside class="recommendations">
                  <h1 class="pdp-stage-title">Recommended watch</h1>
                  <div class="stage-details">
                    <dl><dt>Reference</dt><dd>01 733 7789 4121-Set</dd>
                    <dt>Material</dt><dd>Recommendation only</dd></dl>
                  </div>
                  <div class="stage-price">USD9,999.00</div>
                  <div class="stage-slider"><img src="https://www.oris.ch/recommendation.jpg"></div>
                </aside></div></div>
                </body>
                """
                    .trimIndent(),
        )
}
