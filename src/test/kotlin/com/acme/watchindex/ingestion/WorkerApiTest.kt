package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.BodyCodec
import com.acme.watchindex.application.ingestion.CollectorRegistry
import com.acme.watchindex.application.ingestion.FetchedDocument
import com.acme.watchindex.application.ingestion.IngestionTransport
import com.acme.watchindex.application.ingestion.RemoteTask
import com.acme.watchindex.application.ingestion.TaskExecutor
import com.acme.watchindex.application.ingestion.WorkerApi
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

class WorkerApiTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val registry = CollectorRegistry.standard(mapper = mapper)

    @Test
    fun `register claim and complete preserve saved extraction and tolerate a stale lease without repeating fetch`() {
        val extractedTask =
            task(
                token = "saved",
                key = "mido.official.detail",
                url = "https://www.midowatches.com/en/multifort-tv-big-date-m0495261108100.html",
                stage = "EXTRACT_ONLY",
                body = fixture(name = "mido-detail.html"),
            )
        val fetchedTask =
            task(
                token = "fresh",
                key = "mido.official",
                url = "https://www.midowatches.com/en/watches/collections.html",
                stage = "LIST_DISCOVERY",
                body = null,
            )
        val (info, stored) = BodyCodec.encode(raw = requireNotNull(value = extractedTask.body))
        val fixture =
            ApiFixture(
                tasks = listOf(extractedTask.copy(body = stored, compression = info), fetchedTask)
            )
        val requestedUrls = mutableListOf<String>()
        val fetcher =
            object : IngestionTransport {
                override fun fetch(
                    url: URI,
                ): FetchedDocument {
                    requestedUrls.add(element = url.toString())
                    return FetchedDocument(
                        url = url.toString(),
                        status = 200,
                        contentType = "text/html",
                        body = fixture(name = "mido-list-latest.html"),
                    )
                }
            }
        val executor = TaskExecutor(registry = registry, transport = fetcher)

        fixture.use {
            fixture.api.register(registry = registry)
            assertTrue(fixture.api.step(executor = executor))
            assertTrue(requestedUrls.isEmpty())
            assertTrue(fixture.api.step(executor = executor))
            assertFalse(fixture.api.step(executor = executor))
        }

        val registration = fixture.registrations.single()
        val mido =
            registration.path("entries").single {
                it.path("definition").path("key").asString() == "mido.official"
            }
        assertEquals("mido.official.detail", mido.path("detailCollectorKey").asString())
        assertTrue(fixture.authorizations.all { it.isEmpty() })
        assertEquals(listOf(element = fetchedTask.url), requestedUrls)
        val (saved, fresh) = fixture.completions.toList()
        assertEquals("saved", saved.path("token").asString())
        assertTrue(saved.path("document").isNull)
        assertEquals(
            "SUCCEEDED",
            saved.path("page").path("payload").path("extractionStatus").asString(),
        )
        assertEquals("ZSTD", fresh.path("document").path("compression").path("encoding").asString())
        assertEquals("fresh", fresh.path("token").asString())
        assertEquals(fetchedTask.url, fresh.path("document").path("url").asString())
        assertEquals(24, fresh.path("page").path("details").size())
    }

    @Test
    fun `repack refuses remote backend before sending any request`() {
        val api = WorkerApi(base = URI("https://example.invalid"), mapper = mapper, revision = "1")
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            api.repack(limit = 1)
        }
    }

    @Test
    fun `repack only touches storage and round trips legacy bytes`() {
        val fixture = ApiFixture(tasks = emptyList())
        fixture.use { it.api.repack(limit = 1) }
        val stored = fixture.replacements.single()
        assertEquals("fixture-id", stored.path("id").asString())
        assertEquals(3, stored.path("version").asInt())
        assertEquals("ZSTD", stored.at("/compression/encoding").asString())
        assertEquals(
            "dff86034beb114daeb39e60d317c981b5bc34f85969b4cb1026461dda2522043",
            stored.at("/compression/contentHash").asString(),
        )
        assertTrue(fixture.registrations.isEmpty() && fixture.completions.isEmpty())
    }

    private fun task(
        token: String,
        key: String,
        url: String,
        stage: String,
        body: ByteArray?,
    ): RemoteTask =
        RemoteTask(
            token = token,
            url = url,
            collectorKey = key,
            collectorVersion = registry.get(key = key).definition.version,
            config = emptyMap(),
            stage = stage,
            fetch = body == null,
            parse = true,
            body = body,
        )

    private fun fixture(
        name: String,
    ): ByteArray =
        requireNotNull(value = javaClass.getResourceAsStream("/ingestion/stages/$name")).use {
            it.readBytes()
        }

    private inner class ApiFixture(tasks: List<RemoteTask>) : AutoCloseable {
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val replacements = ConcurrentLinkedQueue<JsonNode>()
        val registrations = ConcurrentLinkedQueue<JsonNode>()
        val completions = ConcurrentLinkedQueue<JsonNode>()
        val authorizations = ConcurrentLinkedQueue<String>()
        private val claimIndex = AtomicInteger()

        init {
            server.createContext("/api/internal/ingestion/collectors/register") { exchange ->
                exchange.use {
                    registrations.add(read(exchange = it))
                    it.responseHeaders.set("X-Collector-Body-Encoding", "ZSTD")
                    it.sendResponseHeaders(204, -1)
                }
            }
            server.createContext("/api/internal/ingestion/tasks/claim") { exchange ->
                exchange.use {
                    read(exchange = it)
                    val task = tasks.getOrNull(index = claimIndex.getAndIncrement())
                    if (task == null) {
                        it.sendResponseHeaders(204, -1)
                    } else {
                        val bytes = mapper.writeValueAsBytes(task)
                        it.responseHeaders.set("Content-Type", "application/json")
                        it.sendResponseHeaders(200, bytes.size.toLong())
                        it.responseBody.write(bytes)
                    }
                }
            }
            server.createContext("/api/internal/ingestion/tasks/complete") { exchange ->
                exchange.use {
                    val completion = read(exchange = it)
                    completions.add(completion)
                    it.sendResponseHeaders(
                        if (completion.path("token").asString() == "fresh") 409 else 204,
                        -1,
                    )
                }
            }
            server.createContext("/api/internal/ingestion/storage/next") { exchange ->
                exchange.use {
                    check(value = it.requestHeaders.getFirst("X-Repack-Token") == null)
                    val body =
                        mapper.writeValueAsBytes(
                            mapOf(
                                "id" to "fixture-id",
                                "version" to 3,
                                "body" to "<html>saved</html>".toByteArray(),
                                "contentHash" to
                                    "dff86034beb114daeb39e60d317c981b5bc34f85969b4cb1026461dda2522043",
                            )
                        )
                    it.sendResponseHeaders(200, body.size.toLong())
                    it.responseBody.write(body)
                }
            }
            server.createContext("/api/internal/ingestion/storage/replace") { exchange ->
                exchange.use {
                    check(value = it.requestHeaders.getFirst("X-Repack-Token") == null)
                    replacements.add(read(exchange = it))
                    it.sendResponseHeaders(204, -1)
                }
            }
            server.start()
        }

        val api =
            WorkerApi(
                base = URI("http://127.0.0.1:${server.address.port}"),
                mapper = mapper,
                revision = "1",
            )

        private fun read(
            exchange: HttpExchange,
        ): JsonNode {
            authorizations.add(exchange.requestHeaders.getFirst("Authorization").orEmpty())
            return mapper.readTree(exchange.requestBody.readAllBytes())
        }

        override fun close() {
            server.stop(0)
        }
    }
}
