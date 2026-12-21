package com.acme.watchindex.application.ingestion

import java.net.URI
import java.security.MessageDigest
import java.util.HexFormat
import java.util.Locale
import org.jsoup.nodes.Document
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper

internal object LonginesListingEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val stage = LonginesPage(url = url, rule = rule)
        val structured = stage.structured(document = document, mapper = mapper)
        val products = ProductJsonLd.read(document = document, mapper = mapper)
        val itemLists =
            document
                .select("script[type=application/ld+json]")
                .mapNotNull { readLonginesMap(value = it.data(), mapper = mapper) }
                .filter { it["@type"] == "ItemList" }
        val listedUrls =
            itemLists
                .flatMap { it.records(key = "itemListElement") }
                .mapNotNull { it["url"] as? String }
        val cards =
            stage.candidates(
                values =
                    document.select("a[data-qa-id=plp-card-link][href]").map { it.attr("href") }
            )
        val details =
            stage.candidates(
                values = document.select("a[href]").map { it.attr("href") } + listedUrls
            )
        val next =
            document
                .select("a[aria-label=\"Go to next page\"][href]")
                .mapNotNull { stage.normalize(value = it.attr("href")) }
                .filter {
                    URI(it).path == url.path && pageNumber(url = URI(it)) > pageNumber(url = url)
                }
                .distinct()
        val payload =
            mapOf(
                "parser" to "longines-html-jsonld-addresses",
                "links" to next,
                "discoveryEvidence" to
                    mapOf(
                        "observedCardCount" to cards.size,
                        "observedDetailCandidateCount" to details.size,
                        "itemLists" to itemLists,
                        "products" to products,
                    ),
                "listingCoverage" to
                    coverage(url = url, structured = structured, cards = cards, next = next),
            )
        return ExtractedPage(
            links = next,
            payload = payload,
            details = details.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
        )
    }

    private fun coverage(
        url: URI,
        structured: LonginesStructuredPage,
        cards: List<String>,
        next: List<String>,
    ): Map<String, Any> {
        return buildMap {
            val info = structured.props.record(key = "productsPageInfo")
            val listing =
                structured.fallbackRecord(prefix = "@\"ProductList\",").record(key = "products")
            val items = listing.records(key = "items")
            val refs = items.associate { it["url_key"] to it["sku"] }
            val ids = cards.map {
                refs[URI(it).path.substringAfterLast(delimiter = '/')] as? String ?: it
            }
            put(key = "listingKey", value = url.path)
            put(key = "requestedPageNumber", value = pageNumber(url = url))
            (info["current_page"] as? Number)?.let { put(key = "observedPageNumber", value = it) }
            (info["page_size"] as? Number)?.let { put(key = "pageSize", value = it) }
            (listing["total_count"] as? Number)?.let {
                put(key = "declaredProductCount", value = it)
            }
            put(key = "gridProductUrls", value = cards)
            put(key = "canonicalGridProductIds", value = ids)
            put(key = "paginationUrls", value = next)
            if (ids.isNotEmpty()) {
                val bytes = ids.sorted().joinToString(separator = "\n").toByteArray()
                put(
                    key = "pageFingerprint",
                    value =
                        HexFormat.of()
                            .formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),
                )
            }
        }
    }

    private fun pageNumber(
        url: URI,
    ): Int = url.rawQuery?.removePrefix(prefix = "page=")?.toIntOrNull() ?: 1
}

internal object LonginesDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val stage = LonginesPage(url = url, rule = rule)
        val identity = identity(document = document, stage = stage)
        val products = ProductJsonLd.read(document = document, mapper = mapper)
        val structured = stage.structured(document = document, mapper = mapper)
        val specs = specifications(structured = structured, reference = identity["reference"])
        val provenance =
            mutableMapOf<String, Any>(
                "parser" to "longines-html-next-jsonld-detail",
                "products" to products,
            )
        if (identity.isNotEmpty()) {
            provenance["displayReference"] = identity.getValue(key = "reference")
            provenance["displayReferenceLocation"] = identity.getValue(key = "referenceLocation")
            provenance["productImageEvidence"] = images(document = document)
            provenance["displayPriceEvidence"] =
                document.select("main [data-qa-id=product-price]").map {
                    mapOf("valueRaw" to it.text(), "location" to it.cssSelector())
                }
            provenance["descriptionEvidence"] =
                document
                    .select("main [data-qa-id=product-description]")
                    .map {
                        mapOf("textRaw" to it.text(), "location" to it.cssSelector())
                    }
                    .distinctBy { it["textRaw"] }
        }
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products =
                products.filter {
                    matchesProduct(product = it, identity = identity, stage = stage)
                },
            provenance = provenance,
            specificationEvidenceOverride = specs,
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = identity.isNotEmpty(),
        )
    }

    private fun identity(
        document: Document,
        stage: LonginesPage,
    ): Map<String, String> {
        val canonical =
            document.select("head link[rel=canonical][href]").singleOrNull()?.let {
                stage.normalize(value = it.attr("href"))
            }
        val heading =
            document.select("main h1").singleOrNull()?.takeIf { it.ownText().isNotBlank() }
        val label = heading?.select(".sr-only")?.singleOrNull()
        val reference = label?.text()?.removePrefix(prefix = "-")?.trim().orEmpty()
        val slug = reference.lowercase(locale = Locale.ROOT).replace(oldChar = '.', newChar = '-')
        val matchesPage =
            canonical == stage.url.toString() &&
                reference.isNotBlank() &&
                stage.url.path.endsWith(suffix = "-$slug")
        return if (matchesPage && heading != null && label != null) {
            mapOf(
                "name" to heading.ownText(),
                "nameLocation" to heading.cssSelector(),
                "reference" to reference,
                "referenceLocation" to label.cssSelector(),
            )
        } else emptyMap()
    }

    private fun matchesProduct(
        product: Map<String, Any?>,
        identity: Map<String, String>,
        stage: LonginesPage,
    ): Boolean {
        val reference = identity["reference"] ?: return false
        val explicit =
            (product["url"] as? String) ?: (product.record(key = "offers")["url"] as? String)
        return product["sku"] == reference &&
            (explicit == null || stage.normalize(value = explicit) == stage.url.toString())
    }

    private fun specifications(
        structured: LonginesStructuredPage,
        reference: String?,
    ): List<Map<String, String>> {
        val main = structured.product(documentName = "ProductPageDocument")
        val additional = structured.product(documentName = "ProductPageAdditionalDocument")
        val sameProduct = main["uid"]?.let { it == additional["uid"] } == true
        val bound = reference != null && main["sku"] == reference && sameProduct
        if (!bound) return emptyList()
        val rows = additional.record(key = "custom_attributesV2").records(key = "items")
        return rows.flatMap { row ->
            val label = row["label"] as? String
            val code = row["code"] as? String
            val options =
                row.records(key = "selected_options").mapNotNull { it["label"] as? String }
            val values = listOfNotNull(element = row["value"] as? String) + options
            if (label.isNullOrBlank() || code.isNullOrBlank()) emptyList()
            else
                values
                    .filter { it.isNotBlank() }
                    .map { value ->
                        mapOf(
                            "labelRaw" to label,
                            "valueRaw" to value,
                            "codeRaw" to code,
                            "location" to
                                "script#__NEXT_DATA__ ProductPageAdditionalDocument custom_attributesV2.$code",
                        )
                    }
        }
    }

    private fun images(
        document: Document,
    ): List<Map<String, String>> =
        document
            .select("main [data-qa-id=pdp-gallery] img[src]")
            .mapNotNull { image ->
                val url =
                    image.absUrl("src").takeIf { it.startsWith(prefix = "https://") }
                        ?: return@mapNotNull null
                mapOf(
                    "url" to url,
                    "urlRaw" to image.attr("src"),
                    "altRaw" to image.attr("alt"),
                    "location" to image.cssSelector(),
                )
            }
            .distinctBy { it["url"] }
}

private data class LonginesPage(val url: URI, val rule: OfficialSiteRule) {
    fun normalize(
        value: String,
    ): String? =
        normalizeOfficialUrl(
            rule = rule,
            allowedHost = URI(rule.startUrl).host,
            base = url,
            value = value,
        )

    fun candidates(
        values: List<String>,
    ): List<String> =
        values
            .mapNotNull(transform = ::normalize)
            .filter { isCandidatePath(rule = rule, path = URI(it).path) }
            .distinct()

    fun structured(
        document: Document,
        mapper: ObjectMapper,
    ): LonginesStructuredPage {
        val script = document.selectFirst("script#__NEXT_DATA__[type=application/json]")
        val root = script?.let { readLonginesMap(value = it.data(), mapper = mapper) }.orEmpty()
        return LonginesStructuredPage(
            props = root.record(key = "props").record(key = "pageProps"),
            slug = url.path.substringAfterLast(delimiter = '/'),
        )
    }
}

private data class LonginesStructuredPage(val props: Map<*, *>, val slug: String) {
    fun fallbackRecord(
        prefix: String,
    ): Map<*, *> =
        props
            .record(key = "fallback")
            .entries
            .singleOrNull { (key, _) -> (key as? String)?.startsWith(prefix = prefix) == true }
            ?.value as? Map<*, *> ?: emptyMap<String, Any>()

    fun product(
        documentName: String,
    ): Map<*, *> =
        props
            .record(key = "fallback")
            .record(key = "@\"$documentName\",\"en-us\",\"$slug\",")
            .record(key = "products")
            .records(key = "items")
            .singleOrNull() ?: emptyMap<String, Any>()
}

private fun readLonginesMap(
    value: String,
    mapper: ObjectMapper,
): Map<String, Any?>? {
    return runCatching {
        mapper.readValue(value, object : TypeReference<Map<String, Any?>>() {})
    }
        .getOrNull()
}

private fun Map<*, *>.record(
    key: String,
): Map<*, *> = get(key = key) as? Map<*, *> ?: emptyMap<String, Any>()

private fun Map<*, *>.records(
    key: String,
): List<Map<*, *>> = (get(key = key) as? List<*>)?.filterIsInstance<Map<*, *>>().orEmpty()
