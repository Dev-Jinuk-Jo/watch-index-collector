package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document

internal object JunghansListingEvidence {
    fun extract(
        links: List<String>,
        details: Set<String>,
    ): Map<String, Any?> {
        val watches = links.filter { URI(it).path.startsWith(prefix = "/en/watches/") }.toSet()
        return mapOf(
            "observedWatchLinkCount" to watches.size,
            "observedDetailCandidateCount" to watches.count { it in details },
            "observedListingUrls" to (watches - details).sorted(),
            "expectedProductCount" to null,
            "coverageVerified" to false,
            "coverageReason" to
                "No declared total or terminal pagination evidence in the captured HTML",
        )
    }
}

internal data class JunghansDetailEvidence(
    val reference: Map<String, String>,
    val specifications: List<Map<String, String>>,
) {
    companion object {
        fun extract(
            document: Document,
        ): JunghansDetailEvidence {
            val article = document.select("main h1").singleOrNull()?.nextElementSibling()
            val match = article?.text()?.let { ARTICLE.matchEntire(input = it) }
            val reference =
                if (article != null && match != null) {
                    mapOf(
                        "displayReference" to match.groupValues[1],
                        "displayReferenceLocation" to article.cssSelector(),
                    )
                } else emptyMap()
            return JunghansDetailEvidence(
                reference = reference,
                specifications = specifications(document = document),
            )
        }

        private fun specifications(
            document: Document,
        ): List<Map<String, String>> {
            val section = document.select("main section#technische-details").singleOrNull()
            return section?.select("p").orEmpty().mapNotNull { value ->
                val label = value.previousElementSibling()?.takeIf { it.tagName() == "div" }
                HtmlSpecificationEvidence.fact(
                        label = label?.text().orEmpty(),
                        value = value.text(),
                        location = value.cssSelector(),
                    )
                    ?.plus(pair = "sectionRaw" to "Technical details")
            }
        }

        private val ARTICLE = Regex(pattern = "^Article no\\.:\\s*([0-9]+/[0-9]+\\.[0-9]+)$")
    }
}
