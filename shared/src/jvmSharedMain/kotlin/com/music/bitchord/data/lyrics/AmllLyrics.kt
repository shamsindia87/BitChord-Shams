package com.music.bitchord.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.text.Normalizer
import java.util.Locale

/**
 * AMLL TTML DB — community-contributed, reviewed word-by-word TTML.
 *
 * The public API at `https://api.amll.dev` needs no auth for reads:
 * `GET /v1/lyrics/search?musicName=&artistName=` lists matching entries and
 * `GET /v1/lyrics/get?id=` returns one entry with its full TTML in `lyrics`.
 * Both shapes were verified against the live service; see
 * `bitchord-lyrics/test-amll.md` in the workspace for the captured responses.
 *
 * Three quirks of that service shape everything below:
 *
 *  - Search is fuzzy-contains with AND logic, and it matches the names as
 *    catalogued, not as displayed. `artistName=Taylor Swift & Ed Sheeran`
 *    finds nothing — the entry credits them separately — so the search is
 *    asked with the core title and the first artist only, and falls back to
 *    the title alone. Precision is then enforced here, in [ranked], not
 *    trusted to the search.
 *  - Album names are unreliable ("Shape of You" is filed under "Pop"), so the
 *    album is never a query filter or a reason to reject; it only breaks a
 *    tie between duplicate entries.
 *  - No entry carries a duration, and the TTML's own end is the last sung
 *    moment, not the track length — "Easy On Me" ends its lyric at 3:27 of a
 *    3:44 track. A symmetric duration check would refuse that correct match,
 *    so duration only rejects the impossible direction: lyrics still running
 *    more than [OVERRUN_TOLERANCE_MS] after the track has ended, which is a
 *    longer recording than the one playing.
 *
 * Coverage skews to the catalogue its contributors file (much of it
 * Chinese/Japanese/Korean releases and platform IDs), so a miss is ordinary
 * and the sources behind this one get their turn.
 */
object AmllLyrics {

    private const val BASE = "https://api.amll.dev/v1/lyrics"

    /** One page is plenty: an exact title+artist match is never deep in it. */
    private const val PAGE_SIZE = 20

    /**
     * Duplicate entries for one recording are common. Fetching the best few
     * in turn costs a request each only when the one before it fails
     * validation — a different edit whose lyric overruns the track, say.
     */
    private const val MAX_FETCHES = 3

    /** How far past the track's end a lyric may run before it is another edit. */
    private const val OVERRUN_TOLERANCE_MS = 5_000L

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        if (title.isBlank()) return@withContext null
        for (candidate in candidates(title, artist, album).take(MAX_FETCHES)) {
            fetch(candidate, title, artist, durationMs)?.let { return@withContext it }
        }
        null
    }

    /**
     * Entries that pass [ranked], best first. The title-only retry runs only
     * when the narrower search produced nothing usable — the artist as
     * catalogued is often not the artist as displayed (see the class note),
     * and [ranked] still refuses anything that is not this recording.
     */
    private fun candidates(title: String, artist: String, album: String?): List<Item> {
        val narrowed = ranked(search(title, firstArtistOf(artist)), title, artist, album)
        if (narrowed.isNotEmpty()) return narrowed
        return ranked(search(title, null), title, artist, album)
    }

    private fun search(title: String, artist: String?): List<Item> {
        val url = "$BASE/search".toHttpUrl().newBuilder()
            .addQueryParameter("musicName", searchTitleOf(title))
            .apply {
                if (!artist.isNullOrBlank()) addQueryParameter("artistName", artist)
            }
            .addQueryParameter("pageSize", PAGE_SIZE.toString())
            .build()
        val body = lyricsGet(url.toString()) ?: return emptyList()
        return runCatching { lyricsJson.decodeFromString<SearchResponse>(body) }
            .getOrNull()?.data?.items.orEmpty()
    }

    private fun fetch(
        candidate: Item,
        title: String,
        artist: String,
        durationMs: Long,
    ): List<LyricLine>? {
        val url = "$BASE/get".toHttpUrl().newBuilder()
            .apply {
                val filename = candidate.filename
                when {
                    candidate.id != null -> addQueryParameter("id", candidate.id.toString())
                    !filename.isNullOrBlank() -> addQueryParameter("filename", filename)
                    else -> return null
                }
            }
            .build()
        val body = lyricsGet(url.toString()) ?: return null
        val item = runCatching { lyricsJson.decodeFromString<GetResponse>(body) }
            .getOrNull()?.data ?: return null
        return linesOf(item, title, artist, durationMs)
    }

    /**
     * The entries that are this recording, best first.
     *
     * A miss here is recoverable — the sources behind this one get their turn —
     * and the wrong words scrolling in time with the right song is not, so
     * every test is a requirement rather than a score:
     *
     *  - some catalogued name has the same core title as the playing track,
     *    outside its brackets and any " - " suffix;
     *  - the version words in those brackets ([VERSION_WORDS]: live, remix,
     *    cover…) are the same on both sides — a live cut is not the studio
     *    recording however close the title;
     *  - at least one credited artist is shared, splitting both sides on the
     *    usual separators, since entries credit "Billie Eilish&Khalid" as one
     *    string as readily as two names.
     *
     * Of the entries that pass, one filed under the playing album wins, and
     * the newest breaks a remaining tie — duplicates are usually revisions,
     * and the service itself answers platform-ID lookups with the newest.
     */
    fun ranked(items: List<Item>, title: String, artist: String, album: String?): List<Item> =
        items
            .filter { (it.id != null || !it.filename.isNullOrBlank()) && matches(it, title, artist) }
            .sortedWith(
                compareByDescending<Item> { albumMatches(it, album) }
                    .thenByDescending { it.createdAt ?: 0L },
            )

    /**
     * A fetched entry as lines, or null if it is not this recording after all.
     *
     * The search result was already checked in [ranked]; the fetched entry is
     * checked again because it is the document actually being trusted, and
     * its TTML is where the duration evidence lives (see the class note).
     */
    fun linesOf(item: Item, title: String, artist: String, durationMs: Long): List<LyricLine>? {
        if (!matches(item, title, artist)) return null
        if (item.format != null && !item.format.equals("ttml", ignoreCase = true)) return null
        val ttml = item.lyrics?.takeIf { it.isNotBlank() } ?: return null
        val lines = TtmlLyrics.parse(ttml)
        if (lines.none { it.text.isNotBlank() }) return null
        if (durationMs > 0) {
            val lyricEndMs = lines.maxOf { it.endMs }
            if (lyricEndMs > durationMs + OVERRUN_TOLERANCE_MS) return null
        }
        return lines
    }

    private fun matches(item: Item, title: String, artist: String): Boolean {
        val wantedCore = coreOf(title)
        val wantedVersion = versionOf(title)
        val titleMatches = item.musicNames.orEmpty().any { name ->
            coreOf(name) == wantedCore && versionOf(name) == wantedVersion
        }
        if (!titleMatches) return false
        val wantedArtists = artistsOf(artist)
        if (wantedArtists.isEmpty()) return true
        val credited = item.artistNames.orEmpty()
            .flatMap { artistsOf(it) }
            .toSet()
        return credited.any { it in wantedArtists }
    }

    private fun albumMatches(item: Item, album: String?): Boolean {
        if (album.isNullOrBlank()) return false
        val wanted = coreOf(album)
        return wanted.isNotEmpty() && item.albumNames.orEmpty().any { coreOf(it) == wanted }
    }

    /**
     * What to ask the search for: the title without the parts that differ
     * between catalogues. "Cruel Summer (Live from TS The Eras Tour)" is asked
     * as "Cruel Summer" and the live entry is then kept or refused by
     * [versionOf], here rather than by the service's fuzzy match.
     */
    private fun searchTitleOf(title: String): String =
        title.replace(BRACKETED, " ").substringBefore(" - ")
            .replace(WHITESPACE, " ").trim()
            .ifEmpty { title.trim() }

    /** The first credited artist, as one name the catalogue might hold. */
    private fun firstArtistOf(artist: String): String? =
        artist.split(ARTIST_SEPARATORS).firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }

    /** "Song (Live) - 2011 Remaster" → "song". */
    private fun coreOf(title: String): String =
        normalized(title.replace(BRACKETED, " ").substringBefore(" - "))
            .ifEmpty { normalized(title) }

    /** The version words in the parts [coreOf] throws away. */
    private fun versionOf(title: String): Set<String> {
        val extras = BRACKETED.findAll(title).joinToString(" ") { it.value } +
            " " + title.substringAfter(" - ", "")
        return normalized(extras).split(' ').filter { it in VERSION_WORDS }.toSet()
    }

    private fun artistsOf(artist: String): Set<String> =
        artist.split(ARTIST_SEPARATORS).map(::normalized).filter { it.isNotEmpty() }.toSet()

    /** Lower case, accents off ("ROSÉ" is "rose"), and only letters and digits. */
    private fun normalized(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFD)
            .replace(COMBINING_MARKS, "")
            .lowercase(Locale.ROOT)
            .map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("")
            .replace(WHITESPACE, " ")
            .trim()

    private val BRACKETED = Regex("""[(\[][^)\]]*[)\]]""")
    private val COMBINING_MARKS = Regex("""\p{Mn}+""")
    private val WHITESPACE = Regex("""\s+""")
    private val ARTIST_SEPARATORS = Regex(
        """\s*(?:,|&|;|/|\s+and\s+|\s+x\s+|\s+with\s+|\s+feat\.?\s+|\s+ft\.?\s+)\s*""",
        RegexOption.IGNORE_CASE,
    )

    /** Bracket words that make it a different recording, not a different label. */
    private val VERSION_WORDS = setOf(
        "live", "remix", "remixed", "mix", "acoustic", "unplugged", "instrumental",
        "karaoke", "cappella", "acapella", "demo", "edit", "version", "cover",
        "sped", "slowed", "reverb", "nightcore", "lofi", "orchestral", "extended",
    )

    @Serializable
    data class SearchResponse(
        val status: Int? = null,
        val data: SearchData? = null,
    )

    @Serializable
    data class SearchData(
        val items: List<Item>? = null,
        // Pagination is ignored: only the first page is ever looked at.
    )

    @Serializable
    data class GetResponse(
        val status: Int? = null,
        val data: Item? = null,
    )

    /**
     * One catalogued entry. Search results carry everything except [lyrics]
     * and [format]; a get carries those too. There is no duration field.
     */
    @Serializable
    data class Item(
        /** 53-bit integer generated from [filename]. */
        val id: Long? = null,
        val filename: String? = null,
        val createdAt: Long? = null,
        val musicNames: List<String>? = null,
        val artistNames: List<String>? = null,
        val albumNames: List<String>? = null,
        /** Full TTML, on a get only. */
        val lyrics: String? = null,
        /** `ttml`, on a get only. */
        val format: String? = null,
    )
}
