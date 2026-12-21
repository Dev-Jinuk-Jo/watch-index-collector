package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import tools.jackson.databind.ObjectMapper

internal object HublotDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val canonical = document.select("link[rel=canonical]").singleOrNull()?.absUrl("href")
        val hero = document.select(".pd_hero__wrapper[data-id][data-name]").singleOrNull()
        val identity = if (canonical == url.toString()) identity(hero = hero) else emptyMap()
        val provenance = mutableMapOf<String, Any>()
        identity["reference"]?.let { provenance["displayReference"] = it }
        identity["referenceLocation"]?.let { provenance["displayReferenceLocation"] = it }
        val products = ProductJsonLd.read(document = document, mapper = mapper)
        if (canonical != url.toString() && products.isNotEmpty()) {
            provenance["unmatchedStructuredProducts"] = products
        }
        return DetailValueExtraction.extract(
            url = url,
            document = document,
            rule = rule,
            products = if (canonical == url.toString()) products else emptyList(),
            provenance = provenance,
            specificationEvidenceOverride = specifications(document = document),
            htmlIdentityEvidence = identity,
            htmlIdentityConfirmed = identity.isNotEmpty(),
        )
    }

    private fun identity(
        hero: Element?,
    ): Map<String, String> {
        if (hero == null) return emptyMap()
        val name = hero.attr("data-name")
        val reference = hero.attr("data-id")
        return if (name.isNotBlank() && reference.isNotBlank()) {
            mapOf(
                "name" to name,
                "nameLocation" to "${hero.cssSelector()}@data-name",
                "reference" to reference,
                "referenceLocation" to "${hero.cssSelector()}@data-id",
            )
        } else emptyMap()
    }

    private fun specifications(
        document: Document,
    ): List<Map<String, String>> =
        document.select(".pd_full_specs__category").flatMap { section ->
            val group = section.select(".pd_full_specs__category_title").text()
            section.select(".pd_full_specs__spec_title").mapNotNull { label ->
                val value =
                    label.nextElementSibling()?.takeIf { it.hasClass("pd_full_specs__spec") }
                HtmlSpecificationEvidence.fact(
                        label = label.text(),
                        value = value?.text(),
                        location = label.cssSelector(),
                    )
                    ?.plus(pair = "groupRaw" to group)
            }
        }
}
