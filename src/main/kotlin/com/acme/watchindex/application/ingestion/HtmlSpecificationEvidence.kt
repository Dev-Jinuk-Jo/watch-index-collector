package com.acme.watchindex.application.ingestion

import org.jsoup.nodes.Document

internal object HtmlSpecificationEvidence {
    fun extract(
        document: Document,
    ): List<Map<String, String>> {
        val definitions =
            document.select("dl dt").mapNotNull { term ->
                val value = term.nextElementSibling()?.takeIf { it.tagName() == "dd" }
                fact(label = term.text(), value = value?.text(), location = term.cssSelector())
            }
        val tables =
            document.select("table tr").mapNotNull { row ->
                val cells = row.children().filter { it.tagName() in setOf("th", "td") }
                if (cells.size == 2)
                    fact(
                        label = cells[0].text(),
                        value = cells[1].text(),
                        location = row.cssSelector(),
                    )
                else null
            }
        return (definitions + tables).distinct().take(n = 100)
    }

    fun fact(
        label: String,
        value: String?,
        location: String,
    ): Map<String, String>? =
        if (label.isNotBlank() && !value.isNullOrBlank())
            mapOf(
                "labelRaw" to label,
                "valueRaw" to value,
                "location" to location,
                "interpretation" to "UNCONFIRMED",
            )
        else null
}
