package com.music.bitchord.data.lyrics

import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class LyricsDiskCacheTest {

    private lateinit var tempDir: java.io.File

    @BeforeTest
    fun setUp() {
        tempDir = Files.createTempDirectory("lyrics-disk-cache-test").toFile()
        LyricsDiskCache.cacheDir = tempDir
    }

    @AfterTest
    fun tearDown() {
        LyricsDiskCache.cacheDir = null
        tempDir.deleteRecursively()
    }

    @Test
    fun `round-trips syllable-synced and background lines across gzip disk cache`() {
        val sequence = listOf(LyricsSource.LRC_RED, LyricsSource.LRCLIB)
        val expected = LyricsRepository.Result(
            source = LyricsSource.LRC_RED,
            lines = listOf(
                LyricLine(
                    timeMs = 1_000L,
                    text = "enough",
                    words = listOf(
                        LyricWord(
                            startMs = 1_000L,
                            endMs = 1_600L,
                            text = "enough",
                            syllables = listOf(
                                LyricSyllable(1_000L, 1_150L, 0, 1),
                                LyricSyllable(1_150L, 1_600L, 1, 6),
                            ),
                        ),
                    ),
                    background = LyricLine(
                        timeMs = 1_400L,
                        text = "(ooh)",
                        alignment = LyricAlignment.End,
                    ),
                ),
            ),
        )

        LyricsDiskCache.put(
            videoId = "vid-1",
            title = "Song",
            artist = "Artist",
            durationSeconds = 180L,
            sequence = sequence,
            prioritizeSyllableSync = true,
            result = expected,
        )

        val restored = LyricsDiskCache.get(
            videoId = "vid-1",
            title = "Song",
            artist = "Artist",
            durationSeconds = 181L,
            sequence = sequence,
            prioritizeSyllableSync = true,
        )
        assertNotNull(restored)
        assertEquals(LyricsSource.LRC_RED, restored.source)
        assertEquals(1, restored.lines.size)
        assertEquals(2, restored.lines[0].words[0].syllables.size)
        assertEquals("(ooh)", restored.lines[0].background?.text)
        assertEquals(LyricAlignment.End, restored.lines[0].background?.alignment)

        // Disabled source in Settings must not be returned from cache.
        val filteredOut = LyricsDiskCache.get(
            videoId = "vid-1",
            title = "Song",
            artist = "Artist",
            durationSeconds = 180L,
            sequence = listOf(LyricsSource.LRCLIB),
            prioritizeSyllableSync = true,
        )
        assertNull(filteredOut)
    }
}
