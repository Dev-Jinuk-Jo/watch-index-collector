package com.acme.watchindex.application.ingestion

import java.net.URI
import java.security.MessageDigest
import org.jsoup.nodes.Document
import tools.jackson.databind.ObjectMapper

internal object HamiltonListingEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
    ): ExtractedPage {
        val details =
            normalize(
                    values = document.select("a[href]").map { it.attr("href") },
                    url = url,
                    rule = rule,
                )
                .filter {
                    isCandidatePath(rule = rule, path = URI(it).path)
                }
        val next =
            normalize(
                    values =
                        document.select("link[rel=next], .pages-item-next a[role=next]").map {
                            it.attr("href")
                        },
                    url = url,
                    rule = rule,
                )
                .filter { URI(it).path == URI(rule.startUrl).path && it != url.toString() }
        val grid =
            normalize(
                    values =
                        document.select("ol.product-items a.product-item-link[href]").map {
                            it.attr("href")
                        },
                    url = url,
                    rule = rule,
                )
                .filter { isCandidatePath(rule = rule, path = URI(it).path) }
        val payload =
            mutableMapOf<String, Any>("parser" to "hamilton-html-addresses", "links" to next)
        if (grid.isNotEmpty())
            payload["listingCoverage"] = coverage(document = document, url = url, grid = grid)
        return ExtractedPage(
            links = next,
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
        grid: List<String>,
    ): Map<String, Any?> {
        val ids =
            grid
                .map {
                    URI(it)
                        .path
                        .substringAfterLast(delimiter = '/')
                        .substringBefore(delimiter = '-')
                }
                .sorted()
        val toolbar =
            document
                .selectFirst(".toolbar-products[data-mage-init]")
                ?.attr("data-mage-init")
                .orEmpty()
        val size =
            Regex(pattern = "\"limitDefault\"\\s*:\\s*(\\d+)")
                .find(input = toolbar)
                ?.groupValues
                ?.get(index = 1)
                ?.toIntOrNull()
        return mapOf(
            "listingKey" to url.path,
            "pageSize" to size,
            "requestedPageNumber" to
                (url.rawQuery?.substringAfter(delimiter = "p=")?.toIntOrNull() ?: 1),
            "observedPageNumber" to
                document
                    .selectFirst(".pages .item.current strong.page span:last-child")
                    ?.text()
                    ?.toIntOrNull(),
            "gridProductUrls" to grid,
            "canonicalGridProductIds" to ids,
            "pageFingerprint" to
                MessageDigest.getInstance("SHA-256")
                    .digest(ids.joinToString(separator = "\n").toByteArray())
                    .joinToString(separator = "") { "%02x".format(it) },
        )
    }
}

internal object HamiltonDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val facts =
            document
                .select(
                    "#additional .attribute-label, [id='product.attributes.strap'] .attribute-label"
                )
                .mapNotNull {
                    HtmlSpecificationEvidence.fact(
                        label = it.text(),
                        value =
                            it.nextElementSibling()
                                ?.takeIf { sibling -> sibling.hasClass("attribute-value") }
                                ?.text(),
                        location = it.cssSelector(),
                    )
                }
        val reference = facts.singleOrNull { it["labelRaw"] == "Reference" }?.get(key = "valueRaw")
        val title = document.select(".product-info-main h1.page-title").singleOrNull()
        val identity =
            if (
                !reference.isNullOrBlank() &&
                    title != null &&
                    url.path
                        .substringAfterLast(delimiter = '/')
                        .substringBefore(delimiter = '-')
                        .equals(other = reference, ignoreCase = true)
            ) {
                mapOf(
                    "name" to title.text(),
                    "nameLocation" to title.cssSelector(),
                    "reference" to reference,
                    "referenceLocation" to "#additional .attribute-label + .attribute-value",
                )
            } else emptyMap()
        val provenance = mutableMapOf<String, Any>()
        identity["reference"]?.let { provenance["displayReference"] = it }
        identity["referenceLocation"]?.let { provenance["displayReferenceLocation"] = it }
        document.selectFirst(".product.attribute.description")?.let {
            provenance["descriptionEvidence"] =
                mapOf("textRaw" to it.text(), "location" to it.cssSelector())
        }
        document.selectFirst("[id='product.info.caliber.tab'] .caliber-text")?.let {
            provenance["movementDescriptionEvidence"] =
                mapOf("textRaw" to it.text(), "location" to it.cssSelector())
        }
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
