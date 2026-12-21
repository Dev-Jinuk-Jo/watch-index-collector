package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.IngestionRules
import com.acme.watchindex.application.ingestion.PatekCatalogCollector
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PatekCatalogCollectorTest {
    private val collector = PatekCatalogCollector()

    @Test
    fun `옵션 기본값과 상한을 검증하고 임의 옵션을 거절한다`() {
        val url = URI("https://www.patek.com/en/collection")
        assertEquals(
            mapOf(pair = "maxPages" to 25),
            collector.validate(url = url, config = emptyMap()),
        )
        for (config in
            listOf(
                mapOf(pair = "maxPages" to 0),
                mapOf(pair = "maxPages" to 201),
                mapOf(pair = "maxPages" to 2.5),
                mapOf(pair = "command" to "x"),
            )) {
            assertThrows(IllegalArgumentException::class.java) {
                collector.validate(url = url, config = config)
            }
        }
    }

    @Test
    fun `공식 컬렉션 밖의 URL과 우회 주소는 거절한다`() {
        for (url in
            listOf(
                "http://www.patek.com/en/collection",
                "https://127.0.0.1/en/collection",
                "https://www.patek.com.evil.test/en/collection",
                "https://user@www.patek.com/en/collection",
                "https://www.patek.com/en/preview",
                "https://www.patek.com/en/collection?url=x",
            )) {
            assertThrows(IllegalArgumentException::class.java) {
                collector.validate(url = URI(url), config = emptyMap())
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            IngestionRules.url(value = "https://example.com/#fragment")
        }
    }

    @Test
    fun `주소 수집기는 중복과 외부 링크를 제거하고 제품 값을 추정하지 않는다`() {
        val url = URI("https://www.patek.com/en/collection/nautilus/5811-1g-001")
        val html =
            """<html><head><title>Nautilus &amp; watch</title></head><body>
            <a href="/en/collection/nautilus/all-watches">all</a>
            <a href="/en/collection/nautilus/all-watches">same</a>
            <a href="https://other.test/en/collection">other</a>
            <a href="/en/collection/movements">movement</a></body></html>"""
        val result = collector.extract(url = url, body = html.toByteArray())
        assertEquals(
            listOf(
                "https://www.patek.com/en/collection/nautilus/all-watches",
                "https://www.patek.com/en/collection/movements",
            ),
            result.links,
        )
        assertFalse(result.payload.containsKey(key = "pageCode"))
        assertEquals("Nautilus & watch", result.payload["title"])
        assertFalse(result.payload.containsKey(key = "manufacturerReference"))
    }
}
