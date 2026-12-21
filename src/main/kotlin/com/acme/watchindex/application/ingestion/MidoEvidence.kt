package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import tools.jackson.databind.ObjectMapper

internal object MidoListingEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
    ): ExtractedPage {
        val cards = document.select("main .products-grid a.product-item-link[href]")
        val details =
            document
                .select("a[href]")
                .mapNotNull { midoLink(element = it, base = url, rule = rule) }
                .filter { isCandidatePath(rule = rule, path = URI(it).path) }
                .distinct()
        val currentPage = pageNumber(url = url)
        val next =
            document
                .selectFirst("main nav.pages .pager__item--next:not(.-hide) a[href]")
                ?.let { midoLink(element = it, base = url, rule = rule) }
                ?.takeIf {
                    val candidate = URI(it)
                    candidate.path == url.path && pageNumber(url = candidate) > currentPage
                }
        val links = listOfNotNull(element = next)
        return ExtractedPage(
            links = links,
            details = details.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
            payload =
                mapOf(
                    "parser" to "mido-html-addresses",
                    "links" to links,
                    "discoveryEvidence" to
                        mapOf(
                            "observedCardCount" to cards.size,
                            "observedDetailCandidateCount" to details.size,
                            "hasNextPageLink" to (next != null),
                            "coverageVerified" to false,
                        ),
                ),
        )
    }

    private fun pageNumber(
        url: URI,
    ): Int = url.rawQuery?.removePrefix(prefix = "p=")?.toIntOrNull() ?: 1
}

internal object MidoDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val product = document.select("main .page-product").singleOrNull()
        val identity = identity(product = product, document = document, url = url, rule = rule)
        val products = ProductJsonLd.read(document = document, mapper = mapper)
        val provenance =
            mutableMapOf<String, Any>(
                "parser" to "mido-html-jsonld-detail",
                "products" to products,
            )
        val confirmedProduct = product?.takeIf { identity.isNotEmpty() }
        if (confirmedProduct != null) {
            provenance["displayReference"] = identity.getValue(key = "reference")
            provenance["displayReferenceLocation"] = identity.getValue(key = "referenceLocation")
            provenance["productImageEvidence"] = images(product = confirmedProduct)
        }
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products =
                products.filter {
                    matchesProduct(product = it, reference = identity["reference"])
                },
            provenance = provenance,
            specificationEvidenceOverride =
                confirmedProduct?.let { specifications(product = it) }.orEmpty(),
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = confirmedProduct != null,
        )
    }

    private fun identity(
        product: Element?,
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
    ): Map<String, String> {
        val canonical = document.select("head link[rel=canonical][href]").singleOrNull()
        if (canonical?.let { midoLink(element = it, base = url, rule = rule) } != url.toString()) {
            return emptyMap()
        }
        val info = product?.select(".product-mosaic__info")?.singleOrNull()
        val name =
            info?.select("h1[itemprop=name]")?.singleOrNull()?.takeIf { it.text().isNotBlank() }
        val sku = info?.select(".product-sku")?.singleOrNull()
        val reference = sku?.let { displayReference(sku = it, url = url) }
        return if (name != null && sku != null && reference != null) {
            mapOf(
                "name" to name.text(),
                "nameLocation" to name.cssSelector(),
                "reference" to reference,
                "referenceLocation" to sku.cssSelector(),
            )
        } else {
            emptyMap()
        }
    }

    private fun displayReference(
        sku: Element,
        url: URI,
    ): String? {
        val reference = sku.select("meta[itemprop=sku][content]").singleOrNull()?.attr("content")
        if (reference.isNullOrBlank()) return null
        val referenceSlug = reference.filter(predicate = Char::isLetterOrDigit)
        val visible = sku.ownText()
        return reference.takeIf {
            url.path.endsWith(suffix = "-$referenceSlug.html", ignoreCase = true) &&
                (visible == reference || visible.startsWith(prefix = "$reference -"))
        }
    }

    private fun matchesProduct(
        product: Map<String, Any?>,
        reference: String?,
    ): Boolean {
        if (reference == null) return false
        val key = reference.replace(oldValue = ".", newValue = "")
        return listOf("sku", "mpn", "productID").any {
            (product[it] as? String)
                ?.replace(oldValue = ".", newValue = "")
                ?.equals(other = key, ignoreCase = true) == true
        }
    }

    private fun specifications(
        product: Element,
    ): List<Map<String, String>> =
        product.select(".product-specs [role=tabpanel] > ul > li").mapNotNull { row ->
            val label = row.children().firstOrNull { it.normalName() == "h4" }?.text()
            val value = row.children().firstOrNull { it.normalName() == "p" }?.text()
            if (label.isNullOrBlank() || value.isNullOrBlank()) return@mapNotNull null
            mapOf("labelRaw" to label, "valueRaw" to value, "location" to row.cssSelector())
        }

    private fun images(
        product: Element,
    ): List<Map<String, String>> =
        product
            .select(".product-mosaic__medias .product-images__items meta[itemprop=image][content]")
            .mapNotNull { image ->
                val url =
                    image.absUrl("content").takeIf { it.startsWith(prefix = "https://") }
                        ?: return@mapNotNull null
                mapOf(
                    "url" to url,
                    "urlRaw" to image.attr("content"),
                    "altRaw" to image.attr("alt"),
                    "location" to image.cssSelector(),
                )
            }
            .distinctBy { it["url"] }
}

private fun midoLink(
    element: Element,
    base: URI,
    rule: OfficialSiteRule,
): String? =
    normalizeOfficialUrl(
        rule = rule,
        allowedHost = URI(rule.startUrl).host,
        base = base,
        value = element.absUrl("href"),
    )
