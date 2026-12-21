package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element

internal const val ORIS_COLLECTOR_KEY = "oris.official"
internal const val LANGE_COLLECTOR_KEY = "a-lange-s-hne.official"
private const val CREDOR_COLLECTOR_KEY = "credor.official"

internal object OfficialListingEvidence {
    fun supports(
        key: String,
    ): Boolean = key in setOf(LANGE_COLLECTOR_KEY, CREDOR_COLLECTOR_KEY, ORIS_COLLECTOR_KEY)

    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailCollectorKey: String,
    ): ExtractedPage {
        val cards =
            document
                .select(cardSelector(key = rule.key))
                .mapNotNull { anchor ->
                    val address =
                        normalize(rule = rule, base = url, value = anchor.attr("href"))
                            ?: return@mapNotNull null
                    if (!isCandidatePath(rule = rule, path = URI(address).path))
                        return@mapNotNull null
                    val evidence =
                        cardEvidence(key = rule.key, anchor = anchor, address = URI(address))
                            ?: return@mapNotNull null
                    evidence + ("url" to address)
                }
                .distinctBy { it["url"] }
        val links =
            document
                .select("a[href], link[rel=next]")
                .mapNotNull {
                    normalize(rule = rule, base = url, value = it.attr("href"))
                }
                .distinct()
                .filterNot { it == url.toString() }
        val (candidateLinks, listingLinks) =
            links.partition { isCandidatePath(rule = rule, path = URI(it).path) }
        val detailLinks = candidateLinks.filter {
            rule.key != CREDOR_COLLECTOR_KEY || URI(it).rawQuery != null
        }
        val continuation = listingLinks.sortedBy { URI(it).rawQuery == null }
        return ExtractedPage(
            links = continuation,
            payload =
                mapOf(
                    "parser" to "${rule.key.substringBefore(delimiter = '.')}-listing-cards",
                    "links" to continuation,
                    "discoveryEvidence" to mapOf(pair = "productCards" to cards),
                ),
            details =
                detailLinks.map {
                    DetailAddress(url = it, collectorKey = detailCollectorKey)
                },
        )
    }

    private fun normalize(
        rule: OfficialSiteRule,
        base: URI,
        value: String,
    ): String? =
        normalizeOfficialUrl(
            rule = rule,
            allowedHost = URI(rule.startUrl).host,
            base = base,
            value = value,
        )

    private fun cardSelector(
        key: String,
    ): String =
        when (key) {
            LANGE_COLLECTOR_KEY -> "a.product-card__link[href]"
            CREDOR_COLLECTOR_KEY -> "ul.watchList li > a[href]"
            else -> "li > a[data-id][href]"
        }

    private fun cardEvidence(
        key: String,
        anchor: Element,
        address: URI,
    ): Map<String, String>? =
        when (key) {
            LANGE_COLLECTOR_KEY ->
                mapOf(
                        "name" to anchor.selectFirst(".product-card__name")?.text(),
                        "reference" to anchor.selectFirst(".product-card__ref")?.text(),
                        "materialText" to anchor.selectFirst(".product-card__collection")?.text(),
                        "imageSource" to
                            anchor.closest(".product-card")?.selectFirst("img")?.attr("src"),
                    )
                    .withoutEmptyValues()
            CREDOR_COLLECTOR_KEY -> credorCard(anchor = anchor, address = address)
            else ->
                mapOf(
                        "name" to anchor.selectFirst("p.line-clamp-2")?.text(),
                        "referenceInUrl" to address.path.substringAfterLast(delimiter = '/'),
                        "productId" to anchor.attr("data-id"),
                        "imageSource" to anchor.selectFirst("figure img")?.attr("src"),
                    )
                    .withoutEmptyValues()
        }

    private fun credorCard(
        anchor: Element,
        address: URI,
    ): Map<String, String>? {
        val reference = address.rawQuery?.removePrefix(prefix = "no=") ?: return null
        val displayedReference = anchor.selectFirst("strong")?.text()
        return mapOf(
                "referenceInUrl" to reference,
                "displayReference" to displayedReference,
                "referenceMatchesUrl" to displayedReference?.let { (it == reference).toString() },
                "collection" to anchor.selectFirst(".subBrandType")?.text(),
                "imageSource" to anchor.selectFirst("img[data-src]")?.attr("data-src"),
            )
            .withoutEmptyValues()
    }

    private fun Map<String, String?>.withoutEmptyValues(): Map<String, String> =
        mapNotNull { (key, value) ->
            value?.takeIf { it.isNotBlank() }?.let { key to it }
        }
        .toMap()
}
