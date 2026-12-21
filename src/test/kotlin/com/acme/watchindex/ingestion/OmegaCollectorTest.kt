package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.OfficialSiteCollectors
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class OmegaCollectorTest {
    @Test
    fun `separates catalog links and all distinct official flagship addresses`() {
        val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
        val collectors = OfficialSiteCollectors(mapper = mapper).collectors()
        val listing = collectors.single { it.definition.key == "omega.official" }
        val detail = collectors.single { it.definition.key == "omega.official.detail" }
        val body =
            requireNotNull(value = javaClass.getResourceAsStream("/ingestion/omega-listing.html"))
                .use { it.readBytes() }
        val url = URI("https://www.omegawatches.com/en-us/watches")
        val page = listing.extract(url = url, body = body)
        assertEquals(16, page.links.size)
        assertEquals(23, page.details.size)
        assertEquals(16, page.details.count { "/watch-omega-" in it.url })
        page.details.forEach {
            assertEquals(detail.definition.key, it.collectorKey)
            detail.validate(url = URI(it.url), config = emptyMap())
        }
        assertThrows(IllegalArgumentException::class.java) {
            detail.validate(url = url, config = emptyMap())
        }
    }
}
