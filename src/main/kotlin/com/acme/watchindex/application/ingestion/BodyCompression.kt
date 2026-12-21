package com.acme.watchindex.application.ingestion

import com.github.luben.zstd.Zstd
import com.github.luben.zstd.ZstdCompressCtx
import java.security.MessageDigest
import java.util.HexFormat

internal data class BodyCompression(
    val encoding: String,
    val originalSize: Int,
    val storedSize: Int,
    val contentHash: String,
    val storedHash: String,
)

internal class StoredBodyTooLarge : RuntimeException()

internal object BodyCodec {
    private const val LEVEL = 3
    private const val STORED_LIMIT = 4 * 1024 * 1024
    private const val CHECKSUM_FLAG = 4

    fun encode(
        raw: ByteArray,
    ): Pair<BodyCompression, ByteArray> {
        if (raw.size > HttpIngestionTransport.MAX_BYTES) throw StoredBodyTooLarge()
        val stored =
            ZstdCompressCtx().use {
                it.setLevel(LEVEL).setChecksum(true).setContentSize(true).compress(raw)
            }
        if (stored.size > STORED_LIMIT) throw StoredBodyTooLarge()
        val info =
            BodyCompression(
                encoding = "ZSTD",
                originalSize = raw.size,
                storedSize = stored.size,
                contentHash = sha256(bytes = raw),
                storedHash = sha256(bytes = stored),
            )
        return info to stored
    }

    fun decode(
        stored: ByteArray,
        info: BodyCompression?,
    ): ByteArray {
        if (info == null) {
            require(value = stored.size <= 2 * 1024 * 1024)
            return stored
        }
        require(
            value =
                info.encoding == "ZSTD" && info.originalSize in 0..HttpIngestionTransport.MAX_BYTES
        )
        require(value = stored.size in 13..STORED_LIMIT && stored.size == info.storedSize)
        require(value = sha256(bytes = stored) == info.storedHash)
        require(value = stored[4].toInt() and CHECKSUM_FLAG != 0)
        require(value = Zstd.getFrameContentSize(stored) == info.originalSize.toLong())
        require(value = Zstd.findFrameCompressedSize(stored) == stored.size.toLong())
        val raw = Zstd.decompress(stored, info.originalSize)
        require(value = raw.size == info.originalSize && sha256(bytes = raw) == info.contentHash)
        return raw
    }

    private fun sha256(
        bytes: ByteArray,
    ): String = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
}
