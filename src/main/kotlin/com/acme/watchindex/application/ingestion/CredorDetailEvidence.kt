package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document
import org.jsoup.nodes.Element
import tools.jackson.databind.ObjectMapper

internal object CredorDetailEvidence {
    fun extract(
        document: Document,
        url: URI,
        rule: OfficialSiteRule,
        mapper: ObjectMapper,
    ): ExtractedPage {
        val identity = identity(document = document, url = url)
        val provenance = mutableMapOf<String, Any>()
        if (identity.isNotEmpty()) {
            provenance["displayReference"] = identity.getValue(key = "reference")
            provenance["displayReferenceLocation"] = identity.getValue(key = "referenceLocation")
        }
        provenance["priceEvidence"] =
            document.select("#mainContents .watchDetail > .price").map {
                mapOf("textRaw" to it.text(), "location" to it.cssSelector())
            }
        provenance["productImageEvidence"] = images(document = document)
        provenance["descriptionEvidence"] =
            document.select("#mainContents > section.description").map {
                mapOf("textRaw" to it.text(), "location" to it.cssSelector())
            }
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
        val heading = document.select("#mainContents .watchDetail > h1").singleOrNull()
        val reference = heading?.text().orEmpty()
        val nameRow =
            document.select("#mainContents .watchInfo dt").singleOrNull { it.text() == "製品名" }
        val displayedName =
            nameRow?.nextElementSibling()?.takeIf { it.normalName() == "dd" }?.text()
        val matches = url.rawQuery == "no=$reference" && reference == displayedName
        return if (heading != null && reference.isNotBlank() && matches) {
            val modelName =
                document
                    .selectFirst("#mainContents .watchDetail > .ref_modelname")
                    ?.text()
                    .orEmpty()
            mapOf(
                "reference" to reference,
                "referenceLocation" to heading.cssSelector(),
                "name" to
                    listOf(modelName, reference)
                        .filter { it.isNotBlank() }
                        .joinToString(separator = " "),
                "nameLocation" to heading.cssSelector(),
            )
        } else emptyMap()
    }

    private fun specifications(
        document: Document,
    ): List<Map<String, String>> =
        document.select("#mainContents .watchInfo dl > dt").mapNotNull { label ->
            val value = label.nextElementSibling()?.takeIf { it.normalName() == "dd" }
            HtmlSpecificationEvidence.fact(
                label = label.text(),
                value = value?.text(),
                location = label.cssSelector(),
            )
        }

    private fun images(
        document: Document,
    ): List<Map<String, String>> =
        document
            .select(
                "#mainContents .watchSlider img[src], #mainContents > section.description img[src]"
            )
            .mapNotNull { image -> imageEvidence(image = image) }
            .distinctBy { it["url"] }

    private fun imageEvidence(
        image: Element,
    ): Map<String, String>? {
        val address = image.absUrl("src")
        return if (address.startsWith(prefix = "https://")) {
            mapOf(
                "url" to address,
                "urlRaw" to image.attr("src"),
                "location" to image.cssSelector(),
            )
        } else null
    }
}
