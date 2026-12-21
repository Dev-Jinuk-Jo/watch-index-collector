package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import tools.jackson.databind.ObjectMapper

internal object ReferenceProductEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val canonical = document.select("head link[rel=canonical]").singleOrNull()?.attr("href")
        val displayed =
            document
                .select(".reference-informations__heading-reference span")
                .singleOrNull()
                ?.text()
        val product =
            ProductJsonLd.read(document = document, mapper = mapper).singleOrNull {
                canonical == url.toString() &&
                    matches(product = it, url = url, key = rule.key, displayed = displayed) &&
                    (it["url"] == null || it["url"] == canonical)
            }
        val provenance = mutableMapOf<String, Any>("parser" to "official-reference-product")
        val reference =
            when (rule.key) {
                LANGE_COLLECTOR_KEY -> displayed
                OMEGA_KR_KEY -> product?.get(key = "sku")
                else -> product?.get(key = "mpn") ?: product?.get(key = "sku")
            }
        if (product != null && reference != null) provenance["displayReference"] = reference
        provenance["productImageEvidence"] =
            OfficialAnchorDetailEvidence.imageEvidence(products = listOfNotNull(element = product))
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = listOfNotNull(element = product),
            provenance = provenance,
            specificationEvidenceOverride =
                if (product == null) emptyList()
                else specifications(document = document, key = rule.key, product = product),
        )
    }

    private fun specifications(
        document: Document,
        key: String,
        product: Map<String, Any?>,
    ): List<Map<String, String>> =
        when (key) {
            LANGE_COLLECTOR_KEY ->
                specificationRows(
                    document = document,
                    selector = ".technical-details__detail-title",
                    valueSelector = "li",
                )
            OMEGA_KR_KEY ->
                specificationRows(
                    document = document,
                    selector = "dt.ow-font-bold",
                    valueSelector = "dd.technical-data-value",
                )
            "cartier.official" -> cartier(document = document)
            "blancpain.official" ->
                specificationRows(
                    document = document,
                    selector = "dt",
                    valueSelector = "dd",
                )
            else -> properties(product = product)
        }

    private fun properties(
        product: Map<String, Any?>,
    ): List<Map<String, String>> {
        val properties = product["additionalProperty"] as? List<*>
        return properties.orEmpty().mapIndexedNotNull { index, item ->
            val row = item as? Map<*, *> ?: return@mapIndexedNotNull null
            val label = row["name"] as? String
            val value = row["value"] as? String
            if (label.isNullOrBlank() || value.isNullOrBlank()) return@mapIndexedNotNull null
            mapOf(
                "labelRaw" to label,
                "valueRaw" to value,
                "location" to "Product.additionalProperty[$index]",
            )
        }
    }

    private fun matches(
        product: Map<String, Any?>,
        url: URI,
        key: String,
        displayed: String?,
    ): Boolean {
        val sku = product["sku"] as? String ?: return false
        val segment = url.path.substringAfterLast(delimiter = '/')
        val offer = product["offers"] as? Map<*, *>
        val address = offer?.get(key = "url")
        return when (key) {
            LANGE_COLLECTOR_KEY ->
                address == url.toString() &&
                    displayed != null &&
                    segment.endsWith(suffix = "-" + displayed.replace(oldChar = '.', newChar = '-'))
            OMEGA_KR_KEY ->
                product["url"] == url.toString() &&
                    sku.replace(oldValue = ".", newValue = "") ==
                        segment.substringAfterLast(delimiter = '-')
            "cartier.official" -> address == url.path && segment.endsWith(suffix = "-$sku.html")
            "blancpain.official" ->
                address == url.toString() && segment.endsWith(suffix = "-$sku", ignoreCase = true)
            else -> product["@id"] == "$url#product" && sku == segment
        }
    }

    private fun cartier(
        document: Document,
    ): List<Map<String, String>> =
        document.select(".pdp__product-spec .attribute").mapNotNull { row ->
            val label = row.selectFirst(".heading-type")?.text()
            val value = row.select(".font-family--serif").text()
            if (label.isNullOrBlank() || value.isBlank()) return@mapNotNull null
            mapOf("labelRaw" to label, "valueRaw" to value, "location" to row.cssSelector())
        }
}

internal fun specificationRows(
    document: Document,
    selector: String,
    valueSelector: String,
): List<Map<String, String>> =
    document.select(selector).mapNotNull { label ->
        val next = label.nextElementSibling() ?: return@mapNotNull null
        if (!next.`is`(valueSelector) || label.text().isBlank() || next.text().isBlank())
            return@mapNotNull null
        mapOf(
            "labelRaw" to label.text(),
            "valueRaw" to next.text(),
            "location" to label.cssSelector(),
        )
    }
