package com.acme.watchindex.application.ingestion

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal data class TissotDetailEvidence(
    val reference: Map<String, String>,
    val specifications: List<Map<String, String>>,
) {
    companion object {
        fun extract(
            document: Document,
        ): TissotDetailEvidence {
            val product = document.select(".product-detail[data-product-detail]").singleOrNull()
            val panel = product?.select(".ti-pdp-right-side-wrapper")?.singleOrNull()
            val reference = panel?.select("p.product-reference")?.singleOrNull()
            val value = reference?.text()?.takeIf { it.isNotBlank() }
            return TissotDetailEvidence(
                reference =
                    if (reference != null && value != null)
                        mapOf(
                            "displayReference" to value,
                            "displayReferenceLocation" to reference.cssSelector(),
                        )
                    else emptyMap(),
                specifications =
                    panel
                        ?.select(
                            ".ti-pdp-description-details-container > " +
                                ".ti-pdp-strap-details-wrapper > ul > li.accordion"
                        )
                        .orEmpty()
                        .flatMap(transform = ::specifications),
            )
        }

        private fun specifications(
            accordion: Element,
        ): List<Map<String, String>> {
            val heading =
                accordion
                    .children()
                    .singleOrNull { it.hasClass("ti-pdp-details-heading") }
                    ?.selectFirst("h3")
                    ?.text()
            if (heading != "Watch technical data" && heading != "Strap") return emptyList()
            val region = accordion.children().singleOrNull { it.attr("role") == "region" }
            return region?.select("div.ti-pdp-details-content").orEmpty().mapNotNull { row ->
                val cells = row.children().filter { it.hasClass("ti-pdp-attribute") }
                if (cells.size != 2) null
                else
                    HtmlSpecificationEvidence.fact(
                            label = cells[0].text(),
                            value = cells[1].text(),
                            location = row.cssSelector(),
                        )
                        ?.plus(pair = "sectionRaw" to heading)
            }
        }
    }
}
