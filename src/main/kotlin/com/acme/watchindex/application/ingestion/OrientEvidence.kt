package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import tools.jackson.databind.ObjectMapper

internal object OrientListingEvidence {
    private const val DEFAULT_OFFSET = "rt_bn_products_list_def_skip"
    private val offsets =
        setOf(
            DEFAULT_OFFSET,
            "rt_bn_products_list_expensive_def_skip",
            "rt_bn_products_list_chip_def_skip",
            "rt_bn_products_list_release_def_skip",
        )
    private val decimal = Regex(pattern = "[0-9]{0,8}")

    fun acceptsPagination(
        rule: OfficialSiteRule,
        url: URI,
    ): Boolean {
        if (url.path.trimEnd('/') != URI(rule.startUrl).path.trimEnd('/')) return false
        val parameters = url.rawQuery.orEmpty().split('&').map { it.split('=', limit = 2) }
        return parameters.size == offsets.size &&
            parameters.map { it.first() }.toSet() == offsets &&
            parameters.all { it.size == 2 && decimal.matches(input = it.last()) }
    }

    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
    ): ExtractedPage {
        val observedLinks = links(document = document, url = url, rule = rule, selector = "a[href]")
        val details = observedLinks.filter { isCandidatePath(rule = rule, path = URI(it).path) }
        val next = nextPage(document = document, url = url, rule = rule)
        val searchPath = URI(rule.startUrl).path.trimEnd('/')
        val search = observedLinks.firstOrNull {
            val link = URI(it)
            link.path.trimEnd('/') == searchPath && link.rawQuery == null
        }
        val continuation =
            listOfNotNull(element = if (url.path.trimEnd('/') == searchPath) next else search)
        val reportedTotal = document.selectFirst("main .rt_bn_products_list_def_total")?.text()
        return ExtractedPage(
            links = continuation,
            details = details.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
            payload =
                mapOf(
                    "parser" to "orient-html-addresses",
                    "links" to continuation,
                    "discoveryEvidence" to
                        mapOf(
                            "observedDetailCandidateCount" to details.size,
                            "reportedResultCountRaw" to reportedTotal.orEmpty(),
                            "hasNextPageLink" to (next != null),
                            "coverageVerified" to false,
                        ),
                ),
        )
    }

    private fun nextPage(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
    ): String? {
        val candidates =
            links(
                    document = document,
                    url = url,
                    rule = rule,
                    selector = "main .mod-paginate a.mod-paginate-next[href]",
                )
                .filter { acceptsPagination(rule = rule, url = URI(it)) }
        val current = activeOffset(url = url)
        val preferredKey = current?.first ?: DEFAULT_OFFSET
        val forward = candidates.mapNotNull { candidate ->
            val offset = activeOffset(url = URI(candidate)) ?: return@mapNotNull null
            if (
                current != null && (offset.first != preferredKey || offset.second <= current.second)
            )
                return@mapNotNull null
            candidate to offset.first
        }
        return forward.firstOrNull { it.second == preferredKey }?.first
            ?: forward.firstOrNull()?.first
    }

    private fun activeOffset(
        url: URI,
    ): Pair<String, Int>? =
        url.rawQuery
            .orEmpty()
            .split('&')
            .mapNotNull { parameter ->
                val name = parameter.substringBefore(delimiter = '=')
                val value =
                    parameter
                        .substringAfter(delimiter = '=', missingDelimiterValue = "")
                        .toIntOrNull()
                if (name in offsets && value != null && value > 0) name to value else null
            }
            .singleOrNull()

    private fun links(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        selector: String,
    ): List<String> =
        document
            .select(selector)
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
}

internal object OrientDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val product = document.select("main .products-detail.rt_bn_products").singleOrNull()
        val reference = url.path.trimEnd('/').substringAfterLast(delimiter = '/')
        val identity = identity(product = product, reference = reference)
        val jsonProducts = ProductJsonLd.read(document = document, mapper = mapper)
        val provenance =
            mutableMapOf<String, Any>(
                "parser" to "orient-html-jsonld-detail",
                "products" to jsonProducts,
            )
        val confirmedProduct = product?.takeIf { identity.isNotEmpty() }
        if (confirmedProduct != null) {
            provenance["displayReference"] = identity.getValue(key = "reference")
            provenance["displayReferenceLocation"] = identity.getValue(key = "referenceLocation")
            provenance["productImageEvidence"] = images(product = confirmedProduct)
            provenance["specificationNoteEvidence"] =
                confirmedProduct.select("#accuracy-notes").map {
                    mapOf("textRaw" to it.text(), "location" to it.cssSelector())
                }
        }
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products =
                jsonProducts.filter {
                    matchesProduct(product = it, url = url, rule = rule, reference = reference)
                },
            provenance = provenance,
            specificationEvidenceOverride =
                confirmedProduct?.let { specifications(product = it) }.orEmpty(),
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = confirmedProduct != null,
        )
    }

    private fun matchesProduct(
        product: Map<String, Any?>,
        url: URI,
        rule: OfficialSiteRule,
        reference: String,
    ): Boolean =
        listOf("sku", "mpn", "productID").any { product[it] == reference } &&
            (product["url"] as? String)?.let {
                normalizeOfficialUrl(
                    rule = rule,
                    allowedHost = URI(rule.startUrl).host,
                    base = url,
                    value = it,
                ) == url.toString()
            } == true

    private fun identity(
        product: Element?,
        reference: String,
    ): Map<String, String> {
        val header =
            product?.select(".products-detail-right h1.rt_cf_p_name")?.singleOrNull()?.takeIf {
                it.text() == reference
            } ?: return emptyMap()
        val displayReference = header.text()
        val name = product.selectFirst(".products-detail-right .rt_cf_p_petname_petname") ?: header
        return mapOf(
            "name" to name.text().ifBlank { displayReference },
            "nameLocation" to name.cssSelector(),
            "reference" to displayReference,
            "referenceLocation" to header.cssSelector(),
        )
    }

    private fun specifications(
        product: Element,
    ): List<Map<String, String>> =
        product.select(".products-detail-right table.products-detail-tbl tr").mapNotNull { row ->
            val label = row.children().firstOrNull { it.normalName() == "th" }?.text()
            val value = row.children().firstOrNull { it.normalName() == "td" }?.text()
            if (label.isNullOrBlank() || value.isNullOrBlank()) return@mapNotNull null
            mapOf("labelRaw" to label, "valueRaw" to value, "location" to row.cssSelector())
        }

    private fun images(
        product: Element,
    ): List<Map<String, String>> =
        product
            .select(".products-detail-slider img[src]")
            .mapNotNull { image ->
                val url =
                    image.absUrl("src").takeIf { it.startsWith(prefix = "https://") }
                        ?: return@mapNotNull null
                mapOf(
                    "url" to url,
                    "urlRaw" to image.attr("src"),
                    "altRaw" to image.attr("alt"),
                    "location" to image.cssSelector(),
                )
            }
            .distinctBy { it["url"] }
}
