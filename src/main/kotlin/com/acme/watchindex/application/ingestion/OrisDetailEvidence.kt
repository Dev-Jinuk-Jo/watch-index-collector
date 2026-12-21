package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import tools.jackson.databind.ObjectMapper

internal object OrisDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val product = document.select(PRODUCT_ROOT).singleOrNull()
        val stage = product?.select("> .grid-container:has(h1.pdp-stage-title)")?.singleOrNull()
        val definitions = stage?.select(".stage-details > dl")?.singleOrNull()
        val reference =
            definitions
                ?.select("> dt")
                ?.singleOrNull { it.text() == "Reference" }
                ?.nextElementSibling()
                ?.takeIf { it.tagName() == "dd" && it.text().isNotBlank() }
        val identity =
            OrisProductIdentity.extract(
                document = document,
                url = url,
                rule = rule,
                stage = stage,
                reference = reference,
            )
        val technical = technicalDetails(product = product)
        val provenance =
            mutableMapOf<String, Any>(
                "priceEvidence" to prices(stage = stage),
                "productImageEvidence" to images(document = document, stage = stage),
            )
        reference?.let {
            provenance["displayReference"] = it.wholeText().trim()
            provenance["displayReferenceLocation"] = it.cssSelector()
        }
        technical?.let {
            provenance["technicalDetailsEvidence"] =
                mapOf("textRaw" to it.text(), "location" to it.cssSelector())
        }
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = ProductJsonLd.read(document = document, mapper = mapper),
            provenance = provenance,
            specificationEvidenceOverride =
                stageSpecifications(definitions = definitions) +
                    technicalSpecifications(technical = technical),
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = identity.isNotEmpty(),
        )
    }

    private fun stageSpecifications(
        definitions: Element?,
    ): List<Map<String, String>> =
        definitions
            ?.select("> dt")
            .orEmpty()
            .filterNot { it.text() == "Reference" }
            .mapNotNull { term ->
                val value = term.nextElementSibling()?.takeIf { it.tagName() == "dd" }
                specification(term = term, value = value, section = null)
            }

    private fun technicalDetails(
        product: Element?,
    ): Element? =
        product?.select("div.layout-grid.paragraph")?.singleOrNull {
            it.select("> h2").singleOrNull()?.text() == "Technical Details" &&
                it.select("#watch-technical-details").size == 1
        }

    private fun technicalSpecifications(
        technical: Element?,
    ): List<Map<String, String>> {
        val caseSummary = technical?.select("> [class*=md:grid-cols-8]")?.singleOrNull()
        val case = caseSummary?.select("> .grid")?.singleOrNull()
        val dimensions = caseSummary?.select("> .relative").orEmpty()
        val expanded = technical?.selectFirst("#watch-technical-details")
        val movement = expanded?.select("> .grid.pt-32")?.singleOrNull()
        val movementContent = movement?.children()?.getOrNull(index = 1)
        val movementSummary =
            specification(
                term = movement?.children()?.firstOrNull(),
                value = movementContent?.children()?.firstOrNull(),
            )
        val caseMaterial = case?.let { labelBeforeValue(row = it) }
        return listOfNotNull(caseMaterial, movementSummary) +
            dimensions
                .flatMap { it.select("div:has(> .text-4xl)") }
                .mapNotNull { valueBeforeLabel(row = it) } +
            movementContent?.select("> div:has(> [class*=text-3xl])").orEmpty().mapNotNull {
                valueBeforeLabel(row = it)
            } +
            movementContent?.select(".flex.flex-col.gap-8").orEmpty().mapNotNull {
                labelBeforeValue(row = it)
            } +
            expanded?.select("> .grid.items-center").orEmpty().mapNotNull {
                labelBeforeValue(row = it)
            }
    }

    private fun valueBeforeLabel(
        row: Element,
    ): Map<String, String>? {
        val cells = row.children()
        return if (cells.size == 2) specification(term = cells[1], value = cells[0]) else null
    }

    private fun labelBeforeValue(
        row: Element,
    ): Map<String, String>? {
        val cells = row.children()
        return specification(term = cells.getOrNull(index = 0), value = cells.getOrNull(index = 1))
    }

    private fun specification(
        term: Element?,
        value: Element?,
        section: String? = "Technical Details",
    ): Map<String, String>? {
        return term?.let {
            HtmlSpecificationEvidence.fact(
                    label = it.text(),
                    value = value?.text(),
                    location = it.cssSelector(),
                )
                ?.let { fact -> section?.let { fact + ("sectionRaw" to it) } ?: fact }
        }
    }

    private fun prices(
        stage: Element?,
    ): List<Map<String, String>> =
        stage?.select(".stage-price").orEmpty().map {
            mapOf(
                "textRaw" to it.text(),
                "currencyRaw" to it.select("meta[itemprop=priceCurrency][content]").attr("content"),
                "priceRaw" to it.select("meta[itemprop=price][content]").attr("content"),
                "location" to it.cssSelector(),
            )
        }

    private fun images(
        document: Document,
        stage: Element?,
    ): List<Map<String, String>> {
        val openGraph =
            document.select("head meta[property=og:image][content]").map {
                mapOf("url" to it.attr("content"), "location" to it.cssSelector())
            }
        val gallery =
            stage?.select(".stage-image img[src], .stage-slider img[src]").orEmpty().map {
                mapOf(
                    "url" to it.absUrl("src"),
                    "srcsetRaw" to it.attr("srcset"),
                    "altRaw" to it.attr("alt"),
                    "location" to it.cssSelector(),
                )
            }
        return (openGraph + gallery).distinctBy { it["url"] }
    }

    private const val PRODUCT_ROOT = "#main-content > [data-provider-entity-bundle=watch_default]"
}

private object OrisProductIdentity {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        stage: Element?,
        reference: Element?,
    ): Map<String, String> {
        val title =
            stage?.select("h1.pdp-stage-title")?.singleOrNull()?.takeIf { it.text().isNotBlank() }
        val canonical = document.select("head link[rel=canonical][href]").singleOrNull()
        if (title == null || canonical == null || reference == null) return emptyMap()

        val retailerId =
            document.select("head meta[property=product:retailer_item_id][content]").singleOrNull()
        val canonicalUrl =
            normalizeOfficialUrl(
                    rule = rule,
                    allowedHost = URI(rule.startUrl).host,
                    base = url,
                    value = canonical.attr("href"),
                )
                ?.let { URI(it) }
        val referenceRaw = reference.wholeText().trim()
        val pathReference = url.normalize().path.trimEnd('/').substringAfterLast(delimiter = '/')
        val referencesMatch =
            referenceRaw.isNotBlank() &&
                referenceSlug(reference = referenceRaw)
                    .equals(other = pathReference, ignoreCase = true) &&
                referenceSlug(reference = retailerId?.attr("content").orEmpty())
                    .equals(other = pathReference, ignoreCase = true)
        return if (
            retailerId != null &&
                referencesMatch &&
                urlMatches(url = url, canonicalUrl = canonicalUrl)
        )
            mapOf(
                "name" to title.text(),
                "nameLocation" to title.cssSelector(),
                "reference" to referenceRaw,
                "referenceLocation" to reference.cssSelector(),
                "retailerItemIdRaw" to retailerId.attr("content"),
                "retailerItemIdLocation" to retailerId.cssSelector(),
                "canonicalUrlRaw" to canonical.attr("href"),
                "canonicalUrlLocation" to canonical.cssSelector(),
            )
        else emptyMap()
    }

    private fun urlMatches(
        url: URI,
        canonicalUrl: URI?,
    ): Boolean =
        canonicalUrl != null &&
            canonicalUrl.host.equals(other = url.host, ignoreCase = true) &&
            canonicalUrl.path
                .trimEnd('/')
                .equals(
                    other = url.normalize().path.trimEnd('/'),
                    ignoreCase = true,
                )

    private fun referenceSlug(
        reference: String,
    ): String = reference.trim().replace(regex = REFERENCE_SPACES, replacement = "-")

    private val REFERENCE_SPACES = Regex(pattern = "[\\s\\u00a0]+")
}
