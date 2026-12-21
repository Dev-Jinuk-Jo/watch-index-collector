package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal object CampanolaEvidence {
    fun withListingEvidence(
        document: Document,
        page: ExtractedPage,
    ): ExtractedPage {
        val details = page.details.map { it.url }.toSet()
        val cards = listingCards(document = document, details = details)
        return if (cards.isEmpty()) page
        else page.copy(payload = page.payload + ("productCardEvidence" to cards))
    }

    private fun listingCards(
        document: Document,
        details: Set<String>,
    ): List<Map<String, String>> =
        document
            .select("a[href]:has(.sec_collection_details_product_details)")
            .mapNotNull { card ->
                val url = card.absUrl("href")
                if (url !in details) return@mapNotNull null
                mapOf(
                    "url" to url,
                    "nameRaw" to
                        card.selectFirst(".sec_collection_details_product_name")?.text().orEmpty(),
                    "textRaw" to
                        card
                            .selectFirst(".sec_collection_details_product_details")
                            ?.wholeText()
                            ?.trim()
                            .orEmpty(),
                    "location" to card.cssSelector(),
                )
            }
            .distinctBy { it["url"] }

    fun detail(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        products: List<Map<String, Any?>>,
    ): ExtractedPage {
        val product = document.select("#prodactinner[data-no]").singleOrNull()
        val identity = productIdentity(document = document, product = product, url = url)
        val provenance = mutableMapOf<String, Any>()
        identity["reference"]?.let { provenance["displayReference"] = it }
        identity["referenceLocation"]?.let { provenance["displayReferenceLocation"] = it }
        val specs = product?.selectFirst("#js-add-spec")
        if (specs != null && specs.text().isBlank()) {
            provenance["specificationCoverage"] = "RUNTIME_SPECIFICATION_UNAVAILABLE"
            provenance["specificationSourceLocation"] = specs.cssSelector()
        }
        val features = featureEvidence(product = product)
        if (features.isNotEmpty()) provenance["featureEvidence"] = features
        val images = imageEvidence(product = product, url = url)
        if (images.isNotEmpty()) provenance["productImageEvidence"] = images
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = products,
            provenance = provenance,
            specificationEvidenceOverride =
                specs
                    ?.select("dt")
                    ?.mapNotNull { term ->
                        val value = term.nextElementSibling()?.takeIf { it.tagName() == "dd" }
                        HtmlSpecificationEvidence.fact(
                            label = term.text(),
                            value = value?.text(),
                            location = term.cssSelector(),
                        )
                    }
                    .orEmpty(),
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = identity.isNotEmpty(),
        )
    }

    private fun productIdentity(
        document: Document,
        product: Element?,
        url: URI,
    ): Map<String, String> {
        val title = document.selectFirst("title") ?: return emptyMap()
        val name = title.text().substringBefore(delimiter = '｜').trim()
        val reference = product?.attr("data-no")
        val referenceFromUrl =
            url.path.substringAfterLast(delimiter = '/').removeSuffix(suffix = ".html")
        return if (product != null && reference == referenceFromUrl && name == reference)
            mapOf(
                "name" to name,
                "nameLocation" to title.cssSelector(),
                "reference" to referenceFromUrl,
                "referenceLocation" to "${product.cssSelector()}[data-no]",
            )
        else emptyMap()
    }

    private fun featureEvidence(
        product: Element?,
    ): List<Map<String, String>> =
        product
            ?.select("[id=function] .inner500:has(p.copy), #description .inner500:has(p.copy)")
            .orEmpty()
            .map { block ->
                mapOf(
                    "headingRaw" to block.selectFirst("h4")?.text().orEmpty(),
                    "textRaw" to block.selectFirst("p.copy")?.text().orEmpty(),
                    "location" to block.cssSelector(),
                )
            }

    private fun imageEvidence(
        product: Element?,
        url: URI,
    ): List<Map<String, String>> =
        product
            ?.select("#description .picture[style], [id=function] .image img[src]")
            .orEmpty()
            .mapNotNull { image ->
                val source =
                    if (image.tagName() == "img") image.attr("src")
                    else
                        BACKGROUND.find(input = image.attr("style"))
                            ?.groupValues
                            ?.get(index = 1)
                            .orEmpty()
                val resolved =
                    runCatching { url.resolve(source) }.getOrNull() ?: return@mapNotNull null
                if (
                    resolved.host != url.host ||
                        resolved.scheme != "https" ||
                        !resolved.path.startsWith(prefix = "/cms/campanola/images/collection/")
                )
                    return@mapNotNull null
                mapOf("url" to resolved.toString(), "location" to image.cssSelector())
            }
            .distinctBy { it["url"] }

    private val BACKGROUND =
        Regex(pattern = """background-image:\s*url\(\s*['"]?([^'")]+)['"]?\s*\)""")
}
