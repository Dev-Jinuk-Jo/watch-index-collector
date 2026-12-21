package com.acme.watchindex.application.ingestion

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

internal data class FetchedDocument(
    val url: String,
    val status: Int,
    val contentType: String?,
    val body: ByteArray,
    val retryAfterSeconds: Long? = null,
    val observedAt: java.time.LocalDateTime? = null,
    val reusedFetchId: Long? = null,
)

internal interface IngestionTransport {
    fun fetch(
        url: URI,
    ): FetchedDocument
}

internal class HttpIngestionTransport constructor(private val browser: BrowserIngestionTransport?) :
    IngestionTransport {
    constructor() : this(browser = null)

    private val client =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NEVER)
            .build()

    override fun fetch(
        url: URI,
    ): FetchedDocument {
        browser?.fetchIfSelected(url = url)?.let {
            return it
        }
        val request =
            HttpRequest.newBuilder(url)
                .timeout(Duration.ofSeconds(20))
                .header("User-Agent", BROWSER_USER_AGENT)
                .header("Accept", BROWSER_ACCEPT)
                .GET()
                .build()
        val response =
            client.send(
                request,
                HttpResponse.BodyHandlers.limiting(
                    HttpResponse.BodyHandlers.ofByteArray(),
                    MAX_BYTES.toLong(),
                ),
            )
        require(value = response.body().size <= MAX_BYTES) { "응답이 원문 저장 상한을 초과했습니다." }
        return FetchedDocument(
            url = response.uri().toString(),
            status = response.statusCode(),
            contentType = response.headers().firstValue("Content-Type").orElse(null),
            body = response.body(),
            retryAfterSeconds =
                retryAfterSeconds(
                    value = response.headers().firstValue("Retry-After").orElse(null)
                ),
        )
    }

    companion object {
        const val MAX_BYTES = 16 * 1024 * 1024
        private const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        private const val BROWSER_ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8"
    }
}

internal fun retryAfterSeconds(
    value: String?,
): Long? {
    return value?.let {
        it.toLongOrNull()
            ?: runCatching {
                java.time.Duration.between(
                        java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC),
                        java.time.ZonedDateTime.parse(
                            it,
                            java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME,
                        ),
                    )
                    .seconds
            }
                .getOrNull()
    }
}
