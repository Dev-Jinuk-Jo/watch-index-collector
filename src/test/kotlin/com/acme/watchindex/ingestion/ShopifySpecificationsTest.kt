package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.CollectorRegistry
import com.acme.watchindex.application.ingestion.ShopifySpecifications
import java.io.File
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.HexFormat
import org.jsoup.Jsoup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import tools.jackson.module.kotlin.KotlinModule

class ShopifySpecificationsTest {
    private val url = URI("https://matheytissot.com/products/nestar-d714abu")
    private val canonical = """<link rel="canonical" href="$url">"""

    @Test
    fun `Mathey Tissot uses labelled features without guessing from titles`() {
        val html =
            canonical +
                """
            <ul class="features">
              <li><span>Movement Type:</span> Quartz</li>
              <li><span>Case Diameter:</span> 28 mm</li>
              <li><span>Water Resistance:</span> 5 ATM</li>
              <li><span>Lug to lug:</span> 7 mm</li>
              <li><span>Lug to lug:</span> 22 mm</li>
            </ul>
        """
        val facts =
            ShopifySpecifications.read(
                document = Jsoup.parse(html),
                url = url,
                key = "mathey-tissot.official",
            )
        assertEquals(
            mapOf("movement" to "quartz", "case_diameter" to "28", "water_resistance" to "5"),
            facts.associate { it.field to it.value },
        )
        assertEquals("atm", facts.single { it.field == "water_resistance" }.unit)
        assertTrue(facts.all { it.location.isNotBlank() })
    }

    @Test
    fun `only unambiguous specifications from matching products are retained`() {
        val html =
            canonical +
                """
            <table class="product-specifications"><tr><th>Case size</th><td>43 mm</td></tr></table>
            <div class="product__description">
              <dl><dt>Movement</dt><dd>Automatic</dd></dl>
              <p>Movement: Quartz</p>
              <p>Power reserve: 42 hours</p>
            </div>
            <footer><div class="product-specs"><p>Case size: 20 mm</p></div></footer>
            <product-recommendations><div class="product__description"><p>Water resistance: 5 ATM</p></div></product-recommendations>
        """
        val document = Jsoup.parse(html)
        val facts = ShopifySpecifications.read(document = document, url = url, key = null)
        assertEquals(
            mapOf("case_size" to "43", "power_reserve" to "42"),
            facts.associate { it.field to it.value },
        )
        assertTrue(
            ShopifySpecifications.read(document = document, url = URI("$url-x"), key = null)
                .isEmpty()
        )
    }

    @Test
    fun `localized rows and units from table headings preserve the original evidence`() {
        val html =
            canonical +
                """
            <table><tr><td>Case size (mm)</td><td>38.7</td></tr></table>
            <dl><div class="ogs__row"><dt>방수</dt><dd>3 ATM, 30m / 100ft</dd></div></dl>
            <div class="disclosure__content"><p><strong>Mouvement :</strong> Mécanique automatique.</p></div>
            <p>Case thickness: 9,5 mm<br>Lug width: 19 mm</p>
        """
        val facts =
            ShopifySpecifications.read(
                    document = Jsoup.parse(html),
                    url = url,
                    key = "bell-and-ross.official",
                )
                .associateBy { it.field }
        assertEquals("38.7", facts["case_size"]?.value)
        assertEquals("mm", facts["case_size"]?.unit)
        assertEquals("방수: 3 ATM, 30m / 100ft", facts["water_resistance"]?.evidence)
        assertEquals("automatic", facts["movement"]?.value)
        assertEquals("9.5", facts["case_thickness"]?.value)
        assertEquals("19", facts["lug_width"]?.value)
    }

    @Test
    fun `meca quartz remains distinct from quartz`() {
        val html =
            canonical +
                """<div class="product__description"><p>Movement: Hybrid meca-quartz chronograph</p></div>"""
        val facts = ShopifySpecifications.read(document = Jsoup.parse(html), url = url, key = null)
        assertEquals("meca-quartz", facts.single().value)
    }

    @Test
    fun `registered detail collectors use raw table evidence only after identity verification`() {
        val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
        val collector =
            CollectorRegistry.standard(mapper = mapper).get(key = "mathey-tissot.official.detail")
        val identity =
            """<script type="application/ld+json">{"@type":"Product","name":"Nestar","url":"$url","sku":"D714ABU"}</script>"""
        val table =
            """<table class="product-specifications"><tr><th>Case diameter</th><td>28 mm</td></tr></table>"""
        val page = collector.extract(url = url, body = (canonical + identity + table).toByteArray())
        val fact = (page.payload["specificationEvidence"] as List<*>).single() as Map<*, *>
        assertEquals("Case diameter", fact["labelRaw"])
        assertEquals("28 mm", fact["valueRaw"])
        assertEquals("UNCONFIRMED", fact["interpretation"])
        val noIdentity = collector.extract(url = url, body = (canonical + table).toByteArray())
        assertTrue("specificationEvidence" !in noIdentity.payload)
    }

    @Test
    fun `replay saved Shopify product pages`() {
        val root = File(".run/coverage-detail")
        assumeTrue(root.isDirectory)
        val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
        val keys =
            requireNotNull(value = javaClass.getResourceAsStream("/ingestion/official-sites.json"))
                .use { source ->
                    mapper.readTree(source).associate {
                        URI(it["startUrl"].asString()).host to it["key"].asString()
                    }
                }
        val target = File(".run/coverage-html.jsonl")
        val pending = File.createTempFile("coverage-html-", ".jsonl", target.parentFile)
        pending.deleteOnExit()
        pending.bufferedWriter().use { output ->
            root
                .walkTopDown()
                .filter { it.name == "response.json" }
                .forEach { path ->
                    val metadata = mapper.readTree(path)
                    val body = File(path.parentFile, "body.bin")
                    if (metadata["status"].asInt() == 200 && body.isFile) {
                        val address = URI(metadata["url"].asString())
                        val host = path.parentFile.parentFile.name
                        val slug = path.parentFile.name
                        val original = "https://$host/products/$slug"
                        if (
                            address.host.removePrefix(prefix = "www.") !=
                                host.removePrefix(prefix = "www.") ||
                                !address.rawPath.endsWith(suffix = "/products/$slug")
                        )
                            return@forEach
                        val bytes = body.readBytes()
                        val hash =
                            HexFormat.of()
                                .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
                        val page = Jsoup.parse(bytes.inputStream(), null, address.toString())
                        ShopifySpecifications.read(
                                document = page,
                                url = address,
                                key = keys[host],
                            )
                            .forEach {
                                val record = mapper.valueToTree<ObjectNode>(it.copy(url = original))
                                record.put("bodySha256", hash)
                                output.appendLine(value = mapper.writeValueAsString(record))
                            }
                    }
                }
        }
        Files.move(
            pending.toPath(),
            target.toPath(),
            StandardCopyOption.REPLACE_EXISTING,
            StandardCopyOption.ATOMIC_MOVE,
        )
    }
}
