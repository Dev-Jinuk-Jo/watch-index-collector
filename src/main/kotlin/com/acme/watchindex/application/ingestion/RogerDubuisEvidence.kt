package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import tools.jackson.databind.ObjectMapper

internal object RogerDubuisListingEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val grids = document.select("main mixed-grid")
        val embedded = grids.flatMap { grid ->
            (RogerDubuisJson.read(value = grid.attr(":products"), mapper = mapper) as? List<*>)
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
                    "parser" to "roger-dubuis-html-embedded-addresses",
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

internal object RogerDubuisDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val embedded =
            document
                .select("light-checkout-panel")
                .mapNotNull {
                    RogerDubuisJson.read(value = it.attr(":reference"), mapper = mapper)
                        as? Map<*, *>
                }
                .singleOrNull { it["url"] == url.toString() }
        val identity = identity(document = document, url = url, embedded = embedded)
        val provenance = mutableMapOf<String, Any>()
        if (embedded != null) provenance["embeddedProduct"] = embedded
        identity["reference"]?.let { provenance["displayReference"] = it }
        identity["referenceLocation"]?.let { provenance["displayReferenceLocation"] = it }
        provenance["productImageEvidence"] = images(document = document, embedded = embedded)
        provenance["priceEvidence"] =
            document.select(".page-header .sgphx-product-banner__price").map {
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

    private fun identity(
        document: Document,
        url: URI,
        embedded: Map<*, *>?,
    ): Map<String, String> {
        val title =
            document.select(".page-header .sgphx-product-banner__title h1").singleOrNull()?.takeIf {
                it.text().isNotBlank()
            }
        val reference = embedded?.get(key = "sapReference") as? String
        return if (
            title != null &&
                !reference.isNullOrBlank() &&
                url.path.endsWith(suffix = "-$reference", ignoreCase = true)
        ) {
            mapOf(
                "name" to title.text(),
                "nameLocation" to title.cssSelector(),
                "reference" to reference,
                "referenceLocation" to "light-checkout-panel@:reference.sapReference",
            )
        } else emptyMap()
    }

    private fun specifications(
        document: Document,
    ): List<Map<String, String>> {
        val highlights =
            document.select("main .sgphx-highlights-card").mapNotNull {
                HtmlSpecificationEvidence.fact(
                    label = it.select(".sgphx-highlights-card__title").text(),
                    value = it.select(".sgphx-collapse__content").text(),
                    location = it.cssSelector(),
                )
            }
        val descriptions =
            document.select("main .sgphx-fifty-fifty__text").mapNotNull {
                HtmlSpecificationEvidence.fact(
                    label = it.select(".sgphx-headings__titles").text(),
                    value = it.select(".sgphx-rich-text").text(),
                    location = it.cssSelector(),
                )
            }
        return (highlights + descriptions).distinctBy { it["labelRaw"] to it["valueRaw"] }
    }

    private fun images(
        document: Document,
        embedded: Map<*, *>?,
    ): List<Map<String, String>> {
        val images =
            document.select(".page-header .sgphx-product-banner img[src]").map {
                mapOf(
                    "url" to it.absUrl("src"),
                    "srcsetRaw" to it.attr("srcset"),
                    "location" to it.cssSelector(),
                )
            }
        val image = ((embedded?.get(key = "image") as? Map<*, *>)?.get(key = "image") as? Map<*, *>)
        val source = image?.get(key = "src") as? String
        val embeddedImages =
            if (source?.startsWith(prefix = "https://") == true)
                listOf(
                    element =
                        mapOf(
                            "url" to source,
                            "location" to "light-checkout-panel@:reference.image.image.src",
                        )
                )
            else emptyList()
        return (images + embeddedImages)
            .filter { it.getValue(key = "url").startsWith(prefix = "https://") }
            .distinctBy { it["url"] }
    }
}

private object RogerDubuisJson {
    fun read(
        value: String,
        mapper: ObjectMapper,
    ): Any? = runCatching { mapper.readValue(value, Any::class.java) }.getOrNull()
}
