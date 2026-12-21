package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.BrowserIngestionTransport
import com.acme.watchindex.application.ingestion.BrowserTransportError
import com.acme.watchindex.application.ingestion.BrowserTransportException
import com.acme.watchindex.application.ingestion.HttpIngestionTransport
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tools.jackson.databind.json.JsonMapper

class BrowserIngestionTransportTest {
    @TempDir private lateinit var temp: Path

    @Test
    fun `only an exact enabled host uses the helper and healthy HTML removes temporary files`() {
        val browser = adapter(status = 200)
        assertNull(browser.fetchIfSelected(url = URI("https://sub.example.test/watches")))
        assertNull(browser.fetchIfSelected(url = URI("https://example.test.other.test/watches")))

        val page = HttpIngestionTransport(browser = browser).fetch(url = URI(URL))

        assertEquals(URL, page.url)
        assertEquals(200, page.status)
        assertEquals(41L, page.retryAfterSeconds)
        assertEquals("text/html", page.contentType)
        assertEquals("<html>Catalog</html>", page.body.decodeToString())
        assertTrue(archives().isEmpty())
    }

    @Test
    fun `HTTP denial remains a response and preserves the request evidence`() {
        val page = HttpIngestionTransport(browser = adapter(status = 403)).fetch(url = URI(URL))

        assertEquals(403, page.status)
        val stored = archives().single()
        assertEquals("<html>Catalog</html>", Files.readString(stored.resolve("response/body.bin")))
        assertTrue(Files.exists(stored.resolve("response/headers.json")))
        assertTrue(Files.exists(stored.resolve("response/response.json")))
    }

    @Test
    fun `HTTP 200 access challenge keeps its response artifacts`() {
        val body =
            requireNotNull(
                    value =
                        javaClass.getResourceAsStream(
                            "/ingestion/stages/casio-access-challenge.html"
                        )
                )
                .bufferedReader()
                .use { it.readText() }
        val browser = adapter(status = 200, body = body)
        val page = HttpIngestionTransport(browser = browser).fetch(url = URI(URL))

        assertEquals(200, page.status)
        assertEquals(body, page.body.decodeToString())
        val stored = archives().single()
        assertEquals(body, Files.readString(stored.resolve("response/body.bin")))
        assertTrue(Files.exists(stored.resolve("response/headers.json")))
        assertTrue(Files.exists(stored.resolve("response/response.json")))
    }

    @Test
    fun `helper transport errors preserve diagnostics and surface a stable code`() {
        val browser = adapter(status = 0, errorCode = "BODY_TOO_LARGE")
        val error =
            assertThrows(BrowserTransportException::class.java) {
                HttpIngestionTransport(browser = browser).fetch(url = URI(URL))
            }

        assertEquals(BrowserTransportError.RESPONSE_TOO_LARGE, error.code)
        assertEquals("RESPONSE_TOO_LARGE", error.message)
        val stored = archives().single()
        assertTrue(
            Files.readString(stored.resolve("response/response.json"))
                .contains(other = "body failure")
        )
        assertEquals("helper diagnostic", Files.readString(stored.resolve("stderr.log")).trim())
        val request =
            JsonMapper.builder().build().readTree(Files.readString(stored.resolve("request.json")))
        assertEquals(URL, request.path("url").asString())
        assertEquals("go-browser-helper", request.path("backend").asString())
        assertTrue(request.path("startedAt").isString)
    }

    private fun archives(): List<Path> = Files.list(temp.resolve("archive")).use { it.toList() }

    private fun adapter(
        status: Int,
        errorCode: String? = null,
        body: String = "<html>Catalog</html>",
    ): BrowserIngestionTransport {
        val executable = temp.resolve("helper")
        val responseBody = temp.resolve("response-body")
        Files.writeString(responseBody, body)
        val error = errorCode?.let { """{"code":"$it","message":"body failure"}""" } ?: "null"
        val exit = if (errorCode == null) 0 else 1
        val script =
            """
            #!/bin/sh
            [ "$1" = '--url' ] && [ "$2" = '$URL' ] && [ "$3" = '--output-dir' ] || exit 9
            [ ! -e "$4/request.json" ] && [ ! -e "$4/stderr.log" ] || exit 8
            printf '%s' '{"url":"$URL","status":$status,"contentType":"text/html","retryAfter":"41","elapsedMs":2,"error":$error}' > "$4/response.json"
            printf '%s' '{}' > "$4/headers.json"
            cp "$responseBody" "$4/body.bin"
            printf '%s' 'helper diagnostic' >&2
            exit $exit
            """
                .trimIndent()
        Files.writeString(executable, script)
        check(value = executable.toFile().setExecutable(true))
        return BrowserIngestionTransport(
            mapper = JsonMapper.builder().build(),
            hosts = "example.test",
            command = executable.toString(),
            archiveRoot = temp.resolve("archive"),
        )
    }

    private companion object {
        const val URL = "https://example.test/watches"
    }
}
