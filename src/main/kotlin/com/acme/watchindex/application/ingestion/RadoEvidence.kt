package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper

internal object RadoListingEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
    ): ExtractedPage {
        val allowedHost = URI(rule.startUrl).host
        val links =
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
                .filter { it != url.toString() }
                .distinct()
        val (details, continuation) =
            links.partition { isCandidatePath(rule = rule, path = URI(it).path) }
        return ExtractedPage(
            links = continuation,
            details = details.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
            payload =
                mapOf(
                    "parser" to "rado-html-addresses",
                    "links" to continuation,
                    "discoveryEvidence" to
                        mapOf(
                            "observedDetailCandidateCount" to details.size,
                            "clientRenderedProductGrid" to
                                document.select(".product-list template[x-for]").isNotEmpty(),
                            "coverageVerified" to false,
                        ),
                ),
        )
    }
}

internal object RadoDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val identity = identity(document = document, url = url)
        val provenance = mutableMapOf<String, Any>()
        if (identity.isNotEmpty()) {
            provenance["displayReference"] = identity.getValue(key = "reference")
            provenance["displayReferenceLocation"] = identity.getValue(key = "referenceLocation")
        }
        provenance["productImageEvidence"] = images(document = document, mapper = mapper)
        provenance["productMetadataEvidence"] =
            document.select("meta[property=og:description], meta[property^=product:price:]").map {
                mapOf(
                    "labelRaw" to it.attr("property"),
                    "valueRaw" to it.attr("content"),
                    "location" to it.cssSelector(),
                )
            }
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
        document: Document,
        url: URI,
    ): Map<String, String> {
        val heading = document.select(".product-info-main h1:has(> span.sr-only)").singleOrNull()
        val reference = heading?.children()?.singleOrNull { it.hasClass("sr-only") }
        val name = heading?.children()?.firstOrNull()
        if (name == null || reference == null || name == reference) return emptyMap()
        val hasText = name.text().isNotBlank() && reference.text().isNotBlank()
        val referenceMatches =
            url.path.endsWith(suffix = "-${reference.text()}.html", ignoreCase = true)
        val canonical = document.select("link[rel=canonical]").singleOrNull()?.absUrl("href")
        return if (hasText && referenceMatches && canonical == url.toString()) {
            mapOf(
                "name" to name.text(),
                "nameLocation" to name.cssSelector(),
                "reference" to reference.text(),
                "referenceLocation" to reference.cssSelector(),
            )
        } else emptyMap()
    }

    private fun specifications(
        document: Document,
    ): List<Map<String, String>> {
        val groups = document.select("[x-data=initAccordionGroup] [x-ref^=accordion-]:has(h4)")
        return groups.flatMap { group ->
            val groupLabel = group.select("h2").text()
            group.select("h4").mapNotNull { label ->
                val value = label.nextElementSibling()?.takeIf { it.tagName() == "p" }
                HtmlSpecificationEvidence.fact(
                        label = label.text(),
                        value = value?.text(),
                        location = label.cssSelector(),
                    )
                    ?.plus(pair = "groupRaw" to groupLabel)
            }
        }
    }

    private fun images(
        document: Document,
        mapper: ObjectMapper,
    ): List<Map<String, Any>> {
        val gallery =
            document
                .select(".product-info-main [x-data^='initProductGallerySlider(']")
                .singleOrNull()
                ?.attr("x-data")
                ?.removePrefix(prefix = "initProductGallerySlider(")
                ?.removeSuffix(suffix = ")")
        val entries =
            gallery
                ?.let { value ->
                    runCatching {
                        mapper.readValue(value, object : TypeReference<List<Map<String, Any>>>() {})
                    }
                        .getOrNull()
                }
                .orEmpty()
        val images = entries.mapIndexedNotNull { index, image ->
            val source = (image["src"] as? String)?.takeIf { it.startsWith(prefix = "https://") }
            source?.let {
                image + mapOf("url" to it, "location" to "initProductGallerySlider[$index]")
            }
        }
        val preview =
            document
                .select("meta[property=og:image]")
                .singleOrNull()
                ?.attr("content")
                ?.takeIf { it.startsWith(prefix = "https://") }
                ?.let { mapOf("url" to it, "location" to "meta[property=og:image]") }
        return (images + listOfNotNull(element = preview)).distinctBy { it["url"] }
    }
}
