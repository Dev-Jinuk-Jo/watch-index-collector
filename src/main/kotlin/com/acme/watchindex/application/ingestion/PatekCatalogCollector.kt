package com.acme.watchindex.application.ingestion

import java.io.StringReader
import java.net.URI
import javax.swing.text.MutableAttributeSet
import javax.swing.text.html.HTML
import javax.swing.text.html.HTMLEditorKit
import javax.swing.text.html.parser.ParserDelegator
import org.jsoup.Jsoup
import tools.jackson.databind.ObjectMapper

internal class PatekCatalogCollector : DetailAddressCollector {
    override val detailCollectorKey = "patek.detail"

    override val definition =
        CollectorDefinition(
            key = "patek.catalog",
            version = "2.0.0",
            name = "파텍 필립 공식 상세 주소 수집",
            allowedHosts = setOf(element = PATEK_HOST),
            configSchema = OFFICIAL_CONFIG_SCHEMA,
            kind = CollectorKind.DETAIL_ADDRESSES,
        )

    override fun validate(
        url: URI,
        config: Map<String, Any>,
    ): Map<String, Any> {
        require(value = accepts(url = url)) { "파텍 공식 영문 컬렉션 URL만 사용할 수 있습니다." }
        return validateOfficialConfig(config = config)
    }

    override fun extract(
        url: URI,
        body: ByteArray,
    ): ExtractedPage {
        val links = linkedSetOf<String>()
        val title = StringBuilder()
        var inTitle = false
        ParserDelegator()
            .parse(
                StringReader(body.toString(charset = Charsets.UTF_8)),
                object : HTMLEditorKit.ParserCallback() {
                    override fun handleStartTag(
                        tag: HTML.Tag,
                        attributes: MutableAttributeSet,
                        position: Int,
                    ) {
                        if (tag == HTML.Tag.TITLE) inTitle = true
                        if (tag == HTML.Tag.A) {
                            val href =
                                attributes.getAttribute(HTML.Attribute.HREF)?.toString() ?: return
                            val destination =
                                runCatching { url.resolve(href).normalize() }.getOrNull() ?: return
                            if (accepts(url = destination)) links.add(destination.toString())
                        }
                    }

                    override fun handleEndTag(
                        tag: HTML.Tag,
                        position: Int,
                    ) {
                        if (tag == HTML.Tag.TITLE) inTitle = false
                    }

                    override fun handleText(
                        data: CharArray,
                        position: Int,
                    ) {
                        if (inTitle) title.append(data)
                    }
                },
                true,
            )
        val details = linkedSetOf<String>()
        if (isCandidatePath(rule = PATEK_RULE, path = url.path)) details += url.toString()
        links
            .filter { isCandidatePath(rule = PATEK_RULE, path = URI(it).path) }
            .forEach { details += it }
        val continuation = links.filterNot { it in details }
        val payload = mutableMapOf<String, Any>("links" to continuation)
        title
            .toString()
            .trim()
            .takeIf { it.isNotEmpty() }
            ?.let { payload["title"] = it.take(n = MAX_TITLE_LENGTH) }
        return ExtractedPage(
            links = continuation,
            payload = payload,
            details = details.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
        )
    }

    private fun accepts(
        url: URI,
    ): Boolean =
        url.scheme == "https" &&
            url.host == PATEK_HOST &&
            url.port in PATEK_PORTS &&
            url.userInfo == null &&
            url.query == null &&
            url.fragment == null &&
            PATEK_PATH.matches(input = url.path) &&
            !Regex(pattern = "(?i)%2f|%5c|%2e|%25").containsMatchIn(input = url.rawPath)

    private companion object {
        const val MAX_TITLE_LENGTH = 2000
    }
}

internal class PatekDetailCollector(private val mapper: ObjectMapper) : DetailValueCollector {
    override val definition =
        CollectorDefinition(
            key = "patek.detail",
            version = "2.1.0",
            name = "파텍 필립 공식 상세 정보 수집",
            allowedHosts = setOf(element = "www.patek.com"),
            configSchema = OFFICIAL_CONFIG_SCHEMA,
            kind = CollectorKind.DETAIL_VALUES,
        )

    override fun validate(
        url: URI,
        config: Map<String, Any>,
    ): Map<String, Any> {
        require(value = acceptsPatekDetail(url = url)) { "파텍 공식 상세 URL만 사용할 수 있습니다." }
        return validateOfficialConfig(config = config)
    }

    override fun extract(
        url: URI,
        body: ByteArray,
    ): ExtractedPage {
        val document = Jsoup.parse(body.inputStream(), null, url.toString())
        val slug = url.path.substringAfterLast(delimiter = '/')
        val canonical = document.select("head link[rel=canonical]").singleOrNull()?.attr("href")
        val products =
            ProductJsonLd.read(document = document, mapper = mapper).filter {
                canonical == url.toString() &&
                    slug.equals(other = it["sku"] as? String, ignoreCase = true)
            }
        val specs =
            document.select("p > strong").mapNotNull { label ->
                val text =
                    label.nextSibling() as? org.jsoup.nodes.TextNode ?: return@mapNotNull null
                val value = text.text().trim()
                if (!label.text().endsWith(suffix = ":") || value.isEmpty()) return@mapNotNull null
                mapOf(
                    "labelRaw" to label.text().removeSuffix(suffix = ":"),
                    "valueRaw" to value,
                    "location" to label.cssSelector(),
                )
            }
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = PATEK_RULE,
            products = products,
            provenance = mapOf(pair = "pageCode" to slug),
            specificationEvidenceOverride = if (products.isEmpty()) emptyList() else specs,
        )
    }
}

private fun acceptsPatekDetail(
    url: URI,
): Boolean =
    url.scheme == "https" &&
        url.host == PATEK_HOST &&
        url.port in PATEK_PORTS &&
        url.userInfo == null &&
        url.query == null &&
        url.fragment == null &&
        PATEK_DETAIL_PATH.matches(input = url.path) &&
        !Regex(pattern = "(?i)%2f|%5c|%2e|%25").containsMatchIn(input = url.rawPath)

private const val PATEK_HOST = "www.patek.com"
private val PATEK_PORTS = setOf(-1, 443)
private val PATEK_PATH = Regex(pattern = "^/en/collection(?:/[a-z0-9-]+){0,2}$")
private val PATEK_DETAIL_PATH =
    Regex(pattern = "^/en/collection(?:/[a-z0-9-]+/)?[0-9]{4,}[a-z0-9-]*$")

private val PATEK_RULE =
    OfficialSiteRule(
        key = "patek.catalog",
        name = "Patek Philippe",
        startUrl = "https://www.patek.com/en/collection",
        pathPrefixes = emptyList(),
        pathPatterns = listOf(element = PATEK_PATH.pattern),
        candidatePathPatterns = listOf(element = PATEK_DETAIL_PATH.pattern),
    )
