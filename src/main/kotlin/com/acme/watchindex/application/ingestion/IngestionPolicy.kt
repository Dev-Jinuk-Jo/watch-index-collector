package com.acme.watchindex.application.ingestion

import java.net.URI
import java.time.LocalDateTime
import org.jsoup.Jsoup
import org.jsoup.nodes.Document

internal enum class IngestionBodyFailure(val reason: String) {
    EMPTY_BODY("HTML 본문이 비어 있습니다."),
    ACCESS_CHALLENGE("[ACCESS_CHALLENGE] 사이트 접근 확인 페이지를 받았습니다."),
}

internal object IngestionPolicy {
    const val MAX_BRAND_ID = 42L
    const val MAX_ATTEMPTS = 3
    const val LEASE_SECONDS = 120L
    const val WORK_SLICE_MINUTES = 120L
    const val HOST_INTERVAL_SECONDS = 30L
    const val FORBIDDEN = 403
    const val PARTIAL_CONTENT = 206
    const val TOO_MANY_REQUESTS = 429
    const val MIN_RETRY_SECONDS = 300L
    const val BLOCKED_HOST_SECONDS = 86400L
    const val SELECTION_LIMIT = 100L
    val INTERVAL_SECONDS = 3600..2678400
    val SUCCESS_STATUSES = 200..299
    private val SERVER_ERRORS = 500..599
    private val CHALLENGE_MARKERS =
        listOf("sec-if-cpt-container", "challenge-form", "px-captcha", "challenge-container")
    private const val CHALLENGE_SELECTOR = "#sec-if-cpt-container, form#challenge-form, #px-captcha"

    fun inScope(
        brandId: Long,
    ): Boolean = brandId in 1..MAX_BRAND_ID

    fun htmlFailure(
        status: Int?,
        contentType: String?,
    ): String? =
        when {
            status == null || status !in SUCCESS_STATUSES -> "HTTP ${status ?: "응답 없음"}"
            contentType?.substringBefore(delimiter = ';')?.trim()?.lowercase() !in
                setOf("text/html", "application/xhtml+xml") -> "지원하지 않는 콘텐츠 유형입니다."
            status == PARTIAL_CONTENT -> "부분 응답으로 HTML 원문이 완전하지 않습니다."
            else -> null
        }

    fun bodyFailure(
        body: ByteArray,
    ): IngestionBodyFailure? {
        if (body.all { it.toInt().toChar() in " \t\r\n" }) return IngestionBodyFailure.EMPTY_BODY
        val html = body.toString(charset = Charsets.ISO_8859_1)
        val hasMarker = CHALLENGE_MARKERS.any { html.contains(other = it, ignoreCase = true) }
        val document = if (hasMarker) Jsoup.parse(html) else null
        return if (
            document != null &&
                (document.selectFirst(CHALLENGE_SELECTOR) != null ||
                    isAwsWafChallenge(document = document))
        ) {
            IngestionBodyFailure.ACCESS_CHALLENGE
        } else null
    }

    private fun isAwsWafChallenge(
        document: Document,
    ): Boolean {
        if (document.selectFirst("#challenge-container") == null) return false
        val hasChallengeScript =
            document.select("script[src$='/challenge.js']").any {
                val source = runCatching { URI(it.attr("src")) }.getOrNull()
                source?.scheme == "https" &&
                    source.host?.endsWith(suffix = ".token.awswaf.com") == true
            }
        val scripts = document.select("script:not([src])").map { it.data() }
        return hasChallengeScript &&
            scripts.any { it.contains(other = "AwsWafIntegration") } &&
            scripts.any { it.contains(other = "gokuProps") }
    }

    fun retryAt(
        status: Int?,
        attempts: Int,
        now: LocalDateTime,
        retryAfterSeconds: Long?,
    ): LocalDateTime? {
        val transient = status == null || status == TOO_MANY_REQUESTS || status in SERVER_ERRORS
        if (attempts >= MAX_ATTEMPTS || !transient) return null
        val seconds =
            retryAfterSeconds?.coerceAtLeast(minimumValue = MIN_RETRY_SECONDS)
                ?: (MIN_RETRY_SECONDS * attempts * attempts)
        return now.plusSeconds(seconds)
    }

    fun hostReadyAt(
        status: Int?,
        retryAt: LocalDateTime?,
        retryAfterSeconds: Long?,
        now: LocalDateTime,
    ): LocalDateTime =
        when (status) {
            FORBIDDEN -> now.plusSeconds(BLOCKED_HOST_SECONDS)
            TOO_MANY_REQUESTS ->
                retryAt
                    ?: now.plusSeconds(
                        retryAfterSeconds?.coerceAtLeast(minimumValue = BLOCKED_HOST_SECONDS)
                            ?: BLOCKED_HOST_SECONDS
                    )
            else -> now.plusSeconds(HOST_INTERVAL_SECONDS)
        }
}
