package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import tools.jackson.databind.ObjectMapper

internal object JaegerLeCoultreListingEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
    ): ExtractedPage {
        val links =
            document
                .select("a[href], link[rel=next][href]")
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
        val (details, continuations) =
            links.partition { isCandidatePath(rule = rule, path = URI(it).path) }
        return ExtractedPage(
            links = continuations,
            details = details.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
            payload =
                mapOf(
                    "parser" to "jaeger-lecoultre-html-addresses",
                    "links" to continuations,
                    "discoveryEvidence" to
                        mapOf(
                            "observedDetailCandidateCount" to details.size,
                            "coverageVerified" to false,
                        ),
                ),
        )
    }
}

internal object JaegerLeCoultreDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val products = ProductJsonLd.read(document = document, mapper = mapper)
        val currentProducts = products.mapNotNull { product ->
            currentReference(product = product, url = url, rule = rule)?.let { product to it }
        }
        val provenance = mutableMapOf<String, Any>("products" to products)
        currentProducts.firstOrNull()?.let { (product, reference) ->
            val location = "script[type=application/ld+json] Product.${reference.first}"
            provenance["displayReference"] = reference.second
            provenance["displayReferenceLocation"] = location
            provenance["evidenceLocation"] = "$location and official product link path"
            provenance["productImageEvidence"] = images(document = document, product = product)
        }
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = currentProducts.map { it.first },
            provenance = provenance,
            specificationEvidenceOverride = specifications(document = document),
        )
    }

    private fun currentReference(
        product: Map<String, Any?>,
        url: URI,
        rule: OfficialSiteRule,
    ): Pair<String, String>? {
        val name = product["name"] as? String
        if (name.isNullOrBlank() || !isCandidatePath(rule = rule, path = url.path)) return null
        val references =
            listOf("sku", "mpn").mapNotNull { key ->
                (product[key] as? String)?.takeIf { it.isNotBlank() }?.let { key to it }
            }
        val pathReference = url.path.substringAfterLast(delimiter = '-')
        val productUrl = product["url"] as? String
        val matchesUrl =
            productUrl.isNullOrBlank() ||
                normalizeOfficialUrl(
                    rule = rule,
                    allowedHost = URI(rule.startUrl).host,
                    base = url,
                    value = productUrl,
                ) == url.toString()
        return references.firstOrNull()?.takeIf {
            matchesUrl &&
                references.all { it.second.equals(other = pathReference, ignoreCase = true) }
        }
    }

    private fun specifications(
        document: Document,
    ): List<Map<String, String>> {
        val movement = document.getElementById("product-accordion-tab-movement")
        val calibre =
            movement?.children()?.firstOrNull {
                it.hasClass("product-page-details__infos_subtitle")
            }
        val calibreFact = calibre?.let {
            HtmlSpecificationEvidence.fact(
                label = "Calibre",
                value = it.text(),
                location = it.cssSelector(),
            )
        }
        val rows =
            document
                .select(
                    ":is(#product-accordion-tab-feature, #product-accordion-tab-movement, " +
                        "#product-accordion-tab-straps-and-buckles) [data-tooltip-key^=ProductPage.specification.]"
                )
                .mapNotNull { label ->
                    val value =
                        label.nextElementSibling()?.takeIf {
                            it.hasClass("product-page-details__infos_text")
                        } ?: return@mapNotNull null
                    HtmlSpecificationEvidence.fact(
                        label = label.select(".product-page-details__infos_subtitle").text(),
                        value = value.text(),
                        location = value.cssSelector(),
                    )
                }
        return listOfNotNull(element = calibreFact) + rows
    }

    private fun images(
        document: Document,
        product: Map<String, Any?>,
    ): List<Map<String, String>> {
        val structured =
            (product["image"] as? List<*> ?: listOf(element = product["image"]))
                .filterIsInstance<String>()
                .map {
                    mapOf(
                        "url" to it,
                        "location" to "script[type=application/ld+json] Product.image",
                    )
                }
        val html =
            document
                .select(
                    ".product-page-details__images img.img-block[src], #product-accordion-tab-movement img[src]"
                )
                .map {
                    mapOf(
                        "url" to it.absUrl("src"),
                        "srcsetRaw" to it.attr("srcset"),
                        "location" to it.cssSelector(),
                    )
                }
        return (html + structured)
            .filter { it.getValue(key = "url").startsWith(prefix = "https://") }
            .distinctBy { it["url"] }
    }
}
