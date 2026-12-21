package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import tools.jackson.databind.ObjectMapper

internal object AudemarsPiguetEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val product =
            document.select("main ap-product-info .ap-productinfo[itemscope]").singleOrNull()
        val reference =
            product?.select(".ap-productinfo__text .ap-productinfo__ref > span")?.singleOrNull()
        val identity =
            if (product != null && reference != null)
                identity(product = product, reference = reference, url = url)
            else emptyMap()
        val provenance = mutableMapOf<String, Any>()
        if (reference != null && reference.text().isNotBlank()) {
            provenance["displayReference"] = reference.text()
            provenance["displayReferenceLocation"] = reference.cssSelector()
        }
        val images = productImages(product = product)
        if (images.isNotEmpty()) provenance["productImageEvidence"] = images
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = ProductJsonLd.read(document = document, mapper = mapper),
            provenance = provenance,
            specificationEvidenceOverride = specifications(document = document),
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = identity.isNotEmpty(),
        )
    }

    private fun identity(
        product: Element,
        reference: Element,
        url: URI,
    ): Map<String, String> {
        val heading = product.select(".ap-productinfo__text h2").singleOrNull() ?: return emptyMap()
        val visibleHeading = heading.clone()
        if (visibleHeading.selectFirst("i[v-else]") != null) {
            visibleHeading.select("template[v-if]").remove()
        }
        val name = visibleHeading.text()
        val sku = product.select("meta[itemprop=sku]").singleOrNull()?.attr("content")
        val expectedReference = url.path.trimEnd('/').substringAfterLast(delimiter = '/')
        val displayReference = reference.text()
        return if (
            sku == expectedReference &&
                displayReference.removePrefix(prefix = "Ref. ") == sku &&
                name.isNotBlank()
        )
            mapOf(
                "name" to name,
                "nameLocation" to heading.cssSelector(),
                "reference" to expectedReference,
                "referenceLocation" to reference.cssSelector(),
            )
        else emptyMap()
    }

    private fun specifications(
        document: Document,
    ): List<Map<String, String>> {
        val specifications = document.selectFirst("main ap-specifications") ?: return emptyList()
        val calibre = specifications.selectFirst(".ap-specifications__calibre")
        val case = specifications.selectFirst("#tab-panel-tech-spec-1 .ap-specifications__cell")
        val caseFacts =
            facts(rows = case?.select(".ap-specifications__list > li").orEmpty(), section = "Case")
        val calibreFacts =
            facts(
                rows = calibre?.select(".ap-specifications__list > li").orEmpty(),
                section = "Calibre",
            )
        val descriptiveFacts =
            specifications.select("#tab-panel-tech-spec-1 .ap-specifications__cell").mapNotNull {
                cell ->
                val text = cell.selectFirst(".ap-specifications__text") ?: return@mapNotNull null
                HtmlSpecificationEvidence.fact(
                    label = cell.selectFirst(".ap-specifications__subtitle")?.text().orEmpty(),
                    value = text.text(),
                    location = text.cssSelector(),
                )
            }
        val calibreName = calibre?.selectFirst(".ap-specifications__subtitle")
        val featuredCaseFacts =
            document
                .select("main ap-featured-products .ap-featuredproducts__list > li")
                .mapNotNull { row ->
                    val value =
                        row.select(
                                ".ap-featuredproducts__list-value, .ap-featuredproducts__list-unit"
                            )
                            .text()
                    HtmlSpecificationEvidence.fact(
                            label =
                                row.selectFirst(".ap-featuredproducts__list-label")
                                    ?.text()
                                    .orEmpty(),
                            value = value,
                            location = row.cssSelector(),
                        )
                        ?.plus(pair = "section" to "Case")
                }
        val calibreFact =
            HtmlSpecificationEvidence.fact(
                label = "Calibre",
                value = calibreName?.text(),
                location = calibreName?.cssSelector().orEmpty(),
            )
        return (caseFacts +
                featuredCaseFacts +
                descriptiveFacts +
                listOfNotNull(element = calibreFact) +
                calibreFacts)
            .distinctBy { listOf(it["section"], it["labelRaw"], it["valueRaw"]) }
            .take(n = 100)
    }

    private fun facts(
        rows: List<Element>,
        section: String,
    ): List<Map<String, String>> {
        return rows.mapNotNull { row ->
            HtmlSpecificationEvidence.fact(
                    label = row.selectFirst(".ap-specifications__list-label")?.text().orEmpty(),
                    value = row.selectFirst(".ap-specifications__list-value")?.text(),
                    location = row.cssSelector(),
                )
                ?.plus(pair = "section" to section)
        }
    }

    private fun productImages(
        product: Element?,
    ): List<Map<String, String>> =
        product
            ?.select(".ap-productinfo__image img[data-src], .ap-productinfo__image img[src]")
            .orEmpty()
            .mapNotNull { image ->
                val url = image.absUrl("data-src").ifBlank { image.absUrl("src") }
                if (!url.startsWith(prefix = "https://")) return@mapNotNull null
                mapOf(
                    "url" to url,
                    "altRaw" to image.attr("alt"),
                    "location" to image.cssSelector(),
                )
            }
            .distinctBy { it["url"] }
}
