package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import tools.jackson.databind.ObjectMapper

internal object BreitlingListingEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
    ): ExtractedPage {
        val links =
            document
                .select("a[href], link[rel=next]")
                .mapNotNull {
                    normalizeOfficialUrl(
                        rule = rule,
                        allowedHost = URI(rule.startUrl).host,
                        base = url,
                        value = it.attr("href"),
                    )
                }
                .filter { it != url.toString() }
                .distinct()
        val details = links.filter { isCandidatePath(rule = rule, path = URI(it).path) }
        val continuation = links.filterNot { it in details }
        return ExtractedPage(
            links = continuation,
            details = details.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
            payload =
                mapOf(
                    "parser" to "breitling-html-addresses",
                    "links" to continuation,
                    "discoveryEvidence" to
                        mapOf(
                            "observedDetailCandidateCount" to details.size,
                            "observedDetailUrls" to details,
                            "coverageVerified" to false,
                        ),
                ),
        )
    }
}

internal object BreitlingDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val sku = document.select("main [data-test-id=ProductDetailSku]").singleOrNull()
        val reference = sku?.text().orEmpty()
        val provenance = mutableMapOf<String, Any>()
        if (reference.isNotBlank() && url.path.trimEnd('/').endsWith(suffix = "/$reference")) {
            provenance["displayReference"] = reference
            provenance["displayReferenceLocation"] = sku?.cssSelector().orEmpty()
        }
        val variant = variant(document = document, mapper = mapper)
        if (variant?.get(key = "sku") == reference && reference.isNotBlank()) {
            provenance["embeddedVariantEvidence"] = variant
        }
        provenance["productImageEvidence"] = images(document = document)
        provenance["modelStoryEvidence"] =
            document.select("main [data-test-id=ModelStoryContent]").map {
                mapOf(
                    "textRaw" to it.text(),
                    "htmlRaw" to it.html(),
                    "location" to it.cssSelector(),
                )
            }
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = ProductJsonLd.read(document = document, mapper = mapper),
            provenance = provenance,
            specificationEvidenceOverride = specifications(document = document),
        )
    }

    private fun specifications(
        document: Document,
    ): List<Map<String, String>> =
        document
            .select("main [data-test-id=TechnicalDataSection] [data-test-id^=NameValueWrapper-]")
            .mapNotNull {
                HtmlSpecificationEvidence.fact(
                    label = it.select("[data-test-id^=Name-]").text(),
                    value = it.select("[data-test-id^=Value-]").text(),
                    location = it.cssSelector(),
                )
            }
            .distinctBy { it["labelRaw"] to it["valueRaw"] }

    private fun images(
        document: Document,
    ): List<Map<String, String>> =
        document
            .select("main [data-test-id=ProductDetailSection] img[data-test-id=ProductCardImage]")
            .map {
                mapOf(
                    "url" to it.absUrl("src"),
                    "srcsetRaw" to it.attr("srcset"),
                    "altRaw" to it.attr("alt"),
                    "location" to it.cssSelector(),
                )
            }
            .distinctBy { it["url"] }

    private fun variant(
        document: Document,
        mapper: ObjectMapper,
    ): Map<*, *>? {
        val data = document.selectFirst("script#__NEXT_DATA__")?.data() ?: return null
        val root = runCatching { mapper.readValue(data, Map::class.java) }.getOrNull()
        val props = root?.get(key = "props") as? Map<*, *>
        val page = props?.get(key = "pageProps") as? Map<*, *>
        return page?.get(key = "productVariant") as? Map<*, *>
    }
}
