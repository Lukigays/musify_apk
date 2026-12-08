package com.music.bitchord.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class ChunkedDataSourceParallelTest {

    @Test
    fun `reads full payload with 64k first block and concurrent 256k blocks`() {
        val total = 1_000_000 // ~1 MB
        val payload = ByteArray(total) { i -> ((i * 31 + 7) and 0xFF).toByte() }

        val firstBlockLen = AtomicInteger(-1)
        val inFlight = AtomicInteger(0)
        val peakConcurrency = AtomicInteger(0)
        val secondWaveGate = CountDownLatch(2)

        val reader = ChunkedDataSource.ParallelRangeReader(
            openPosition = 0L,
            endOffset = total.toLong(),
            firstBlockBytes = 64L * 1024,
            workerBlockBytes = 256L * 1024,
            lookaheadBlocks = 3,
        ) { start, expectedLen, _ ->
            if (start == 0L) firstBlockLen.set(expectedLen)
            val active = inFlight.incrementAndGet()
            peakConcurrency.updateAndGet { prev -> maxOf(prev, active) }
            if (start > 0L) {
                secondWaveGate.countDown()
                secondWaveGate.await(2, TimeUnit.SECONDS)
            }
            try {
                val slice = payload.copyOfRange(start.toInt(), start.toInt() + expectedLen)
                ChunkedDataSource.BlockResult(slice, slice.size)
            } finally {
                inFlight.decrementAndGet()
            }
        }

        val out = ByteArray(total)
        var offset = 0
        while (offset < total) {
            val read = reader.read(out, offset, 8_192)
            if (read == C.RESULT_END_OF_INPUT) break
            offset += read
        }
        reader.close()

        assertEquals(64 * 1024, firstBlockLen.get())
        assertEquals(total, offset)
        assertTrue("Expected concurrent range workers >= 2, got ${peakConcurrency.get()}", peakConcurrency.get() >= 2)
        assertArrayEquals(payload, out)
    }

    @Test
    fun `handles short upstream range without losing or duplicating bytes`() {
        val total = 500_000
        val payload = ByteArray(total) { i -> (i and 0x7F).toByte() }
        val reader = ChunkedDataSource.ParallelRangeReader(
            openPosition = 0L,
            endOffset = total.toLong(),
            firstBlockBytes = 64L * 1024,
            workerBlockBytes = 256L * 1024,
            lookaheadBlocks = 3,
        ) { start, expectedLen, _ ->
            // Simulate a server returning at most 100 KB per range.
            val actualLen = minOf(expectedLen, 100_000)
            val slice = payload.copyOfRange(start.toInt(), start.toInt() + actualLen)
            ChunkedDataSource.BlockResult(slice, slice.size)
        }

        val out = ByteArray(total)
        var offset = 0
        while (offset < total) {
            val read = reader.read(out, offset, 16_384)
            if (read == C.RESULT_END_OF_INPUT) break
            offset += read
        }
        reader.close()

        assertEquals(total, offset)
        assertArrayEquals(payload, out)
    }

    @Test(expected = IOException::class)
    fun `propagates worker error on read`() {
        val reader = ChunkedDataSource.ParallelRangeReader(
            openPosition = 0L,
            endOffset = 100_000L,
            firstBlockBytes = 64L * 1024,
            workerBlockBytes = 256L * 1024,
            lookaheadBlocks = 3,
        ) { _, _, _ ->
            ChunkedDataSource.BlockResult(ByteArray(0), 0, IOException("HTTP 403"))
        }
        try {
            reader.read(ByteArray(1024), 0, 1024)
        } finally {
            reader.close()
        }
    }
}
