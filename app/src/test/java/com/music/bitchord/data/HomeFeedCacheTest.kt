package com.music.bitchord.data

import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import java.io.File
import kotlin.io.path.createTempDirectory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class HomeFeedCacheTest {

    private fun sampleShelves() = listOf(
        HomeShelf(
            title = "Quick picks",
            subtitle = "From your library",
            layout = ShelfLayout.LIST,
            items = listOf(
                ShelfItem(
                    title = "Midnight City",
                    subtitle = "M83",
                    thumbnailUrl = "https://example.com/1.jpg",
                    videoId = "dX3k_QDnzHE",
                    browseId = null,
                    isVideo = false,
                ),
            ),
        ),
        HomeShelf(
            title = "Albums for you",
            layout = ShelfLayout.CARDS,
            items = listOf(
                ShelfItem(
                    title = "Hurry Up, We're Dreaming",
                    subtitle = "M83",
                    thumbnailUrl = "https://example.com/2.jpg",
                    videoId = null,
                    browseId = "MPREb_123",
                ),
            ),
        ),
    )

    @Test
    fun `round-trips home shelves for matching listener and rejects other listener`() {
        val dir = createTempDirectory("home-cache-test").toFile()
        try {
            val file = File(dir, "home_feed_cache.json")
            HomeFeedCache.write(
                file = file,
                listener = "acc1:prof1",
                shelves = sampleShelves(),
                continuation = "cont_tok",
                nowMs = 10_000L,
            )

            val hit = HomeFeedCache.read(file, listener = "acc1:prof1", nowMs = 20_000L)
            assertNotNull(hit)
            assertEquals("cont_tok", hit!!.continuation)
            assertEquals(2, hit.shelves.size)
            assertEquals("Quick picks", hit.shelves[0].title)
            assertEquals(ShelfLayout.LIST, hit.shelves[0].layout)
            assertEquals("MPREb_123", hit.shelves[1].items[0].browseId)

            assertNull(HomeFeedCache.read(file, listener = "acc2:prof1", nowMs = 20_000L))
            assertNull(HomeFeedCache.read(file, listener = null, nowMs = 20_000L))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `expires stale snapshot older than max age`() {
        val dir = createTempDirectory("home-cache-ttl-test").toFile()
        try {
            val file = File(dir, "home_feed_cache.json")
            HomeFeedCache.write(
                file = file,
                listener = null,
                shelves = sampleShelves(),
                continuation = null,
                nowMs = 1_000L,
            )

            assertNotNull(HomeFeedCache.read(file, listener = null, nowMs = 1_000L + 60_000L))
            assertNull(HomeFeedCache.read(file, listener = null, nowMs = 1_000L + 25L * 60 * 60 * 1000))
        } finally {
            dir.deleteRecursively()
        }
    }
}
