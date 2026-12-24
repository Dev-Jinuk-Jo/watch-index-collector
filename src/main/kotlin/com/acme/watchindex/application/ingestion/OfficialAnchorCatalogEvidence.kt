package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document

internal object OfficialAnchorCatalogEvidence {
    // INGESTION-016: keep direct model links usable while skipping oversized collection pages.
    private val oversizedRolexListings =
        setOf("/watches/datejust", "/watches/land-dweller", "/watches/day-date")

    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
    ): ExtractedPage {
        val links =
            document
                .select("a[href], link[rel=next][href]")
                .mapNotNull {
                    normalizeOfficialUrl(
                        rule = rule,
                        allowedHost = URI(rule.startUrl).host,
                        base = url,
                        value = it.attr("href"),
                    )
                }
                .map { address ->
                    if (rule.key == FREDERIQUE_CONSTANT_KEY && url.rawQuery != null)
                        address.substringBefore(delimiter = '?') + "?" + url.rawQuery
                    else address
                }
                .filter { it != url.toString() }
                .distinct()
        val (details, listings) =
            links.partition { isCandidatePath(rule = rule, path = URI(it).path) }
        val continuation =
            if (rule.key == ROLEX_COLLECTOR_KEY) {
                listings
                    .filterNot { URI(it).path in oversizedRolexListings }
                    .sortedByDescending { URI(it).path == "/watches/air-king" }
            } else listings
        return ExtractedPage(
            links = continuation,
            details = details.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
            payload =
                mapOf(
                    "parser" to "official-html-catalog-anchors",
                    "links" to continuation,
                    "discoveryEvidence" to
                        mapOf(
                            "observedDetailCandidateCount" to details.size,
                            "observedContinuationCount" to continuation.size,
                            "coverageVerified" to false,
                        ),
                ),
        )
    }
}
