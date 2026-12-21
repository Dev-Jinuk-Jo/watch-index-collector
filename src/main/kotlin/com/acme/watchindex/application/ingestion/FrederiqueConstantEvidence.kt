package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document

internal object FrederiqueConstantEvidence {
    fun detail(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
    ): ExtractedPage {
        val canonical = document.select("head link[rel=canonical]").singleOrNull()?.attr("href")
        val heading = document.select("h1.product_title").singleOrNull()
        val reference = heading?.select(".sku")?.singleOrNull()
        val code = url.path.trimEnd('/').substringAfterLast(delimiter = '/')
        val name = heading?.ownText().orEmpty()
        val collection = heading?.selectFirst(".product_name_collection")?.text().orEmpty()
        val matches =
            canonical == url.toString().substringBefore(delimiter = '?') &&
                name.isNotBlank() &&
                code.equals(other = reference?.text(), ignoreCase = true)
        val identity =
            if (matches && heading != null && reference != null)
                mapOf(
                    "name" to "$collection $name".trim(),
                    "nameLocation" to heading.cssSelector(),
                    "reference" to reference.text(),
                    "referenceLocation" to reference.cssSelector(),
                )
            else emptyMap()
        return DetailValueExtraction.extract(
            url = url,
            rule = rule,
            document = document,
            products = emptyList(),
            provenance = mapOf(pair = "parser" to "frederique-constant-product"),
            htmlIdentityConfirmed = identity.isNotEmpty(),
            htmlIdentityEvidence = identity,
            specificationEvidenceOverride =
                if (identity.isEmpty()) emptyList()
                else
                    specificationRows(
                        document = document,
                        selector = "th.woocommerce-product-attributes-item__label",
                        valueSelector = "td.woocommerce-product-attributes-item__value",
                    ),
        )
    }
}
