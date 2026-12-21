package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import tools.jackson.databind.ObjectMapper

internal object PiagetListingEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val grids = document.select("main mixed-grid")
        val embedded = grids.flatMap { grid ->
            (PiagetJson.read(value = grid.attr(":products"), mapper = mapper) as? List<*>)
                .orEmpty()
                .filterIsInstance<Map<String, Any?>>()
        }
        val rawLinks =
            document.select("a[href], link[rel=next]").map { it.attr("href") } +
                embedded.mapNotNull { it["url"] as? String }
        val links =
            rawLinks
                .mapNotNull {
                    normalizeOfficialUrl(
                        rule = rule,
                        allowedHost = URI(rule.startUrl).host,
                        base = url,
                        value = it,
                    )
                }
                .filter { it != url.toString() }
                .distinct()
        val details = links.filter { isCandidatePath(rule = rule, path = URI(it).path) }
        val continuation = links.filterNot { it in details }
        return ExtractedPage(
            links = continuation,
            details = details.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
            payload =
                mapOf(
                    "parser" to "piaget-html-embedded-addresses",
                    "links" to continuation,
                    "discoveryEvidence" to
                        mapOf(
                            "observedDetailCandidateCount" to details.size,
                            "embeddedProductCount" to embedded.size,
                            "hasLoadMore" to grids.any { it.attr(":has-load-more") == "true" },
                            "coverageVerified" to false,
                        ),
                ),
        )
    }
}

internal object PiagetDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val descriptions = descriptions(document = document, mapper = mapper)
        val identity = identity(document = document, url = url, descriptions = descriptions)
        val provenance = mutableMapOf<String, Any>("technicalDescriptionEvidence" to descriptions)
        identity["reference"]?.let { provenance["displayReference"] = it }
        identity["referenceLocation"]?.let { provenance["displayReferenceLocation"] = it }
        val embedded = embeddedProduct(document = document, url = url, mapper = mapper)
        if (embedded != null) provenance["embeddedProduct"] = embedded
        provenance["productImageEvidence"] = images(document = document)
        provenance["priceEvidence"] =
            document.select("main .phxsg-product-banner__price").map {
                mapOf("textRaw" to it.text(), "location" to it.cssSelector())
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

    private fun descriptions(
        document: Document,
        mapper: ObjectMapper,
    ): List<Map<String, String>> =
        document
            .select(
                "main .phxsg-product-banner [data-cy=product-technical-description] phxsg-info-block"
            )
            .mapNotNull {
                val html = PiagetJson.read(value = it.attr(":text"), mapper = mapper) as? String
                html
                    ?.takeIf { value -> value.isNotBlank() }
                    ?.let { value ->
                        mapOf(
                            "htmlRaw" to value,
                            "textRaw" to Jsoup.parseBodyFragment(value).text(),
                            "location" to it.cssSelector(),
                            "attribute" to ":text",
                        )
                    }
            }

    private fun images(
        document: Document,
    ): List<Map<String, String>> =
        document
            .select("main .phxsg-product-banner .phxsg-product-gallery img[src]")
            .map {
                mapOf(
                    "url" to it.absUrl("src"),
                    "srcsetRaw" to it.attr("srcset"),
                    "altRaw" to it.attr("alt"),
                    "location" to it.cssSelector(),
                )
            }
            .distinctBy { it["url"] }

    private fun identity(
        document: Document,
        url: URI,
        descriptions: List<Map<String, String>>,
    ): Map<String, String> {
        val title =
            document
                .select("main .phxsg-product-banner h1[data-cy=product-title]")
                .singleOrNull()
                ?.takeIf { it.text().isNotBlank() }
        val references =
            descriptions
                .flatMap {
                    REFERENCE.findAll(input = it["textRaw"].orEmpty())
                        .map { match -> match.groupValues[1] }
                        .toList()
                }
                .distinct()
        val reference = references.singleOrNull()
        return if (
            title != null &&
                reference != null &&
                url.path.endsWith(suffix = "-$reference", ignoreCase = true)
        )
            mapOf(
                "name" to title.text(),
                "nameLocation" to title.cssSelector(),
                "reference" to reference,
                "referenceLocation" to
                    descriptions
                        .first { it["textRaw"].orEmpty().contains(other = reference) }
                        .getValue(key = "location"),
            )
        else emptyMap()
    }

    private fun specifications(
        document: Document,
    ): List<Map<String, String>> =
        document
            .select("main .phxsg-product-banner .phxsg-characteristics__table dt")
            .mapNotNull {
                val value = it.nextElementSibling()?.takeIf { node -> node.tagName() == "dd" }
                HtmlSpecificationEvidence.fact(
                    label = it.text(),
                    value = value?.text(),
                    location = it.cssSelector(),
                )
            }
            .distinctBy { it["labelRaw"] to it["valueRaw"] }

    private fun embeddedProduct(
        document: Document,
        url: URI,
        mapper: ObjectMapper,
    ): Map<*, *>? =
        document
            .select("script")
            .asSequence()
            .flatMap { it.data().lineSequence() }
            .map { it.trim() }
            .filter { it.startsWith(prefix = "new Product(") && it.endsWith(suffix = ");") }
            .mapNotNull {
                PiagetJson.read(
                    value = it.removePrefix(prefix = "new Product(").removeSuffix(suffix = ");"),
                    mapper = mapper,
                ) as? Map<*, *>
            }
            .firstOrNull { it["url"] == url.toString() }

    private val REFERENCE =
        Regex(pattern = "\\bWatch\\s+(G0A[0-9]+)\\b", option = RegexOption.IGNORE_CASE)
}

private object PiagetJson {
    fun read(
        value: String,
        mapper: ObjectMapper,
    ): Any? = runCatching { mapper.readValue(value, Any::class.java) }.getOrNull()
}
