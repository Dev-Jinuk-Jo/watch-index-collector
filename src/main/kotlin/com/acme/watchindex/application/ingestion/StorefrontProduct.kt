package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import tools.jackson.databind.ObjectMapper

internal data class StorefrontProduct(
    val reference: String,
    val name: String,
    val location: String,
    val nameLocation: String = location,
    val product: Map<String, Any?>? = null,
) {
    companion object {
        fun read(
            document: Document,
            url: URI,
            key: String,
            mapper: ObjectMapper,
        ): StorefrontProduct? {
            if (key in WatchPageEvidence.keys || key in CatalogWatch.keys)
                return if (key in WatchPageEvidence.keys)
                    WatchPageEvidence.product(document = document, url = url, key = key)
                else CatalogWatch.read(document = document, url = url, key = key)
            val canonical =
                document.select("link[rel=canonical]").singleOrNull()?.absUrl("href").orEmpty()
            val expected =
                url.toString()
                    .substringBefore(delimiter = '?')
                    .replace(
                        regex = Regex(pattern = "/collections/[^/]+/products/"),
                        replacement = "/products/",
                    )
            val alias =
                key == "yema.official" &&
                    document
                        .select("link[rel=alternate][hreflang=en]")
                        .singleOrNull()
                        ?.absUrl("href") == expected &&
                    canonical.startsWith(prefix = "https://yema.com/products/")
            return if (canonical != expected && !alias) null
            else
                when (key) {
                    in DisplayedWatchReference.headings ->
                        DisplayedWatchReference.read(
                            document = document,
                            key = key,
                            url = url,
                            mapper = mapper,
                            canonical = canonical,
                        )
                    "bremont.official",
                    "ingersoll.official",
                    -> fromHeading(document = document, url = url, key = key)
                    else ->
                        fromSchema(
                            document = document,
                            url = url,
                            canonical = canonical,
                            key = key,
                            mapper = mapper,
                        )
                }
        }

        private fun fromHeading(
            document: Document,
            url: URI,
            key: String,
        ): StorefrontProduct? {
            val bremont = key == "bremont.official"
            val heading =
                document
                    .select(if (bremont) "h1.prd-Details_Title" else "h1.product_title")
                    .singleOrNull() ?: return null
            val ref =
                if (bremont)
                    document
                        .select(
                            ".prd-Accordion_Item:has(h3:matchesOwn(^Reference No[.]$)) .prd-Accordion_Body"
                        )
                        .singleOrNull()
                else heading
            val code = ref?.text()?.substringAfterLast(delimiter = ' ').orEmpty()
            val slug = url.path.substringAfterLast(delimiter = '/')
            val matches =
                if (bremont) slug.equals(other = code, ignoreCase = true)
                else
                    code.matches(regex = Regex(pattern = "I[0-9]+")) &&
                        slug.endsWith(suffix = "-$code", ignoreCase = true)
            val identified = code.isNotBlank() && matches && heading.text().isNotBlank()
            return if (ref != null && identified)
                StorefrontProduct(
                    reference = code,
                    name = heading.text(),
                    location = ref.cssSelector(),
                    nameLocation = heading.cssSelector(),
                )
            else null
        }

        private fun fromSchema(
            document: Document,
            url: URI,
            canonical: String,
            key: String,
            mapper: ObjectMapper,
        ): StorefrontProduct? {
            val products =
                ProductJsonLd.read(document = document, mapper = mapper)
                    .filter {
                        if (
                            key in
                                setOf(
                                    "flik-flak.official",
                                    "swatch.official",
                                    "movado.official",
                                    "ebel.official",
                                )
                        )
                            matchesSku(product = it, url = url)
                        else it["url"] == canonical
                    }
                    .mapNotNull { selectVariant(group = it, url = url) }
            val codes =
                products
                    .mapNotNull {
                        (it["sku"] as? String)?.trim()?.takeIf(predicate = String::isNotBlank)
                    }
                    .distinct()
            val code = codes.singleOrNull() ?: return null
            val product = products.first { (it["sku"] as? String)?.trim() == code }
            val name = product["name"] as? String
            val matches =
                key != "yema.official" ||
                    url.path.endsWith(
                        suffix = code.replace(oldChar = '.', newChar = '-'),
                        ignoreCase = true,
                    )
            return if (name.isNullOrBlank() || !matches) null
            else
                StorefrontProduct(
                    reference = code,
                    name = name,
                    location = "script[type=application/ld+json] sku",
                    nameLocation = "script[type=application/ld+json] name",
                    product = product,
                )
        }

        private fun matchesSku(
            product: Map<String, Any?>,
            url: URI,
        ): Boolean {
            val sku = product["sku"] as? String ?: return false
            val slug = url.path.substringAfterLast(delimiter = '/').removeSuffix(suffix = ".html")
            return sku == slug.substringAfterLast(delimiter = '-')
        }

        private fun selectVariant(
            group: Map<String, Any?>,
            url: URI,
        ): Map<String, Any?>? {
            val variants = ProductJsonLd.variants(product = group)
            if (url.rawQuery != null)
                return variants.singleOrNull {
                    (it["offers"] as? Map<*, *>)?.get(key = "url") == url.toString()
                }
            return if (group["@type"] == "ProductGroup") variants.singleOrNull() else group
        }
    }
}
