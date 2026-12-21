package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import tools.jackson.databind.ObjectMapper

internal object RichardMilleEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val identity = identity(document = document, url = url)
        val provenance = mutableMapOf<String, Any>()
        identity["reference"]?.let { provenance["displayReference"] = it }
        identity["referenceLocation"]?.let { provenance["displayReferenceLocation"] = it }
        provenance["descriptionEvidence"] =
            document.select(".product .hero__intro-content").map {
                mapOf("textRaw" to it.text(), "location" to it.cssSelector())
            }
        provenance["productImageEvidence"] =
            document
                .select("meta[property=og:image]")
                .map {
                    mapOf("url" to it.attr("content"), "location" to it.cssSelector())
                }
                .filter { it["url"].orEmpty().startsWith(prefix = "https://") }
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = ProductJsonLd.read(document = document, mapper = mapper),
            provenance = provenance,
            specificationEvidenceOverride = specifications(document = document),
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = identity.isNotEmpty(),
        )
    }

    private fun identity(
        document: Document,
        url: URI,
    ): Map<String, String> {
        val heading = document.select(".product .hero h1.hero__title").singleOrNull()
        val reference = heading?.text().orEmpty()
        val subtitle = document.select(".product .hero .hero__text").singleOrNull()
        val slug = reference.lowercase().replace(oldValue = " ", newValue = "-")
        val path = url.path.substringAfterLast(delimiter = '/')
        val matches = path == slug || path.startsWith(prefix = "$slug-")
        val validReference = REFERENCE.matches(input = reference) && matches
        return if (heading != null && validReference && subtitle != null)
            mapOf(
                "reference" to reference,
                "referenceLocation" to heading.cssSelector(),
                "name" to "$reference ${subtitle.text()}",
                "nameLocation" to subtitle.cssSelector(),
            )
        else emptyMap()
    }

    private fun specifications(
        document: Document,
    ): List<Map<String, String>> {
        val selectors =
            listOf(
                ".product .text-image__text" to ".text-image__title",
                ".product .text-big" to ".text-big__title",
                ".product .details__item" to ".details__item-title",
            )
        return selectors
            .flatMap { (container, heading) ->
                document.select(container).mapNotNull { block ->
                    fact(block = block, headingSelector = heading)
                }
            }
            .distinctBy { it["labelRaw"] to it["valueRaw"] }
    }

    private fun fact(
        block: Element,
        headingSelector: String,
    ): Map<String, String>? {
        val heading = block.selectFirst(headingSelector)
        val value = block.clone()
        value.select("$headingSelector, .text-image__surtitle").remove()
        return HtmlSpecificationEvidence.fact(
            label = heading?.text().orEmpty(),
            value = value.text(),
            location = block.cssSelector(),
        )
    }

    private val REFERENCE = Regex(pattern = "RM [A-Z0-9]+(?:-[A-Z0-9]+)*")
}
