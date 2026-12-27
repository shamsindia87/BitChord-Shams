package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LyricsMatcherTest {

    private fun candidate(
        title: String,
        artist: String,
        durationSeconds: Double? = 200.0,
        album: String? = null,
    ) = LyricsMatcher.Candidate(title, artist, album, durationSeconds)

    @Test
    fun `normalization strips accents punctuation and case`() {
        assertEquals("beyonce deja vu", LyricsMatcher.normalize("Beyoncé — Déjà Vu!"))
        assertEquals("dont stop", LyricsMatcher.normalize("Don't Stop"))
        assertEquals("sigur ros", LyricsMatcher.normalize("Sigur Rós"))
        assertEquals("aeon flux", LyricsMatcher.normalize("Æon Flux"))
    }

    @Test
    fun `similarity is one for the same name written differently`() {
        assertEquals(1.0, LyricsMatcher.similarity("Beyoncé", "beyonce"))
        assertTrue(LyricsMatcher.similarity("Shape of You", "Perfect") < 0.5)
        assertTrue(LyricsMatcher.similarity("Blinding Lights", "Blinding Light") > 0.8)
    }

    @Test
    fun `version words are read where a version is declared`() {
        assertEquals(setOf("remix"), LyricsMatcher.versionTags("Song (Remix)"))
        assertEquals(setOf("live"), LyricsMatcher.versionTags("Song [Live at Wembley]"))
        assertEquals(setOf("acoustic"), LyricsMatcher.versionTags("Song - Acoustic"))
        assertEquals(setOf("sped up"), LyricsMatcher.versionTags("Song (Sped Up)"))
        assertEquals(setOf("slowed"), LyricsMatcher.versionTags("Song - Slowed + Reverb"))
        assertEquals(setOf("karaoke"), LyricsMatcher.versionTags("Song Karaoke"))
        assertEquals(setOf("cover"), LyricsMatcher.versionTags("Song (Cover)"))
        assertEquals(setOf("instrumental"), LyricsMatcher.versionTags("Song (Instrumental)"))
    }

    @Test
    fun `a version word inside a title is not a version`() {
        assertEquals(emptySet(), LyricsMatcher.versionTags("Live Forever"))
        assertEquals(emptySet(), LyricsMatcher.versionTags("Acoustic Guitar"))
        assertEquals(emptySet(), LyricsMatcher.versionTags("Cover Me"))
    }

    @Test
    fun `the same recording is accepted at full score`() {
        val match = LyricsMatcher.score(
            "Blinding Lights", "The Weeknd", 200.0,
            candidate = candidate("Blinding Lights", "The Weeknd", 201.0),
        )
        assertTrue(match.accepted)
        assertEquals(1.0, match.score)
        assertFalse(match.versionMismatch)
    }

    @Test
    fun `packaging and credits do not lower the title score`() {
        val match = LyricsMatcher.score(
            "Song (Official Video)", "Artist", 200.0,
            candidate = candidate("Song", "Artist"),
        )
        assertEquals(1.0, match.titleScore)
        assertTrue(match.accepted)
    }

    @Test
    fun `a version mismatch is rejected however well the rest matches`() {
        val remix = LyricsMatcher.score(
            "Song", "Artist", 200.0,
            candidate = candidate("Song (Remix)", "Artist"),
        )
        assertTrue(remix.versionMismatch)
        assertFalse(remix.accepted)
        assertTrue(remix.score < LyricsMatcher.ACCEPT_THRESHOLD)

        val original = LyricsMatcher.score(
            "Song (Sped Up)", "Artist", 200.0,
            candidate = candidate("Song", "Artist"),
        )
        assertFalse(original.accepted)
    }

    @Test
    fun `the same version on both sides is accepted`() {
        val match = LyricsMatcher.score(
            "Song (Remix)", "Artist", 200.0,
            candidate = candidate("Song - Remix", "Artist"),
        )
        assertFalse(match.versionMismatch)
        assertTrue(match.accepted)
    }

    @Test
    fun `the same title by another artist is rejected`() {
        val match = LyricsMatcher.score(
            "Shape of You", "Ed Sheeran", 234.0,
            candidate = candidate("Shape of You", "Adele", 234.0),
        )
        assertFalse(match.accepted)
        assertTrue(match.artistScore < LyricsMatcher.MIN_ARTIST_SCORE)
    }

    @Test
    fun `another song by the same artist is rejected`() {
        val match = LyricsMatcher.score(
            "Shape of You", "Ed Sheeran", 234.0,
            candidate = candidate("Perfect", "Ed Sheeran", 234.0),
        )
        assertFalse(match.accepted)
        assertTrue(match.titleScore < LyricsMatcher.MIN_TITLE_SCORE)
    }

    @Test
    fun `a numbered part is a different song`() {
        val match = LyricsMatcher.score(
            "Song", "Artist", 200.0,
            candidate = candidate("Song (Part 2)", "Artist"),
        )
        assertFalse(match.accepted)
    }

    @Test
    fun `a featured credit does not break the artist match`() {
        val match = LyricsMatcher.score(
            "Love Me Harder", "Ariana Grande", 236.0,
            candidate = candidate("Love Me Harder", "Ariana Grande feat. The Weeknd", 236.0),
        )
        assertEquals(1.0, match.artistScore)
        assertTrue(match.accepted)
    }

    @Test
    fun `duration scoring falls away with distance`() {
        assertEquals(1.0, LyricsMatcher.durationScore(200.0, 202.0))
        assertEquals(0.5, LyricsMatcher.durationScore(200.0, 210.0))
        assertEquals(0.25, LyricsMatcher.durationScore(200.0, 220.0))
        assertEquals(0.0, LyricsMatcher.durationScore(200.0, 231.0))
        assertNull(LyricsMatcher.durationScore(null, 200.0))
        assertNull(LyricsMatcher.durationScore(200.0, null))
        assertNull(LyricsMatcher.durationScore(200.0, 0.0))
    }

    @Test
    fun `an unknown duration is not held against a candidate`() {
        val match = LyricsMatcher.score(
            "Song", "Artist", null,
            candidate = candidate("Song", "Artist", durationSeconds = null),
        )
        assertNull(match.durationScore)
        assertTrue(match.accepted)
    }

    @Test
    fun `best picks the accepted hit over a closer wrong version`() {
        val best = LyricsMatcher.best(
            "Song", "Artist", 200.0,
            candidates = listOf(
                candidate("Song (Karaoke)", "Artist", 200.0),
                candidate("Song", "Artist", 205.0),
                candidate("Song", "Someone Else", 200.0),
            ),
        )
        assertEquals("Song", best?.first?.title)
        assertEquals("Artist", best?.first?.artist)
    }

    @Test
    fun `best is null when nothing is accepted`() {
        val best = LyricsMatcher.best(
            "Song", "Artist", 200.0,
            candidates = listOf(candidate("Other Song", "Artist")),
        )
        assertNull(best)
    }
}
