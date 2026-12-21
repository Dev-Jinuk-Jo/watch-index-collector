package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document

internal object NomosListingEvidence {
    fun extract(
        document: Document,
        details: Set<String>,
    ): Map<String, Any?> {
        val cardUrls =
            document
                .select(".product-box--watch a[href]")
                .mapNotNull { it.absUrl("href").takeIf(predicate = String::isNotBlank) }
                .distinct()
        val families =
            document
                .select("a[href]")
                .mapNotNull { it.absUrl("href").takeIf(predicate = String::isNotBlank) }
                .filter {
                    runCatching {
                            URI(it).path?.startsWith(prefix = "/en/watches/families/") == true
                        }
                        .getOrDefault(defaultValue = false)
                }
                .distinct()
        return mapOf(
            "observedProductCardLinkCount" to cardUrls.size,
            "observedDetailCandidateCount" to cardUrls.count { it in details },
            "observedProductCardUrls" to cardUrls,
            "observedFamilyAndModelUrls" to families,
            "expectedProductCount" to null,
            "coverageVerified" to false,
        )
    }
}

internal data class NomosDetailEvidence(
    val reference: Map<String, String>,
    val identityEvidence: Map<String, String>,
    val identityConfirmed: Boolean,
    val specifications: List<Map<String, String>>,
) {
    companion object {
        fun extract(
            document: Document,
        ): NomosDetailEvidence {
            val nameElement = document.select("main.product-detail--watch h1").singleOrNull()
            val referenceElement =
                document
                    .select(
                        "main.product-detail--watch #specs " +
                            ".product-specs__header.specs-list--ref dd"
                    )
                    .singleOrNull()
            val name = nameElement?.text().orEmpty()
            val referenceText = referenceElement?.text().orEmpty()
            val identityEvidence =
                if (name.isNotBlank() && referenceText.isNotBlank()) {
                    mapOf(
                        "name" to name,
                        "nameLocation" to nameElement?.cssSelector().orEmpty(),
                        "reference" to referenceText,
                        "referenceLocation" to referenceElement?.cssSelector().orEmpty(),
                    )
                } else emptyMap()
            val reference =
                if (referenceText.isNotBlank()) {
                    mapOf(
                        "displayReference" to referenceText,
                        "displayReferenceLocation" to referenceElement?.cssSelector().orEmpty(),
                    )
                } else emptyMap()
            return NomosDetailEvidence(
                reference = reference,
                identityEvidence = identityEvidence,
                identityConfirmed = identityEvidence.isNotEmpty(),
                specifications = specifications(document = document),
            )
        }

        private fun specifications(
            document: Document,
        ): List<Map<String, String>> =
            document
                .select(
                    "main.product-detail--watch #specs .product-specs__listing dl, " +
                        "main.product-detail--watch #caliber .product-caliber__listing dl"
                )
                .flatMap { list ->
                    list.select("dt").mapNotNull { term ->
                        val value = term.nextElementSibling()?.takeIf { it.tagName() == "dd" }
                        HtmlSpecificationEvidence.fact(
                            label = term.text(),
                            value = value?.text(),
                            location = value?.cssSelector().orEmpty(),
                        )
                    }
                }
                .distinct()
                .take(n = 100)
    }
}
