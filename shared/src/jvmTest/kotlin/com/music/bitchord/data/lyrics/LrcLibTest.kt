package com.music.bitchord.data.lyrics

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LrcLibTest {

    private fun record(
        track: String = "Song",
        artist: String = "Artist",
        duration: Double = 200.0,
        album: String? = null,
        synced: String? = null,
        plain: String? = null,
        lyricsfile: String? = null,
        hasWordSync: Boolean = false,
    ): JsonObject = buildJsonObject {
        put("trackName", track)
        put("artistName", artist)
        put("duration", duration)
        if (album != null) put("albumName", album)
        if (synced != null) put("syncedLyrics", synced)
        if (plain != null) put("plainLyrics", plain)
        if (lyricsfile != null) put("lyricsfile", lyricsfile)
        put("hasWordSync", hasWordSync)
    }

    private fun sung(lines: List<LyricLine>?) = lines.orEmpty().filterNot { it.isGap }

    @Test
    fun `lyricsfile word timing is read with word ends`() {
        val yaml = """
            version: '1.0'
            metadata:
              title: Song
              artist: Artist
              duration_ms: 200000
            lines:
              - text: 'Only love never hesitates'
                start_ms: 1000
                end_ms: 4360
                words:
                  - text: 'Only '
                    start_ms: 1000
                    end_ms: 1500
                  - text: 'love '
                    start_ms: 1500
                    end_ms: 2000
                  - text: 'never '
                    start_ms: 2000
                    end_ms: 3000
                  - text: 'hesitates'
                    start_ms: 3000
                    end_ms: 4360
            plain: |
              Only love never hesitates
        """.trimIndent()

        val line = sung(LrcLib.parseLyricsfile(yaml)).single()
        assertEquals(1000L, line.timeMs)
        assertEquals("Only love never hesitates", line.text)
        assertEquals(
            listOf("Only", "love", "never", "hesitates"),
            line.words.map { it.text },
        )
        assertEquals(1000L, line.words.first().startMs)
        assertEquals(4360L, line.words.last().endMs)
    }

    @Test
    fun `lyricsfile at column zero with words missing end_ms`() {
        // The shape real LRCLIB entries use: line items unindented,
        // words without end_ms, '' for an apostrophe.
        val yaml = """
            version: '1.0'
            metadata:
              title: Song
              artist: Artist
              duration_ms: 236000
            lines:
            - text: Tell me something, I need to know
              start_ms: 3200
              end_ms: 7368
              words:
              - text: 'Tell '
                start_ms: 3200
              - text: 'me '
                start_ms: 3907
              - text: know
                start_ms: 6606
            - text: '''Cause if you want to keep me'
              start_ms: 41150
              end_ms: 43834
              words:
              - text: '''Cause '
                start_ms: 41150
              - text: 'if '
                start_ms: 41601
            plain: |-
              Tell me something, I need to know
        """.trimIndent()

        val lines = sung(LrcLib.parseLyricsfile(yaml))
        assertEquals(2, lines.size)
        val first = lines[0]
        assertEquals(listOf("Tell", "me", "know"), first.words.map { it.text })
        // A word with no end_ms ends where the next word starts, and
        // the last where its line ends.
        assertEquals(3907L, first.words[0].endMs)
        assertEquals(7368L, first.words[2].endMs)
        assertEquals("'Cause if you want to keep me", lines[1].text)
        assertEquals("'Cause", lines[1].words[0].text)
    }

    @Test
    fun `double quoted lyricsfile scalars and split syllables`() {
        val yaml = """
            version: "1.0"
            metadata:
              title: Blinding Lights
              artist: The Weeknd
              duration_ms: 200040
            lines:
            - text: "I've been on my own for long enough "
              start_ms: 1000
              end_ms: 4330
              words:
              - text: "I've "
                start_ms: 1000
                end_ms: 1207
              - text: e
                start_ms: 3640
                end_ms: 3797
              - text: "nough "
                start_ms: 3797
                end_ms: 4330
        """.trimIndent()

        val line = sung(LrcLib.parseLyricsfile(yaml)).single()
        assertEquals("I've been on my own for long enough", line.text)
        // "e" + "nough" is one word carrying its syllables.
        assertEquals(listOf("I've", "enough"), line.words.map { it.text })
        assertEquals(2, line.words[1].syllables.size)
    }

    @Test
    fun `line only lyricsfile keeps each line end`() {
        val yaml = """
            version: '1.0'
            metadata:
              title: Song
              artist: Artist
              instrumental: false
            lines:
            - text: First line
              start_ms: 1000
              end_ms: 3000
            - text: Second line
              start_ms: 9000
              end_ms: 11000
        """.trimIndent()

        val lines = sung(LrcLib.parseLyricsfile(yaml))
        assertEquals(listOf("First line", "Second line"), lines.map { it.text })
        assertTrue(lines.none { it.isWordSynced })
        assertEquals(3000L, lines[0].sungUntilMs)
    }

    @Test
    fun `unknown version instrumental and blank lyricsfiles are refused`() {
        assertNull(LrcLib.parseLyricsfile(""))
        assertNull(
            LrcLib.parseLyricsfile(
                """
                version: '2.0'
                lines:
                - text: First line
                  start_ms: 1000
                """.trimIndent(),
            ),
        )
        assertNull(
            LrcLib.parseLyricsfile(
                """
                version: '1.0'
                metadata:
                  instrumental: true
                lines:
                - text: First line
                  start_ms: 1000
                """.trimIndent(),
            ),
        )
    }

    @Test
    fun `search hits are validated not picked by closest duration`() {
        val lines = LrcLib.selectLines(
            hits = listOf(
                // Closest in length, and the wrong recording twice over.
                record(
                    track = "Song (Karaoke)",
                    duration = 200.0,
                    synced = "[00:01.00]karaoke words",
                ),
                record(
                    track = "Song",
                    artist = "Someone Else",
                    duration = 200.0,
                    synced = "[00:01.00]cover words",
                ),
                record(
                    duration = 206.0,
                    synced = "[00:01.00]the right words",
                ),
            ),
            title = "Song",
            artist = "Artist",
            expectedSeconds = 200.0,
            album = null,
        )
        assertEquals(listOf("the right words"), sung(lines).map { it.text })
    }

    @Test
    fun `word synced lyricsfile beats the synced lrc beside it`() {
        val yaml = """
            version: '1.0'
            lines:
            - text: word timed
              start_ms: 1000
              end_ms: 2000
              words:
              - text: 'word '
                start_ms: 1000
                end_ms: 1500
              - text: timed
                start_ms: 1500
                end_ms: 2000
        """.trimIndent()
        val lines = LrcLib.selectLines(
            hits = listOf(
                record(
                    synced = "[00:01.00]line timed",
                    lyricsfile = yaml,
                    hasWordSync = true,
                ),
            ),
            title = "Song",
            artist = "Artist",
            expectedSeconds = 200.0,
            album = null,
        )
        val line = sung(lines).single()
        assertEquals("word timed", line.text)
        assertTrue(line.isWordSynced)
    }

    @Test
    fun `plain lyrics are the fallback when nothing timed is accepted`() {
        val lines = LrcLib.selectLines(
            hits = listOf(
                record(plain = "first plain line\nsecond plain line\n"),
            ),
            title = "Song",
            artist = "Artist",
            expectedSeconds = 200.0,
            album = null,
        )
        assertEquals(
            listOf("first plain line", "second plain line"),
            lines?.map { it.text },
        )
        assertTrue(lines.orEmpty().all { it.timeMs == 0L })
    }

    @Test
    fun `timed hits beat a plain hit of the same recording`() {
        val lines = LrcLib.selectLines(
            hits = listOf(
                record(plain = "plain words"),
                record(duration = 204.0, synced = "[00:01.00]timed words"),
            ),
            title = "Song",
            artist = "Artist",
            expectedSeconds = 200.0,
            album = null,
        )
        assertEquals(listOf("timed words"), sung(lines).map { it.text })
    }

    @Test
    fun `no accepted hit means no lyrics`() {
        val lines = LrcLib.selectLines(
            hits = listOf(
                record(
                    track = "Song (Live)",
                    synced = "[00:01.00]live words",
                    plain = "live words",
                ),
            ),
            title = "Song",
            artist = "Artist",
            expectedSeconds = 200.0,
            album = null,
        )
        assertNull(lines)
    }
}
