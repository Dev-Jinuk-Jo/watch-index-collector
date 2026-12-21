package com.acme.watchindex.application.ingestion

import java.net.URI
import java.util.Locale
import org.jsoup.nodes.Document
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper

internal object OfficialAnchorDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val panerai = rule.key == "panerai.official"
        val identity = identity(document = document, url = url, rule = rule, panerai = panerai)
        val products =
            if (panerai) paneraiProducts(document = document, mapper = mapper)
            else ProductJsonLd.read(document = document, mapper = mapper)
        val reference = identity["reference"]
        val matched = products.filter {
            reference != null &&
                (it["sku"] as? String)?.let { sku ->
                    compact(value = sku) == compact(value = reference)
                } == true &&
                (it["url"] as? String)?.let { value ->
                    address(value = value, url = url, rule = rule)
                } == url.toString()
        }
        val provenance =
            mutableMapOf<String, Any>(
                "parser" to "official-html-catalog-detail",
                "products" to products,
            )
        if (reference != null) {
            provenance["displayReference"] = reference
            provenance["displayReferenceLocation"] = identity.getValue(key = "referenceLocation")
            provenance["productImageEvidence"] = imageEvidence(products = matched)
        }
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = matched,
            provenance = provenance,
            specificationEvidenceOverride =
                if (reference == null) emptyList()
                else specifications(document = document, panerai = panerai),
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = reference != null,
        )
    }

    private fun identity(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        panerai: Boolean,
    ): Map<String, String> {
        val canonical =
            document.select("head link[rel=canonical][href]").singleOrNull()?.let {
                address(value = it.attr("href"), url = url, rule = rule)
            }
        val nameSelector = if (panerai) "h1.pan-ref-detail-name" else "h1.variant-hero__title"
        val refSelector = if (panerai) ".pan-ref-reference-id" else ".variant-hero__reference"
        val heading =
            document.select(nameSelector).singleOrNull()?.takeIf { it.text().isNotBlank() }
        val reference =
            document.select(refSelector).singleOrNull()?.takeIf { it.text().isNotBlank() }
        if (canonical != url.toString() || heading == null || reference == null) return emptyMap()
        val normalized = compact(value = reference.text())
        val segment = url.path.substringAfterLast(delimiter = '/')
        val matches =
            if (panerai) segment.substringBefore(delimiter = '-') == normalized
            else segment == normalized
        return if (matches) {
            mapOf(
                "name" to heading.text(),
                "nameLocation" to heading.cssSelector(),
                "reference" to reference.text(),
                "referenceLocation" to reference.cssSelector(),
            )
        } else emptyMap()
    }

    private fun specifications(
        document: Document,
        panerai: Boolean,
    ): List<Map<String, String>> {
        val rows =
            if (panerai) ".pan-technical-details-v3 .pan-technical-detail-description p"
            else ".specifications .specifications-item"
        val labelSelector =
            if (panerai) ".pan-technical-detail-description-label" else ".specifications-item-label"
        val valueSelector =
            if (panerai) ".pan-technical-detail-description-label + span"
            else ".specifications-item-value"
        return document.select(rows).mapNotNull { row ->
            val label = row.selectFirst(labelSelector)?.text()
            val value = row.selectFirst(valueSelector)?.text()
            if (label.isNullOrBlank() || value.isNullOrBlank()) return@mapNotNull null
            mapOf("labelRaw" to label, "valueRaw" to value, "location" to row.cssSelector())
        }
    }

    private fun paneraiProducts(
        document: Document,
        mapper: ObjectMapper,
    ): List<Map<String, Any?>> =
        document.select("script[type=application/ld+json]").mapNotNull {
            runCatching {
                mapper.readValue(it.data(), object : TypeReference<Map<String, Any?>>() {})
            }
                .getOrNull()
                ?.takeIf { product ->
                    product["@type"] == "product" || product["@type"] == "Product"
                }
        }

    fun imageEvidence(
        products: List<Map<String, Any?>>,
    ): List<Map<String, String>> =
        products
            .flatMap {
                when (val image = it["image"]) {
                    is List<*> -> image.filterIsInstance<String>()
                    is Map<*, *> -> listOfNotNull(element = image["url"] as? String)
                    is String -> listOf(element = image)
                    else -> emptyList()
                }
            }
            .filter { it.startsWith(prefix = "https://") }
            .distinct()
            .map {
                mapOf(
                    "url" to it,
                    "urlRaw" to it,
                    "location" to "script[type=application/ld+json] image",
                )
            }

    private fun compact(
        value: String,
    ): String = value.filter(predicate = Char::isLetterOrDigit).lowercase(locale = Locale.ROOT)

    private fun address(
        value: String,
        url: URI,
        rule: OfficialSiteRule,
    ): String? =
        normalizeOfficialUrl(
            rule = rule,
            allowedHost = URI(rule.startUrl).host,
            base = url,
            value = value,
        )
}
