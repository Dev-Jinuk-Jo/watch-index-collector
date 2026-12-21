package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import tools.jackson.databind.ObjectMapper

internal object IwcEvidence {
    fun listing(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val anchors =
            OfficialAnchorCatalogEvidence.extract(
                document = document,
                url = url,
                rule = rule,
                detailCollectorKey = detailCollectorKey,
            )
        val cards =
            document.select("short-mixed-grid-collection[v-bind]").flatMap { element ->
                val data = runCatching { mapper.readTree(element.attr("v-bind")) }.getOrNull()
                if (data == null) return@flatMap emptyList()
                data.path("shortMixedGrids").flatMap { section ->
                    section.path("grid").path("products").mapNotNull { product ->
                        val address =
                            normalizeOfficialUrl(
                                rule = rule,
                                allowedHost = URI(rule.startUrl).host,
                                base = url,
                                value = product.path("url").asString(""),
                            ) ?: return@mapNotNull null
                        val path = URI(address).path
                        val reference = product.path("modelReference").asString("")
                        if (
                            isCandidatePath(rule = rule, path = path) &&
                                path
                                    .substringAfterLast(delimiter = '/')
                                    .substringBefore(delimiter = '-')
                                    .equals(other = reference, ignoreCase = true)
                        )
                            DetailAddress(url = address, collectorKey = detailCollectorKey)
                        else null
                    }
                }
            }
        val details = (anchors.details + cards).distinct()
        return ExtractedPage(
            links = anchors.links,
            details = details,
            payload =
                mapOf(
                    "parser" to "iwc-short-mixed-grid",
                    "links" to anchors.links,
                    "discoveryEvidence" to
                        mapOf(
                            "observedDetailCandidateCount" to details.size,
                            "observedContinuationCount" to anchors.links.size,
                            "coverageVerified" to false,
                        ),
                ),
        )
    }

    fun detail(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
    ): ExtractedPage {
        val rows =
            document.select(".phxsg-specs-table__row").mapNotNull { row ->
                val label = row.selectFirst(".phxsg-specs-table__row-left")?.text()
                val value = row.selectFirst(".phxsg-specs-table__row-right")?.text()
                if (label.isNullOrBlank() || value.isNullOrBlank()) return@mapNotNull null
                mapOf("labelRaw" to label, "valueRaw" to value, "location" to row.cssSelector())
            }
        val reference = rows.singleOrNull { it["labelRaw"] == "Reference" }
        val code = reference?.get(key = "valueRaw")
        val heading = document.selectFirst("h1.text-card__title")?.takeIf { it.text().isNotBlank() }
        val canonical = document.select("head link[rel=canonical]").singleOrNull()?.attr("href")
        val segment = url.path.substringAfterLast(delimiter = '/').substringBefore(delimiter = '-')
        val matches = canonical == url.toString() && segment.equals(other = code, ignoreCase = true)
        val identity =
            if (matches && heading != null && code != null)
                mapOf(
                    "name" to heading.text(),
                    "nameLocation" to heading.cssSelector(),
                    "reference" to code,
                    "referenceLocation" to reference.getValue(key = "location"),
                )
            else emptyMap()
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = emptyList(),
            provenance = mapOf(pair = "parser" to "iwc-specs-table"),
            specificationEvidenceOverride = if (identity.isEmpty()) emptyList() else rows,
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = identity.isNotEmpty(),
        )
    }
}
