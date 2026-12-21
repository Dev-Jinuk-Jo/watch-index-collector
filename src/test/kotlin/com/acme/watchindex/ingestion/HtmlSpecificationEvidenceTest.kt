package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.HtmlSpecificationEvidence
import org.jsoup.Jsoup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HtmlSpecificationEvidenceTest {
    @Test
    fun `단위와 원문 라벨을 변환하지 않고 위치와 함께 보존한다`() {
        val document =
            Jsoup.parse(
                "<dl><dt>Diameter</dt><dd>38 mm</dd><dt>Unknown</dt></dl>" +
                    "<table><tr><th>防水</th><td>10気圧</td></tr></table>"
            )
        val facts = HtmlSpecificationEvidence.extract(document = document)
        assertEquals(listOf("38 mm", "10気圧"), facts.map { it["valueRaw"] })
        assertTrue(
            facts.all { it["interpretation"] == "UNCONFIRMED" && !it["location"].isNullOrBlank() }
        )
    }
}
