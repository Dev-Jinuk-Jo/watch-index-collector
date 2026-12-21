package com.acme.watchindex.application.ingestion

import java.net.URI
import tools.jackson.databind.ObjectMapper

internal data class DetailAddress(val url: String, val collectorKey: String)

internal data class ExtractedPage(
    val links: List<String>,
    val payload: Map<String, Any>,
    val details: List<DetailAddress> = emptyList(),
)

internal interface DetailAddressCollector : SiteCollector {
    val detailCollectorKey: String
}

internal interface DetailValueCollector : SiteCollector

internal interface SiteCollector {
    val definition: CollectorDefinition

    fun validate(
        url: URI,
        config: Map<String, Any>,
    ): Map<String, Any>

    fun extract(
        url: URI,
        body: ByteArray,
    ): ExtractedPage
}

internal class CollectorRegistry(
    collectors: List<SiteCollector>,
    officialSites: OfficialSiteCollectors? = null,
) {
    private val all = collectors + officialSites?.collectors().orEmpty()
    private val entries = all.associateBy { it.definition.key }

    init {
        require(value = entries.size == all.size)
        all.filterIsInstance<DetailAddressCollector>().forEach {
            require(value = it.definition.kind == CollectorKind.DETAIL_ADDRESSES)
            require(value = entries[it.detailCollectorKey] is DetailValueCollector)
        }
        all.filterIsInstance<DetailValueCollector>().forEach {
            require(value = it.definition.kind == CollectorKind.DETAIL_VALUES)
        }
    }

    fun definitions(): List<CollectorDefinition> =
        entries.values.map { it.definition }.sortedBy { it.key }

    fun version(
        key: String,
    ): String? = entries[key]?.definition?.version

    fun resourceCollector(
        resourceKey: String,
    ): DetailValueCollector? = entries[resourceKey] as? DetailValueCollector

    fun get(
        key: String,
    ): SiteCollector = requireNotNull(value = entries[key]) { "등록되지 않은 콜렉터입니다." }

    companion object {
        fun standard(
            mapper: ObjectMapper,
        ): CollectorRegistry {
            val press = OfficialPressCollectors()
            return CollectorRegistry(
                collectors =
                    listOf(
                        PatekCatalogCollector(),
                        PatekDetailCollector(mapper = mapper),
                        press.langePressListing(),
                        press.langePressDetail(),
                        press.jaegerLeCoultrePressListing(),
                        press.jaegerLeCoultrePressDetail(),
                    ),
                officialSites = OfficialSiteCollectors(mapper = mapper),
            )
        }
    }
}

internal object IngestionRules {
    fun text(
        value: String,
        limit: Int,
    ): String {
        val trimmed = value.trim()
        require(
            value =
                trimmed.isNotEmpty() &&
                    trimmed.codePointCount(beginIndex = 0, endIndex = trimmed.length) <= limit
        )
        return trimmed
    }

    fun url(
        value: String,
    ): URI {
        val uri =
            try {
                URI(text(value = value, limit = 2000)).normalize()
            } catch (error: java.net.URISyntaxException) {
                throw IllegalArgumentException("올바른 URL이 아닙니다.", error)
            }
        require(
            value =
                uri.scheme.equals(other = "https", ignoreCase = true) &&
                    !uri.host.isNullOrBlank() &&
                    uri.userInfo == null &&
                    uri.fragment == null
        )
        require(value = uri.port == -1 || uri.port == 443)
        val host = uri.host.lowercase(locale = java.util.Locale.ROOT)
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        return URI("https://$host${uri.rawPath.orEmpty()}$query")
    }

    fun origin(
        value: String,
    ): String = "https://${url(value = value).host}"

    fun language(
        value: String,
    ): String {
        require(
            value =
                value.length <= 35 &&
                    value.matches(regex = Regex(pattern = "[a-zA-Z]{2,8}(-[a-zA-Z0-9]{1,8})*"))
        )
        return try {
            java.util.Locale.Builder().setLanguageTag(value).build().toLanguageTag()
        } catch (error: java.util.IllformedLocaleException) {
            throw IllegalArgumentException("올바른 언어 태그가 아닙니다.", error)
        }
    }
}
