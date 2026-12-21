package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import tools.jackson.core.JacksonException
import tools.jackson.databind.ObjectMapper

internal const val OMEGA_COLLECTOR_KEY = "omega.official"

internal const val OMEGA_KR_KEY = "omega-kr.official"

internal fun omegaFlagships(
    rule: OfficialSiteRule,
    document: Document,
    url: URI,
    mapper: ObjectMapper,
): List<String> {
    if (rule.key != OMEGA_COLLECTOR_KEY && rule.key != OMEGA_KR_KEY) return emptyList()
    val data = document.selectFirst("script#__NEXT_DATA__[type=application/json]")?.data() ?: ""
    val state =
        try {
            mapper.readTree(data)?.at("/props/pageProps/dehydratedState")
        } catch (_: JacksonException) {
            null
        }
    return state
        ?.findValuesAsString("flagship_url")
        .orEmpty()
        .mapNotNull {
            normalizeOfficialUrl(
                rule = rule,
                allowedHost = URI(rule.startUrl).host,
                base = url,
                value = it,
            )
        }
        .filter { isCandidatePath(rule = rule, path = URI(it).path) }
        .distinct()
}
