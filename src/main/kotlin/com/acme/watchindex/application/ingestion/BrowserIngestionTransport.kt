package com.acme.watchindex.application.ingestion

import java.io.IOException
import java.io.OutputStream
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.util.Comparator
import java.util.Locale
import java.util.concurrent.TimeUnit
import org.slf4j.LoggerFactory
import tools.jackson.core.JacksonException
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper

internal enum class BrowserTransportError {
    REQUEST_TIMEOUT,
    RESPONSE_TOO_LARGE,
    HTTP2_STREAM_RESET,
    IO_ERROR,
}

internal class BrowserTransportException(val code: BrowserTransportError) : IOException(code.name)

internal class BrowserIngestionTransport(
    private val mapper: ObjectMapper,
    hosts: String,
    command: String,
    private val archiveRoot: Path,
) {
    private val selectedHosts =
        hosts
            .split(',')
            .map { it.trim().lowercase(locale = Locale.ROOT) }
            .filter { it.isNotEmpty() }
            .toSet()
            .also { configured ->
                require(value = configured.all { URI("https://$it").host == it }) {
                    "브라우저 수집 호스트는 정확한 호스트 이름이어야 합니다."
                }
            }

    private val executable =
        command
            .trim()
            .takeIf { selectedHosts.isNotEmpty() }
            ?.let {
                require(value = it.isNotEmpty()) { "브라우저 수집 실행 파일을 지정해야 합니다." }
                Path.of(it).toAbsolutePath().normalize().also { path ->
                    require(value = Files.isRegularFile(path) && Files.isExecutable(path)) {
                        "브라우저 수집 실행 파일을 실행할 수 없습니다."
                    }
                }
            }

    fun fetchIfSelected(
        url: URI,
    ): FetchedDocument? =
        executable
            ?.takeIf { url.host?.lowercase(locale = Locale.ROOT) in selectedHosts }
            ?.let {
                require(
                    value = url.scheme == "https" && url.userInfo == null && url.fragment == null
                )
                fetch(url = url, executable = it)
            }

    private fun fetch(
        url: URI,
        executable: Path,
    ): FetchedDocument {
        val directory = Files.createTempDirectory(Files.createDirectories(archiveRoot), "request-")
        var archiveReason: String? = "INTERRUPTED"
        try {
            writeRequestMetadata(url = url, directory = directory)
            val responseDirectory = Files.createDirectory(directory.resolve("response"))
            val exitCode =
                runHelper(
                    url = url,
                    executable = executable,
                    directory = directory,
                    responseDirectory = responseDirectory,
                )
            val document =
                readResponse(url = url, directory = responseDirectory, exitCode = exitCode)
            archiveReason =
                when {
                    IngestionPolicy.htmlFailure(
                        status = document.status,
                        contentType = document.contentType,
                    ) != null -> "HTTP_${document.status}"
                    else -> IngestionPolicy.bodyFailure(body = document.body)?.name
                }
            return document
        } catch (error: BrowserTransportException) {
            archiveReason = error.code.name
            recordFailure(directory = directory, code = error.code)
            throw error
        } catch (_: JacksonException) {
            archiveReason = BrowserTransportError.IO_ERROR.name
            failIo(directory = directory)
        } catch (_: IOException) {
            archiveReason = BrowserTransportError.IO_ERROR.name
            failIo(directory = directory)
        } finally {
            if (archiveReason == null) cleanup(directory = directory)
            else logger.warn("브라우저 수집 증거 보존 {} {}", archiveReason, directory.toAbsolutePath())
        }
    }

    private fun failIo(
        directory: Path,
    ): Nothing {
        recordFailure(directory = directory, code = BrowserTransportError.IO_ERROR)
        throw BrowserTransportException(code = BrowserTransportError.IO_ERROR)
    }

    private fun writeRequestMetadata(
        url: URI,
        directory: Path,
    ) {
        val metadata =
            mapOf(
                "url" to url.toASCIIString(),
                "startedAt" to Instant.now().toString(),
                "backend" to "go-browser-helper",
            )
        Files.write(directory.resolve("request.json"), mapper.writeValueAsBytes(metadata))
    }

    private fun runHelper(
        url: URI,
        executable: Path,
        directory: Path,
        responseDirectory: Path,
    ): Int {
        val process =
            ProcessBuilder(
                    executable.toString(),
                    "--url",
                    url.toASCIIString(),
                    "--output-dir",
                    responseDirectory.toAbsolutePath().toString(),
                )
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start()
        val stderr = Thread.startVirtualThread {
            runCatching {
                process.errorStream.use { stream ->
                    Files.write(
                        directory.resolve("stderr.log"),
                        stream.readNBytes(MAX_STDERR_BYTES),
                    )
                    stream.transferTo(OutputStream.nullOutputStream())
                }
            }
        }
        try {
            process.outputStream.close()
            if (!process.waitFor(PROCESS_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
                throw BrowserTransportException(code = BrowserTransportError.REQUEST_TIMEOUT)
            }
            stderr.join(Duration.ofSeconds(1))
            return process.exitValue()
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun readResponse(
        url: URI,
        directory: Path,
        exitCode: Int,
    ): FetchedDocument {
        val metadata =
            mapper.readTree(
                readBounded(file = directory.resolve("response.json"), limit = MAX_METADATA_BYTES)
            )
        val error = metadata.path("error")
        logger.info(
            "ingestion_transport host={} backend=chrome_tls status={} elapsed_ms={} peak_rss_bytes={}",
            url.host,
            metadata.path("status").asInt(),
            metadata.path("elapsedMs").asLong(),
            metadata.path("peakRssBytes").asLong(),
        )
        if (exitCode != 0 || !error.isMissingNode && !error.isNull) {
            throw BrowserTransportException(code = helperError(error = error))
        }
        val status = metadata.path("status").asInt()
        val finalUrl = text(metadata = metadata, field = "url")
        if (status !in MIN_HTTP_STATUS..MAX_HTTP_STATUS || finalUrl != url.toASCIIString()) {
            throw BrowserTransportException(code = BrowserTransportError.IO_ERROR)
        }
        return FetchedDocument(
            url = url.toString(),
            status = status,
            contentType = text(metadata = metadata, field = "contentType"),
            body =
                readBounded(
                    file = directory.resolve("body.bin"),
                    limit = HttpIngestionTransport.MAX_BYTES,
                ),
            retryAfterSeconds =
                retryAfterSeconds(value = text(metadata = metadata, field = "retryAfter")),
        )
    }

    private fun text(
        metadata: JsonNode,
        field: String,
    ): String? = metadata.path(field).takeIf { it.isString }?.asString()?.takeIf { it.isNotBlank() }

    private fun helperError(
        error: JsonNode,
    ): BrowserTransportError =
        when (text(metadata = error, field = "code")) {
            "TIMEOUT" -> BrowserTransportError.REQUEST_TIMEOUT
            "BODY_TOO_LARGE" -> BrowserTransportError.RESPONSE_TOO_LARGE
            "HTTP2_STREAM_RESET" -> BrowserTransportError.HTTP2_STREAM_RESET
            else -> BrowserTransportError.IO_ERROR
        }

    private fun readBounded(
        file: Path,
        limit: Int,
    ): ByteArray =
        Files.newInputStream(file).use { stream ->
            val bytes = stream.readNBytes(limit + 1)
            if (bytes.size > limit) {
                throw BrowserTransportException(code = BrowserTransportError.RESPONSE_TOO_LARGE)
            }
            bytes
        }

    private fun recordFailure(
        directory: Path,
        code: BrowserTransportError,
    ) {
        runCatching { Files.writeString(directory.resolve("adapter-error.txt"), code.name) }
            .onFailure { logger.warn("브라우저 수집 실패 코드를 파일에 저장하지 못했습니다.") }
    }

    private fun cleanup(
        directory: Path,
    ) {
        runCatching {
            Files.walk(directory).use { paths ->
                paths.sorted(Comparator.reverseOrder()).forEach(Files::delete)
            }
        }
            .onFailure { logger.warn("브라우저 수집 임시 파일을 삭제하지 못했습니다.") }
    }

    private companion object {
        val logger = LoggerFactory.getLogger(BrowserIngestionTransport::class.java)
        const val PROCESS_TIMEOUT_SECONDS = 25L
        const val MIN_HTTP_STATUS = 100
        const val MAX_HTTP_STATUS = 599
        const val MAX_METADATA_BYTES = 64 * 1024
        const val MAX_STDERR_BYTES = 16 * 1024
    }
}
