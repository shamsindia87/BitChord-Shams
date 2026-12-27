package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Fixtures are trimmed from responses captured from the live
 * `api.amll.dev` on 2026-12-27 (see `bitchord-lyrics/test-amll.md`):
 * the "Shape of You" search hit, the studio and live "Cruel Summer" hits,
 * and the "Easy On Me" get with its first and last TTML lines kept whole.
 */
class AmllLyricsTest {

    private val shapeSearch = """
        {"status":200,"data":{"items":[{"id":638303942317135,
        "filename":"1702114211000-132769718-62fc6fa3.ttml","createdAt":1702114211000,
        "musicNames":["Shape of You"],"artistNames":["Ed Sheeran"],
        "albumNames":["Pop"],"ncmMusicIds":["1320331036","451703096"],
        "qqMusicIds":[],"appleMusicIds":[],"spotifyIds":[],"isrcs":[],
        "authorIds":["132769718"],"authorUsernames":["Y-CIAO"]}],
        "pagination":{"page":1,"pageSize":50,"total":1,"totalPages":1,"hasMore":false}}}
    """.trimIndent()

    private val cruelSummer = AmllLyrics.Item(
        id = 6564432383964236,
        filename = "1768574717550-250306205-62pRlhMe.ttml",
        createdAt = 1768574717550,
        musicNames = listOf("Cruel Summer"),
        artistNames = listOf("Taylor Swift"),
        albumNames = listOf("Cruel Summer", "Lover"),
    )

    private val cruelSummerLive = AmllLyrics.Item(
        id = 1526461989363309,
        filename = "1764613224652-207428447-b7Npq4DP.ttml",
        createdAt = 1764613224652,
        musicNames = listOf(
            "Cruel Summer (Live from TS The Eras Tour)",
            "Cruel Summer (Live from TS | The Eras Tour)",
        ),
        artistNames = listOf("Taylor Swift"),
        albumNames = listOf("Cruel Summer (Live from TS | The Eras Tour)"),
    )

    /** The real "Easy On Me" get, TTML trimmed to its first and last lines. */
    private val easyOnMeGet = """
        {"status":200,"data":{"id":4426143579056007,
        "filename":"1759035604388-140155464-2726d7aa.ttml","createdAt":1759035604388,
        "musicNames":["Easy On Me"],"artistNames":["Adele"],"albumNames":["30"],
        "format":"ttml","lyrics":"<tt xmlns=\"http://www.w3.org/ns/ttml\" xmlns:ttm=\"http://www.w3.org/ns/ttml#metadata\" xmlns:itunes=\"http://music.apple.com/lyric-ttml-internal\" xmlns:amll=\"http://www.example.com/ns/amll\"><head><metadata xmlns=\"\"><ttm:agent type=\"person\" xml:id=\"v1\"/><amll:meta key=\"artists\" value=\"Adele\"/><amll:meta key=\"album\" value=\"30\"/><amll:meta key=\"musicName\" value=\"Easy On Me\"/></metadata></head><body dur=\"03:27.177\"><div xmlns=\"\" begin=\"00:13.084\" end=\"03:27.177\"><p begin=\"00:13.084\" end=\"00:18.804\" ttm:agent=\"v1\" itunes:key=\"L1\"><span begin=\"00:13.084\" end=\"00:13.313\">There</span> <span begin=\"00:13.313\" end=\"00:13.845\">ain't</span> <span begin=\"00:13.845\" end=\"00:14.521\">no</span> <span begin=\"00:14.521\" end=\"00:16.334\">gold</span> <span begin=\"00:16.334\" end=\"00:16.739\">in</span> <span begin=\"00:16.739\" end=\"00:17.238\">this</span> <span begin=\"00:17.238\" end=\"00:18.804\">river</span><span ttm:role=\"x-translation\" xml:lang=\"zh-CN\">你我间那情愫的河流中已再无金石般的存在</span></p><p begin=\"03:22.340\" end=\"03:27.177\" ttm:agent=\"v1\" itunes:key=\"L33\"><span begin=\"03:22.340\" end=\"03:22.616\">So</span> <span begin=\"03:22.616\" end=\"03:23.169\">go</span> <span begin=\"03:23.169\" end=\"03:25.510\">easy</span> <span begin=\"03:25.510\" end=\"03:26.132\">on</span> <span begin=\"03:26.132\" end=\"03:27.177\">me</span><span ttm:role=\"x-translation\" xml:lang=\"zh-CN\">所以请用你最后的宽容待我</span></p></div></body></tt>"}}
    """.trimIndent()

    @Test
    fun `search response decodes and the hit is accepted for its own track`() {
        val items = lyricsJson.decodeFromString<AmllLyrics.SearchResponse>(shapeSearch)
            .data?.items.orEmpty()

        // The album as catalogued is "Pop", not "÷": a wrong album name is a
        // ranking hint at most, never a reason to refuse the only hit.
        val ranked = AmllLyrics.ranked(items, "Shape of You", "Ed Sheeran", album = "÷")

        assertEquals(listOf<Long?>(638303942317135L), ranked.map { it.id })
    }

    @Test
    fun `a hit is refused for a different title or a different artist`() {
        val items = lyricsJson.decodeFromString<AmllLyrics.SearchResponse>(shapeSearch)
            .data?.items.orEmpty()

        assertTrue(AmllLyrics.ranked(items, "Perfect", "Ed Sheeran", null).isEmpty())
        assertTrue(AmllLyrics.ranked(items, "Shape of You", "Adele", null).isEmpty())
    }

    @Test
    fun `live and studio cuts are not interchangeable`() {
        val items = listOf(cruelSummerLive, cruelSummer)

        assertEquals(
            listOf(cruelSummer.id),
            AmllLyrics.ranked(items, "Cruel Summer", "Taylor Swift", "Lover").map { it.id },
        )
        assertEquals(
            listOf(cruelSummerLive.id),
            AmllLyrics.ranked(
                items,
                "Cruel Summer (Live from TS The Eras Tour)",
                "Taylor Swift",
                null,
            ).map { it.id },
        )
    }

    @Test
    fun `remix and cover entries do not answer for the original`() {
        val remix = AmllLyrics.Item(
            id = 1L,
            musicNames = listOf("Shape of You (Remix)"),
            artistNames = listOf("Ed Sheeran"),
        )
        val cover = AmllLyrics.Item(
            id = 2L,
            musicNames = listOf("Shape of You - Cover"),
            artistNames = listOf("Ed Sheeran"),
        )

        assertTrue(
            AmllLyrics.ranked(listOf(remix, cover), "Shape of You", "Ed Sheeran", null).isEmpty(),
        )
        assertEquals(
            listOf<Long?>(1L),
            AmllLyrics.ranked(listOf(remix), "Shape of You (Remix)", "Ed Sheeran", null)
                .map { it.id },
        )
    }

    @Test
    fun `artists credited as one string still match a separated credit`() {
        // The live entry for "lovely" credits exactly this one string.
        val lovely = AmllLyrics.Item(
            id = 3529765074564489,
            musicNames = listOf("lovely"),
            artistNames = listOf("Billie Eilish&Khalid"),
        )

        assertEquals(
            listOf(lovely.id),
            AmllLyrics.ranked(listOf(lovely), "lovely", "Billie Eilish & Khalid", null)
                .map { it.id },
        )
    }

    @Test
    fun `the album breaks a tie between duplicates before recency does`() {
        val newerOtherAlbum = cruelSummer.copy(
            id = 10L,
            createdAt = 9_999L,
            albumNames = listOf("Lover"),
        )
        val olderThisAlbum = cruelSummer.copy(
            id = 11L,
            createdAt = 1L,
            albumNames = listOf("The Cruelest Summer"),
        )

        val ranked = AmllLyrics.ranked(
            listOf(newerOtherAlbum, olderThisAlbum),
            "Cruel Summer",
            "Taylor Swift",
            album = "The Cruelest Summer",
        )

        assertEquals(listOf<Long?>(11L, 10L), ranked.map { it.id })
    }

    @Test
    fun `fetched TTML parses word-timed without its translation spans`() {
        val item = lyricsJson.decodeFromString<AmllLyrics.GetResponse>(easyOnMeGet).data
        assertNotNull(item)

        // 3:44 track, lyric ends 3:27: the outro is not a mismatch.
        val lines = AmllLyrics.linesOf(item, "Easy On Me", "Adele", durationMs = 224_000L)
        assertNotNull(lines)

        val sung = lines.filter { it.text.isNotBlank() }
        assertEquals("There ain't no gold in this river", sung.first().text)
        assertEquals("So go easy on me", sung.last().text)
        assertTrue(sung.all { it.isWordSynced })
        assertEquals(13_084L, sung.first().timeMs)
        assertEquals(207_177L, sung.last().endMs)
    }

    @Test
    fun `a lyric running past the end of the track is another edit`() {
        val item = lyricsJson.decodeFromString<AmllLyrics.GetResponse>(easyOnMeGet).data
        assertNotNull(item)

        // Same document against a 3:00 edit: it sings 27 s past the end.
        assertNull(AmllLyrics.linesOf(item, "Easy On Me", "Adele", durationMs = 180_000L))
        // Unknown duration is not evidence either way.
        assertNotNull(AmllLyrics.linesOf(item, "Easy On Me", "Adele", durationMs = 0L))
    }

    @Test
    fun `a fetched entry for another recording is refused`() {
        val item = lyricsJson.decodeFromString<AmllLyrics.GetResponse>(easyOnMeGet).data
        assertNotNull(item)

        assertNull(AmllLyrics.linesOf(item, "Hello", "Adele", durationMs = 224_000L))
        assertNull(AmllLyrics.linesOf(item, "Easy On Me", "Ed Sheeran", durationMs = 224_000L))
        assertNull(
            AmllLyrics.linesOf(
                item.copy(format = "lrc"),
                "Easy On Me",
                "Adele",
                durationMs = 224_000L,
            ),
        )
    }
}
