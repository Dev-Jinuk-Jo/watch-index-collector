package com.acme.watchindex.application.ingestion

import org.jsoup.nodes.Document

internal object GlashutteOriginalListingEvidence {
    fun extract(
        document: Document,
        detailCount: Int,
    ): Map<String, Any> {
        val grid = document.selectFirst("[data-product-listing]")
        val evidence =
            mutableMapOf<String, Any>(
                "observedDetailCandidateCount" to detailCount,
                "hasLoadMore" to document.select("[data-product-listing-load-more]").isNotEmpty(),
                "coverageVerified" to false,
            )
        grid?.attr("data-product-listing-server-total")?.toIntOrNull()?.let {
            evidence["declaredProductCount"] = it
        }
        grid?.attr("data-product-listing-server-count")?.toIntOrNull()?.let {
            evidence["declaredPageProductCount"] = it
        }
        grid?.attr("data-product-listing-page-size")?.toIntOrNull()?.let {
            evidence["declaredPageSize"] = it
        }
        return evidence
    }
}
