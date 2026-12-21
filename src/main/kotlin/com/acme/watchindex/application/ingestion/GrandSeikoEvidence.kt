package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal object GrandSeikoListingEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
    ): ExtractedPage {
        val allowedHost = URI(rule.startUrl).host
        val listingUrls =
            document
                .select("a[href], link[rel=next]")
                .mapNotNull {
                    normalizeOfficialUrl(
                        rule = rule,
                        allowedHost = allowedHost,
                        base = url,
                        value = it.attr("href"),
                    )
                }
                .filter {
                    it != url.toString() && !isCandidatePath(rule = rule, path = URI(it).path)
                }
                .distinct()
        val cardUrls =
            document
                .select("main.l-mainContent-wrapper .productCardCarousel a.productCard[href]")
                .mapNotNull {
                    normalizeOfficialUrl(
                        rule = rule,
                        allowedHost = allowedHost,
                        base = url,
                        value = it.attr("href"),
                    )
                }
                .filter { isCandidatePath(rule = rule, path = URI(it).path) }
                .distinct()
        val detailUrls =
            if (isCandidatePath(rule = rule, path = url.path)) {
                listOfNotNull(
                    element =
                        GrandSeikoDetailEvidence.displayedReference(document = document, url = url)
                            ?.let { url.toString() }
                )
            } else cardUrls
        val discoveryEvidence =
            mapOf(
                "observedProductCardLinkCount" to cardUrls.size,
                "observedProductCardUrls" to cardUrls,
                "observedDetailCandidateCount" to detailUrls.size,
                "observedListingUrls" to listingUrls,
                "watchFinderShellPresent" to watchFinderShellPresent(document = document),
                "expectedProductCount" to null,
                "coverageVerified" to false,
            )
        return ExtractedPage(
            links = listingUrls,
            payload =
                mapOf(
                    "parser" to "grand-seiko-html-addresses",
                    "links" to listingUrls,
                    "discoveryEvidence" to discoveryEvidence,
                ),
            details = detailUrls.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
        )
    }

    private fun watchFinderShellPresent(
        document: Document,
    ): Boolean =
        document.selectFirst("main #app") != null &&
            document.selectFirst("script[src^=/vendor/gs/watchfinder/watchfinder.js]") != null
}

internal object GrandSeikoDetailEvidence {
    fun displayedReference(
        document: Document,
        url: URI,
    ): Element? =
        document
            .select("main.l-mainContent-wrapper .productMain > .productMain-data h1._title")
            .singleOrNull()
            ?.takeIf {
                val reference = it.text()
                reference.isNotBlank() &&
                    reference.equals(
                        other = url.path.substringAfterLast(delimiter = '/'),
                        ignoreCase = true,
                    )
            }

    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        products: List<Map<String, Any?>>,
    ): ExtractedPage {
        val referenceElement = displayedReference(document = document, url = url)
        val identity =
            referenceElement
                ?.let {
                    mapOf(
                        "name" to it.text(),
                        "nameLocation" to it.cssSelector(),
                        "reference" to it.text(),
                        "referenceLocation" to it.cssSelector(),
                    )
                }
                .orEmpty()
        val provenance =
            referenceElement
                ?.let {
                    mapOf(
                        "displayReference" to it.text(),
                        "displayReferenceLocation" to it.cssSelector(),
                    )
                }
                .orEmpty()
        val specifications =
            document
                .select(
                    "main.l-mainContent-wrapper .productSpec > .productSpec-data " +
                        "table.gs-product-spec-table-width > tbody > tr"
                )
                .mapNotNull { row ->
                    val label = row.children().singleOrNull { it.tagName() == "th" }
                    val value = row.children().singleOrNull { it.tagName() == "td" }
                    HtmlSpecificationEvidence.fact(
                        label = label?.text().orEmpty(),
                        value = value?.text(),
                        location = row.cssSelector(),
                    )
                }
                .distinct()
                .take(n = 100)
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = products,
            provenance = provenance + presentation(document = document),
            specificationEvidenceOverride = specifications,
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = identity.isNotEmpty(),
        )
    }

    private fun presentation(
        document: Document,
    ): Map<String, Any> {
        val main =
            document.select("main.l-mainContent-wrapper .productMain").singleOrNull()
                ?: return emptyMap()
        val fields =
            main
                .select(
                    ".productMain-data ._price, .productMain-data ._collection, .productMain-data ._label"
                )
                .map { mapOf("textRaw" to it.text(), "location" to it.cssSelector()) }
        val images =
            main
                .select(".productMain-image img[src]")
                .map {
                    mapOf(
                        "url" to it.absUrl("src"),
                        "altRaw" to it.attr("alt"),
                        "location" to it.cssSelector(),
                    )
                }
                .distinctBy { it["url"] }
        return mapOf("productPresentationEvidence" to fields, "productImageEvidence" to images)
    }
}
