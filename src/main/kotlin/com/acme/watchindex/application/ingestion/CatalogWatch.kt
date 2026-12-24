package com.acme.watchindex.application.ingestion

import java.net.URI
import org.jsoup.nodes.Document

internal object CatalogWatch {
    private data class Identity(
        val heading: String,
        val reference: String,
        val attribute: String = "",
    )

    private val identities =
        mapOf(
            "edox.official" to
                Identity(
                    heading = ".pro_detail .product_name",
                    reference = ".pro_detail .product_reference_no",
                ),
            "minase.official" to
                Identity(heading = "h3.product_title", reference = "h3.product_title"),
            "laco.official" to
                Identity(
                    heading = "h1.product-detail-name",
                    reference = ".product-detail-ordernumber[itemprop=sku]",
                ),
            "archimede.official" to
                Identity(
                    heading = "h1.product-detail-name",
                    reference = ".product-detail-ordernumber[itemprop=sku]",
                ),
            "damasko.official" to Identity(heading = "h1.product-detail-name", reference = "title"),
            "tutima.official" to Identity(heading = "hgroup h2", reference = "hgroup h2"),
            "eberhard-co.official" to Identity(heading = "title", reference = "title"),
            "van-cleef-arpels.official" to
                Identity(
                    heading = "h1 .vca-pdp-v2-name",
                    reference =
                        "dd.vca-pdp-v2-product-detail-panel-list-definition:matchesOwn(^VC[A-Z0-9]{8}$)",
                ),
            "maurice-lacroix.official" to
                Identity(heading = "h1.product-title", reference = "h2.product-sku"),
            "f-p-journe.official" to
                Identity(
                    heading = "h1[class*=ProductHero-module__title]",
                    reference = "p[class*=ProductHero-module__description]",
                ),
            "jaquet-droz.official" to
                Identity(
                    heading = ".titleBlock h1",
                    reference = "input[name=visit[reference]]",
                    attribute = "value",
                ),
            "ball.official" to Identity(heading = "title", reference = ".ciopmodel"),
            "le-jour.official" to
                Identity(heading = "h1.product_name", reference = "h1.product_name"),
            "doxa.official" to Identity(heading = "h1.product-title", reference = "variant-sku"),
            "arnold-son.official" to
                Identity(
                    heading = "h1.wp-block-heading",
                    reference = "div.lining-nums:has(> span:matchesOwn(^Reference:))",
                ),
            "armin-strom.official" to
                Identity(
                    heading = "h1.product_title",
                    reference = "meta[property=product:retailer_item_id]",
                    attribute = "content",
                ),
            "montblanc.official" to
                Identity(heading = "h1.product-name", reference = ".ident-no-wrapper .product-id"),
            "girard-perregaux.official" to
                Identity(heading = "h1.text-h1", reference = "h1.text-h1 span.sr-only"),
            "wempe.official" to
                Identity(heading = "h1 > span._d-block:first-child", reference = ".js_ordernumber"),
            "bulova.official" to
                Identity(
                    heading = "[data-testid=product-details-page] h1",
                    reference = "[data-testid=product-details-page]",
                    attribute = "data-pid",
                ),
            "certina.official" to
                Identity(
                    heading = ".title-area:has(.watch-features-subtitle)",
                    reference = ".watch-features-subtitle",
                ),
            "union-glashutte.official" to
                Identity(heading = "h1.product-name", reference = ".product-sku"),
            "baume-mercier.official" to
                Identity(
                    heading = "h1.h1-title",
                    reference = "[data-product-reference]",
                    attribute = "data-product-reference",
                ),
            "chopard.official" to
                Identity(
                    heading = "h1.info-title",
                    reference = "[data-action=Product-Show]",
                    attribute = "data-querystring",
                ),
            "ming.official" to
                Identity(
                    heading = "#product-name-title",
                    reference = "#product-name-title + cl-price",
                    attribute = "code",
                ),
            "muhle-glashutte.official" to
                Identity(
                    heading = ".main-title h1.title",
                    reference = ".main-title:has(h1.title) > .subtitle",
                ),
            "skagen.official" to
                Identity(
                    heading = "h1.product-name-desktop",
                    reference = ".product-number .product-id",
                ),
            "hermes.official" to
                Identity(
                    heading = "h1.product-title-container",
                    reference = ".product-sku-display-sku",
                ),
            "wenger.official" to
                Identity(
                    heading = "h1.c-product-name__title",
                    reference = ".c-attribute-table__attribute--sku + div",
                ),
            "chronoswiss.official" to
                Identity(heading = "h1", reference = "div.text-grey-300:matchesOwn(^CH-)"),
            "emporio-armani.official" to
                Identity(heading = "h1", reference = "h3:matchesOwn(^Product code$) + div"),
            "gucci.official" to
                Identity(
                    heading = "h1[data-testid=product-title]",
                    reference = "header p:matchesOwn(^Style )",
                ),
            "squale.official" to Identity(heading = "h1", reference = ".sticky-ref"),
        )
    val keys = identities.keys

    fun read(
        document: Document,
        url: URI,
        key: String,
    ): StorefrontProduct? {
        val rule = identities.getValue(key = key)
        val headings = document.select(rule.heading)
        val references = document.select(rule.reference)
        val name =
            headings
                .map { if (key == "certina.official") it.ownText() else it.text() }
                .distinct()
                .singleOrNull()
                .orEmpty()
        val code =
            references
                .map {
                    val raw =
                        if (rule.attribute.isEmpty()) it.ownText() else it.attr(rule.attribute)
                    normalize(key = key, raw = raw)
                }
                .distinct()
                .singleOrNull()
                .orEmpty()
        if (name.isBlank() || code.isBlank()) return null
        return if (
            matches(document = document, url = url, key = key) &&
                consistent(key = key, url = url, code = code, name = name)
        )
            StorefrontProduct(
                reference = code,
                name = name,
                location = references[0].cssSelector(),
                nameLocation = headings[0].cssSelector(),
            )
        else null
    }

    private fun normalize(
        key: String,
        raw: String,
    ): String =
        when (key) {
            "f-p-journe.official" ->
                raw.substringAfter(delimiter = "Ref. ", missingDelimiterValue = "")
                    .substringBefore(delimiter = " - ")
                    .trim()
            "minase.official" ->
                raw.substringAfterLast(delimiter = '[', missingDelimiterValue = "")
                    .substringBefore(delimiter = ']')
            "damasko.official" ->
                raw.substringAfterLast(delimiter = '|', missingDelimiterValue = "").trim()
            "edox.official" -> raw.removePrefix(prefix = "REF.").trim()
            "tutima.official" -> raw.substringAfterLast(delimiter = ' ')
            "eberhard-co.official" ->
                Regex(pattern = " [0-9]{5}[.][A-Z0-9]+(?: [A-Z]+)?(?= - Eberhard)")
                    .find(input = raw)
                    ?.value
                    .orEmpty()
                    .trim()
            "armin-strom.official" -> raw.removePrefix(prefix = "Ref.").trim()
            "doxa.official" -> raw.removePrefix(prefix = "SKU:").trim()
            "certina.official" ->
                raw.substringAfter(delimiter = "Reference:", missingDelimiterValue = "").trim()
            "chopard.official" ->
                raw.substringAfter(delimiter = "pid=", missingDelimiterValue = "")
                    .substringBefore(delimiter = '&')
            "gucci.official" ->
                raw.removePrefix(prefix = "Style").filter(predicate = Char::isLetterOrDigit)
            "squale.official" -> raw.removePrefix(prefix = "REF.").trim()
            else -> raw.trim()
        }

    private fun matches(
        document: Document,
        url: URI,
        key: String,
    ): Boolean {
        val canonical =
            document
                .select("link[rel=canonical]")
                .map { it.absUrl("href") }
                .distinct()
                .singleOrNull()
        return when (key) {
            "bulova.official" ->
                canonical == url.toString().replaceFirst(oldValue = "://www.", newValue = "://")
            "muhle-glashutte.official" ->
                document.select("meta[property=og:url]").singleOrNull()?.attr("content") ==
                    url.toString()
            "squale.official" ->
                document.body().hasClass("page--" + url.path.substringAfterLast(delimiter = '/'))
            "ming.official" ->
                document.title() == document.selectFirst("#product-name-title")?.text()
            "ball.official" ->
                canonical ==
                    url.resolve("/en/" + url.path.substringAfterLast(delimiter = '/')).toString()
            "le-jour.official" ->
                canonical ==
                    url.resolve("/products/" + url.path.substringAfterLast(delimiter = '/'))
                        .toString()
            "wempe.official" -> canonical == url.toString().substringBefore(delimiter = '?')
            "doxa.official" ->
                canonical == url.toString().substringBefore(delimiter = '?') &&
                    selectedVariant(document = document, url = url)
            "jaquet-droz.official" -> canonical == url.resolve("/en" + url.path).toString()
            else -> canonical == url.toString()
        }
    }

    private fun selectedVariant(
        document: Document,
        url: URI,
    ): Boolean {
        val ids =
            document.select("select[name=id] option[selected]").map { it.attr("value") }.distinct()
        return ids.singleOrNull()?.let { "variant=$it" == url.rawQuery } == true
    }

    private fun consistent(
        key: String,
        url: URI,
        code: String,
        name: String,
    ): Boolean {
        val slug =
            url.path.trimEnd('/').substringAfterLast(delimiter = '/').removeSuffix(suffix = ".html")
        return when (key) {
            "certina.official",
            "union-glashutte.official",
            ->
                code
                    .filter(predicate = Char::isLetterOrDigit)
                    .equals(other = slug, ignoreCase = true)
            "baume-mercier.official" ->
                code.startsWith(prefix = "M0A") && code.drop(n = 3) in slug.split('-')
            "emporio-armani.official" ->
                slug
                    .substringAfter(delimiter = "-cod-")
                    .filter(predicate = Char::isLetterOrDigit) == code
            "ming.official" -> matchesMing(slug = slug, name = name, code = code)
            "muhle-glashutte.official" -> code.startsWith(prefix = "M")
            "wenger.official" ->
                code.matches(regex = Regex(pattern = "[0-9]{2}[.][0-9]{4}[.][0-9]{3}"))
            "squale.official" -> code.any(predicate = Char::isDigit)
            else -> matchesModel(key = key, slug = slug, code = code)
        }
    }

    private fun matchesModel(
        key: String,
        slug: String,
        code: String,
    ): Boolean =
        when (key) {
            "eberhard-co.official" ->
                slug.endsWith(
                    suffix =
                        "-" +
                            code
                                .replace(oldChar = '.', newChar = '-')
                                .replace(oldChar = ' ', newChar = '-'),
                    ignoreCase = true,
                )
            "van-cleef-arpels.official" -> slug.startsWith(prefix = "$code---", ignoreCase = true)
            "jaquet-droz.official" -> code.matches(regex = Regex(pattern = "J[0-9]{10}"))
            "f-p-journe.official" -> code.matches(regex = Regex(pattern = "[A-Z0-9.]+"))
            "armin-strom.official" -> code.matches(regex = Regex(pattern = "M[0-9]+-[A-Z0-9.]+"))
            "doxa.official" -> code.matches(regex = Regex(pattern = "[0-9]+([.][0-9A-Z]+){3,}"))
            "arnold-son.official" ->
                slug.endsWith(
                    suffix = "-" + code.replace(oldChar = '.', newChar = '-'),
                    ignoreCase = true,
                )
            else ->
                slug.equals(other = code, ignoreCase = true) ||
                    slug.endsWith(suffix = "-$code", ignoreCase = true)
        }

    private fun matchesMing(
        slug: String,
        name: String,
        code: String,
    ): Boolean {
        val suffix = slug.removePrefix(prefix = "ming-").filter(predicate = Char::isLetterOrDigit)
        val model = code.substringBefore(delimiter = '_')
        return name
            .filter(predicate = Char::isLetterOrDigit)
            .endsWith(suffix = suffix, ignoreCase = true) &&
            suffix.startsWith(prefix = model, ignoreCase = true)
    }
}
