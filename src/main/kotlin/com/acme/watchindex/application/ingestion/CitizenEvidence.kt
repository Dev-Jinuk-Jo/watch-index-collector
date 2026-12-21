package com.acme.watchindex.application.ingestion

import java.net.URI
import java.security.MessageDigest
import org.jsoup.nodes.Document
import tools.jackson.databind.ObjectMapper

internal object CitizenListingEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
    ): ExtractedPage {
        val anchors = document.select("a[href]").map { it.attr("href") }
        val links = normalize(values = anchors, url = url, rule = rule)
        val details = links.filter { isCandidatePath(rule = rule, path = URI(it).path) }
        val continuation = links.filterNot { it in details || it == url.toString() }
        val payload =
            mutableMapOf<String, Any>(
                "parser" to "citizen-html-addresses",
                "links" to continuation,
            )
        val cards = document.select(".block-goods-list-d--items > li")
        if (cards.isNotEmpty() && document.selectFirst(".pager-current") != null) {
            val gridUrls =
                normalize(
                        values = cards.select("a[href]").map { it.attr("href") },
                        url = url,
                        rule = rule,
                    )
                    .filter { isCandidatePath(rule = rule, path = URI(it).path) }
            payload["listingCoverage"] =
                coverage(document = document, url = url, gridUrls = gridUrls)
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
    ): Map<String, Any?> {
        val query = query(url = url)
        val pagination =
            document.select(".pagination a[href]").map { query(url = url.resolve(it.attr("href"))) }
        val size = pagination.mapNotNull { it["ps"]?.toIntOrNull() }.distinct().singleOrNull()
        val count =
            document
                .selectFirst(".pager-count > span")
                ?.text()
                ?.replace(oldValue = ",", newValue = "")
                ?.toIntOrNull()
        val ids =
            gridUrls
                .map { URI(it).path.substringAfterLast(delimiter = "/g/g").trimEnd('/') }
                .sorted()
        return mapOf(
            "listingKey" to url.path,
            "pageSize" to size,
            "declaredProductCount" to count,
            "declaredPageCount" to
                if (count != null && size != null) (count + size - 1) / size else null,
            "requestedPageNumber" to (query["p"]?.toIntOrNull() ?: 1),
            "observedPageNumber" to document.selectFirst(".pager-current")?.text()?.toIntOrNull(),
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

internal object CitizenDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val reference = document.select("#hidden_goods").singleOrNull()?.attr("value")
        val title =
            document.select("main h1.block-goods-name--text").singleOrNull()?.takeIf {
                it.text() == reference
            }
        val identity =
            if (
                title != null &&
                    !reference.isNullOrBlank() &&
                    url.path.endsWith(suffix = "/g$reference/")
            ) {
                mapOf(
                    "name" to title.text(),
                    "nameLocation" to title.cssSelector(),
                    "reference" to reference,
                    "referenceLocation" to "#hidden_goods@value",
                )
            } else emptyMap()
        val provenance = mutableMapOf<String, Any>()
        identity["reference"]?.let { provenance["displayReference"] = it }
        identity["referenceLocation"]?.let { provenance["displayReferenceLocation"] = it }
        provenance["productImageEvidence"] =
            document
                .select("main .js-goods-detail-goods-slider img[src]")
                .map {
                    mapOf(
                        "url" to it.absUrl("src"),
                        "altRaw" to it.attr("alt"),
                        "location" to it.cssSelector(),
                    )
                }
                .distinctBy { it["url"] }
        val facts =
            document
                .select("main .pane-goods-footer--spec-hidden dt")
                .mapNotNull {
                    val value =
                        it.nextElementSibling()?.takeIf { element -> element.tagName() == "dd" }
                    HtmlSpecificationEvidence.fact(
                        label = it.text(),
                        value = value?.text(),
                        location = it.cssSelector(),
                    )
                }
                .distinct()
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = ProductJsonLd.read(document = document, mapper = mapper),
            provenance = provenance,
            specificationEvidenceOverride = facts,
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = identity.isNotEmpty(),
        )
    }
}
