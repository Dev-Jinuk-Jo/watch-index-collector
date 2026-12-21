package com.acme.watchindex.application.ingestion

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.file.Path
import java.time.Duration
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import tools.jackson.databind.ObjectMapper
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule

internal data class LegacyBody(
    val id: String,
    val version: Int,
    val body: ByteArray,
    val contentHash: String,
)

internal data class RemoteTask(
    val token: String,
    val url: String,
    val collectorKey: String,
    val collectorVersion: String,
    val config: Map<String, Any>,
    val stage: String,
    val fetch: Boolean,
    val parse: Boolean,
    val body: ByteArray? = null,
    val compression: BodyCompression? = null,
)

internal data class Completion(
    val token: String,
    val document: Map<String, Any?>?,
    val page: ExtractedPage?,
    val failure: String?,
)

internal class TaskExecutor(
    private val registry: CollectorRegistry,
    private val transport: IngestionTransport,
) {
    @Suppress("TooGenericExceptionCaught")
    fun execute(
        task: RemoteTask,
    ): Completion {
        var document: Map<String, Any?>? = null
        return try {
            val collector = registry.get(key = task.collectorKey)
            require(value = collector.definition.version == task.collectorVersion)
            val url = URI(task.url)
            collector.validate(url = url, config = task.config)
            val fetched = if (task.fetch) fetch(task = task, url = url) else null
            val failure = fetched?.let { IngestionPolicy.bodyFailure(body = it.body) }
            document = fetched?.wire(failure = failure)
            val page =
                if (task.parse && failure == null && fetched.isHtmlOrSaved()) {
                    val raw =
                        fetched?.body
                            ?: BodyCodec.decode(
                                stored = requireNotNull(value = task.body),
                                info = task.compression,
                            )
                    collector.extract(url = url, body = raw)
                } else null
            Completion(token = task.token, document = document, page = page, failure = null)
        } catch (error: Exception) {
            if (error is InterruptedException) throw error
            val code =
                when (error) {
                    is StoredBodyTooLarge -> "RESPONSE_TOO_LARGE"
                    is BrowserTransportException -> error.code.name
                    is java.net.http.HttpTimeoutException -> "REQUEST_TIMEOUT"
                    is java.io.IOException -> "IO_ERROR"
                    else -> "COLLECTOR_ERROR"
                }
            Completion(
                token = task.token,
                document = document,
                page = null,
                failure = "[$code] ${error.javaClass.simpleName}",
            )
        }
    }

    private fun fetch(
        task: RemoteTask,
        url: URI,
    ): FetchedDocument {
        require(
            value = task.stage != "EXTRACT_ONLY" && task.body == null && task.compression == null
        )
        return transport.fetch(url = url)
    }

    private fun FetchedDocument?.isHtmlOrSaved(): Boolean =
        this == null ||
            IngestionPolicy.htmlFailure(status = status, contentType = contentType) == null

    private fun FetchedDocument.wire(
        failure: IngestionBodyFailure?,
    ): Map<String, Any?> {
        val (compression, stored) = BodyCodec.encode(raw = body)
        return mapOf(
            "url" to url,
            "status" to status,
            "contentType" to contentType,
            "body" to stored,
            "compression" to compression,
            "bodyStatus" to (failure?.name ?: "OK"),
            "retryAfterSeconds" to retryAfterSeconds,
        )
    }
}

internal class WorkerApi(
    private val base: URI,
    private val mapper: ObjectMapper,
    private val revision: String,
) {
    private val client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()

    init {
        require(
            value =
                base.host != null &&
                    base.userInfo == null &&
                    base.rawQuery == null &&
                    base.fragment == null
        )
        val loopback =
            base.scheme == "http" && base.host in setOf("localhost", "127.0.0.1", "[::1]")
        require(value = base.scheme == "https" || loopback)
        require(value = revision.toLong() > 0)
    }

    private lateinit var registered: CollectorRegistry

    fun register(
        registry: CollectorRegistry,
    ) {
        registered = registry
        val entries =
            registry.definitions().map {
                val collector = registry.get(key = it.key)
                mapOf(
                    "definition" to it,
                    "detailCollectorKey" to
                        (collector as? DetailAddressCollector)?.detailCollectorKey,
                )
            }
        val response =
            post(
                path = "collectors/register",
                data = mapOf("revision" to revision, "entries" to entries),
            )
        check(
            value = response.headers().firstValue("X-Collector-Body-Encoding").orElse("") == "ZSTD"
        ) {
            "Backend does not support ZSTD ingestion"
        }
        check(value = response.statusCode() == NO_CONTENT) {
            "Registration failed HTTP ${response.statusCode()}"
        }
    }

    fun step(
        executor: TaskExecutor,
    ): Boolean {
        val response = post(path = "tasks/claim", data = emptyMap<String, String>())
        if (response.statusCode() in setOf(NO_CONTENT, REGISTRATION_REQUIRED)) {
            if (response.statusCode() == REGISTRATION_REQUIRED) register(registry = registered)
            return false
        }
        check(value = response.statusCode() == OK) {
            System.err.println("Claim failed HTTP ${response.statusCode()}")
            "Claim failed HTTP ${response.statusCode()}"
        }
        val task = mapper.readValue(response.body(), RemoteTask::class.java)
        System.out.println("Claimed ${task.stage} ${task.collectorKey} fetch=${task.fetch}")
        val result = executor.execute(task = task)
        deliver(result = result)
        return true
    }

    private fun deliver(
        result: Completion,
    ) {
        repeat(times = DELIVERY_ATTEMPTS) { attempt ->
            val status =
                try {
                    post(path = "tasks/complete", data = result).statusCode()
                } catch (_: java.io.IOException) {
                    SERVICE_UNAVAILABLE
                }
            if (status == NO_CONTENT || status == STALE_COMPLETION) return
            check(value = status >= SERVER_ERROR) { "Completion refused HTTP $status" }
            if (attempt + 1 < DELIVERY_ATTEMPTS)
                Thread.sleep(INITIAL_DELIVERY_BACKOFF_MILLIS shl attempt)
        }
        error(message = "Completion unavailable")
    }

    fun repack(
        limit: Int,
        secret: String,
    ) {
        require(value = limit in 1..10000 && secret.isNotBlank())
        repeat(times = limit) {
            val response =
                post(path = "storage/next", data = emptyMap<String, String>(), secret = secret)
            if (response.statusCode() == NO_CONTENT) return
            check(value = response.statusCode() == OK) {
                "Read failed HTTP ${response.statusCode()}"
            }
            val input = mapper.readValue(response.body(), LegacyBody::class.java)
            val (info, stored) = BodyCodec.encode(raw = input.body)
            check(value = info.contentHash == input.contentHash)
            check(
                value =
                    BodyCodec.decode(stored = stored, info = info).contentEquals(other = input.body)
            )
            val result =
                post(
                    path = "storage/replace",
                    secret = secret,
                    data =
                        mapOf(
                            "id" to input.id,
                            "version" to input.version,
                            "body" to stored,
                            "compression" to info,
                        ),
                )
            check(value = result.statusCode() == NO_CONTENT) {
                "Replace failed HTTP ${result.statusCode()}"
            }
            System.out.println("Repacked ${input.id} ${info.originalSize} -> ${info.storedSize}")
        }
    }

    private fun post(
        path: String,
        data: Any,
        secret: String? = null,
    ): HttpResponse<ByteArray> {
        val request =
            HttpRequest.newBuilder(base.resolve("/api/internal/ingestion/$path"))
                .apply { if (secret != null) header("X-Repack-Token", secret) }
                .header("X-Collector-Revision", revision)
                .header("X-Collector-Body-Encoding", "ZSTD")
                .header("Content-Type", "application/json")
                .timeout(if (path == "tasks/claim") CLAIM_TIMEOUT else REQUEST_TIMEOUT)
                .POST(HttpRequest.BodyPublishers.ofByteArray(mapper.writeValueAsBytes(data)))
                .build()
        return client.send(request, HttpResponse.BodyHandlers.ofByteArray())
    }
}

object WorkerMain {
    @JvmStatic
    fun main(
        args: Array<String>,
    ) {
        val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
        // Load the platform JNI library before accepting leases, including in the CI smoke test.
        val probe = "watch-index".toByteArray()
        val (info, frame) = BodyCodec.encode(raw = probe)
        check(value = BodyCodec.decode(stored = frame, info = info).contentEquals(other = probe))
        val registry = CollectorRegistry.standard(mapper = mapper)
        val env = System.getenv()
        val api =
            WorkerApi(
                base = URI(env.getValue(key = "WATCH_INGESTION_API_URL")),
                mapper = mapper,
                revision = env.getValue(key = "WATCH_COLLECTOR_REVISION"),
            )
        env["WATCH_COLLECTOR_REPACK_LIMIT"]?.let {
            api.repack(
                limit = it.toInt(),
                secret = env.getValue(key = "WATCH_INGESTION_REPACK_TOKEN"),
            )
            return
        }
        val browser =
            BrowserIngestionTransport(
                mapper = mapper,
                hosts = env["WATCH_INGESTION_BROWSER_HOSTS"].orEmpty(),
                command = env["WATCH_INGESTION_BROWSER_COMMAND"].orEmpty(),
                archiveRoot = Path.of(".run/ingestion-errors"),
            )
        val executor =
            TaskExecutor(registry = registry, transport = HttpIngestionTransport(browser = browser))
        val workers = (env["WATCH_COLLECTOR_WORKERS"] ?: MAX_WORKERS.toString()).toInt()
        require(value = workers in 1..MAX_WORKERS)
        api.register(registry = registry)
        val running = AtomicBoolean(true)
        val pool = Executors.newFixedThreadPool(workers)
        Runtime.getRuntime()
            .addShutdownHook(
                Thread {
                    running.set(false)
                    pool.shutdown()
                    pool.awaitTermination(SHUTDOWN_GRACE_SECONDS, TimeUnit.SECONDS)
                }
            )
        repeat(times = workers) {
            pool.execute { poll(api = api, executor = executor, running = running) }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun poll(
        api: WorkerApi,
        executor: TaskExecutor,
        running: AtomicBoolean,
    ) {
        while (running.get()) {
            try {
                if (!api.step(executor = executor)) Thread.sleep(IDLE_POLL_MILLIS)
            } catch (error: Exception) {
                if (error is InterruptedException) {
                    Thread.currentThread().interrupt()
                    break
                }
                System.err.println("Worker API failure: ${error.javaClass.simpleName}")
                Thread.sleep(FAILURE_POLL_MILLIS)
            }
        }
    }
}

// Cache lookup is part of claim. Leave time in the 120-second lease for fetch and delivery.
private val CLAIM_TIMEOUT = Duration.ofSeconds(80)
private val REQUEST_TIMEOUT = Duration.ofSeconds(15)
private const val REGISTRATION_REQUIRED = 428
private const val OK = 200
private const val NO_CONTENT = 204
private const val STALE_COMPLETION = 409
private const val SERVER_ERROR = 500
private const val SERVICE_UNAVAILABLE = 503
private const val DELIVERY_ATTEMPTS = 3
private const val INITIAL_DELIVERY_BACKOFF_MILLIS = 1_000L
private const val MAX_WORKERS = 4
private const val SHUTDOWN_GRACE_SECONDS = 90L
private const val IDLE_POLL_MILLIS = 5_000L
private const val FAILURE_POLL_MILLIS = 10_000L
