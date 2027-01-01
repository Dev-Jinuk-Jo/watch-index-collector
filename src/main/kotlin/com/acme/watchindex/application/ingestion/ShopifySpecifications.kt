package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal data class ShopifyFact(
    val url: String,
    val field: String,
    val value: String,
    val unit: String,
    val evidence: String,
    val location: String,
)

internal object ShopifySpecifications {
    private const val MAX_LENGTH = 1000
    private val labels =
        mapOf(
            "case diameter" to "case_diameter",
            "diameter" to "case_diameter",
            "case width" to "case_width",
            "case size" to "case_size",
            "watch size" to "case_size",
            "band width" to "band_width",
            "water rating" to "water_resistance",
            "watch movement type" to "movement",
            "watch case thickness" to "case_thickness",
            "watch case material" to "case_material",
            "mouvement" to "movement",
            "étanchéité" to "water_resistance",
            "방수" to "water_resistance",
            "방수 기능" to "water_resistance",
            "lug to lug length" to "lug_to_lug",
            "유리" to "crystal",
            "무브먼트" to "movement",
            "케이스 직경" to "case_diameter",
            "케이스 두께" to "case_thickness",
            "waterproofness" to "water_resistance",
            "w/r" to "water_resistance",
            "case thickness" to "case_thickness",
            "case height" to "case_height",
            "case length" to "case_length",
            "lug width" to "lug_width",
            "lug to lug" to "lug_to_lug",
            "water resistance" to "water_resistance",
            "water resistant" to "water_resistance",
            "waterproof" to "water_resistance",
            "power reserve" to "power_reserve",
            "movement type" to "movement",
            "movement" to "movement",
            "glass" to "crystal",
            "crystal" to "crystal",
            "case material" to "case_material",
        )
    private val measurement =
        Regex(
            pattern =
                """^ø?\s*(\d{1,4}(?:[.,]\d{1,2})?)\s*(mm|m|meters?|metres?|atm|bar|h|hrs?|hours?)\b"""
        )
    private val movement =
        Regex(
            pattern =
                """\b(automatic|automatique|mech?a[- ]?quartz|quartz|solar|manual winding|hand[- ]wound|쿼츠|오토매틱)\b"""
        )
    private const val SCOPES =
        ".product__description, .product-description, .product-single__description, [class*=specification], [id*=specification], .product-specs, [itemprop=description], details:has(summary:matches((?i)specifications|technical details|product details))"

    fun read(
        document: Document,
        url: URI,
        key: String?,
    ): List<ShopifyFact> = candidates(document = document, url = url, key = key).map { it.fact }

    fun evidence(
        document: Document,
        url: URI,
    ): List<Map<String, String>> =
        candidates(document = document, url = url, key = null)
            .filterNot { it.raw.containsKey(key = "evidence") }
            .map { it.raw }

    private data class Candidate(val fact: ShopifyFact, val raw: Map<String, String>)

    private fun candidates(
        document: Document,
        url: URI,
        key: String?,
    ): List<Candidate> {
        val canonical = document.select("link[rel=canonical]").map { it.absUrl("href") }.distinct()
        val address = canonical.singleOrNull()?.let { runCatching { URI(it) }.getOrNull() }
        if (address != url) return emptyList()
        val product = document.clone()
        product
            .select(
                "footer, nav, template, product-recommendations, product-card, .related-products, " +
                    ".product-recommendations, .recently-viewed, .jdgm-rev, [itemprop=review]"
            )
            .empty()
        return extract(document = product, url = url, key = key)
    }

    private fun extract(
        document: Document,
        url: URI,
        key: String?,
    ): List<Candidate> {
        val specific =
            key?.let { StorefrontSpecifications.read(document = document, key = it) }.orEmpty()
        val common =
            document.select(SCOPES).flatMap { section ->
                section.select("tr, dt, p, li").mapNotNull { pair(row = it) }
            }
        val accordions =
            document
                .select(
                    "details > summary, .specs__item > h3, .product__shinola-mini-details-chart-item-label, " +
                        ".accordion-mf__spec-label, .accordionItem__Key, .specifications__content-list h3"
                )
                .mapNotNull {
                    HtmlSpecificationEvidence.fact(
                        label = it.text(),
                        value = it.nextElementSibling()?.text(),
                        location = it.cssSelector(),
                    )
                }
        val definitions =
            document
                .select(
                    ".product-info__block dt, details dl dt, .ogs__row dt, .TechSpecs__Item dt, " +
                        "table:has(tr:matches((?i)water resistance|case size|movement)) tr, " +
                        "div:has(> strong + [class^=metafield-]), li:has(> strong:first-child), " +
                        ".metafield-rich_text_field p, .product-info__block-item p, .pdp-usp-list li, " +
                        ".prd-Accordion_Body li, p:matchesOwn((?i)^(water resistance|lug width|case thickness):)"
                )
                .mapNotNull { pair(row = it) }
        return (specific +
                common +
                accordions +
                definitions +
                description(document = document) +
                lines(document = document) +
                storeRows(document = document, host = url.host))
            .mapNotNull { raw ->
                normalize(url = url, fact = raw)?.let { Candidate(fact = it, raw = raw) }
            }
            // Mathey-Tissot uses “Lug to lug” for values smaller than the case diameter.
            .filterNot { url.host == "matheytissot.com" && it.fact.field == "lug_to_lug" }
            .filter {
                it.fact.evidence.length <= MAX_LENGTH && it.fact.location.length <= MAX_LENGTH
            }
            .groupBy { it.fact.field }
            .mapNotNull { (_, facts) ->
                facts.distinctBy { it.fact.value to it.fact.unit }.singleOrNull()
            }
    }

    private fun lines(
        document: Document,
    ): List<Map<String, String>> =
        document
            .select(
                ":is(p,div,span):has(> br):matches((?i)water resistance|case diameter|case thickness|lug width|W/R:)"
            )
            .flatMap { row ->
                row.wholeText()
                    .lines()
                    .map { it.replace(oldValue = " - ", newValue = ": ") }
                    .filter { ':' in it }
                    .mapNotNull {
                        HtmlSpecificationEvidence.fact(
                            label = it.substringBefore(delimiter = ":").trim(),
                            value = it.substringAfter(delimiter = ":").trim(),
                            location = row.cssSelector(),
                        )
                    }
            }

    private fun storeRows(
        document: Document,
        host: String,
    ): List<Map<String, String>> =
        when (host) {
            "luminox.com",
            "mondaine.com",
            ->
                document
                    .select(".product__callouts-item-text p:matches((?i)\\d+\\s*atm\\b)")
                    .mapNotNull {
                        HtmlSpecificationEvidence.fact(
                            label = "Water resistance",
                            value = it.text(),
                            location = it.cssSelector(),
                        )
                    }
            "www.ice-watch.com" ->
                document.select("li > span:only-child").mapNotNull {
                    HtmlSpecificationEvidence.fact(
                        label = it.parent()?.ownText().orEmpty(),
                        value = it.text(),
                        location = it.cssSelector(),
                    )
                }
            "undone.com" ->
                document.select(".tab-content h6").mapNotNull {
                    HtmlSpecificationEvidence.fact(
                        label = it.text(),
                        value = (it.nextSibling() as? org.jsoup.nodes.TextNode)?.text()?.trim(),
                        location = it.cssSelector(),
                    )
                }
            else -> emptyList()
        }

    private val descriptions =
        mapOf(
            "Movement" to
                Regex(
                    pattern =
                        """(?i)\b(?:automatic|mech?a[- ]?quartz|quartz|solar) (?:gmt |chronograph )?movement\b"""
                ),
            "Water resistance" to Regex(pattern = """(?i)\b\d{1,3}\s*(?:atm|bar)\b"""),
            "Water resistant" to
                Regex(
                    pattern =
                        """(?i)\b\d{1,4}\s*(?:m|metres|meters)(?:/\d+ft)? (?:of )?water[- ]resistan(?:ce|t)\b"""
                ),
            "Crystal" to
                Regex(pattern = """(?i)^sapphire (?:glass|crystal)(?: \(hard-wearing\))?$"""),
        )

    private fun description(
        document: Document,
    ): List<Map<String, String>> =
        document
            .select(
                "meta[name=description], title, .accordion__text p, .product__description p, " +
                    ".prod_desc-details, .metafield-multi_line_text_field, .collapsible-content__inner li, " +
                    ".product-block li span, p:has(br):matches((?i)\\d+\\s*atm\\b)"
            )
            .flatMap { meta ->
                val text = if (meta.tagName() == "meta") meta.attr("content") else meta.text()
                descriptions.flatMap { (label, pattern) ->
                    pattern.findAll(input = text).mapNotNull {
                        HtmlSpecificationEvidence.fact(
                                label = label,
                                value = it.value,
                                location = meta.cssSelector(),
                            )
                            ?.plus(pair = "evidence" to it.value)
                    }
                }
            }

    private fun pair(
        row: Element,
    ): Map<String, String>? {
        val (label, value) =
            when (row.tagName()) {
                "dt" ->
                    row.text() to row.nextElementSibling()?.takeIf { it.tagName() == "dd" }?.text()
                "tr" -> {
                    val cells = row.children().filter { it.tagName() in setOf("th", "td") }
                    if (cells.size != 2) return null
                    cells[0].text() to cells[1].text()
                }
                else ->
                    row.text().substringBefore(delimiter = ":") to
                        row.text().substringAfter(delimiter = ":", missingDelimiterValue = "")
            }
        return HtmlSpecificationEvidence.fact(
            label = label.trim().removeSuffix(suffix = ":"),
            value = value?.trim(),
            location = row.cssSelector(),
        )
    }

    private fun normalize(
        url: URI,
        fact: Map<String, String>,
    ): ShopifyFact? {
        val label = fact.getValue(key = "labelRaw").trim()
        val raw = fact.getValue(key = "valueRaw")
        val key = label.lowercase().replace(oldChar = '-', newChar = ' ')
        val field = labels[key.removeSuffix(suffix = " (mm)")] ?: return null
        val text =
            if (key.endsWith(suffix = " (mm)")) "$raw mm"
            else raw.lowercase().replace(oldValue = "mètres", newValue = "metres")
        return parseValue(field = field, text = text)?.let { (value, unit) ->
            ShopifyFact(
                url = url.toString(),
                field = field,
                value =
                    when (value) {
                        "automatique",
                        "오토매틱",
                        -> "automatic"
                        "쿼츠" -> "quartz"
                        else -> value
                    },
                unit = unit,
                evidence = fact["evidence"] ?: "$label: $raw",
                location = fact.getValue(key = "location"),
            )
        }
    }

    private fun parseValue(
        field: String,
        text: String,
    ): Pair<String, String>? =
        when (field) {
            "movement" ->
                movement
                    .findAll(input = text)
                    .map { if (it.value.startsWith(prefix = "mec")) "meca-quartz" else it.value }
                    .distinct()
                    .singleOrNull()
                    ?.let { it to "" }
            "crystal" ->
                if (
                    text in
                        setOf(
                            "sapphire",
                            "sapphire glass",
                            "sapphire crystal",
                            "사파이어 글라스",
                            "sapphire glass (hard-wearing)",
                        )
                )
                    "sapphire" to ""
                else null
            "case_material" ->
                if (
                    text in setOf("stainless steel", "stainless steel 316l", "316l stainless steel")
                )
                    "stainless steel" to ""
                else null
            else -> measure(field = field, text = text)
        }

    private val waterUnits =
        mapOf(
            "atm" to "atm",
            "bar" to "bar",
            "m" to "m",
            "meter" to "m",
            "meters" to "m",
            "metre" to "m",
            "metres" to "m",
        )

    private fun measure(
        field: String,
        text: String,
    ): Pair<String, String>? {
        val match =
            if (field == "water_resistance") measurement.find(input = text)
            else measurement.matchEntire(input = text)
        if (match == null) return null
        val value = match.groupValues[1].replace(oldChar = ',', newChar = '.')
        val unit = match.groupValues[2]
        val normalized =
            when (field) {
                "water_resistance" -> waterUnits[unit]
                "power_reserve" -> if (unit.startsWith(prefix = "h")) "h" else null
                else -> if (unit == "mm") unit else null
            }
        return normalized?.let { value to it }
    }
}
