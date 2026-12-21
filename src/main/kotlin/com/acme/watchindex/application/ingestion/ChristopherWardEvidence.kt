package com.acme.watchindex.application.ingestion

import java.net.URI
import java.security.MessageDigest
import org.jsoup.nodes.Document
import tools.jackson.databind.ObjectMapper

internal object ChristopherWardListingEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
    ): ExtractedPage {
        val anchors = document.select("a[href]").map { it.attr("href") }
        val more = document.select(".show-more button[data-url]").map { it.attr("data-url") }
        val links = normalize(values = anchors + more, url = url, rule = rule)
        val details = links.filter { isCandidatePath(rule = rule, path = URI(it).path) }
        val continuation = links.filterNot { it in details || it == url.toString() }
        val payload =
            mutableMapOf<String, Any>(
                "parser" to "christopher-ward-html-addresses",
                "links" to continuation,
            )
        val cards = document.select(".product[data-pid]")
        if (cards.isNotEmpty() && document.selectFirst(".grid-footer") != null) {
            val gridUrls =
                normalize(
                        values = cards.select("a[href]").map { it.attr("href") },
                        url = url,
                        rule = rule,
                    )
                    .filter { isCandidatePath(rule = rule, path = URI(it).path) }
            payload["listingCoverage"] =
                coverage(document = document, url = url, gridUrls = gridUrls, more = more)
        }
        return ExtractedPage(
            links = continuation,
            payload = payload,
            details = details.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
        )
    }

    private fun normalize(
        values: List<String>,
        url: URI,
        rule: OfficialSiteRule,
    ): List<String> =
        values
            .mapNotNull {
                normalizeOfficialUrl(
                    rule = rule,
                    allowedHost = URI(rule.startUrl).host,
                    base = url,
                    value = it,
                )
            }
            .distinct()

    private fun coverage(
        document: Document,
        url: URI,
        gridUrls: List<String>,
        more: List<String>,
    ): Map<String, Any?> {
        val footer = document.selectFirst(".grid-footer")
        val size = footer?.attr("data-page-size")?.toDoubleOrNull()?.toInt()?.takeIf { it > 0 }
        val query = query(url = url)
        val nextQuery = more.firstOrNull()?.let { query(url = url.resolve(it)) }.orEmpty()
        val count =
            document.selectFirst("#filter-results-counter")?.attr("data-counter")?.toIntOrNull()
        val offset = query["start"]?.toIntOrNull() ?: 0
        val ids =
            document.select(".product[data-pid]").map { it.attr("data-pid") }.distinct().sorted()
        return mapOf(
            "listingKey" to
                (query["cgid"]
                    ?: nextQuery["cgid"]
                    ?: url.path.substringAfterLast(delimiter = '/')),
            "pageSize" to size,
            "declaredProductCount" to count,
            "declaredPageCount" to
                if (count != null && size != null) (count + size - 1) / size else null,
            "requestedPageNumber" to if (size != null) offset / size + 1 else null,
            "observedPageNumber" to
                footer?.attr("data-page-number")?.toIntOrNull()?.plus(other = 1),
            "gridProductUrls" to gridUrls,
            "canonicalGridProductIds" to ids,
            "pageFingerprint" to
                MessageDigest.getInstance("SHA-256")
                    .digest(ids.joinToString(separator = "\n").toByteArray())
                    .joinToString(separator = "") { "%02x".format(it) },
        )
    }

    private fun query(
        url: URI,
    ): Map<String, String> =
        url.rawQuery
            ?.split('&')
            ?.associate {
                it.substringBefore(delimiter = '=') to
                    it.substringAfter(delimiter = '=', missingDelimiterValue = "")
            }
            .orEmpty()
}

internal object ChristopherWardDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val main = document.select(".product-detail[data-pid]").singleOrNull()
        val sku = main?.select(".product-sku")?.singleOrNull()
        val reference = sku?.text().orEmpty()
        val provenance = mutableMapOf<String, Any>()
        if (reference.isNotBlank() && main?.attr("data-pid") == reference) {
            provenance["displayReference"] = reference
            provenance["displayReferenceLocation"] = sku?.cssSelector().orEmpty()
        }
        provenance["productImageEvidence"] =
            main
                ?.select(".primary-images img[src]")
                .orEmpty()
                .map {
                    mapOf(
                        "url" to it.absUrl("src"),
                        "srcsetRaw" to it.attr("srcset"),
                        "location" to it.cssSelector(),
                    )
                }
                .filter { it["url"].orEmpty().startsWith(prefix = "https://") }
                .distinctBy { it["url"] }
        provenance["featureEvidence"] =
            document
                .select("#product-technical-data .technical-features-list li")
                .filter { it.selectFirst(".product-technical-label") == null }
                .map { mapOf("textRaw" to it.text(), "location" to it.cssSelector()) }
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
            .select("#product-technical-data li")
            .mapNotNull {
                HtmlSpecificationEvidence.fact(
                    label = it.selectFirst(".product-technical-label")?.text().orEmpty(),
                    value = it.selectFirst(".product-technical-value")?.text(),
                    location = it.cssSelector(),
                )
            }
            .distinctBy { it["labelRaw"] to it["valueRaw"] }
}
