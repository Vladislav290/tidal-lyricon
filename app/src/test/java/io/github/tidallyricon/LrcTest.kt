package io.github.tidallyricon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcTest {

    @Test
    fun parsesCentisecondsMillisAndNoFraction() {
        val lines = LrcParser.parse(
            """
            [ti:Song]
            [ar:Artist]
            [00:01.50]one
            [00:02.123]two
            [00:03]three
            [01:04.5]four
            """.trimIndent()
        )
        assertEquals(listOf(1500L, 2123L, 3000L, 64500L), lines.map { it.timeMs })
        assertEquals(listOf("one", "two", "three", "four"), lines.map { it.text })
    }

    @Test
    fun expandsMultipleTimestampsAndSorts() {
        val lines = LrcParser.parse("[00:10.00][00:02.00]chorus\n[00:05.00]verse")
        assertEquals(listOf(2000L, 5000L, 10000L), lines.map { it.timeMs })
        assertEquals(listOf("chorus", "verse", "chorus"), lines.map { it.text })
    }

    @Test
    fun appliesOffsetTag() {
        val lines = LrcParser.parse("[offset:+500]\n[00:02.00]a\n[00:00.20]b")
        assertEquals(listOf(0L, 1500L), lines.map { it.timeMs })
    }

    @Test
    fun timedLinesEndAtNextTimestampAndSkipBlanks() {
        val parsed = LrcParser.parse("[00:01.00]a\n[00:03.00]\n[00:05.00]b")
        val timed = LrcParser.toTimedLines(parsed, durationMs = 10_000)
        assertEquals(listOf(TimedLine(1000, 3000, "a"), TimedLine(5000, 10_000, "b")), timed)
    }

    @Test
    fun lastLineCappedWhenDurationUnknown() {
        val timed = LrcParser.toTimedLines(LrcParser.parse("[00:01.00]a"), durationMs = 0)
        assertEquals(TimedLine(1000, 1000 + LrcParser.LAST_LINE_MAX_MS, "a"), timed.single())
    }

    @Test
    fun rejectsAnotherSongOfTheSameLength() {
        assertTrue(TrackText.sameSong("Halo", "Beyoncé", "Halo", "Beyonce", sameLength = true))
        assertFalse(TrackText.sameSong("Halo", "Beyoncé", "Irreplaceable", "Beyoncé", sameLength = true))
        // Same title by someone else is only trusted when the length agrees.
        assertFalse(TrackText.sameSong("Hello", "Adele", "Hello", "Lionel Richie", sameLength = false))
        assertTrue(TrackText.sameSong("Группа крови", "Кино", "Группа крови", "Kino", sameLength = true))
        assertTrue(TrackText.sameSong("Song (feat. X)", "A, B", "Song - 2011 Remaster", "A", sameLength = false))
        assertTrue(TrackText.sameSong("???", "A", "???", "A", sameLength = false))
    }

    @Test
    fun cleansTidalTitlesAndArtists() {
        assertEquals("Song", TrackText.cleanTitle("Song (feat. Someone)"))
        assertEquals("Song", TrackText.cleanTitle("Song - 2011 Remaster"))
        assertEquals("Song", TrackText.cleanTitle("Song (Remastered 2009)"))
        assertEquals("Song", TrackText.cleanTitle("Song feat. X"))
        assertEquals("Song (Live)", TrackText.cleanTitle("Song (Live)"))
        assertEquals("A", TrackText.primaryArtist("A, B & C"))
        assertEquals("A", TrackText.primaryArtist("A feat. B"))
        assertEquals("AC/DC", TrackText.primaryArtist("AC/DC"))
    }
}
