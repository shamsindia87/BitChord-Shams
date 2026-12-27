package com.music.bitchord.data.lyrics

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LyricsCacheTest {

    private lateinit var dir: File
    private var now = 1_700_000_000_000L

    private fun cache(
        maxEntries: Int = 500,
        positiveTtlMs: Long = LyricsCache.DEFAULT_POSITIVE_TTL_MS,
        negativeTtlMs: Long = LyricsCache.DEFAULT_NEGATIVE_TTL_MS,
    ) = LyricsCache(
        dir = dir,
        maxEntries = maxEntries,
        positiveTtlMs = positiveTtlMs,
        negativeTtlMs = negativeTtlMs,
        clock = { now },
    )

    @BeforeTest
    fun setUp() {
        dir = Files.createTempDirectory("lyrics-cache-test").toFile()
        now = 1_700_000_000_000L
    }

    @AfterTest
    fun tearDown() {
        dir.deleteRecursively()
    }

    private val lines = listOf(
        LyricLine(
            timeMs = 1_000,
            text = "Is this the real life?",
            words = listOf(
                LyricWord(
                    startMs = 1_000,
                    endMs = 1_400,
                    text = "real",
                    syllables = listOf(
                        LyricSyllable(startMs = 1_000, endMs = 1_200, startChar = 0, endChar = 2),
                        LyricSyllable(startMs = 1_200, endMs = 1_400, startChar = 2, endChar = 4),
                    ),
                ),
            ),
            sungUntilMs = 3_000,
            background = LyricLine(timeMs = 2_000, text = "(real life)"),
            alignment = LyricAlignment.End,
        ),
        LyricLine(timeMs = 4_000, text = "Is this just fantasy?"),
    )

    @Test
    fun `a hit comes back with its source and every timing intact`() {
        val cache = cache()
        cache.put("BSTsnWoslP4", "Bohemian Rhapsody", "Queen", "Unison", lines)

        val hit = assertIs<LyricsCache.Lookup.Hit>(
            cache.get("BSTsnWoslP4", "Bohemian Rhapsody", "Queen"),
        )
        assertEquals("Unison", hit.source)
        assertEquals(lines, hit.lines)
    }

    @Test
    fun `what one instance stored another reads back from disk`() {
        cache().put("id1", "Song", "Artist", "LRCLIB", lines)

        // A fresh instance over the same directory: the offline read.
        val hit = assertIs<LyricsCache.Lookup.Hit>(cache().get("id1", "Song", "Artist"))
        assertEquals(lines, hit.lines)
    }

    @Test
    fun `title and artist are normalised into the key`() {
        val cache = cache()
        cache.put("id1", "Bohemian Rhapsody", "Queen", "Unison", lines)

        assertIs<LyricsCache.Lookup.Hit>(
            cache.get("id1", "  bohemian   RHAPSODY! ", "queen"),
        )
        // A different video id is a different recording, however alike the names.
        assertNull(cache.get("id2", "Bohemian Rhapsody", "Queen"))
        assertNull(cache.get(null, "Bohemian Rhapsody", "Queen"))
    }

    @Test
    fun `a track nobody had is remembered, then forgotten after a week`() {
        val cache = cache()
        cache.putNegative("id1", "Obscure Song", "Nobody")

        assertEquals(
            LyricsCache.Lookup.Negative,
            cache.get("id1", "Obscure Song", "Nobody"),
        )

        now += LyricsCache.DEFAULT_NEGATIVE_TTL_MS + 1
        assertNull(cache.get("id1", "Obscure Song", "Nobody"))
        assertEquals(0, cache.size())
    }

    @Test
    fun `lyrics keep for thirty days and no longer`() {
        val cache = cache()
        cache.put("id1", "Song", "Artist", "Unison", lines)

        now += LyricsCache.DEFAULT_POSITIVE_TTL_MS
        assertIs<LyricsCache.Lookup.Hit>(cache.get("id1", "Song", "Artist"))

        now += 1
        assertNull(cache.get("id1", "Song", "Artist"))
        assertEquals(0, cache.size())
    }

    @Test
    fun `storing no lines is a negative answer, not an empty hit`() {
        val cache = cache()
        cache.put("id1", "Song", "Artist", "Unison", emptyList())
        assertEquals(LyricsCache.Lookup.Negative, cache.get("id1", "Song", "Artist"))
    }

    @Test
    fun `a later answer replaces an earlier one`() {
        val cache = cache()
        cache.putNegative("id1", "Song", "Artist")
        cache.put("id1", "Song", "Artist", "Unison", lines)
        assertIs<LyricsCache.Lookup.Hit>(cache.get("id1", "Song", "Artist"))

        cache.remove("id1", "Song", "Artist")
        assertNull(cache.get("id1", "Song", "Artist"))
    }

    @Test
    fun `over the cap the oldest entries are pruned first`() {
        val cache = cache(maxEntries = 2)
        cache.put("id1", "First", "Artist", "Unison", lines)
        now += 1_000
        cache.put("id2", "Second", "Artist", "Unison", lines)
        now += 1_000
        cache.put("id3", "Third", "Artist", "Unison", lines)

        assertEquals(2, cache.size())
        assertNull(cache.get("id1", "First", "Artist"))
        assertIs<LyricsCache.Lookup.Hit>(cache.get("id2", "Second", "Artist"))
        assertIs<LyricsCache.Lookup.Hit>(cache.get("id3", "Third", "Artist"))
    }

    @Test
    fun `prune drops what has expired and keeps the rest`() {
        val cache = cache()
        cache.put("id1", "Old", "Artist", "Unison", lines)
        cache.putNegative("id2", "Missing", "Artist")
        now += LyricsCache.DEFAULT_NEGATIVE_TTL_MS + 1
        cache.put("id3", "Fresh", "Artist", "Unison", lines)

        cache.prune()

        assertNull(cache.get("id2", "Missing", "Artist"))
        assertIs<LyricsCache.Lookup.Hit>(cache.get("id1", "Old", "Artist"))
        assertIs<LyricsCache.Lookup.Hit>(cache.get("id3", "Fresh", "Artist"))
    }

    @Test
    fun `a corrupt entry reads as no memory and is removed`() {
        val cache = cache()
        cache.put("id1", "Song", "Artist", "Unison", lines)
        val stored = dir.listFiles().orEmpty().single()
        stored.writeText("this is not json")

        assertNull(cache.get("id1", "Song", "Artist"))
        assertEquals(0, cache.size())
    }

    @Test
    fun `clear forgets everything`() {
        val cache = cache()
        cache.put("id1", "Song", "Artist", "Unison", lines)
        cache.putNegative("id2", "Other", "Artist")
        cache.clear()
        assertEquals(0, cache.size())
        assertNull(cache.get("id1", "Song", "Artist"))
    }

    @Test
    fun `concurrent readers and writers do not corrupt the cache`() {
        val cache = cache()
        val pool = Executors.newFixedThreadPool(8)
        try {
            val jobs = (0 until 64).map { index ->
                pool.submit {
                    cache.put("id$index", "Song $index", "Artist", "Unison", lines)
                    cache.get("id$index", "Song $index", "Artist")
                    cache.putNegative("missing$index", "Missing $index", "Artist")
                }
            }
            jobs.forEach { it.get(30, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }

        assertEquals(128, cache.size())
        for (index in 0 until 64) {
            assertIs<LyricsCache.Lookup.Hit>(cache.get("id$index", "Song $index", "Artist"))
        }
        assertTrue(dir.listFiles().orEmpty().none { it.name.endsWith(".tmp") })
    }
}
