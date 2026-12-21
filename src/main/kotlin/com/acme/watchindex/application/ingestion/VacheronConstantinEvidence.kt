package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal object VacheronConstantinListingEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
    ): ExtractedPage {
        val allowedHost = URI(rule.startUrl).host
        val candidates =
            document.select(".vac-product-card a.vac-absolute-link[href]").mapNotNull { anchor ->
                normalizeOfficialUrl(
                    rule = rule,
                    allowedHost = allowedHost,
                    base = url,
                    value = anchor.attr("href"),
                )
            }
        val details =
            candidates.filter { isCandidatePath(rule = rule, path = URI(it).path) }.distinct()
        val links =
            document
                .select("a[href], link[rel=next]")
                .mapNotNull { anchor ->
                    normalizeOfficialUrl(
                        rule = rule,
                        allowedHost = allowedHost,
                        base = url,
                        value = anchor.attr("href"),
                    )
                }
                .filterNot {
                    it == url.toString() || isCandidatePath(rule = rule, path = URI(it).path)
                }
                .distinct()
        return ExtractedPage(
            links = links,
            details = details.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
            payload =
                mapOf(
                    "parser" to "vacheron-constantin-html-addresses",
                    "links" to links,
                    "discoveryEvidence" to
                        mapOf(
                            "observedDetailCandidateCount" to details.size,
                            "coverageVerified" to false,
                        ),
                ),
        )
    }
}

internal object VacheronConstantinDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
    ): ExtractedPage {
        val product =
            document
                .select("main vac-product-page [itemscope][itemtype='http://schema.org/Product']")
                .singleOrNull()
        val identity = identity(document = document, url = url, product = product)
        val provenance =
            mutableMapOf<String, Any>(
                "productImageEvidence" to images(document = document, product = product),
                "productMetadataEvidence" to metadata(product = product),
            )
        identity["reference"]?.let { provenance["displayReference"] = it }
        identity["referenceLocation"]?.let { provenance["displayReferenceLocation"] = it }
        document.selectFirst("main .vac-details-block__reference")?.let {
            provenance["displayReferenceTextRaw"] = it.text()
        }
        document.selectFirst("main vac-product-detail-price[price-on-demand-label]")?.let {
            provenance["priceOnDemandLabelRaw"] = it.attr("price-on-demand-label")
        }
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = emptyList(),
            provenance = provenance,
            specificationEvidenceOverride = specifications(document = document),
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = identity.isNotEmpty(),
        )
    }

    private fun identity(
        document: Document,
        url: URI,
        product: Element?,
    ): Map<String, String> {
        val name = product?.select("meta[itemprop=name]").orEmpty().singleOrNull()
        val sku = product?.select("meta[itemprop=sku]").orEmpty().singleOrNull()
        val canonical = document.select("link[rel=canonical]").singleOrNull()?.absUrl("href")
        if (name == null || sku == null || canonical != url.toString()) return emptyMap()
        val reference = sku.attr("content")
        val referencePath = reference.replace(oldChar = '/', newChar = '-')
        val pathMatches =
            url.path
                .substringAfterLast(delimiter = '/')
                .equals(other = "$referencePath.html", ignoreCase = true)
        return if (reference.isNotBlank() && name.attr("content").isNotBlank() && pathMatches) {
            mapOf(
                "name" to name.attr("content"),
                "nameLocation" to name.cssSelector(),
                "reference" to reference,
                "referenceLocation" to sku.cssSelector(),
            )
        } else emptyMap()
    }

    private fun specifications(
        document: Document,
    ): List<Map<String, String>> =
        document.select("main vac-tab-panel .vac-specification__content").mapNotNull { row ->
            val label = row.selectFirst(".vac-text-gold")
            val value = label?.nextElementSibling()?.text()
            val group = row.closest("vac-tab-panel")?.attr("value").orEmpty()
            HtmlSpecificationEvidence.fact(
                    label = label?.text().orEmpty(),
                    value = value,
                    location = row.cssSelector(),
                )
                ?.plus(pair = "groupRaw" to group)
        }

    private fun metadata(
        product: Element?,
    ): List<Map<String, String>> =
        product
            ?.select(
                "meta[itemprop=brand], meta[itemprop=gtin13], meta[itemprop=description], " +
                    "meta[itemprop=price], meta[itemprop=priceCurrency], meta[itemprop=availability]"
            )
            .orEmpty()
            .map {
                mapOf(
                    "labelRaw" to it.attr("itemprop"),
                    "valueRaw" to it.attr("content"),
                    "location" to it.cssSelector(),
                )
            }

    private fun images(
        document: Document,
        product: Element?,
    ): List<Map<String, String>> {
        val hero =
            product?.selectFirst("meta[itemprop=image]")?.let {
                mapOf("url" to it.attr("content"), "location" to it.cssSelector())
            }
        val gallery =
            document
                .select(
                    "main vac-gallery-slide img[data-src], .vac-details-block__main-image img[data-src]"
                )
                .map {
                    mapOf(
                        "url" to it.absUrl("data-src"),
                        "altRaw" to it.attr("alt"),
                        "location" to it.cssSelector(),
                    )
                }
        return (listOfNotNull(element = hero) + gallery)
            .filter { it.getValue(key = "url").startsWith(prefix = "https://") }
            .distinctBy { it["url"] }
    }
}
