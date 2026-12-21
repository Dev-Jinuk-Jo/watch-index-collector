package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.HttpIngestionTransport
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.atomic.AtomicReference
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HttpIngestionTransportTest {
    @Test
    fun `official page requests send browser headers and retain the HTML response`() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val userAgent = AtomicReference<String>()
        val accept = AtomicReference<String>()
        val contentType = "text/html; charset=utf-8"
        val body = "<html><body>Catalog</body></html>".toByteArray()
        try {
            server.createContext("/watches") { exchange ->
                exchange.use {
                    userAgent.set(it.requestHeaders.getFirst("User-Agent"))
                    accept.set(it.requestHeaders.getFirst("Accept"))
                    it.responseHeaders.set("Content-Type", contentType)
                    it.sendResponseHeaders(200, body.size.toLong())
                    it.responseBody.write(body)
                }
            }
            server.start()

            val uri = URI("http://127.0.0.1:${server.address.port}/watches")
            val document = HttpIngestionTransport().fetch(url = uri)

            assertEquals(
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36",
                userAgent.get(),
            )
            assertEquals(
                "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8",
                accept.get(),
            )
            assertEquals(200, document.status)
            assertEquals(contentType, document.contentType)
            assertArrayEquals(body, document.body)
        } finally {
            server.stop(0)
        }
    }
}
