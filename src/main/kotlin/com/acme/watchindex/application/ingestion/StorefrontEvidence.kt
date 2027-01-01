package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import tools.jackson.databind.ObjectMapper

internal object StorefrontEvidence {
    private const val CHOPARD_PAGE_SIZE = 32
    private val cards =
        mapOf(
            "edox.official" to "a.woocommerce-LoopProduct-link",
            "minase.official" to "a.product-link",
            "laco.official" to "a.product-name.stretched-link",
            "archimede.official" to "a.product-name.stretched-link",
            "damasko.official" to "a.product-image-link.is-standard",
            "flik-flak.official" to "a[data-analytics]",
            "tutima.official" to "a.button.link",
            "eberhard-co.official" to "a[href]",
            "van-cleef-arpels.official" to "script[type=application/ld+json]",
            "maurice-lacroix.official" to "a.link-remove-hover",
            "ebel.official" to "a[href]",
            "f-p-journe.official" to "a[class*=ProductCard-module__wrapper]",
            "jaquet-droz.official" to "a[title=Discover]",
            "ball.official" to "a.watchfinder-item-cart",
            "le-jour.official" to "a.product-info__caption",
            "doxa.official" to "a.product-card__media",
            "arnold-son.official" to "a[href]",
            "armin-strom.official" to "a[href]",
            "montblanc.official" to "a.plp-images",
            "girard-perregaux.official" to "a[href]",
            "wempe.official" to "a.product--image",
            "bulova.official" to "a[data-testid^=sf-product-tile-]",
            "certina.official" to "a.full-slide-link",
            "union-glashutte.official" to "a.product-thumbnail.product-item-link",
            "baume-mercier.official" to "a[href]",
            "chopard.official" to "a.product-card__title",
            "ming.official" to "a.product-item-new",
            "muhle-glashutte.official" to "a[href]",
            "skagen.official" to "a.slide-link",
            "hermes.official" to "a.product-title-link",
            "wenger.official" to "a.c-product-image__image",
            "chronoswiss.official" to "a[href]",
            "emporio-armani.official" to "a[href]",
            "gucci.official" to "a[class*=ProductGrid_product_card_link]",
            "squale.official" to "a[href]",
            "swatch.official" to "a[data-analytics]",
            "movado.official" to "a.flex.w-full.h-full",
            "aristo.official" to "main a.product-card__link",
            "bell-and-ross.official" to "main a.product-link",
            "cwc.official" to "main a.product-thumbnail__title",
            "glycine.official" to "main a.product-card__media",
            "graham.official" to "main a.grid-product__link",
            "mathey-tissot.official" to "main a.full-unstyled-link",
            "stuhrling-original.official" to "a.product-item-meta__title",
            "vulcain.official" to "main a.full-unstyled-link",
            "alpina.official" to "main a.card-title",
            "bremont.official" to "main a.util-FauxLink_Link",
            "daniel-wellington.official" to "main a.card-media",
            "fortis.official" to "a.product-item_link",
            "ingersoll.official" to ".product-grid-item a.jas_bg.db",
            "luminox.official" to ".collection__products a.product-item__image-link",
            "marathon.official" to "main a.product-link",
            "mondaine.official" to ".collection__products a.product-item__image-link",
            "nixon.official" to ".product-grid-container a.card__media-link",
            "sea-gull.official" to ".product-list__inner a.product-item-meta__title",
            "timex.official" to "#CollectionProductGrid a.product-card__details-title",
            "yema.official" to "product-list a.bold",
        )
    val keys = cards.keys + WatchPageEvidence.keys
    private val accessory =
        Regex(
            pattern =
                """^(?:strap|bracelet|band|gift-card|accessor(?:y|ies)|watch-roll|bundle|the-bremont-tour)(?:-|$)|(?:^|-)(?:clock|changing-tool)(?:-|$)"""
        )

    fun acceptsQuery(
        rule: OfficialSiteRule,
        url: URI,
    ): Boolean {
        val product = isCandidatePath(rule = rule, path = url.path)
        val variant = rule.key in setOf("fortis.official", "doxa.official", "wempe.official")
        val query = url.rawQuery ?: return !(product && variant && rule.key != "wempe.official")
        return product == variant &&
            Regex(pattern = requireNotNull(value = rule.queryPattern)).matches(input = query)
    }

    private fun addresses(
        document: Document,
        key: String,
        mapper: ObjectMapper,
    ): List<String> {
        if (key == "invicta.official") {
            val pattern =
                Regex(
                    pattern =
                        """https://www[.]invictawatch[.]com/watches/detail/[0-9]+-akula-(?:men|women)"""
                )
            return document.allElements.flatMap { node ->
                node.attributes().flatMap { attribute ->
                    pattern.findAll(input = attribute.value).map { it.value }
                }
            }
        }
        val selector = if (key in WatchPageEvidence.keys) "a[href]" else cards.getValue(key = key)
        val elements = document.select(selector)
        return if (key != "van-cleef-arpels.official") elements.map { it.attr("href") }
        else
            elements
                .mapNotNull { runCatching { mapper.readTree(it.data()) }.getOrNull() }
                .filter { it.path("@type").asString() == "ItemList" }
                .flatMap { it.path("itemListElement").toList() }
                .map { it.path("item") }
                .filter { it.path("@type").asString() == "Product" }
                .mapNotNull { it.path("@id").asString().takeIf(predicate = String::isNotBlank) }
    }

    fun listing(
        mapper: ObjectMapper,
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        detailKey: String,
    ): ExtractedPage {
        val details =
            addresses(document = document, key = rule.key, mapper = mapper)
                .mapNotNull {
                    normalizeOfficialUrl(
                        rule = rule,
                        allowedHost = URI(rule.startUrl).host,
                        base = url,
                        value =
                            if (rule.key == "cwc.official")
                                it.removePrefix(prefix = "/collections/all")
                            else it,
                    )
                }
                .distinct()
                .filter {
                    val path = URI(it).path
                    val slug = path.substringAfterLast(delimiter = '/')
                    isCandidatePath(rule = rule, path = path) &&
                        !accessory.containsMatchIn(input = slug) &&
                        !(rule.key == "daniel-wellington.official" && "bracelet" in slug)
                }
                .map { DetailAddress(url = it, collectorKey = detailKey) }
        val next = nextQuery(key = rule.key, url = url)
        val pages =
            document
                .select("link[rel=next][href], a[rel=next][href]")
                .mapNotNull {
                    val href = it.attr("href")
                    normalizeOfficialUrl(
                        rule = rule,
                        allowedHost = URI(rule.startUrl).host,
                        base = url,
                        value = if (href.startsWith(prefix = "?")) url.path + href else href,
                    )
                }
                .filter { URI(it).path == url.path && URI(it).rawQuery == next }
                .distinct()
        val links = pages + collections(document = document, url = url, rule = rule)
        return ExtractedPage(
            links = links,
            details = details,
            payload =
                mapOf(
                    "parser" to "storefront-watch-cards",
                    "links" to links,
                    "discoveryEvidence" to
                        mapOf(
                            "observedDetailCandidateCount" to details.size,
                            "coverageVerified" to false,
                        ),
                ),
        )
    }

    private fun collections(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
    ): List<String> {
        val selector =
            when (rule.key) {
                "f-p-journe.official" -> "a[class*=PostPreview-module__link]"
                "tutima.official" -> "a.button"
                "eberhard-co.official" -> "a.elementor-element"
                "van-cleef-arpels.official" -> "a.vca-small-card"
                "ball.official" -> "a.menu-link"
                "le-jour.official" -> "a.hidden-product-link"
                "doxa.official" -> "a.collection-card"
                else -> null
            }
        if (selector == null || url.toString() != rule.startUrl) return emptyList()
        return document
            .select(selector)
            .mapNotNull {
                normalizeOfficialUrl(
                    rule = rule,
                    allowedHost = url.host,
                    base = url,
                    value = it.attr("href"),
                )
            }
            .filter { it != rule.startUrl && !isCandidatePath(rule = rule, path = URI(it).path) }
            .distinct()
    }

    private fun nextQuery(
        key: String,
        url: URI,
    ): String {
        val index =
            url.rawQuery
                ?.substringBefore(delimiter = '&')
                ?.substringAfter(delimiter = '=')
                ?.toIntOrNull()
        return when (key) {
            "chopard.official" -> "start=${(index ?: 0) + CHOPARD_PAGE_SIZE}&sz=$CHOPARD_PAGE_SIZE"
            "certina.official" -> "page=${(index ?: 0) + 1}"
            else -> "page=${(index ?: 1) + 1}"
        }
    }

    fun detail(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val item =
            StorefrontProduct.read(document = document, url = url, key = rule.key, mapper = mapper)
        val facts =
            if (item == null) emptyList()
            else
                StorefrontSpecifications.read(document = document, key = rule.key).ifEmpty {
                    if (url.path.startsWith(prefix = "/products/") && url.rawQuery == null)
                        ShopifySpecifications.evidence(document = document, url = url)
                    else emptyList()
                }
        val products = listOfNotNull(element = item?.product)
        val identity =
            item
                ?.let {
                    mapOf(
                        "name" to it.name,
                        "nameLocation" to it.nameLocation,
                        "reference" to it.reference,
                        "referenceLocation" to it.location,
                    )
                }
                .orEmpty()
        val provenance = mutableMapOf<String, Any>("parser" to "storefront-watch")
        if (item != null) {
            provenance["displayReference"] = item.reference
            provenance["productImageEvidence"] =
                OfficialAnchorDetailEvidence.imageEvidence(products = products)
        }
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = products,
            provenance = provenance,
            specificationEvidenceOverride = facts,
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = item != null,
        )
    }
}
