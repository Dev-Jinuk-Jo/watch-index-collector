package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.CollectorKind
import com.acme.watchindex.application.ingestion.OfficialDetailCollector
import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import com.acme.watchindex.application.ingestion.OfficialSiteRule
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class OfficialSiteCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val collector =
        OfficialDetailCollector(
            rule =
                OfficialSiteRule(
                    key = "sample.official",
                    name = "Sample",
                    startUrl = "https://example.com/watches",
                    pathPrefixes = listOf(element = "/watches"),
                ),
            mapper = mapper,
        )

    @Test
    fun `동일 출처 허용 경로만 탐색하고 JSON LD 제품의 원문 속성을 보존한다`() {
        val html =
            """<title>Watch</title><a href="/watches/one">one</a><a href="/watches/one#details">same</a>
            <a href="https://evil.test/watches">other</a><a href="/account">account</a>
            <a href="/watches?q=all">unapproved query</a>
            <script type="application/ld+json">{"@graph":[{"@type":"Product","name":"One","url":"https://example.com/watches/one","sku":"RAW-1","additionalProperty":[{"name":"Diameter","value":"38 mm"}]}]}</script>"""
        val result =
            collector.extract(
                url = URI("https://example.com/watches/one"),
                body = html.toByteArray(),
            )
        assertTrue(result.links.isEmpty())
        assertEquals("https://example.com/watches/one", result.payload["candidateUrl"])
        val product = (result.payload["products"] as List<*>).single() as Map<*, *>
        assertEquals("RAW-1", product["sku"])
        assertFalse(result.payload.containsKey(key = "manufacturerReference"))
        assertTrue(product.containsKey(key = "additionalProperty"))
    }

    @Test
    fun `목록 URL이나 페이지 코드를 제품 레퍼런스로 추정하지 않는다`() {
        val result =
            collector.extract(
                url = URI("https://example.com/watches/1234"),
                body = "<title>1234</title>".toByteArray(),
            )
        assertFalse(result.payload.containsKey(key = "candidateUrl"))
        assertFalse(result.payload.containsKey(key = "manufacturerReference"))
        for (url in
            listOf(
                "http://example.com/watches",
                "https://example.com.evil.test/watches",
                "https://user@example.com/watches",
                "https://example.com/watches/%2e%2e/admin",
            )) {
            assertThrows(IllegalArgumentException::class.java) {
                collector.validate(url = URI(url), config = emptyMap())
            }
        }
    }

    @Test
    fun `브랜드별 경로 정의가 중복되지 않고 외부 요청 없이 저장 HTML을 재생한다`() {
        val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
        assertEquals(232, collectors.size)
        assertEquals(232, collectors.map { it.definition.key }.toSet().size)
        val manifest =
            mapper.readTree(
                requireNotNull(
                    value = javaClass.getResourceAsStream("/ingestion/captured/manifest.json")
                )
            )
        var covered = 0
        for (row in manifest) {
            val url = URI(row.get("url").asString())
            val selected =
                collectors.firstOrNull {
                    it.definition.kind == CollectorKind.DETAIL_ADDRESSES &&
                        runCatching { it.validate(url = url, config = emptyMap()) }.isSuccess
                } ?: continue
            val bytes =
                requireNotNull(
                        value =
                            javaClass.getResourceAsStream(
                                "/ingestion/captured/${row.get("fixture").asString()}"
                            )
                    )
                    .use { it.readBytes() }
            val result = selected.extract(url = url, body = bytes)
            result.links.forEach { selected.validate(url = URI(it), config = emptyMap()) }
            if (result.links.isNotEmpty() || result.details.isNotEmpty()) covered++
        }
        assertTrue(covered == manifest.size() - 1, "파텍을 제외한 모든 저장 HTML에서 탐색 링크를 추출해야 합니다: $covered")
    }
}
