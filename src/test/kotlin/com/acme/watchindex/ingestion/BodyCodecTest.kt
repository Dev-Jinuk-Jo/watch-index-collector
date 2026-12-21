package com.acme.watchindex.ingestion

import com.acme.watchindex.application.ingestion.BodyCodec
import com.acme.watchindex.application.ingestion.StoredBodyTooLarge
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class BodyCodecTest {
    @Test
    fun `preserves exact bytes including empty and large responses`() {
        listOf(
                byteArrayOf(),
                "한글".toByteArray(),
                ByteArray(size = 16 * 1024 * 1024) { it.toByte() },
            )
            .forEach {
                val (info, stored) = BodyCodec.encode(raw = it)
                assertArrayEquals(it, BodyCodec.decode(stored = stored, info = info))
            }
    }

    @Test
    fun `rejects corrupt data invalid metadata and oversized documents`() {
        val (info, stored) = BodyCodec.encode(raw = "body".toByteArray())
        listOf(
                info.copy(originalSize = 0),
                info.copy(encoding = "GZIP"),
                info.copy(contentHash = "wrong"),
            )
            .forEach {
                assertThrows(IllegalArgumentException::class.java) {
                    BodyCodec.decode(stored = stored, info = it)
                }
            }
        stored[0] = 0
        assertThrows(IllegalArgumentException::class.java) {
            BodyCodec.decode(stored = stored, info = info)
        }
        assertThrows(StoredBodyTooLarge::class.java) {
            BodyCodec.encode(raw = Random(seed = 17).nextBytes(size = 5 * 1024 * 1024))
        }
        assertThrows(StoredBodyTooLarge::class.java) {
            BodyCodec.encode(raw = ByteArray(size = 16 * 1024 * 1024 + 1))
        }
    }
}
