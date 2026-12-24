package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.CampanolaSpecifications
import com.acme.watchindex.application.ingestion.ExtractedPage
import com.acme.watchindex.application.ingestion.WatchPageEvidence
import java.net.URI
import org.jsoup.Jsoup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class WatchPageEvidenceTest {
    @Test
    fun `case diameter excludes movement and ambiguous product reference`() {
        val key = "carl-f-bucherer.official"
        val url = URI("https://www.carl-f-bucherer.com/en/watches/manero-00-10926-08-53-21")
        val document =
            Jsoup.parse(
                "<h1>Manero</h1><p>Ø 41.6mm | 00.10926.08.53.21 </p><p>Movement Diameter 30.60 mm Height 6.30 mm " +
                    "Case Diameter 41.60 mm Height 12.21 mm</p>"
            )
        assertEquals(
            "00.10926.08.53.21",
            WatchPageEvidence.product(document = document, url = url, key = key)?.reference,
        )
        assertEquals(
            listOf("41.60 mm", "12.21 mm"),
            WatchPageEvidence.facts(document = document, key = key).map { it["valueRaw"] },
        )
        document.body().append("<p>| 00.10926.08.93.01 Another model</p>")
        assertNull(WatchPageEvidence.product(document = document, url = url, key = key))
    }

    @Test
    fun `supplement must match both Campanola page and Citizen goods code`() {
        val page =
            ExtractedPage(
                links = emptyList(),
                payload =
                    mapOf(
                        "displayReference" to "NZ0004-57E",
                        "candidateUrl" to "https://campanola.jp/collection/NZ0004-57E.html",
                        "extractionStatus" to "SUCCEEDED",
                    ),
            )
        val url = URI("https://citizen.jp/api/goodsdetailapi.aspx?goods=NZ0004-57E")
        val xml =
            "<list><item><goods>NZ0004-57E</goods><brand_title_kana>CAMPANOLA</brand_title_kana><caliber>Y513</caliber></item></list>"
        val enriched =
            CampanolaSpecifications.enrich(page = page, url = url, body = xml.toByteArray())
        assertEquals(url.toString(), enriched.payload["specificationSourceUrl"])
        val fact = (enriched.payload["specificationEvidence"] as List<*>).single() as Map<*, *>
        assertEquals("Y513", fact["valueRaw"])
        assertThrows(IllegalArgumentException::class.java) {
            CampanolaSpecifications.enrich(
                page = page,
                url = url,
                body = xml.replace(oldValue = "NZ0004-57E", newValue = "NZ0000-58L").toByteArray(),
            )
        }
    }
}
