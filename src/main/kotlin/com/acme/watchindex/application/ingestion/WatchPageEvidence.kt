package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document

/** Match one primary watch. Repeated mobile/desktop facts must agree. */
internal object WatchPageEvidence {
    private val references =
        mapOf(
                "revue-thommen.official" to """Watch ([0-9]{5}[.][0-9]{4})$""",
                "fossil.official" to """SKU ([A-Z]+[0-9]+[A-Z]*)\b""",
                "zodiac.official" to """SKU (ZO[0-9]+)\b""",
                "raymond-weil.official" to """SKU: *([A-Z0-9-]+)""",
                "titoni.official" to """([0-9]{5} [A-Z0-9-]+) In stock""",
                "stowa.official" to """([A-Z0-9-]+)""",
                "invicta.official" to """Model ([0-9]+) (?:Men|Women)'s Watch""",
                "harry-winston.official" to """Product Reference: ([A-Z0-9]+)""",
                "victorinox.official" to """Item number: ([0-9]+)""",
                "ulysse-nardin.official" to """([0-9]{4}-[0-9A-Z/-]+) Watch [|] Ulysse Nardin""",
                "epos.official" to """Reference: ([0-9]{4}[.][0-9.]+) """,
                "corum.official" to """(C[0-9]{2}[.][0-9A-Z.-]+)""",
                "balmain.official" to """(B[0-9]{4}[.][0-9]{2}[.][0-9]{2}) Be Balmain""",
                "eterna.official" to """Style Number: ([0-9.]+) Series:""",
                "carl-f-bucherer.official" to """[|] (00[.][0-9]{5}[.][0-9.]+) """,
                "calvin-klein.official" to """\b(W[A-Z][0-9]{11}) Shipping""",
                "franck-muller.official" to """PRODUCT NO[.] ([A-Z0-9 ]+) SPEC """,
            )
            .mapValues { Regex(pattern = it.value) }
    val keys = references.keys

    fun product(
        document: Document,
        url: URI,
        key: String,
    ): StorefrontProduct? {
        val heading = document.selectFirst("h1")
        val node =
            when (key) {
                "raymond-weil.official" -> document.select("p.product__sku").singleOrNull()
                "stowa.official" -> document.select("meta[itemprop=sku]").singleOrNull()
                "ulysse-nardin.official" -> document.selectFirst("title")
                "corum.official",
                "revue-thommen.official",
                -> heading
                else -> document.body()
            } ?: return null
        val raw = if (node.tagName() == "meta") node.attr("content") else node.text()
        val reference =
            references
                .getValue(key = key)
                .findAll(input = raw)
                .map { it.groupValues[1] }
                .distinct()
                .singleOrNull()
        val name = heading?.text().orEmpty().trim()
        return if (
            reference == null ||
                name.isBlank() ||
                !matches(document = document, url = url, key = key, reference = reference)
        )
            null
        else
            StorefrontProduct(
                reference = reference,
                name = name,
                location = node.cssSelector(),
                nameLocation = requireNotNull(value = heading).cssSelector(),
            )
    }

    private fun matches(
        document: Document,
        url: URI,
        key: String,
        reference: String,
    ): Boolean {
        val canonical = document.select("link[rel=canonical]").singleOrNull()?.absUrl("href")
        val path = url.path.removeSuffix(suffix = ".html").trimEnd('/')
        val code =
            reference.lowercase().replace(regex = Regex(pattern = """[ ./]"""), replacement = "-")
        return when (key) {
            "stowa.official" ->
                canonical != null &&
                    url.toString().startsWith(prefix = canonical.removeSuffix(suffix = "_1") + "-")
            "raymond-weil.official" -> canonical == url.toString()
            "eterna.official",
            "franck-muller.official",
            ->
                canonical ==
                    url.toString()
                        .replace(
                            regex = Regex(pattern = "/collections/[^/]+/products/"),
                            replacement = "/products/",
                        )
            "invicta.official" ->
                path.endsWith(suffix = "/$code-akula-men") ||
                    path.endsWith(suffix = "/$code-akula-women")
            "balmain.official" ->
                path.endsWith(suffix = "-" + code.replace(oldValue = "-", newValue = ""))
            "harry-winston.official",
            "calvin-klein.official",
            "revue-thommen.official",
            "carl-f-bucherer.official",
            -> path.endsWith(suffix = "-$code")
            else -> path.endsWith(suffix = "/$code", ignoreCase = true)
        }
    }

    private const val MM = """([0-9]+(?:[.,][0-9]+)? ?[mM][mM])"""
    private val specs =
        mapOf(
            "revue-thommen.official" to
                mapOf(pair = "Dial color" to """Diver' (Black|Brown|Red|Orange|Green|Blue) Dial"""),
            "fossil.official" to
                mapOf(
                    "Case width" to "Case Size $MM",
                    "Water resistance" to "Case Water Resistance ([0-9]+ ATM)",
                ),
            "zodiac.official" to
                mapOf(
                    "Case width" to "Case Size: $MM",
                    "Crystal" to "Crystal Type: ([A-Za-z ]+) Case Color:",
                    "Water resistance" to "Case Water Resistance: ([0-9]+ ATM)",
                ),
            "raymond-weil.official" to
                mapOf(
                    "Case width" to "Case size: $MM",
                    "Case thickness" to "Case Thickness: $MM",
                    "Power reserve" to "Power Reserve: ([0-9]+ hours)",
                    "Caliber" to "movement - (RW[0-9]+) Power",
                ),
            "titoni.official" to
                mapOf(
                    "Water resistance" to "Water resistance: ([0-9]+ ATM)",
                    "Glass" to "Glas: (.{1,100}?) Water resistance:",
                ),
            "stowa.official" to
                mapOf(
                    "Case diameter" to "case diameter $MM",
                    "Case thickness" to "case diameter [0-9.]+ mm height $MM",
                    "Lug to lug" to "lug-to-lug size $MM",
                    "Water resistance" to "waterproof up to ([0-9]+ ATM)",
                ),
            "invicta.official" to
                mapOf(
                    "Case width" to "Case Size: $MM",
                    "Caliber" to "Movement Caliber: ([A-Z0-9-]+)",
                    "Water resistance" to "Water Resistance: ([0-9]+m)",
                    "Crystal" to "Crystal Type: ([A-Za-z ]+) Bezel",
                ),
            "harry-winston.official" to
                mapOf(
                    "Case thickness" to "Thickness $MM Caseback",
                    "Caliber" to "Caliber (HW[0-9]+)",
                ),
            "victorinox.official" to
                mapOf(
                    "Case diameter" to "Diameter: $MM",
                    "Weight" to "Weight: ([0-9]+ g)",
                    "Lug width" to "Lug width: $MM",
                    "Case thickness" to "Dimensions Height: $MM",
                ),
            "ulysse-nardin.official" to
                mapOf("Case diameter" to "Ø $MM", "Caliber" to "Caliber (UN-[0-9]+)"),
            "epos.official" to
                mapOf(
                    "Case diameter" to "Diameter $MM Thickness",
                    "Case thickness" to "Thickness $MM Lugs",
                    "Water resistance" to "Water Resistance ([0-9]+ ATM)",
                ),
            "corum.official" to
                mapOf(
                    "Case diameter" to "Diameter: $MM Thickness:",
                    "Case thickness" to "Thickness: $MM Material:",
                    "Caliber" to "Caliber: (CO[0-9]+)",
                    "Power reserve" to "Power Reserve: ([0-9]+ h)",
                ),
            "balmain.official" to
                mapOf(
                    "Case shape" to "Case shape ([A-Za-z]+) Weight",
                    "Water resistance" to "Water resistance ([0-9]+ bar)",
                    "Crystal" to "Crystal (.{1,65}?) Water resistance",
                ),
            "eterna.official" to
                mapOf(
                    "Case diameter" to "Case Diameter: $MM",
                    "Case thickness" to "Case Thickness: $MM",
                    "Crystal" to "Crystal Material: ([A-Za-z ]+) Case Diameter:",
                ),
            "carl-f-bucherer.official" to
                mapOf(
                    "Case diameter" to "Case Diameter $MM",
                    "Case thickness" to "Case Diameter [0-9.]+ mm Height $MM",
                    "Power reserve" to "Power reserve ([0-9]+ hours)",
                ),
            "calvin-klein.official" to
                mapOf(pair = "Water resistance" to "([0-9]+ bar) water resistance"),
            "franck-muller.official" to
                mapOf(pair = "Case material" to "CASE MATERIAL (.{1,75}?) CASE SIZE"),
        )

    fun facts(
        document: Document,
        key: String,
    ): List<Map<String, String>> {
        val text =
            if (key == "revue-thommen.official") document.select("h1.product-single__title").text()
            else if (key == "ulysse-nardin.official")
                document.title() +
                    " " +
                    document
                        .body()
                        .text()
                        .substringBefore(delimiter = "Download instruction manual")
            else document.body().text().substringBefore(delimiter = "RELATED ITEM")
        return specs.getValue(key = key).flatMap { (label, pattern) ->
            Regex(pattern = pattern).findAll(input = text).map {
                mapOf(
                    "labelRaw" to label,
                    "valueRaw" to it.groupValues[1],
                    "location" to "body · " + it.value,
                )
            }
        }
    }
}
