package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.Jsoup
import org.jsoup.parser.Parser

internal object CampanolaSpecifications {
    private val fields =
        mapOf(
            "caliber" to "Caliber",
            "heavy" to "Weight",
            "case_size_thickness" to "Case thickness",
            "case_size_horizontal" to "Case width",
            "glass" to "Crystal",
            "case_material" to "Case material",
        )

    /** Join only the matching Citizen response; the HTML alone has no specification table. */
    fun enrich(
        page: ExtractedPage,
        url: URI,
        body: ByteArray,
    ): ExtractedPage {
        val payload = page.payload
        val ref = requireNotNull(value = payload["displayReference"] as? String)
        require(
            value =
                payload["extractionStatus"] == "SUCCEEDED" &&
                    payload["candidateUrl"] == "https://campanola.jp/collection/$ref.html"
        )
        require(value = url.toString() == "https://citizen.jp/api/goodsdetailapi.aspx?goods=$ref")
        val xml = Jsoup.parse(body.inputStream(), "UTF-8", url.toString(), Parser.xmlParser())
        val item = xml.select("list > item").single()
        require(
            value =
                item.select("goods").single().text() == ref &&
                    item.select("brand_title_kana").single().text() == "CAMPANOLA"
        )
        val facts = fields.mapNotNull { (tag, label) ->
            val value =
                item.select(tag).singleOrNull()?.text()?.takeIf(predicate = String::isNotBlank)
                    ?: return@mapNotNull null
            mapOf("labelRaw" to label, "valueRaw" to value, "location" to "list > item > $tag")
        }
        require(value = facts.isNotEmpty())
        return page.copy(
            payload =
                payload +
                    mapOf(
                        "specificationEvidence" to facts,
                        "specificationSourceUrl" to url.toString(),
                        "specificationCoverage" to "RAW_EVIDENCE",
                    )
        )
    }
}
