package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal class OfficialPressCollectors {
    fun langePressListing(): DetailAddressCollector = PressListingCollector(source = LANGE_PRESS)

    fun langePressDetail(): DetailValueCollector = PressArticleCollector(source = LANGE_PRESS)

    fun jaegerLeCoultrePressListing(): DetailAddressCollector =
        PressListingCollector(source = JAEGER_LECOULTRE_PRESS)

    fun jaegerLeCoultrePressDetail(): DetailValueCollector =
        PressArticleCollector(source = JAEGER_LECOULTRE_PRESS)
}

private data class PressSource(val key: String, val name: String, val host: String) {
    val detailKey = "$key.detail"

    fun accepts(
        url: URI,
    ): Boolean {
        val sameOrigin = url.scheme == "https" && url.host == host && url.port in HTTPS_PORTS
        val unqualified = url.userInfo == null && url.fragment == null && url.rawQuery == null
        return sameOrigin && unqualified
    }

    fun acceptsArticle(
        url: URI,
    ): Boolean =
        accepts(url = url) &&
            ARTICLE_PATH.matches(input = url.rawPath) &&
            url.rawPath !in NON_ARTICLE_PATHS
}

private class PressListingCollector(private val source: PressSource) : DetailAddressCollector {
    override val detailCollectorKey = source.detailKey
    override val definition =
        CollectorDefinition(
            key = source.key,
            version = "1.0.0",
            name = "${source.name} 공식 보도자료 주소 수집",
            allowedHosts = setOf(element = source.host),
            configSchema = OFFICIAL_CONFIG_SCHEMA,
            kind = CollectorKind.DETAIL_ADDRESSES,
        )

    override fun validate(
        url: URI,
        config: Map<String, Any>,
    ): Map<String, Any> {
        require(value = source.accepts(url = url) && url.rawPath in setOf("", "/")) {
            "등록된 공식 보도자료 목록 주소만 사용할 수 있습니다."
        }
        return validateOfficialConfig(config = config)
    }

    override fun extract(
        url: URI,
        body: ByteArray,
    ): ExtractedPage {
        val document = Jsoup.parse(body.inputStream(), null, url.toString())
        val articles =
            document
                .select("a.pp-block-item-container[href], a.pp-newsreel-slider-link[href]")
                .mapNotNull {
                    runCatching { URI(it.absUrl("href")) }
                        .getOrNull()
                        ?.takeIf { address -> source.acceptsArticle(url = address) }
                        ?.toString()
                }
                .distinct()
        return ExtractedPage(
            links = emptyList(),
            payload =
                mapOf(
                    "parser" to "official-press-html-addresses",
                    "observedArticleCount" to articles.size,
                    "coverageVerified" to false,
                ),
            details = articles.map { DetailAddress(url = it, collectorKey = detailCollectorKey) },
        )
    }
}

private class PressArticleCollector(private val source: PressSource) : DetailValueCollector {
    override val definition =
        CollectorDefinition(
            key = source.detailKey,
            version = "1.0.0",
            name = "${source.name} 공식 보도자료 본문 수집",
            allowedHosts = setOf(element = source.host),
            configSchema = OFFICIAL_CONFIG_SCHEMA,
            kind = CollectorKind.DETAIL_VALUES,
        )

    override fun validate(
        url: URI,
        config: Map<String, Any>,
    ): Map<String, Any> {
        require(value = source.acceptsArticle(url = url)) {
            "등록된 공식 보도자료의 공개 기사 경로만 사용할 수 있습니다."
        }
        return validateOfficialConfig(config = config)
    }

    override fun extract(
        url: URI,
        body: ByteArray,
    ): ExtractedPage {
        val document = Jsoup.parse(body.inputStream(), null, url.toString())
        val canonical = document.selectFirst("link[rel=canonical]")?.absUrl("href")
        val title = document.select("#pp-main .title_companyprofile h1").text()
        val textBlocks = document.select("#pp-main .ppmodule_textblock .text_companyprofile")
        val article =
            canonical == url.toString() &&
                document.select("meta[property=og:type][content=article]").isNotEmpty()
        val payload = mutableMapOf<String, Any>("parser" to "official-press-html-article")
        if (article && title.isNotBlank() && textBlocks.text().isNotBlank()) {
            payload["extractionStatus"] = "SUCCEEDED"
            payload["documentKind"] = "PRESS_ARTICLE"
            payload["articleTitle"] = title
            payload["canonicalUrl"] = url.toString()
            document
                .select("#pp-main .subtitle_case h2")
                .text()
                .takeIf { it.isNotBlank() }
                ?.let {
                    payload["articleSubtitle"] = it
                }
            payload["articleTextEvidence"] = textBlocks.map {
                mapOf("textRaw" to it.text(), "location" to it.cssSelector())
            }
            payload["referenceEvidence"] =
                textBlocks.select("p").mapNotNull { paragraph ->
                    val text = paragraph.text()
                    HtmlSpecificationEvidence.fact(
                        label = "Reference",
                        value =
                            text
                                .takeIf { it.startsWith(prefix = "Reference:") }
                                ?.substringAfter(delimiter = ':')
                                ?.trim(),
                        location = paragraph.cssSelector(),
                    )
                }
            payload["articleImageEvidence"] = images(document = document)
            payload["publishedAtEvidence"] =
                document.select("#pp-main .div_date_location").map {
                    mapOf("textRaw" to it.text(), "location" to it.cssSelector())
                }
        } else {
            payload["extractionStatus"] = "UNSUPPORTED_STRUCTURE"
        }
        return ExtractedPage(links = emptyList(), payload = payload)
    }

    private fun images(
        document: Document,
    ): List<Map<String, String>> {
        val preview =
            document.selectFirst("meta[property=og:image]")?.let {
                mapOf("url" to it.attr("content"), "location" to it.cssSelector())
            }
        val gallery =
            document.select("#pp-main .pp-images-module a[data-sourcepath]").map {
                mapOf(
                    "url" to it.attr("data-sourcepath"),
                    "altRaw" to it.select("img").attr("alt"),
                    "location" to it.cssSelector(),
                )
            }
        return (listOfNotNull(element = preview) + gallery)
            .filter { it.getValue(key = "url").startsWith(prefix = "https://") }
            .distinctBy { it["url"] }
    }
}

private val HTTPS_PORTS = setOf(-1, 443)
private val ARTICLE_PATH = Regex(pattern = "/[a-z0-9][a-z0-9-]*/")
private val NON_ARTICLE_PATHS = setOf("/log-in/", "/media-library/", "/sitemap/")

private val LANGE_PRESS =
    PressSource(key = "lange.press", name = "A. Lange & Söhne", host = "press.alange-soehne.com")
private val JAEGER_LECOULTRE_PRESS =
    PressSource(
        key = "jaeger-lecoultre.press",
        name = "Jaeger-LeCoultre",
        host = "press.jaeger-lecoultre.com",
    )
