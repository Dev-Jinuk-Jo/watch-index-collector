package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.CollectorRegistry
import java.net.URI
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class StorefrontCollectorTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val registry = CollectorRegistry.standard(mapper = mapper)
    private val samples =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/storefront.json"))
            .use { mapper.readTree(it).toList() }

    @Test
    fun `watch cards lead to the displayed reference and watch specifications`() {
        assertEquals(57, samples.map { it["key"].asString() }.distinct().size)
        for (row in samples) {
            val key = row["key"].asString()
            val source = registry.get(key = key)
            val base = URI(row["listing"].asString())
            val card = row["card"].asString()
            source.validate(url = base, config = emptyMap())
            val section =
                if (row.has("section")) {
                    val entry = row["entry"].asString()
                    val hub = source.extract(url = base, body = (entry + entry).toByteArray())
                    assertTrue(hub.details.isEmpty())
                    assertEquals(row["section"].asString(), hub.links.single())
                    URI(hub.links.single())
                } else base
            source.validate(url = section, config = emptyMap())
            val page = source.extract(url = section, body = (card + card).toByteArray())
            val target = page.details.single()
            assertEquals(row["detail"].asString(), target.url, key)
            assertEquals("$key.detail", target.collectorKey)
            val url = URI(target.url)
            val detail = registry.get(key = target.collectorKey)
            detail.validate(url = url, config = emptyMap())
            val body = row["body"].asString().toByteArray()
            val payload = detail.extract(url = url, body = body).payload
            assertEquals("SUCCEEDED", payload["extractionStatus"], key)
            assertEquals(row["reference"].asString(), payload["displayReference"], key)
            val facts = payload["specificationEvidence"] as List<*>
            assertTrue(facts.any { (it as Map<*, *>)["valueRaw"] == row["fact"].asString() }, key)
            val wrong = URI(target.url.replace(oldValue = url.path, newValue = url.path + "9"))
            val mismatch = detail.extract(url = wrong, body = body).payload
            assertFalse(mismatch.containsKey(key = "displayReference"), key)
            assertFalse(mismatch.containsKey(key = "specificationEvidence"), key)
            assertThrows(IllegalArgumentException::class.java) {
                detail.validate(url = base, config = emptyMap())
            }
            assertThrows(IllegalArgumentException::class.java) {
                source.validate(url = url, config = emptyMap())
            }
        }
    }

    @Test
    fun `a listed Edox address showing a different case reference is inconclusive`() {
        val sample = samples.single { it["key"].asString() == "edox.official" }
        val url = URI(sample["detail"].asString())
        val parser = registry.get(key = "edox.official.detail")
        val mismatch =
            sample["body"]
                .asString()
                .replace(oldValue = "01128-3NOCA-BUIDN", newValue = "01125-CCN-GNO")
        val payload = parser.extract(url = url, body = mismatch.toByteArray()).payload
        assertFalse(payload.containsKey(key = "displayReference"))
        assertFalse(payload.containsKey(key = "specificationEvidence"))
    }

    @Test
    fun `only equivalent repeated canonical links identify a watch`() {
        val sample = samples.single { it["key"].asString() == "tutima.official" }
        val url = URI(sample["detail"].asString())
        val parser = registry.get(key = "tutima.official.detail")
        val body = sample["body"].asString()
        val same = body + """<link rel="canonical" href="$url">"""
        val different = body + """<link rel="canonical" href="${url}other">"""
        assertEquals(
            "6408-02",
            parser.extract(url = url, body = same.toByteArray()).payload["displayReference"],
        )
        assertFalse(
            parser
                .extract(url = url, body = different.toByteArray())
                .payload
                .containsKey(key = "displayReference")
        )
    }

    @Test
    fun `a different selected DOXA variant cannot supply the requested reference`() {
        val row = samples.single { it["key"].asString() == "doxa.official" }
        val detail = registry.get(key = "doxa.official.detail")
        val url = URI(row["detail"].asString() + "9")
        val payload = detail.extract(url = url, body = row["body"].asString().toByteArray()).payload
        assertFalse(payload.containsKey(key = "displayReference"))
    }

    @Test
    fun `offset and zero based pagination advance one step`() {
        for ((key, query) in
            mapOf("certina.official" to "page=1", "chopard.official" to "start=32&sz=32")) {
            val row = samples.single { it["key"].asString() == key }
            val base = row["listing"].asString()
            val source = registry.get(key = key)
            val body = """<link rel="next" href="?$query">""".toByteArray()
            val page = source.extract(url = URI(base), body = body)
            assertEquals("$base?$query", page.links.single())
            assertTrue(source.extract(url = URI(page.links.single()), body = body).links.isEmpty())
        }
    }

    @Test
    fun `next page stays in the collection and excludes accessories and navigation`() {
        val source = registry.get(key = "luminox.official")
        val start = "https://luminox.com/collections/all-watches"
        val body =
            """
            <link rel="next" href="?page=3">
            <a rel="next" href="?page=2"></a>
            <a rel="next" href="?page=1"></a>
            <a rel="next" href="https://mondaine.com/collections/all-watches?page=3"></a>
            <a class="product-item__image-link" href="/products/nav"></a>
            <div class="collection__products">
              <a class="product-item__image-link" href="/products/strap-changing-tool"></a>
              <a class="product-item__image-link" href="https://other.test/products/item"></a>
              <a class="product-item__image-link" href="/products/green-sea-turtle-4"></a>
            </div>
        """
                .toByteArray()
        val result = source.extract(url = URI("$start?page=2"), body = body)
        assertEquals(listOf(element = "$start?page=3"), result.links)
        assertEquals("https://luminox.com/products/green-sea-turtle-4", result.details.single().url)
        assertTrue(source.extract(url = URI(start), body = byteArrayOf()).details.isEmpty())
    }

    @Test
    fun `variants with different offer addresses remain separate`() {
        val row = samples.single { it["key"].asString() == "fortis.official" }
        val listing = registry.get(key = "fortis.official")
        val card = row["card"].asString()
        val second = card.replace(oldValue = "49565644226908", newValue = "49565644292444")
        val page =
            listing.extract(
                url = URI(row["listing"].asString()),
                body = (card + second).toByteArray(),
            )
        assertEquals(2, page.details.size)
        val parser = registry.get(key = page.details.last().collectorKey)
        val payload =
            parser
                .extract(
                    url = URI(page.details.last().url),
                    body = row["body"].asString().toByteArray(),
                )
                .payload
        assertEquals("F4220017", payload["displayReference"])
    }
}
