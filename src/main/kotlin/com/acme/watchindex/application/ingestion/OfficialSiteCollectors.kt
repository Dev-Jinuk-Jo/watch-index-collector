package com.acme.watchindex.application.ingestion

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import org.jsoup.select.Elements
import tools.jackson.core.type.TypeReference
import tools.jackson.databind.ObjectMapper

internal data class OfficialSiteRule(
    val key: String,
    val name: String,
    val startUrl: String,
    val pathPrefixes: List<String>,
    val pathPatterns: List<String> = emptyList(),
    val queryPattern: String? = null,
    val candidatePathPatterns: List<String> = emptyList(),
)

internal class OfficialSiteCollectors(private val mapper: ObjectMapper) {
    fun collectors(): List<SiteCollector> {
        val resource =
            requireNotNull(value = javaClass.getResourceAsStream("/ingestion/official-sites.json"))
        val rules = resource.use {
            mapper.readValue(it, object : TypeReference<List<OfficialSiteRule>>() {})
        }
        return rules.flatMap { rule ->
            listOf(
                OfficialSiteCollector(rule = rule, mapper = mapper),
                OfficialDetailCollector(rule = rule, mapper = mapper),
            )
        }
    }
}

internal class OfficialSiteCollector(
    private val rule: OfficialSiteRule,
    private val mapper: ObjectMapper,
) : DetailAddressCollector {
    override val detailCollectorKey = "${rule.key}.detail"

    override val definition =
        CollectorDefinition(
            key = rule.key,
            version =
                if (rule.key == ROLEX_COLLECTOR_KEY || rule.key in StorefrontEvidence.keys) "2.2.0"
                else if (
                    OfficialListingEvidence.supports(key = rule.key) ||
                        rule.key in ANCHOR_CATALOG_KEYS ||
                        rule.key in
                            setOf(
                                TISSOT_COLLECTOR_KEY,
                                JUNGHANS_COLLECTOR_KEY,
                                NOMOS_COLLECTOR_KEY,
                                GRAND_SEIKO_COLLECTOR_KEY,
                                SEIKO_COLLECTOR_KEY,
                                CITIZEN_COLLECTOR_KEY,
                                HAMILTON_COLLECTOR_KEY,
                                GLASHUTTE_ORIGINAL_COLLECTOR_KEY,
                                HUBLOT_COLLECTOR_KEY,
                                BREITLING_COLLECTOR_KEY,
                                CAMPANOLA_COLLECTOR_KEY,
                                RICHARD_MILLE_COLLECTOR_KEY,
                                AUDEMARS_PIGUET_COLLECTOR_KEY,
                                PIAGET_COLLECTOR_KEY,
                                RADO_COLLECTOR_KEY,
                                VACHERON_CONSTANTIN_COLLECTOR_KEY,
                                LONGINES_COLLECTOR_KEY,
                                ROGER_DUBUIS_COLLECTOR_KEY,
                                CHRISTOPHER_WARD_COLLECTOR_KEY,
                                JAEGER_LECOULTRE_COLLECTOR_KEY,
                                MIDO_COLLECTOR_KEY,
                                ORIENT_COLLECTOR_KEY,
                                ORIENT_STAR_COLLECTOR_KEY,
                                OMEGA_COLLECTOR_KEY,
                                OMEGA_KR_KEY,
                            )
                )
                    "2.1.0"
                else "2.0.0",
            name = "${rule.name} 공식 상세 주소 수집",
            allowedHosts = setOf(element = URI(rule.startUrl).host),
            configSchema = OFFICIAL_CONFIG_SCHEMA,
            kind = CollectorKind.DETAIL_ADDRESSES,
        )

    override fun validate(
        url: URI,
        config: Map<String, Any>,
    ): Map<String, Any> {
        require(
            value =
                (rule.key !in DISTINCT_OFFICIAL_STAGE_KEYS ||
                    !isCandidatePath(rule = rule, path = url.path)) &&
                    acceptsOfficialUrl(
                        rule = rule,
                        allowedHost = definition.allowedHosts.single(),
                        url = url,
                    )
        ) {
            "등록된 공식 사이트의 수집 경로만 사용할 수 있습니다."
        }
        return validateOfficialConfig(config = config)
    }

    override fun extract(
        url: URI,
        body: ByteArray,
    ): ExtractedPage {
        val document = Jsoup.parse(body.inputStream(), null, url.toString())
        return when {
            rule.key in StorefrontEvidence.keys ->
                StorefrontEvidence.listing(
                    mapper = mapper,
                    document = document,
                    url = url,
                    rule = rule,
                    detailKey = detailCollectorKey,
                )
            rule.key == LONGINES_COLLECTOR_KEY ->
                LonginesListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                    mapper = mapper,
                )
            rule.key == VACHERON_CONSTANTIN_COLLECTOR_KEY ->
                VacheronConstantinListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            rule.key == IWC_COLLECTOR_KEY ->
                IwcEvidence.listing(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                    mapper = mapper,
                )
            rule.key in ANCHOR_CATALOG_KEYS ->
                OfficialAnchorCatalogEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            OfficialListingEvidence.supports(key = rule.key) ->
                OfficialListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            else -> extractBrandListing(document = document, url = url)
        }
    }

    private fun extractBrandListing(
        document: Document,
        url: URI,
    ): ExtractedPage =
        when (rule.key) {
            HAMILTON_COLLECTOR_KEY ->
                HamiltonListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            BREITLING_COLLECTOR_KEY ->
                BreitlingListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            CAMPANOLA_COLLECTOR_KEY ->
                CampanolaEvidence.withListingEvidence(
                    document = document,
                    page = extractOfficial(document = document, url = url),
                )
            CITIZEN_COLLECTOR_KEY ->
                CitizenListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            CHRISTOPHER_WARD_COLLECTOR_KEY ->
                ChristopherWardListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            RADO_COLLECTOR_KEY ->
                RadoListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            else -> extractOtherBrands(document = document, url = url)
        }

    private fun extractOtherBrands(
        document: Document,
        url: URI,
    ): ExtractedPage =
        when (rule.key) {
            JAEGER_LECOULTRE_COLLECTOR_KEY ->
                JaegerLeCoultreListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            MIDO_COLLECTOR_KEY ->
                MidoListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            in ORIENT_COLLECTOR_KEYS ->
                OrientListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            ROGER_DUBUIS_COLLECTOR_KEY ->
                RogerDubuisListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                    mapper = mapper,
                )
            PIAGET_COLLECTOR_KEY ->
                PiagetListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                    mapper = mapper,
                )
            SEIKO_COLLECTOR_KEY ->
                SeikoListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            GRAND_SEIKO_COLLECTOR_KEY ->
                GrandSeikoListingEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    detailCollectorKey = detailCollectorKey,
                )
            else -> extractOfficial(document = document, url = url)
        }

    private fun extractOfficial(
        document: Document,
        url: URI,
    ): ExtractedPage {
        val tissotListing =
            if (rule.key == TISSOT_COLLECTOR_KEY) {
                TissotListingEvidence.extract(document = document, url = url, rule = rule)
            } else null
        val links =
            document
                .select("a[href], link[rel=next]")
                .mapNotNull { element ->
                    normalizeOfficialUrl(
                        rule = rule,
                        allowedHost = definition.allowedHosts.single(),
                        base = url,
                        value = element.attr("href"),
                    )
                }
                .filter { it != url.toString() }
                .distinct()
        val productUrls = linkedProducts(document = document, url = url)
        val details =
            if (rule.key == NOMOS_COLLECTOR_KEY) {
                nomosCardDetailUrls(document = document, url = url, rule = rule)
            } else {
                detailUrls(
                    url = url,
                    links = links,
                    productUrls =
                        productUrls +
                            omegaFlagships(
                                rule = rule,
                                document = document,
                                url = url,
                                mapper = mapper,
                            ),
                )
            }
        val continuation =
            (links.filterNot { it in details } + tissotListing?.paginationUrls.orEmpty()).distinct()
        val payload =
            pagePayload(document = document, links = continuation, listing = tissotListing)
        listingDiscoveryEvidence(document = document, links = links, details = details)?.let {
            payload["discoveryEvidence"] = it
        }
        return ExtractedPage(
            links = continuation,
            payload = payload,
            details = details.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
        )
    }

    private fun linkedProducts(
        document: Document,
        url: URI,
    ): List<String> {
        val products = ProductJsonLd.read(document = document, mapper = mapper)
        return products
            .filter {
                it["@type"] == "Product" ||
                    (it["@type"] as? List<*>)?.contains(element = "Product") == true
            }
            .mapNotNull { it["url"] as? String }
            .mapNotNull { value ->
                normalizeOfficialUrl(
                    rule = rule,
                    allowedHost = definition.allowedHosts.single(),
                    base = url,
                    value = value,
                )
            }
    }

    private fun listingDiscoveryEvidence(
        document: Document,
        links: List<String>,
        details: Set<String>,
    ): Map<String, Any?>? =
        when (rule.key) {
            JUNGHANS_COLLECTOR_KEY ->
                JunghansListingEvidence.extract(links = links, details = details)
            NOMOS_COLLECTOR_KEY ->
                NomosListingEvidence.extract(document = document, details = details)
            GLASHUTTE_ORIGINAL_COLLECTOR_KEY ->
                GlashutteOriginalListingEvidence.extract(
                    document = document,
                    detailCount = details.size,
                )
            HUBLOT_COLLECTOR_KEY ->
                mapOf("observedDetailCandidateCount" to details.size, "coverageVerified" to false)
            else -> null
        }

    private fun detailUrls(
        url: URI,
        links: List<String>,
        productUrls: List<String>,
    ): Set<String> {
        return buildSet {
            if (isCandidatePath(rule = rule, path = url.path) || url.toString() in productUrls) {
                add(element = url.toString())
            }
            links
                .filter(predicate = { isCandidatePath(rule = rule, path = URI(it).path) })
                .forEach(action = { add(element = it) })
            productUrls.forEach(action = { add(element = it) })
        }
    }

    private fun nomosCardDetailUrls(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
    ): Set<String> =
        document
            .select(".product-box--watch a[href]")
            .mapNotNull { element ->
                normalizeOfficialUrl(
                    rule = rule,
                    allowedHost = definition.allowedHosts.single(),
                    base = url,
                    value = element.attr("href"),
                )
            }
            .filter { isCandidatePath(rule = rule, path = URI(it).path) }
            .toSet()

    private fun pagePayload(
        document: Document,
        links: List<String>,
        listing: TissotListingEvidence?,
    ): MutableMap<String, Any> {
        val payload =
            mutableMapOf<String, Any>(
                "links" to links,
                "parser" to
                    if (listing == null) "official-html-jsonld-addresses"
                    else "tissot-listing-pagination",
            )
        listing?.let(block = { payload["listingCoverage"] = it.payload })
        document
            .title()
            .takeIf(predicate = { it.isNotBlank() })
            ?.let(block = { payload["title"] = it.take(n = MAX_TITLE_LENGTH) })
        return payload
    }
}

private data class TissotListingEvidence(
    val paginationUrls: List<String>,
    val payload: Map<String, Any>,
) {
    companion object {
        fun extract(
            document: Document,
            url: URI,
            rule: OfficialSiteRule,
        ): TissotListingEvidence? {
            val grid = document.selectFirst("[data-product-grid]") ?: return null
            val cards = grid.select("[data-pid]")
            val productIds = gridProductIds(cards = cards)
            val productUrls = gridProductUrls(cards = cards, url = url, rule = rule)
            val paginationUrls = paginationUrls(document = document, url = url, rule = rule)
            val metadata = pageMetadata(document = document, url = url, cardCount = cards.size)
            val payload =
                coveragePayload(
                    metadata = metadata,
                    productIds = productIds,
                    productUrls = productUrls,
                    paginationUrls = paginationUrls,
                )
            return TissotListingEvidence(
                paginationUrls = paginationUrls,
                payload = payload,
            )
        }

        private fun gridProductIds(
            cards: Elements,
        ): List<String> =
            cards
                .mapNotNull(
                    transform = { it.attr("data-pid").takeIf(predicate = String::isNotBlank) }
                )
                .distinct()
                .sorted()

        private fun gridProductUrls(
            cards: Elements,
            url: URI,
            rule: OfficialSiteRule,
        ): List<String> =
            cards
                .mapNotNull(
                    transform = { card ->
                        val href =
                            card
                                .selectFirst(
                                    "a[data-product-tile-link][href], a.product-tile[href]"
                                )
                                ?.attr("href") ?: return@mapNotNull null
                        normalizeOfficialUrl(
                            rule = rule,
                            allowedHost = URI(rule.startUrl).host,
                            base = url,
                            value = href,
                        )
                    }
                )
                .distinct()
                .sorted()

        private fun paginationUrls(
            document: Document,
            url: URI,
            rule: OfficialSiteRule,
        ): List<String> =
            document
                .select(".pagination-link[href], link[rel=next][href]")
                .mapNotNull(
                    transform = { element ->
                        normalizeOfficialUrl(
                            rule = rule,
                            allowedHost = URI(rule.startUrl).host,
                            base = url,
                            value = element.attr("href"),
                        )
                    }
                )
                .filterNot(predicate = { it == url.toString() })
                .distinct()

        private fun pageMetadata(
            document: Document,
            url: URI,
            cardCount: Int,
        ): ListingPageMetadata {
            val query = parseQuery(uri = url).orEmpty()
            val paginationQueries = paginationQueries(document = document, url = url)
            val listingKey =
                query["cgid"]
                    ?: paginationQueries.firstNotNullOfOrNull(transform = { it["cgid"] })
                    ?: url.path
            val declaredCount =
                document
                    .selectFirst("[data-product-count]")
                    ?.attr("data-product-count")
                    ?.toIntOrNull()
            val pageSize =
                pageSize(
                    document = document,
                    query = query,
                    paginationQueries = paginationQueries,
                    count = declaredCount,
                    cardCount = cardCount,
                )
            val pageCount =
                pageCount(document = document, declaredCount = declaredCount, pageSize = pageSize)
            return ListingPageMetadata(
                listingKey = listingKey,
                pageSize = pageSize,
                declaredProductCount = declaredCount,
                declaredPageCount = pageCount,
                requestedPageNumber = requestedPageNumber(query = query, pageSize = pageSize),
                observedPageNumber = observedPageNumber(document = document),
            )
        }

        private fun paginationQueries(
            document: Document,
            url: URI,
        ): List<Map<String, String>> =
            document
                .select(".pagination-link[data-url], .pagination-next-step[data-url]")
                .mapNotNull(
                    transform = { element ->
                        runCatching { url.resolve(element.attr("data-url")) }
                            .getOrNull()
                            ?.let(block = ::parseQuery)
                    }
                )

        private fun pageSize(
            document: Document,
            query: Map<String, String>,
            paginationQueries: List<Map<String, String>>,
            count: Int?,
            cardCount: Int,
        ): Int? =
            document
                .selectFirst("[data-page-size]")
                ?.attr("data-page-size")
                ?.toDoubleOrNull()
                ?.toInt()
                ?: (query["sz"] ?: paginationQueries.firstNotNullOfOrNull(transform = { it["sz"] }))
                    ?.toIntOrNull()
                ?: cardCount.takeIf(predicate = { count != null && count <= it && it > 0 })

        private fun pageCount(
            document: Document,
            declaredCount: Int?,
            pageSize: Int?,
        ): Int? {
            val fromLinks =
                document
                    .select(".pagination-link[data-page]")
                    .mapNotNull(transform = { it.attr("data-page").toIntOrNull() })
                    .maxOrNull()
            val fromCount =
                if (declaredCount != null && pageSize != null && pageSize > 0) {
                    (declaredCount + pageSize - 1) / pageSize
                } else null
            return when {
                fromLinks == null -> fromCount
                fromCount == null -> fromLinks
                else -> maxOf(a = fromLinks, b = fromCount)
            }
        }

        private fun requestedPageNumber(
            query: Map<String, String>,
            pageSize: Int?,
        ): Int =
            query["page"]?.toIntOrNull()
                ?: query["start"]
                    ?.toIntOrNull()
                    ?.let(
                        block = { start ->
                            pageSize
                                ?.takeIf(predicate = { it > 0 })
                                ?.let(block = { start / it + 1 })
                        }
                    )
                ?: 1

        private fun observedPageNumber(
            document: Document,
        ): Int? =
            document
                .selectFirst(".pagination-link[aria-current=page][data-page]")
                ?.attr("data-page")
                ?.toIntOrNull()
                ?: document
                    .selectFirst("[data-page-number]")
                    ?.attr("data-page-number")
                    ?.toIntOrNull()
                    ?.plus(other = 1)

        private fun coveragePayload(
            metadata: ListingPageMetadata,
            productIds: List<String>,
            productUrls: List<String>,
            paginationUrls: List<String>,
        ): Map<String, Any> {
            return buildMap {
                put(key = "listingKey", value = metadata.listingKey)
                metadata.pageSize?.let { put(key = "pageSize", value = it) }
                metadata.declaredProductCount?.let { put(key = "declaredProductCount", value = it) }
                metadata.declaredPageCount?.let { put(key = "declaredPageCount", value = it) }
                put(key = "gridProductUrls", value = productUrls)
                put(key = "canonicalGridProductIds", value = productIds)
                put(key = "requestedPageNumber", value = metadata.requestedPageNumber)
                metadata.observedPageNumber?.let { put(key = "observedPageNumber", value = it) }
                put(key = "paginationUrls", value = paginationUrls)
                fingerprint(productIds = productIds)?.let {
                    put(key = "pageFingerprint", value = it)
                }
            }
        }
    }
}

private fun fingerprint(
    productIds: List<String>,
): String? =
    productIds
        .takeIf(predicate = { it.isNotEmpty() })
        ?.let(
            block = { ids ->
                MessageDigest.getInstance("SHA-256")
                    .digest(
                        ids.joinToString(separator = "\n")
                            .toByteArray(charset = StandardCharsets.UTF_8)
                    )
                    .joinToString(
                        separator = "",
                        transform = { byte ->
                            byte
                                .toInt()
                                .and(other = 0xff)
                                .toString(radix = 16)
                                .padStart(length = 2, padChar = '0')
                        },
                    )
            }
        )

private fun parseQuery(
    uri: URI,
): Map<String, String>? =
    uri.rawQuery
        ?.split(delimiters = charArrayOf('&'))
        ?.associate(
            transform = { part ->
                val pair = part.split(delimiters = charArrayOf('='), limit = 2)
                URLDecoder.decode(pair[0], StandardCharsets.UTF_8) to
                    URLDecoder.decode(
                        pair.getOrElse(index = 1, defaultValue = { "" }),
                        StandardCharsets.UTF_8,
                    )
            }
        )

private data class ListingPageMetadata(
    val listingKey: String,
    val pageSize: Int?,
    val declaredProductCount: Int?,
    val declaredPageCount: Int?,
    val requestedPageNumber: Int,
    val observedPageNumber: Int?,
)

internal class OfficialDetailCollector(
    private val rule: OfficialSiteRule,
    private val mapper: ObjectMapper,
) : DetailValueCollector {
    override val definition =
        CollectorDefinition(
            key = "${rule.key}.detail",
            version =
                if (rule.key == RADO_COLLECTOR_KEY || rule.key in StorefrontEvidence.keys) "2.2.0"
                else if (
                    rule.key in ANCHOR_CATALOG_KEYS ||
                        rule.key in
                            setOf(
                                TISSOT_COLLECTOR_KEY,
                                JUNGHANS_COLLECTOR_KEY,
                                NOMOS_COLLECTOR_KEY,
                                GRAND_SEIKO_COLLECTOR_KEY,
                                SEIKO_COLLECTOR_KEY,
                                CITIZEN_COLLECTOR_KEY,
                                HAMILTON_COLLECTOR_KEY,
                                GLASHUTTE_ORIGINAL_COLLECTOR_KEY,
                                HUBLOT_COLLECTOR_KEY,
                                BREITLING_COLLECTOR_KEY,
                                CAMPANOLA_COLLECTOR_KEY,
                                RICHARD_MILLE_COLLECTOR_KEY,
                                AUDEMARS_PIGUET_COLLECTOR_KEY,
                                PIAGET_COLLECTOR_KEY,
                                ROGER_DUBUIS_COLLECTOR_KEY,
                                CHRISTOPHER_WARD_COLLECTOR_KEY,
                                JAEGER_LECOULTRE_COLLECTOR_KEY,
                                MIDO_COLLECTOR_KEY,
                                LONGINES_COLLECTOR_KEY,
                                ORIENT_COLLECTOR_KEY,
                                ORIENT_STAR_COLLECTOR_KEY,
                                OMEGA_COLLECTOR_KEY,
                                OMEGA_KR_KEY,
                                VACHERON_CONSTANTIN_COLLECTOR_KEY,
                                CREDOR_COLLECTOR_KEY,
                                ORIS_COLLECTOR_KEY,
                            )
                )
                    "2.1.0"
                else "2.0.0",
            name = "${rule.name} 공식 상세 정보 수집",
            allowedHosts = setOf(element = URI(rule.startUrl).host),
            configSchema = OFFICIAL_CONFIG_SCHEMA,
            kind = CollectorKind.DETAIL_VALUES,
        )

    override fun validate(
        url: URI,
        config: Map<String, Any>,
    ): Map<String, Any> {
        require(
            value =
                hasAllowedDetailPath(url = url) &&
                    acceptsOfficialUrl(
                        rule = rule,
                        allowedHost = definition.allowedHosts.single(),
                        url = url,
                    )
        ) {
            "등록된 공식 사이트의 상세 경로만 사용할 수 있습니다."
        }
        return validateOfficialConfig(config = config)
    }

    private fun hasAllowedDetailPath(
        url: URI,
    ): Boolean =
        when (rule.key) {
            FREDERIQUE_CONSTANT_KEY,
            GRAND_SEIKO_COLLECTOR_KEY,
            OMEGA_COLLECTOR_KEY,
            OMEGA_KR_KEY,
            CAMPANOLA_COLLECTOR_KEY,
            JAEGER_LECOULTRE_COLLECTOR_KEY,
            -> isCandidatePath(rule = rule, path = url.path)
            CREDOR_COLLECTOR_KEY ->
                url.rawQuery != null && isCandidatePath(rule = rule, path = url.path)
            in StorefrontEvidence.keys -> isCandidatePath(rule = rule, path = url.path)
            in ANCHOR_CATALOG_KEYS ->
                url.rawQuery == null && isCandidatePath(rule = rule, path = url.path)
            HAMILTON_COLLECTOR_KEY,
            GLASHUTTE_ORIGINAL_COLLECTOR_KEY,
            HUBLOT_COLLECTOR_KEY,
            MIDO_COLLECTOR_KEY,
            LONGINES_COLLECTOR_KEY,
            RADO_COLLECTOR_KEY,
            VACHERON_CONSTANTIN_COLLECTOR_KEY,
            ORIS_COLLECTOR_KEY,
            -> url.rawQuery == null && isCandidatePath(rule = rule, path = url.path)
            AUDEMARS_PIGUET_COLLECTOR_KEY ->
                url.rawQuery == null && isCandidatePath(rule = rule, path = url.path)
            else -> true
        }

    override fun extract(
        url: URI,
        body: ByteArray,
    ): ExtractedPage {
        val document = Jsoup.parse(body.inputStream(), null, url.toString())
        return when (rule.key) {
            in ORIENT_COLLECTOR_KEYS ->
                OrientDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            BREITLING_COLLECTOR_KEY ->
                BreitlingDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            CAMPANOLA_COLLECTOR_KEY ->
                CampanolaEvidence.detail(
                    document = document,
                    url = url,
                    rule = rule,
                    products = ProductJsonLd.read(document = document, mapper = mapper),
                )
            RICHARD_MILLE_COLLECTOR_KEY ->
                RichardMilleEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            AUDEMARS_PIGUET_COLLECTOR_KEY ->
                AudemarsPiguetEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            VACHERON_CONSTANTIN_COLLECTOR_KEY ->
                VacheronConstantinDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                )
            HUBLOT_COLLECTOR_KEY ->
                HublotDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            else -> extractAdditionalDetails(document = document, url = url)
        }
    }

    private fun extractCatalogDetail(
        document: Document,
        url: URI,
    ): ExtractedPage =
        when (rule.key) {
            in StorefrontEvidence.keys ->
                StorefrontEvidence.detail(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            IWC_COLLECTOR_KEY -> IwcEvidence.detail(document = document, url = url, rule = rule)
            FREDERIQUE_CONSTANT_KEY ->
                FrederiqueConstantEvidence.detail(document = document, url = url, rule = rule)
            OMEGA_KR_KEY,
            in REFERENCE_KEYS,
            ->
                ReferenceProductEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            else ->
                OfficialAnchorDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
        }

    private fun extractAdditionalDetails(
        document: Document,
        url: URI,
    ): ExtractedPage =
        when (rule.key) {
            OMEGA_KR_KEY,
            in ANCHOR_CATALOG_KEYS,
            in StorefrontEvidence.keys,
            -> extractCatalogDetail(document = document, url = url)
            HAMILTON_COLLECTOR_KEY ->
                HamiltonDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            LONGINES_COLLECTOR_KEY ->
                LonginesDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            MIDO_COLLECTOR_KEY ->
                MidoDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            RADO_COLLECTOR_KEY ->
                RadoDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            CREDOR_COLLECTOR_KEY ->
                CredorDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            ORIS_COLLECTOR_KEY ->
                OrisDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            else -> extractOtherBrands(document = document, url = url)
        }

    private fun extractOtherBrands(
        document: Document,
        url: URI,
    ): ExtractedPage =
        when (rule.key) {
            CITIZEN_COLLECTOR_KEY ->
                CitizenDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            CHRISTOPHER_WARD_COLLECTOR_KEY ->
                ChristopherWardDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )

            JAEGER_LECOULTRE_COLLECTOR_KEY ->
                JaegerLeCoultreDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            ROGER_DUBUIS_COLLECTOR_KEY ->
                RogerDubuisDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            PIAGET_COLLECTOR_KEY ->
                PiagetDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    mapper = mapper,
                )
            SEIKO_COLLECTOR_KEY ->
                SeikoDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    products = ProductJsonLd.read(document = document, mapper = mapper),
                )
            GRAND_SEIKO_COLLECTOR_KEY ->
                GrandSeikoDetailEvidence.extract(
                    document = document,
                    url = url,
                    rule = rule,
                    products = ProductJsonLd.read(document = document, mapper = mapper),
                )
            else -> extractOfficial(document = document, url = url)
        }

    private fun extractOfficial(
        document: Document,
        url: URI,
    ): ExtractedPage {
        val tissotEvidence =
            if (rule.key == TISSOT_COLLECTOR_KEY) TissotDetailEvidence.extract(document = document)
            else null
        val junghansEvidence =
            if (rule.key == JUNGHANS_COLLECTOR_KEY)
                JunghansDetailEvidence.extract(document = document)
            else null
        val nomosEvidence =
            if (rule.key == NOMOS_COLLECTOR_KEY) NomosDetailEvidence.extract(document = document)
            else null
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = ProductJsonLd.read(document = document, mapper = mapper),
            provenance =
                tissotEvidence?.reference
                    ?: junghansEvidence?.reference
                    ?: nomosEvidence?.reference.orEmpty(),
            additionalEvidence =
                tissotEvidence?.specifications
                    ?: junghansEvidence?.specifications
                    ?: nomosEvidence?.specifications.orEmpty(),
            specificationEvidenceOverride = nomosEvidence?.specifications,
            htmlIdentityEvidence = nomosEvidence?.identityEvidence.orEmpty(),
            htmlIdentityConfirmed = nomosEvidence?.identityConfirmed == true,
        )
    }
}

internal object ProductJsonLd {
    fun read(
        document: Document,
        mapper: ObjectMapper,
    ): List<Map<String, Any?>> =
        document.select("script[type=application/ld+json]").flatMap { script ->
            runCatching { mapper.readValue(script.data(), Any::class.java) }
                .getOrNull()
                .let(block = ::products)
        }

    fun variants(
        product: Map<String, Any?>,
    ): List<Map<String, Any?>> = product["hasVariant"]?.let(block = ::products).orEmpty()

    private fun products(
        value: Any?,
    ): List<Map<String, Any?>> =
        when (value) {
            is List<*> -> value.flatMap(transform = ::products)
            is Map<*, *> -> {
                val type = value["@type"]
                val isProductStructure =
                    type == "Product" ||
                        type == "ProductGroup" ||
                        type is List<*> && ("Product" in type || "ProductGroup" in type)
                val own =
                    if (isProductStructure)
                        listOf(
                            element =
                                value.entries
                                    .filter { it.key is String }
                                    .associate { it.key.toString() to it.value }
                        )
                    else emptyList()
                own + value.values.flatMap(transform = ::products)
            }
            else -> emptyList()
        }
}

internal object DetailValueExtraction {
    fun extract(
        url: URI,
        document: Document,
        rule: OfficialSiteRule,
        products: List<Map<String, Any?>>,
        provenance: Map<String, Any> = emptyMap(),
        additionalEvidence: List<Map<String, String>> = emptyList(),
        specificationEvidenceOverride: List<Map<String, String>>? = null,
        htmlIdentityEvidence: Map<String, String> = emptyMap(),
        htmlIdentityConfirmed: Boolean = false,
    ): ExtractedPage {
        val evidence =
            (specificationEvidenceOverride
                    ?: HtmlSpecificationEvidence.extract(document = document) + additionalEvidence)
                .distinct()
        val heading =
            htmlIdentityEvidence["name"] ?: document.select("h1").firstOrNull()?.text().orEmpty()
        val candidatePath = isCandidatePath(rule = rule, path = url.path)
        val match =
            matchProducts(
                url = url,
                rule = rule,
                products = products,
                candidatePath = candidatePath,
            )
        val matchedProducts = match.products
        val candidate = match.explicitMatch || candidatePath && heading.isNotBlank()
        val hasExplicitIdentity =
            matchedProducts.any(predicate = ::hasExplicitIdentity) || htmlIdentityConfirmed
        val hasDetailEvidence =
            match.explicitMatch ||
                candidatePath &&
                    (heading.isNotBlank() || evidence.isNotEmpty() || matchedProducts.isNotEmpty())
        val status =
            extractionStatus(
                hasDetailEvidence = hasDetailEvidence,
                hasExplicitIdentity = hasExplicitIdentity,
            )
        val payload =
            mutableMapOf<String, Any>(
                "parser" to "official-html-jsonld-detail",
                "extractionStatus" to status,
                "products" to products,
                "matchedProducts" to matchedProducts,
                "specificationCoverage" to "RAW_EVIDENCE",
            )
        document
            .title()
            .takeIf { it.isNotBlank() }
            ?.let { payload["title"] = it.take(n = MAX_TITLE_LENGTH) }
        if (candidate) {
            payload["candidateUrl"] = url.toString()
            payload["pageKind"] = "DETAIL_CANDIDATE"
            payload["evidenceLocation"] =
                identityLocation(
                    jsonLdMatch = match.explicitMatch,
                    htmlMatch = htmlIdentityConfirmed,
                )
        }
        if (evidence.isNotEmpty()) payload["specificationEvidence"] = evidence
        if (htmlIdentityEvidence.isNotEmpty())
            payload["htmlIdentityEvidence"] = htmlIdentityEvidence
        payload.putAll(from = provenance)
        return ExtractedPage(links = emptyList(), payload = payload)
    }

    private fun identityLocation(
        jsonLdMatch: Boolean,
        htmlMatch: Boolean,
    ): String =
        when {
            jsonLdMatch -> "script[type=application/ld+json] Product"
            htmlMatch -> "htmlIdentityEvidence nameLocation and referenceLocation"
            else -> "official product link path and h1; identity unconfirmed"
        }

    private fun extractionStatus(
        hasDetailEvidence: Boolean,
        hasExplicitIdentity: Boolean,
    ): String =
        when {
            hasDetailEvidence && hasExplicitIdentity -> "SUCCEEDED"
            hasDetailEvidence -> "MISSING_REQUIRED_FIELDS"
            else -> "UNSUPPORTED_STRUCTURE"
        }

    private data class ProductMatch(
        val explicitMatch: Boolean,
        val products: List<Map<String, Any?>>,
    )

    private fun matchProducts(
        url: URI,
        rule: OfficialSiteRule,
        products: List<Map<String, Any?>>,
        candidatePath: Boolean,
    ): ProductMatch {
        val productUrlMatches = products.filter { product ->
            productUrl(product = product, url = url, rule = rule) == url.toString()
        }
        val hasConflictingProductUrl = products.any { product ->
            val value = product["url"] as? String
            value.isNullOrBlank().not() && product !in productUrlMatches
        }
        val matchedProducts =
            when {
                productUrlMatches.isNotEmpty() ->
                    (productUrlMatches +
                            productUrlMatches.flatMap { ProductJsonLd.variants(product = it) })
                        .distinct()
                candidatePath && !hasConflictingProductUrl ->
                    products.filter { (it["url"] as? String).isNullOrBlank() }
                else -> emptyList()
            }
        return ProductMatch(
            explicitMatch = productUrlMatches.isNotEmpty(),
            products = matchedProducts,
        )
    }

    private fun hasExplicitIdentity(
        product: Map<String, Any?>,
    ): Boolean {
        val name = product["name"] as? String
        val hasCode =
            listOf("sku", "mpn", "productID").any { key ->
                when (val value = product[key]) {
                    is String -> value.isNotBlank()
                    is Number -> true
                    else -> false
                }
            }
        return !name.isNullOrBlank() && hasCode
    }

    private fun productUrl(
        product: Map<String, Any?>,
        url: URI,
        rule: OfficialSiteRule,
    ): String? =
        (product["url"] as? String)?.let { value ->
            normalizeOfficialUrl(
                rule = rule,
                allowedHost = URI(rule.startUrl).host,
                base = url,
                value = value,
            )
        }
}

internal fun isCandidatePath(
    rule: OfficialSiteRule,
    path: String,
): Boolean = rule.candidatePathPatterns.any { Regex(pattern = it).matches(input = path) }

internal fun acceptsOfficialUrl(
    rule: OfficialSiteRule,
    allowedHost: String,
    url: URI,
): Boolean =
    url.scheme == "https" &&
        url.host == allowedHost &&
        url.userInfo == null &&
        url.port in ALLOWED_PORTS &&
        url.fragment == null &&
        acceptsOfficialQuery(rule = rule, url = url) &&
        !Regex(pattern = "(?i)%2f|%5c|%2e|%25").containsMatchIn(input = url.rawPath) &&
        acceptsOfficialPath(rule = rule, url = url)

private fun acceptsOfficialQuery(
    rule: OfficialSiteRule,
    url: URI,
): Boolean =
    when {
        rule.key in StorefrontEvidence.keys ->
            StorefrontEvidence.acceptsQuery(rule = rule, url = url)
        url.rawQuery == null -> true
        rule.key in ORIENT_COLLECTOR_KEYS ->
            OrientListingEvidence.acceptsPagination(rule = rule, url = url)
        else -> acceptsCatalogQuery(rule = rule, url = url)
    }

private fun acceptsCatalogQuery(
    rule: OfficialSiteRule,
    url: URI,
): Boolean {
    val tissotQuery =
        isAllowedTissotProductQuery(rule = rule, url = url) ||
            isAllowedTissotPageQuery(rule = rule, url = url)
    val otherBrandQuery =
        rule.key != TISSOT_COLLECTOR_KEY &&
            (rule.key != AUDEMARS_PIGUET_COLLECTOR_KEY || url.path == "/en/watch-collection") &&
            (rule.key !in setOf(ORIS_COLLECTOR_KEY, HAMILTON_COLLECTOR_KEY) ||
                url.path == URI(rule.startUrl).path) &&
            (rule.key !in setOf(MIDO_COLLECTOR_KEY, LONGINES_COLLECTOR_KEY) ||
                !isCandidatePath(rule = rule, path = url.path)) &&
            rule.queryPattern?.let(
                block = {
                    Regex(pattern = it).matches(input = url.rawQuery)
                }
            ) == true
    return tissotQuery || otherBrandQuery
}

private fun acceptsOfficialPath(
    rule: OfficialSiteRule,
    url: URI,
): Boolean =
    rule.pathPatterns.any(predicate = { Regex(pattern = it).matches(input = url.path) }) ||
        rule.pathPrefixes.any(
            predicate = { prefix ->
                url.path == prefix ||
                    url.path.startsWith(
                        prefix = if (prefix.endsWith(char = '/')) prefix else "$prefix/"
                    )
            }
        )

internal fun normalizeOfficialUrl(
    rule: OfficialSiteRule,
    allowedHost: String,
    base: URI,
    value: String,
): String? {
    return runCatching {
        val resolved = base.resolve(value).normalize()
        val clean = URI(resolved.toASCIIString().substringBefore(delimiter = '#'))
        clean
            .takeIf { acceptsOfficialUrl(rule = rule, allowedHost = allowedHost, url = it) }
            ?.toString()
    }
        .getOrNull()
}

private fun isAllowedTissotProductQuery(
    rule: OfficialSiteRule,
    url: URI,
): Boolean =
    rule.key == TISSOT_COLLECTOR_KEY &&
        rule.candidatePathPatterns.any(
            predicate = { Regex(pattern = it).matches(input = url.path) }
        ) &&
        url.rawQuery?.let(
            block = {
                Regex(pattern = "preselectedStrap=T[0-9]+").matches(input = it)
            }
        ) == true

private fun isAllowedTissotPageQuery(
    rule: OfficialSiteRule,
    url: URI,
): Boolean =
    rule.key == TISSOT_COLLECTOR_KEY &&
        rule.pathPrefixes.any(
            predicate = { prefix ->
                url.path == prefix ||
                    url.path.startsWith(
                        prefix = if (prefix.endsWith(char = '/')) prefix else "$prefix/"
                    )
            }
        ) &&
        rule.queryPattern?.let(
            block = {
                Regex(pattern = it).matches(input = url.rawQuery.orEmpty())
            }
        ) == true

internal fun validateOfficialConfig(
    config: Map<String, Any>,
): Map<String, Any> {
    require(value = config.keys.all { it == "maxPages" })
    val maxPages = config["maxPages"] ?: 25
    require(value = maxPages is Int && maxPages in 1..200)
    return mapOf(pair = "maxPages" to maxPages)
}

internal val OFFICIAL_CONFIG_SCHEMA =
    mapOf<String, Any>(
        "type" to "object",
        "additionalProperties" to false,
        "properties" to
            mapOf(
                pair =
                    "maxPages" to
                        mapOf(
                            "type" to "integer",
                            "minimum" to 1,
                            "maximum" to 200,
                            "default" to 25,
                        )
            ),
    )

private const val TISSOT_COLLECTOR_KEY = "tissot.official"
private const val JUNGHANS_COLLECTOR_KEY = "junghans.official"
private const val GRAND_SEIKO_COLLECTOR_KEY = "grand-seiko.official"
private const val PIAGET_COLLECTOR_KEY = "piaget.official"
private const val NOMOS_COLLECTOR_KEY = "nomos-glash-tte.official"
private const val MAX_TITLE_LENGTH = 2000
private val ALLOWED_PORTS = setOf(-1, 443)

private const val CHRISTOPHER_WARD_COLLECTOR_KEY = "christopher-ward.official"
private const val JAEGER_LECOULTRE_COLLECTOR_KEY = "jaeger-lecoultre.official"
private const val BREGUET_COLLECTOR_KEY = "breguet.official"
private const val PANERAI_COLLECTOR_KEY = "panerai.official"
private const val IWC_COLLECTOR_KEY = "iwc.official"
internal const val FREDERIQUE_CONSTANT_KEY = "frederique-constant.official"
internal const val ROLEX_COLLECTOR_KEY = "rolex.official"
private val REFERENCE_KEYS =
    setOf(
        LANGE_COLLECTOR_KEY,
        ROLEX_COLLECTOR_KEY,
        "tudor.official",
        "blancpain.official",
        "cartier.official",
    )
private val ANCHOR_CATALOG_KEYS =
    REFERENCE_KEYS +
        setOf(
            BREGUET_COLLECTOR_KEY,
            PANERAI_COLLECTOR_KEY,
            IWC_COLLECTOR_KEY,
            FREDERIQUE_CONSTANT_KEY,
        )

private const val LONGINES_COLLECTOR_KEY = "longines.official"
private const val MIDO_COLLECTOR_KEY = "mido.official"
private val DISTINCT_OFFICIAL_STAGE_KEYS =
    StorefrontEvidence.keys +
        ANCHOR_CATALOG_KEYS +
        setOf(MIDO_COLLECTOR_KEY, LONGINES_COLLECTOR_KEY, OMEGA_COLLECTOR_KEY, OMEGA_KR_KEY)
private const val CREDOR_COLLECTOR_KEY = "credor.official"
private const val ORIENT_COLLECTOR_KEY = "orient.official"
private const val ORIENT_STAR_COLLECTOR_KEY = "orient-star.official"
private val ORIENT_COLLECTOR_KEYS = setOf(ORIENT_COLLECTOR_KEY, ORIENT_STAR_COLLECTOR_KEY)

private const val VACHERON_CONSTANTIN_COLLECTOR_KEY = "vacheron-constantin.official"

private const val RADO_COLLECTOR_KEY = "rado.official"

private const val ROGER_DUBUIS_COLLECTOR_KEY = "roger-dubuis.official"

private const val SEIKO_COLLECTOR_KEY = "seiko.official"

private const val CITIZEN_COLLECTOR_KEY = "citizen.official"

private const val BREITLING_COLLECTOR_KEY = "breitling.official"

private const val CAMPANOLA_COLLECTOR_KEY = "campanola.official"

private const val RICHARD_MILLE_COLLECTOR_KEY = "richard-mille.official"

private const val AUDEMARS_PIGUET_COLLECTOR_KEY = "audemars-piguet.official"

private const val GLASHUTTE_ORIGINAL_COLLECTOR_KEY = "glash-tte-original.official"

private const val HUBLOT_COLLECTOR_KEY = "hublot.official"

private const val HAMILTON_COLLECTOR_KEY = "hamilton.official"
