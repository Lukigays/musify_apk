package com.music.bitchord.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SungLyricsTest {

    @Test
    fun `fillers and punctuation are stripped from sung line`() {
        assertEquals(
            "I can't stop the feeling",
            SungLyrics.searchPhrase("La la la, I can't stop the feeling! Oh oh oh"),
        )
    }

    @Test
    fun `pure humming line produces no query`() {
        assertEquals("", SungLyrics.normalize("mmm hmm laaa da da ooh"))
        assertNull(SungLyrics.searchPhrase("La la la, mmm, ooh ooh"))
    }

    @Test
    fun `drawn out fillers detected while real words remain`() {
        assertTrue(SungLyrics.isFiller("laaa"))
        assertTrue(SungLyrics.isFiller("Oooh"))
        assertTrue(SungLyrics.isFiller("mmmm"))
        assertFalse(SungLyrics.isFiller("love"))
        assertFalse(SungLyrics.isFiller("laundry"))
        assertFalse(SungLyrics.isFiller("I"))
        assertFalse(SungLyrics.isFiller("hey"))
    }
}
