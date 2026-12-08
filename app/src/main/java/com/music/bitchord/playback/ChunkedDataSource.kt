package com.music.bitchord.playback

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.innertube.PlayerClient
import com.music.bitchord.data.innertube.StreamResolver
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CancellationException
import java.util.concurrent.Callable
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fetches a `clen`-bearing stream as a pipelined, parallel sliding window of bounded ranges
 * (modeled after `ytm-rs/src/stream.rs`), rather than one sequential open-ended read.
 *
 *  - Opening block is [FIRST_BLOCK_BYTES] (64 KiB) so container headers & initial frames land in
 *    one fast burst to start playback immediately.
 *  - Subsequent blocks are [WORKER_BLOCK_BYTES] (256 KiB, capped by [PlayerClient.rangeBytesFor])
 *    fetched concurrently up to [LOOKAHEAD_BLOCKS] blocks ahead of the active read cursor so there
 *    are zero inter-chunk stalls.
 *  - Non-`clen` streams (addons, SMB, WebDAV, HLS) pass straight through unchanged.
 */
@UnstableApi
class ChunkedDataSource private constructor(
    private val upstreamFactory: DataSource.Factory?,
    private val singleUpstream: DataSource?,
    private val chunkBytes: Long,
) : DataSource {

    constructor(upstream: DataSource, chunkBytes: Long) : this(
        upstreamFactory = null,
        singleUpstream = upstream,
        chunkBytes = chunkBytes,
    )

    constructor(upstreamFactory: DataSource.Factory, chunkBytes: Long) : this(
        upstreamFactory = upstreamFactory,
        singleUpstream = null,
        chunkBytes = chunkBytes,
    )

    internal class BlockResult(
        val data: ByteArray,
        val length: Int,
        val error: IOException? = null,
    )

    private class ScheduledBlock(
        val start: Long,
        val requestedLength: Int,
        val future: Future<BlockResult>,
    )

    /**
     * Pure-JVM sliding-window parallel range scheduler shared by [ChunkedDataSource] and unit tests.
     */
    internal class ParallelRangeReader(
        private val openPosition: Long,
        private val endOffset: Long,
        private val firstBlockBytes: Long,
        private val workerBlockBytes: Long,
        private val lookaheadBlocks: Int = LOOKAHEAD_BLOCKS,
        private val fetcher: (start: Long, expectedLen: Int, isClosed: () -> Boolean) -> BlockResult,
    ) {
        var position: Long = openPosition
            private set
        var bytesRemaining: Long = (endOffset - openPosition).coerceAtLeast(0L)
            private set
        private var scheduledUntil: Long = openPosition
        private val queuedBlocks = ArrayDeque<ScheduledBlock>()
        private var activeBlock: BlockResult? = null
        private var activeOffset = 0
        private var emptyReads = 0

        @Volatile
        var closed: Boolean = false
            private set

        init {
            if (bytesRemaining > 0) scheduleAhead()
        }

        private fun scheduleAhead() {
            while (!closed && queuedBlocks.size < lookaheadBlocks && scheduledUntil < endOffset) {
                val isFirst = scheduledUntil == openPosition
                val blockLimit = if (isFirst) firstBlockBytes else workerBlockBytes
                val len = minOf(blockLimit, endOffset - scheduledUntil).toInt()
                if (len <= 0) break
                val blockStart = scheduledUntil
                scheduledUntil += len
                val future = workerPool.submit(Callable {
                    fetcher(blockStart, len) { closed || Thread.currentThread().isInterrupted }
                })
                queuedBlocks.addLast(ScheduledBlock(blockStart, len, future))
            }
        }

        fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (bytesRemaining == 0L || length == 0) return C.RESULT_END_OF_INPUT
            while (true) {
                val current = activeBlock
                if (current != null && activeOffset < current.length) {
                    val toCopy = minOf(
                        length.toLong(),
                        (current.length - activeOffset).toLong(),
                        bytesRemaining,
                    ).toInt()
                    System.arraycopy(current.data, activeOffset, buffer, offset, toCopy)
                    activeOffset += toCopy
                    position += toCopy
                    bytesRemaining -= toCopy
                    if (activeOffset >= current.length) {
                        activeBlock = null
                        scheduleAhead()
                    }
                    return toCopy
                }

                activeBlock = null
                activeOffset = 0
                if (queuedBlocks.isEmpty()) scheduleAhead()
                val next = queuedBlocks.removeFirstOrNull() ?: return C.RESULT_END_OF_INPUT
                scheduleAhead()

                val result = try {
                    next.future.get()
                } catch (e: ExecutionException) {
                    val cause = e.cause
                    throw (cause as? IOException ?: IOException(cause?.message ?: "Range worker failed", cause))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Interrupted waiting for range")
                } catch (_: CancellationException) {
                    throw InterruptedIOException("Range cancelled")
                }

                result.error?.let { throw it }

                if (result.length == 0) {
                    emptyReads++
                    if (emptyReads >= MAX_EMPTY_RANGES) return C.RESULT_END_OF_INPUT
                    cancelQueuedBlocks()
                    scheduledUntil = position
                    scheduleAhead()
                    continue
                }

                emptyReads = 0
                if (result.length < next.requestedLength) {
                    cancelQueuedBlocks()
                    scheduledUntil = next.start + result.length
                }
                activeBlock = result
                activeOffset = 0
                scheduleAhead()
            }
        }

        private fun cancelQueuedBlocks() {
            while (queuedBlocks.isNotEmpty()) {
                queuedBlocks.removeFirst().future.cancel(true)
            }
        }

        fun close() {
            closed = true
            cancelQueuedBlocks()
            activeBlock = null
            activeOffset = 0
            bytesRemaining = 0L
        }
    }

    private val listeners = CopyOnWriteArrayList<TransferListener>()
    private var baseSpec: DataSpec? = null
    private var passthrough = false
    private var passthroughUpstream: DataSource? = null
    private var parallelReader: ParallelRangeReader? = null

    private var position = 0L
    private var bytesRemaining = 0L

    // Legacy single-upstream sequential fallback fields (when constructed without a Factory).
    private var chunkRemaining = 0L
    private var chunkOpen = false
    private var rangeBytes = chunkBytes

    @Volatile
    private var resolvedUri: Uri? = null

    @Volatile
    private var lastHeaders: Map<String, List<String>> = emptyMap()

    override fun addTransferListener(transferListener: TransferListener) {
        listeners.addIfAbsent(transferListener)
        singleUpstream?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        baseSpec = dataSpec
        position = dataSpec.position
        resolvedUri = null
        lastHeaders = emptyMap()
        parallelReader?.close()
        parallelReader = null

        val total = dataSpec.uri.getQueryParameter("clen")?.toLongOrNull()
        if (total == null) {
            passthrough = true
            val ds = singleUpstream ?: createUpstreamWithListeners()
            passthroughUpstream = ds
            chunkOpen = true
            try {
                return ds.open(dataSpec)
            } catch (e: Exception) {
                if (e !is InterruptedIOException) {
                    val who = dataSpec.uri.host ?: dataSpec.uri.toString().take(120)
                    TrackLog.w(TAG, "$who refused the stream: ${e.message}")
                    report(dataSpec, e)
                }
                throw e
            }
        }

        passthrough = false
        val endOffset = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            total
        } else {
            minOf(total, position + dataSpec.length)
        }
        bytesRemaining = (endOffset - position).coerceAtLeast(0L)
        val clientCap = minOf(chunkBytes, PlayerClient.rangeBytesFor(dataSpec.uri.toString()))

        if (upstreamFactory == null) {
            rangeBytes = clientCap
            if (bytesRemaining > 0) openSequentialChunk()
            return bytesRemaining
        }

        val firstBytes = minOf(FIRST_BLOCK_BYTES, clientCap).coerceAtLeast(1L)
        val workerBytes = minOf(WORKER_BLOCK_BYTES, clientCap).coerceAtLeast(1L)
        parallelReader = ParallelRangeReader(
            openPosition = position,
            endOffset = endOffset,
            firstBlockBytes = firstBytes,
            workerBlockBytes = workerBytes,
        ) { blockStart, expectedLen, isClosed ->
            fetchBlock(dataSpec, blockStart, expectedLen, isClosed)
        }
        return bytesRemaining
    }

    private fun createUpstreamWithListeners(): DataSource =
        requireNotNull(upstreamFactory).createDataSource().also { ds ->
            listeners.forEach { ds.addTransferListener(it) }
        }

    private fun fetchBlock(
        templateSpec: DataSpec,
        blockStart: Long,
        expectedLen: Int,
        isClosed: () -> Boolean,
    ): BlockResult {
        if (isClosed()) {
            return BlockResult(EMPTY_BYTES, 0, InterruptedIOException("Stream closed"))
        }
        val rangeSpec = templateSpec.buildUpon()
            .setPosition(blockStart)
            .setLength(expectedLen.toLong())
            .build()
        val ds = createUpstreamWithListeners()
        return try {
            ds.open(rangeSpec)
            ds.uri?.let { if (resolvedUri == null) resolvedUri = it }
            val headers = ds.responseHeaders
            if (headers.isNotEmpty() && lastHeaders.isEmpty()) lastHeaders = headers

            val out = ByteArray(expectedLen)
            var totalRead = 0
            while (totalRead < expectedLen) {
                if (isClosed()) {
                    return BlockResult(EMPTY_BYTES, 0, InterruptedIOException("Stream closed"))
                }
                val read = ds.read(out, totalRead, expectedLen - totalRead)
                if (read == C.RESULT_END_OF_INPUT) break
                totalRead += read
            }
            BlockResult(out, totalRead)
        } catch (e: Exception) {
            if (!isClosed() && e !is InterruptedIOException) {
                TrackLog.w(
                    TAG,
                    "range $blockStart-${blockStart + expectedLen - 1} refused for " +
                        "${templateSpec.uri.getQueryParameter("c")}: ${e.message}",
                )
                report(rangeSpec, e)
            }
            val io = e as? IOException ?: IOException(e.message ?: "Range fetch failed", e)
            BlockResult(EMPTY_BYTES, 0, io)
        } finally {
            runCatching { ds.close() }
        }
    }

    private fun openSequentialChunk() {
        val ds = requireNotNull(singleUpstream)
        val length = minOf(rangeBytes, bytesRemaining)
        val spec = requireNotNull(baseSpec).buildUpon()
            .setPosition(position)
            .setLength(length)
            .build()
        try {
            ds.open(spec)
        } catch (e: Exception) {
            if (e !is InterruptedIOException) {
                TrackLog.w(
                    TAG,
                    "range $position-${position + length - 1} refused for " +
                        "${spec.uri.getQueryParameter("c")}: ${e.message}",
                )
                report(spec, e)
            }
            throw e
        }
        chunkRemaining = length
        chunkOpen = true
    }

    private fun report(spec: DataSpec, e: Exception) {
        if (e is HttpDataSource.InvalidResponseCodeException) {
            StreamResolver.onPlaybackRefused(spec.uri.toString(), e.responseCode)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (passthrough) return requireNotNull(passthroughUpstream).read(buffer, offset, length)
        if (bytesRemaining == 0L || length == 0) return C.RESULT_END_OF_INPUT
        val reader = parallelReader
        if (reader != null) {
            val read = reader.read(buffer, offset, length)
            if (read > 0) {
                position = reader.position
                bytesRemaining = reader.bytesRemaining
            }
            return read
        }
        return readSequential(buffer, offset, length)
    }

    private fun readSequential(buffer: ByteArray, offset: Int, length: Int): Int {
        val ds = requireNotNull(singleUpstream)
        repeat(MAX_EMPTY_RANGES) {
            if (chunkRemaining == 0L) {
                closeSequentialChunk()
                openSequentialChunk()
            }
            val read = ds.read(buffer, offset, minOf(length.toLong(), chunkRemaining).toInt())
            if (read != C.RESULT_END_OF_INPUT) {
                position += read
                chunkRemaining -= read
                bytesRemaining -= read
                return read
            }
            chunkRemaining = 0L
        }
        return C.RESULT_END_OF_INPUT
    }

    private fun closeSequentialChunk() {
        if (chunkOpen) {
            (passthroughUpstream ?: singleUpstream)?.close()
            chunkOpen = false
        }
    }

    override fun getUri(): Uri? =
        if (passthrough) passthroughUpstream?.uri ?: baseSpec?.uri
        else resolvedUri ?: singleUpstream?.uri ?: baseSpec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        if (passthrough) passthroughUpstream?.responseHeaders ?: emptyMap()
        else if (lastHeaders.isNotEmpty()) lastHeaders else singleUpstream?.responseHeaders ?: emptyMap()

    override fun close() {
        parallelReader?.close()
        parallelReader = null
        if (passthrough) {
            if (chunkOpen) {
                runCatching { passthroughUpstream?.close() }
                chunkOpen = false
            }
            passthroughUpstream = null
        } else {
            closeSequentialChunk()
        }
        baseSpec = null
        bytesRemaining = 0L
        chunkRemaining = 0L
    }

    internal companion object {
        const val TAG = "Musify"
        const val MAX_EMPTY_RANGES = 3
        const val FIRST_BLOCK_BYTES = 64L * 1024
        const val WORKER_BLOCK_BYTES = 256L * 1024
        const val LOOKAHEAD_BLOCKS = 3
        val EMPTY_BYTES = ByteArray(0)
        val workerIds = AtomicInteger(1)
        val workerPool = Executors.newCachedThreadPool { r ->
            Thread(r, "chunk-range-${workerIds.getAndIncrement()}").apply { isDaemon = true }
        }
    }

    /** Wraps [upstream]'s sources so everything opened through it uses parallel ranged blocks. */
    class Factory(
        private val upstream: DataSource.Factory,
        private val chunkBytes: Long,
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            ChunkedDataSource(upstream, chunkBytes)
    }
}
