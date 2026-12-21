package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document

internal object OfficialAnchorCatalogEvidence {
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
        val (details, continuation) =
            links.partition { isCandidatePath(rule = rule, path = URI(it).path) }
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
