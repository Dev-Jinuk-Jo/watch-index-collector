package com.acme.watchindex.application.ingestion

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal object StorefrontSpecifications {
    fun read(
        document: Document,
        key: String,
    ): List<Map<String, String>> =
        readSections(document = document, key = key).distinctBy { it["labelRaw"] to it["valueRaw"] }

    private fun readSections(
        document: Document,
        key: String,
    ): List<Map<String, String>> =
        when (key) {
            in WatchPageEvidence.keys -> WatchPageEvidence.facts(document = document, key = key)
            "aristo.official" ->
                document
                    .select(
                        ".text-block + .text-block p:matchesOwn(^(Gehäusedurchmesser|Wasserdichtigkeit)$)"
                    )
                    .mapNotNull {
                        fact(
                            element = it,
                            label = it.text(),
                            value = it.parent()?.previousElementSibling()?.text(),
                        )
                    }
            "bell-and-ross.official" ->
                document.select(".disclosure__content p > strong:first-child").mapNotNull {
                    fact(element = it, label = it.text(), value = it.parent()?.ownText())
                }
            "cwc.official" ->
                document.select(".product__description li").mapNotNull {
                    fact(element = it, label = "Specification", value = it.text())
                }
            "graham.official" ->
                siblings(
                    document = document,
                    selector = "h3:matchesOwn(^(LIMITED EDITION|DESCRIPTION)$) + p",
                )
            "glycine.official" ->
                siblings(document = document, selector = "p:has(> strong:matchesOwn(:$)) + p")
            "mathey-tissot.official" ->
                document.select("ul.features li > span").mapNotNull {
                    fact(element = it, label = it.text(), value = it.parent()?.ownText())
                }
            "stuhrling-original.official" ->
                document.select("li:matchesOwn(^Case Size:)").mapNotNull {
                    pair(element = it, text = it.text())
                }
            "vulcain.official" ->
                document.select("p.p1 > span.s1").mapNotNull {
                    fact(element = it, label = "Description", value = it.text())
                }
            else -> readAccordions(document = document, key = key)
        }

    private fun readAccordions(
        document: Document,
        key: String,
    ): List<Map<String, String>> =
        when (key) {
            "alpina.official" ->
                document.select(".tab__content p > span:first-child").mapNotNull {
                    val group = it.closest(".tab")?.selectFirst("label")?.text().orEmpty()
                    fact(
                        element = it,
                        label = "$group ${it.text()}",
                        value = it.parent()?.ownText(),
                    )
                }
            "bremont.official" ->
                document.select(".prd-Accordion_Item").mapNotNull {
                    val label = it.selectFirst("h3")?.text()
                    if (
                        label in
                            setOf(
                                "Movement",
                                "Case",
                                "Case back",
                                "Dial & Hands",
                                "Crystal",
                                "Water Resistance",
                                "Strap",
                                "Weight",
                            )
                    )
                        fact(
                            element = it,
                            label = label,
                            value = it.selectFirst(".prd-Accordion_Body")?.text(),
                        )
                    else null
                }
            "daniel-wellington.official" ->
                siblings(document = document, selector = "li > span.fw-light + span.fw-bold")
            "fortis.official" ->
                siblings(
                    document = document,
                    selector = ".specs_item > .subline_primary + .subline_default",
                )
            "yema.official" -> siblings(document = document, selector = ".v-stack > p.h6 + .prose")
            else -> readRows(document = document, key = key)
        }

    private fun readRows(
        document: Document,
        key: String,
    ): List<Map<String, String>> =
        when (key) {
            "ingersoll.official" ->
                document.select("p:has(strong:containsOwn(SPECIFICATIONS))").flatMap { row ->
                    row.textNodes().mapNotNull { pair(element = row, text = it.text()) }
                }
            "luminox.official",
            "mondaine.official",
            ->
                document.select(".product__callouts-item-text p").mapNotNull {
                    fact(element = it, label = "Product callout", value = it.text())
                }
            "marathon.official",
            "sea-gull.official",
            ->
                document
                    .select(
                        "[id$=__technical_info] p > strong:first-child, " +
                            ".product-tabs__tab-item-content p > strong:first-child"
                    )
                    .mapNotNull {
                        fact(
                            element = it,
                            label = it.text(),
                            value = it.parent()?.ownText()?.removePrefix(prefix = ":"),
                        )
                    }
            "nixon.official" ->
                document.select(".product__description-line-item").mapNotNull {
                    pair(element = it, text = it.text())
                }
            "timex.official" ->
                siblings(
                    document = document,
                    selector =
                        ".product-specifications-highlight__spec-list-item-title + " +
                            ".product-specifications-highlight__spec-list-item-value",
                )
            else -> CatalogSpecs.read(document = document, key = key)
        }

    private fun siblings(
        document: Document,
        selector: String,
    ): List<Map<String, String>> =
        document.select(selector).mapNotNull {
            fact(element = it, label = it.previousElementSibling()?.text(), value = it.text())
        }

    private fun pair(
        element: Element,
        text: String,
    ): Map<String, String>? =
        if (':' in text)
            fact(
                element = element,
                label = text.substringBefore(delimiter = ':'),
                value = text.substringAfter(delimiter = ':'),
            )
        else null

    private fun fact(
        element: Element,
        label: String?,
        value: String?,
    ): Map<String, String>? =
        HtmlSpecificationEvidence.fact(
            label = label.orEmpty().trim().removeSuffix(suffix = ":"),
            value = value?.trim(),
            location = element.cssSelector(),
        )
}
