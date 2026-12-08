package com.music.bitchord.data

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class YtMusicRepositoryCacheTest {

    private val defaultClock = MonotonicClock.nowMs

    @AfterTest
    fun restoreClock() {
        MonotonicClock.nowMs = defaultClock
    }

    @Test
    fun `ttl cache returns fresh value before expiration and evicts after`() {
        var now = 1_000L
        MonotonicClock.nowMs = { now }
        val cache = YtMusicRepository.TtlLruCache<String>(maxEntries = 4, ttlMs = 5_000L)

        cache.put("a", "alpha")
        assertEquals("alpha", cache.get("a"))

        now = 6_000L
        assertEquals("alpha", cache.get("a"))

        now = 6_001L
        assertNull(cache.get("a"))
    }

    @Test
    fun `lru cache evicts least recently accessed key when full`() {
        var now = 100L
        MonotonicClock.nowMs = { now }
        val cache = YtMusicRepository.TtlLruCache<Int>(maxEntries = 2, ttlMs = 60_000L)

        cache.put("k1", 1)
        cache.put("k2", 2)
        // Touch k1 so k2 becomes the eldest entry.
        assertEquals(1, cache.get("k1"))
        cache.put("k3", 3)

        assertEquals(1, cache.get("k1"))
        assertNull(cache.get("k2"))
        assertEquals(3, cache.get("k3"))
    }

    @Test
    fun `invalidateWhere removes only matching keys`() {
        val cache = YtMusicRepository.TtlLruCache<String>(maxEntries = 8, ttlMs = 60_000L)
        cache.put("0:en:US:PL1", "one")
        cache.put("0:en:US:PL2", "two")
        cache.invalidateWhere { it.endsWith(":PL1") }

        assertNull(cache.get("0:en:US:PL1"))
        assertEquals("two", cache.get("0:en:US:PL2"))
    }
}
