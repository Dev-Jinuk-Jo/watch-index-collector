package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import tools.jackson.databind.ObjectMapper

internal object DisplayedWatchReference {
    val headings =
        mapOf(
            "aristo.official" to "h1",
            "bell-and-ross.official" to "h1.product-title",
            "cwc.official" to "h1.product__title",
            "glycine.official" to "h1",
            "stuhrling-original.official" to "h1.product-meta__title",
            "vulcain.official" to "h1.product__title",
        )

    fun read(
        document: Document,
        key: String,
        url: URI,
        mapper: ObjectMapper,
        canonical: String,
    ): StorefrontProduct? {
        val heading = document.select(headings.getValue(key = key)).singleOrNull() ?: return null
        val reference = referenceElement(document = document, key = key)
        return reference?.let {
            val code = codeOf(reference = it, key = key)
            val selected = key == "stuhrling-original.official"
            val product =
                if (selected)
                    variant(
                        document = document,
                        mapper = mapper,
                        canonical = canonical,
                        code = code,
                    )
                else null
            val valid =
                when (key) {
                    "aristo.official",
                    "glycine.official",
                    -> url.path.endsWith(suffix = code, ignoreCase = true)
                    "cwc.official" -> code.all(predicate = Char::isDigit)
                    else -> true
                }
            val identified = valid && code.isNotBlank() && heading.text().isNotBlank()
            val resolved = !selected || product != null
            if (identified && resolved)
                StorefrontProduct(
                    reference = code,
                    name = heading.text(),
                    location = reference.cssSelector(),
                    nameLocation = heading.cssSelector(),
                    product = product,
                )
            else null
        }
    }

    private fun referenceElement(
        document: Document,
        key: String,
    ): Element? =
        when (key) {
                "aristo.official" -> document.select("p > strong:containsOwn(Ref.-Nr.)")
                "bell-and-ross.official" -> document.select(".product-block__sku")
                "cwc.official" ->
                    document.select(".product__description p strong:containsOwn(Item code:)")
                "glycine.official" ->
                    document.select("p:has(strong:containsOwn(Reference Number:)) + p")
                "stuhrling-original.official" ->
                    document.select("select[name=id] option[selected][data-sku]")
                else -> document.select(".product__info-container p.product__sku")
            }
            .distinctBy { it.outerHtml() }
            .singleOrNull()

    private fun codeOf(
        reference: Element,
        key: String,
    ): String =
        when (key) {
            "stuhrling-original.official" -> reference.attr("data-sku")
            "vulcain.official" -> reference.ownText()
            else -> reference.text().substringAfterLast(delimiter = ' ')
        }.trim()

    private fun variant(
        document: Document,
        mapper: ObjectMapper,
        canonical: String,
        code: String,
    ): Map<String, Any?>? =
        ProductJsonLd.read(document = document, mapper = mapper)
            .filter { it["url"] == canonical }
            .flatMap { ProductJsonLd.variants(product = it) }
            .singleOrNull { it["sku"] == code }
}
