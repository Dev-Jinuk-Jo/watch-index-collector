package com.acme.watchindex.application.ingestion

import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal object CatalogSpecs {
    private data class Specs(val selector: String, val label: String? = null)

    private val sections =
        mapOf(
            "edox.official" to Specs(selector = ".characteristics_content p > strong + span"),
            "minase.official" to
                Specs(selector = "h5:has(strong:matchesOwn(^SPEC$)) + div", label = "SPEC"),
            "laco.official" to Specs(selector = "dt + dd"),
            "archimede.official" to Specs(selector = "tr > td:first-child + td[valign=top]"),
            "damasko.official" to Specs(selector = "h3.anchor-scroll-margin + p"),
            "flik-flak.official" to
                Specs(selector = ".b-product-highlights li", label = "Specification"),
            "tutima.official" to Specs(selector = "tr > td:first-child + td"),
            "eberhard-co.official" to
                Specs(
                    selector =
                        "[data-widget_type=woocommerce-product-content.default] .elementor-widget-container > p",
                    label = "Specification",
                ),
            "van-cleef-arpels.official" to
                Specs(
                    selector = "p.vca-pdp-v2-product-detail-panel-list-definition",
                    label = "Product details",
                ),
            "maurice-lacroix.official" to
                Specs(selector = "li.attribute-values > .attribute-values__label + span"),
            "ebel.official" to Specs(selector = ".product-bottom-detail", label = "Description"),
            "f-p-journe.official" to
                Specs(
                    selector =
                        "p[class*=ProductPage-module__featureValue]:has(span[class*=ProductPage-module__featureName])"
                ),
            "jaquet-droz.official" to
                Specs(
                    selector = "p:matchesOwn((?i)(power reserve|self-winding movement))",
                    label = "Description",
                ),
            "ball.official" to Specs(selector = "h6.uppercase + ul.attributes"),
            "le-jour.official" to
                Specs(
                    selector =
                        "details:has(summary span:matchesOwn(^SPECIFICATIONS$)) .collapsible-tab__text p",
                    label = "Specifications",
                ),
            "doxa.official" to Specs(selector = "h6 + p:has(.metafield-multi_line_text_field)"),
            "arnold-son.official" to
                Specs(selector = "details.details:has(summary:matchesOwn(^Case$)) dt + dd"),
            "armin-strom.official" to
                Specs(
                    selector = "details p:matchesOwn((diameter|thickness|power reserve|jewels))",
                    label = "Specification",
                ),
            "montblanc.official" to Specs(selector = ".pdp-attr-name + .pdp-attr-group-definition"),
            "girard-perregaux.official" to
                Specs(selector = "li > span.text-neutral-500 + span.text-neutral-700"),
            "wempe.official" to Specs(selector = "dl.we-definition-list dt + dd"),
            "bulova.official" to Specs(selector = "span.h5.shrink-0 + span.h5.text-right"),
            "certina.official" to
                Specs(selector = ".field--label + div:has(.field-title) .field-title"),
            "union-glashutte.official" to Specs(selector = ".tab__content li > h4 + p"),
            "baume-mercier.official" to Specs(selector = "h1.h1-title + h2", label = "Description"),
            "chopard.official" to Specs(selector = "dt.spec + dd.spec__value"),
            "ming.official" to Specs(selector = ".spec-container ul > li", label = "Specification"),
            "muhle-glashutte.official" to
                Specs(selector = ".single-attribute > .font-style-4 + div"),
            "skagen.official" to Specs(selector = ".attribute > .label + .value"),
            "hermes.official" to
                Specs(selector = ".product-toggle-productDetail > p", label = "Product details"),
            "wenger.official" to
                Specs(selector = ".c-attribute-table__attribute + .c-attribute-table__value"),
            "chronoswiss.official" to
                Specs(selector = "div:matchesOwn(^(Water resistance|Diameter)$) > div.text-xl"),
            "emporio-armani.official" to
                Specs(selector = "li.text-light-7 > div:has(br)", label = "Product details"),
            "gucci.official" to
                Specs(
                    selector = "ul:has(> li:matchesOwn(^YA[0-9]+)) > li",
                    label = "Product details",
                ),
            "squale.official" to
                Specs(
                    selector =
                        "span:matchesOwn(^(Case Material|Water Resistant|Case Back Type)$) > strong"
                ),
            "swatch.official" to
                Specs(selector = ".b-product-highlights li", label = "Specification"),
            "movado.official" to Specs(selector = "h5 + span.font-normal"),
        )

    fun read(
        document: Document,
        key: String,
    ): List<Map<String, String>> {
        val rule = sections[key] ?: return emptyList()
        return document.select(rule.selector).mapNotNull {
            val label = rule.label ?: label(element = it, key = key)
            HtmlSpecificationEvidence.fact(
                label = label.orEmpty().removeSuffix(suffix = ":"),
                value =
                    if (key == "f-p-journe.official" || key == "certina.official") it.ownText()
                    else it.text(),
                location = it.cssSelector(),
            )
        }
    }

    private fun label(
        element: Element,
        key: String,
    ): String? =
        when (key) {
            "chronoswiss.official",
            "squale.official",
            -> element.parent()?.ownText()
            "f-p-journe.official" -> element.selectFirst("span")?.text()
            "certina.official" ->
                element
                    .parents()
                    .firstOrNull { it.previousElementSibling()?.hasClass("field--label") == true }
                    ?.previousElementSibling()
                    ?.text()
            else -> element.previousElementSibling()?.text()
        }
}
