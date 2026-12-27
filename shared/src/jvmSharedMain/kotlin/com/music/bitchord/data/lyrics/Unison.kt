package com.music.bitchord.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrl
import kotlin.math.abs

/**
 * A community-submitted lyrics database, and the only source here whose
 * contents are contributed rather than licensed.
 *
 * That is its whole character. Every other source is a window onto somebody's
 * catalogue — Apple's, Musixmatch's, KuGou's — and carries whatever that
 * catalogue has. This one carries what people have uploaded, which means it
 * occasionally has a track none of the others do, and means its coverage is
 * thin and uneven everywhere else. It sits low in the default order for
 * exactly that reason.
 *
 * A video id is the surest way in: submissions are filed against the video
 * they were timed to, so `?v=` names the exact recording rather than hoping
 * the title and artist spellings agree. Verified live 2026-12-27 — the id
 * alone answers, and wrong song/artist parameters alongside it are ignored.
 * Without one (or when the id has no submission), `/lyrics/search` returns
 * every candidate with its votes attached, and [bestOf] picks between them
 * instead of taking the server's first word for it.
 *
 * Each entry is voted on, and the response says so: a `score`, an
 * `effectiveScore`, a `voteCount` and a `confidence`. They break ties here
 * rather than gatekeep — a fresh submission is `confidence: "low"` with no
 * votes at all, so refusing those would refuse nearly the whole database,
 * and the alternative to a lightly-voted entry is usually no lyrics rather
 * than better ones.
 *
 * Three shapes come back, and it says which: Apple-style TTML, ordinary
 * line-stamped LRC, or plain text with no timing at all. Word timing is
 * `syncType: "richsync"` on the wire (older notes say `wordsync`; both are
 * accepted).
 *
 * The submitter travels with the entry — see [Entry.submitter]. Unison asks
 * to be credited, submitter included, wherever its lyrics are shown, so the
 * credit fields are kept on [Entry] and handed back by [find] rather than
 * decoded and thrown away.
 */
object Unison {

    private const val BASE = "https://unison.boidu.dev/lyrics"
    private const val SEARCH = "$BASE/search"

    /** An entry and its parsed lines, kept together so the credit survives. */
    data class Found(val entry: Entry, val lines: List<LyricLine>)

    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        videoId: String? = null,
    ): List<LyricLine>? = find(title, artist, durationMs, album, videoId)?.lines

    /**
     * The best entry for this track, with its lines parsed.
     *
     * Order of asking: the video id first, then a scored search over the
     * title and artist, then — only if the search itself could not be read,
     * as opposed to read and empty — the old single-answer endpoint, so a
     * broken search route degrades to the previous behaviour instead of to
     * nothing. An entry whose lyrics will not parse does not end the hunt;
     * the next candidate gets its chance.
     */
    suspend fun find(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
        videoId: String? = null,
    ): Found? = withContext(Dispatchers.IO) {
        if (!videoId.isNullOrBlank()) {
            val url = BASE.toHttpUrl().newBuilder()
                .addQueryParameter("v", videoId)
                .build()
            entryAt(url.toString())?.let { entry ->
                linesOf(entry)?.let { return@withContext Found(entry, it) }
            }
        }

        val searchUrl = SEARCH.toHttpUrl().newBuilder()
            .addQueryParameter("song", title)
            .addQueryParameter("artist", artist)
            .apply {
                if (!album.isNullOrBlank()) addQueryParameter("album", album)
                val seconds = durationMs / 1000
                if (seconds > 0) addQueryParameter("duration", seconds.toString())
            }
            .build()

        val searched = searchAt(searchUrl.toString())
        if (searched != null) {
            for (entry in ranked(searched, title, artist, durationMs)) {
                linesOf(entry)?.let { return@withContext Found(entry, it) }
            }
            return@withContext null
        }

        // The search could not be read at all. The single-answer endpoint
        // this provider used before may still be standing.
        val url = BASE.toHttpUrl().newBuilder()
            .addQueryParameter("song", title)
            .addQueryParameter("artist", artist)
            .apply {
                if (!album.isNullOrBlank()) addQueryParameter("album", album)
                val seconds = durationMs / 1000
                if (seconds > 0) addQueryParameter("duration", seconds.toString())
            }
            .build()
        entryAt(url.toString())?.let { entry ->
            linesOf(entry)?.let { return@withContext Found(entry, it) }
        }
        null
    }

    /** One entry from the single-answer endpoint, or null for any failure. */
    private fun entryAt(url: String): Entry? {
        val body = lyricsGet(url) ?: return null
        val response = runCatching { lyricsJson.decodeFromString<Response>(body) }.getOrNull()
            ?: return null
        if (response.success != true) return null
        val data = response.data ?: return null
        // The credit occasionally sits beside the entry rather than in it.
        return if (data.submitter == null && response.submitter != null) {
            data.copy(submitter = response.submitter)
        } else {
            data
        }
    }

    /**
     * Every candidate the search returned, or null when the search itself
     * failed — the difference matters, because an empty answer is an answer
     * and a failed one is worth a fallback.
     */
    private fun searchAt(url: String): List<Entry>? {
        val body = lyricsGet(url) ?: return null
        val response = runCatching { lyricsJson.decodeFromString<SearchResponse>(body) }.getOrNull()
            ?: return null
        if (response.success != true) return null
        return response.data.orEmpty()
    }

    /** The pick of [entries] for this track, or null when none is usable. */
    fun bestOf(
        entries: List<Entry>,
        title: String,
        artist: String,
        durationMs: Long = 0,
    ): Entry? = ranked(entries, title, artist, durationMs).firstOrNull()

    /**
     * Candidates best-first. Hidden entries and lyric-less ones are out.
     *
     * The weighting is the judgement call: naming the right song and artist
     * outweighs everything, word timing outweighs a merely line-timed entry
     * for the same song, and the community's votes only separate entries
     * that are otherwise alike. A word-timed entry for a different artist's
     * recording of the same title must not beat a plain one by the right
     * artist, and under these weights it does not.
     */
    fun ranked(
        entries: List<Entry>,
        title: String,
        artist: String,
        durationMs: Long = 0,
    ): List<Entry> = entries
        .filter { it.hidden != true && !it.lyrics.isNullOrBlank() }
        .sortedByDescending { rankScore(it, title, artist, durationMs) }

    private fun rankScore(entry: Entry, title: String, artist: String, durationMs: Long): Double {
        var score = 3.0 * similarity(title, entry.song.orEmpty())
        score += 2.0 * similarity(artist, entry.artist.orEmpty())
        score += 1.5 * syncRank(entry)
        // Votes are a tie-breaker, capped so a much-loved entry cannot
        // outvote being the wrong song.
        val votes = entry.effectiveScore ?: entry.score ?: 0.0
        score += 0.5 * (votes.coerceIn(0.0, 10.0) / 10.0)
        score += when (entry.confidence?.lowercase()) {
            "high" -> 0.25
            "medium" -> 0.12
            else -> 0.0
        }
        val entrySeconds = entry.duration
        if (durationMs > 0 && entrySeconds != null && entrySeconds > 0) {
            val diff = abs(entrySeconds - durationMs / 1000.0)
            score += when {
                diff <= 2.0 -> 0.3
                diff <= 10.0 -> 0.15
                else -> 0.0
            }
        }
        return score
    }

    /** 1 for word timing, less for line timing, least for none. */
    private fun syncRank(entry: Entry): Double = when (entry.syncType?.lowercase()) {
        "richsync", "wordsync" -> 1.0
        "linesync" -> 0.6
        "plain" -> 0.2
        else -> when (entry.format?.lowercase()) {
            TTML -> 1.0
            "lrc" -> 0.6
            else -> 0.2
        }
    }

    /**
     * How alike two names are, 0..1: identical once case and punctuation are
     * set aside, near enough when one contains the other ("Queen" against
     * "Queen - Topic"), otherwise the share of words they have in common.
     */
    private fun similarity(a: String, b: String): Double {
        val left = normalized(a)
        val right = normalized(b)
        if (left.isEmpty() || right.isEmpty()) return 0.0
        if (left == right) return 1.0
        if (left.contains(right) || right.contains(left)) return 0.85
        val leftWords = left.split(' ').toSet()
        val rightWords = right.split(' ').toSet()
        val shared = leftWords.intersect(rightWords).size
        return shared.toDouble() / maxOf(leftWords.size, rightWords.size)
    }

    private fun normalized(text: String): String = text.lowercase()
        .map { if (it.isLetterOrDigit()) it else ' ' }
        .joinToString("")
        .split(' ')
        .filter { it.isNotEmpty() }
        .joinToString(" ")

    /** The three shapes, told apart by what the entry says it is. */
    fun linesOf(data: Entry): List<LyricLine>? {
        val text = data.lyrics?.takeIf { it.isNotBlank() } ?: return null
        val lines = when {
            data.format.equals(TTML, ignoreCase = true) ||
                text.trimStart().startsWith("<tt", ignoreCase = true) ->
                TtmlLyrics.parse(text)
            data.syncType.equals(PLAIN, ignoreCase = true) -> plain(text)
            // Word stamps first: the format field says only "lrc", and an
            // enhanced file is still one. [EnhancedLrc] comes back empty when
            // there are no word stamps in it, which is the signal to fall
            // through rather than a failure.
            else -> EnhancedLrc.parse(text).takeIf { it.isNotEmpty() } ?: LrcLib.parseLrc(text)
        }
        return lines.takeIf { it.isNotEmpty() }
    }

    /**
     * Lyrics with no timing: one line each, all stamped zero, which is how
     * every unsynced source here states the same thing — the panel reads it as
     * words to be scrolled by hand rather than followed.
     */
    private fun plain(text: String): List<LyricLine> = text.lineSequence()
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .map { LyricLine(timeMs = 0, text = it) }
        .toList()

    private const val TTML = "ttml"
    private const val PLAIN = "plain"

    @Serializable
    data class Response(
        val success: Boolean? = null,
        val data: Entry? = null,
        /** Credit, when it is carried beside the entry instead of inside it. */
        val submitter: Submitter? = null,
        val videoId: String? = null,
    )

    @Serializable
    data class SearchResponse(
        val success: Boolean? = null,
        val data: List<Entry>? = null,
    )

    @Serializable
    data class Entry(
        val id: Long? = null,
        val videoId: String? = null,
        val song: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val isrc: String? = null,
        val lyrics: String? = null,
        /** `ttml` or `lrc`. */
        val format: String? = null,
        val language: String? = null,
        /** `richsync`, `linesync` or `plain`. */
        val syncType: String? = null,
        val score: Double? = null,
        val effectiveScore: Double? = null,
        val voteCount: Int? = null,
        val confidence: String? = null,
        val hidden: Boolean? = null,
        /** Seconds, when the entry states it; the live API usually omits it. */
        val duration: Double? = null,
        val variant: String? = null,
        /** Who contributed this entry — the name Unison asks to be shown. */
        val submitter: Submitter? = null,
    )

    /**
     * The contributor behind an entry. [displayName] and [keyId] are the
     * credit itself — the name to show and the curator page it links to —
     * and the rest is kept because the API sent it and a credit line may
     * one day want the badge beside the name.
     */
    @Serializable
    data class Submitter(
        val displayName: String? = null,
        val keyId: String? = null,
        val reputation: Double? = null,
        val tier: String? = null,
        val avatarUrl: String? = null,
    )
}
