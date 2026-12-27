package com.music.bitchord.data.lyrics

import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Decides whether a lyrics-database hit is the recording that is playing.
 *
 * A search endpoint answers with whatever is closest in its catalogue, and
 * "closest" is not the same as "this song": the same title by another
 * artist, the karaoke cut, the live take with the applause baked into the
 * timing. Picking by duration alone — the old LRCLIB rule — happily chose
 * any of those when the length happened to line up. This scores a candidate
 * on title, artist and duration together, and refuses a hit whose version
 * words disagree with the track's, however well everything else matches:
 * a remix's words are the same words at the wrong times, which is worse
 * than no words at all.
 *
 * Scores are 0..1. [Match.accepted] is the gate callers should use; the
 * raw [Match.score] is for ranking several accepted hits against each
 * other.
 */
object LyricsMatcher {

    /** Overall score a candidate needs, on top of the per-field gates. */
    const val ACCEPT_THRESHOLD = 0.70

    /** A title this unlike the track's is a different song, full stop. */
    const val MIN_TITLE_SCORE = 0.75

    /** Likewise the artist, allowing for a partial or reordered credit. */
    const val MIN_ARTIST_SCORE = 0.45

    /** One hit from a lyrics database, as much of it as matching needs. */
    data class Candidate(
        val title: String,
        val artist: String,
        val album: String? = null,
        /** Null or non-positive when the source does not state a length. */
        val durationSeconds: Double? = null,
    )

    data class Match(
        /** Overall 0..1. Capped well under the threshold on a version clash. */
        val score: Double,
        val titleScore: Double,
        val artistScore: Double,
        /** Null when either side's length is unknown; not held against it. */
        val durationScore: Double?,
        val albumScore: Double?,
        val expectedVersionTags: Set<String>,
        val candidateVersionTags: Set<String>,
    ) {
        val versionMismatch: Boolean get() = expectedVersionTags != candidateVersionTags

        val accepted: Boolean
            get() = !versionMismatch &&
                score >= ACCEPT_THRESHOLD &&
                titleScore >= MIN_TITLE_SCORE &&
                artistScore >= MIN_ARTIST_SCORE
    }

    /**
     * Scores [candidate] against the playing track. [expectedDurationSeconds]
     * and [expectedAlbum] may be null when the player does not know them;
     * unknown fields are left out of the weighting rather than scored zero.
     */
    fun score(
        expectedTitle: String,
        expectedArtist: String,
        expectedDurationSeconds: Double? = null,
        expectedAlbum: String? = null,
        candidate: Candidate,
    ): Match {
        val title = titleSimilarity(expectedTitle, candidate.title)
        val artist = artistSimilarity(expectedArtist, candidate.artist)
        val duration = durationScore(expectedDurationSeconds, candidate.durationSeconds)
        val album = if (expectedAlbum.isNullOrBlank() || candidate.album.isNullOrBlank()) {
            null
        } else {
            similarity(expectedAlbum, candidate.album)
        }

        // Title carries the most weight — it is the field a catalogue
        // indexes by — then artist, then duration, which separates edits
        // of one recording rather than recordings from each other.
        var weighted = title * TITLE_WEIGHT + artist * ARTIST_WEIGHT
        var weights = TITLE_WEIGHT + ARTIST_WEIGHT
        if (duration != null) {
            weighted += duration * DURATION_WEIGHT
            weights += DURATION_WEIGHT
        }
        var overall = weighted / weights
        // Album is a tie-breaker, never a gate: compilations and singles
        // carry the same recording under a different album name.
        if (album != null) overall = overall * 0.97 + album * 0.03

        val expectedTags = versionTags(expectedTitle)
        val candidateTags = versionTags(candidate.title)
        if (expectedTags != candidateTags) {
            // Ranked below anything acceptable, so a caller sorting by
            // score alone still cannot land on the wrong version.
            overall = min(overall, VERSION_MISMATCH_CAP)
        }
        return Match(
            score = overall.coerceIn(0.0, 1.0),
            titleScore = title,
            artistScore = artist,
            durationScore = duration,
            albumScore = album,
            expectedVersionTags = expectedTags,
            candidateVersionTags = candidateTags,
        )
    }

    /** The best-scoring accepted candidate, or null when none is accepted. */
    fun best(
        expectedTitle: String,
        expectedArtist: String,
        expectedDurationSeconds: Double? = null,
        expectedAlbum: String? = null,
        candidates: List<Candidate>,
    ): Pair<Candidate, Match>? = candidates
        .map { it to score(expectedTitle, expectedArtist, expectedDurationSeconds, expectedAlbum, it) }
        .filter { it.second.accepted }
        .maxByOrNull { it.second.score }

    /**
     * Lower-cased, accent-free, punctuation-free form for comparison:
     * "Beyoncé — Déjà Vu!" and "beyonce deja vu" meet in the middle.
     * Apostrophes join rather than split ("don't" → "dont", as catalogues
     * file it both ways), everything else that is not a letter or digit
     * becomes a space. Letters of scripts without case or accents pass
     * through untouched, combining marks included — stripping those would
     * mangle Bengali or Devanagari rather than tidy them, so only the
     * combining-diacritic blocks that sit on Latin/Greek/Cyrillic are cut.
     */
    fun normalize(value: String): String {
        val decomposed = Normalizer.normalize(value, Normalizer.Form.NFKD)
        val out = StringBuilder(decomposed.length)
        for (char in decomposed) {
            when {
                char.code in COMBINING_DIACRITICS -> Unit
                char == '\'' || char == '’' || char == 'ʼ' -> Unit
                char == '&' -> out.append(" and ")
                else -> out.append(FOLDED[char] ?: char)
            }
        }
        return out.toString()
            .lowercase(Locale.ROOT)
            .map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("")
            .replace(WHITESPACE, " ")
            .trim()
    }

    /**
     * How alike two names are, 0..1, after [normalize]. The better of a
     * token-overlap (Dice) score, which forgives reordered or extra
     * words, and an edit-distance ratio, which forgives a typo or a
     * transliteration wobble in a single word.
     */
    fun similarity(first: String, second: String): Double {
        val a = normalize(first)
        val b = normalize(second)
        if (a == b) return if (a.isEmpty()) 0.0 else 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val aTokens = a.split(' ').toSet()
        val bTokens = b.split(' ').toSet()
        val shared = aTokens.intersect(bTokens).size
        val dice = 2.0 * shared / (aTokens.size + bTokens.size)
        val editRatio = 1.0 - levenshtein(a, b).toDouble() / max(a.length, b.length)
        return max(dice, editRatio).coerceIn(0.0, 1.0)
    }

    /**
     * The version words a title declares: remix, live, cover, acoustic,
     * instrumental, karaoke, sped up, slowed.
     *
     * Only where a version is declared, not wherever the word occurs —
     * in a bracketed segment ("Song (Live at Wembley)"), after a dash
     * ("Song - Sped Up"), or trailing the title ("Song Remix"). "Live
     * Forever" is a song, not a live recording, and "Acoustic Guitar"
     * is not an acoustic version of "Guitar".
     */
    fun versionTags(title: String): Set<String> {
        val declared = buildList {
            BRACKETED.findAll(title).forEach { add(it.groupValues[1]) }
            title.substringAfter(" - ", "").takeIf { it.isNotEmpty() }?.let(::add)
        }
        val tags = mutableSetOf<String>()
        for (segment in declared) {
            val words = normalize(segment).split(' ').filter { it.isNotEmpty() }
            for (index in words.indices) {
                val pair = if (index + 1 < words.size) "${words[index]} ${words[index + 1]}" else ""
                when {
                    pair == "sped up" || pair == "speed up" -> tags += "sped up"
                    words[index] in VERSION_WORDS -> tags += words[index]
                    // "slowed down" and "slowed + reverb" both file as slowed.
                    words[index] == "slowed" -> tags += "slowed"
                }
            }
        }
        // The unbracketed trailing form: "Song Remix", "Song Sped Up".
        // Only the very end counts, so "Live Forever" stays untagged.
        val words = normalize(title).split(' ').filter { it.isNotEmpty() }
        val lastPair = words.takeLast(2).joinToString(" ")
        when {
            lastPair == "sped up" || lastPair == "speed up" -> tags += "sped up"
            lastPair == "slowed down" -> tags += "slowed"
            words.lastOrNull() in VERSION_WORDS -> tags += words.last()
            words.lastOrNull() == "slowed" -> tags += "slowed"
        }
        return tags
    }

    /**
     * How well two lengths agree, 0..1, or null when either is unknown.
     * Within two seconds is the same edit; the score then falls away to
     * nothing at half a minute apart, by which point line timing from
     * the other edit would be drifting audibly.
     */
    fun durationScore(expectedSeconds: Double?, candidateSeconds: Double?): Double? {
        if (expectedSeconds == null || candidateSeconds == null) return null
        if (expectedSeconds <= 0.0 || candidateSeconds <= 0.0) return null
        val apart = abs(expectedSeconds - candidateSeconds)
        return when {
            apart <= 2.0 -> 1.0
            apart <= 10.0 -> 1.0 - (apart - 2.0) / 8.0 * 0.5
            apart <= 30.0 -> 0.5 - (apart - 10.0) / 20.0 * 0.5
            else -> 0.0
        }
    }

    /**
     * Title similarity on the song's name alone: version and packaging
     * segments come off first, since those are judged separately (a
     * version clash rejects outright; "(Official Video)" says nothing).
     * A bracket that names part of the song stays — "(Part 2)" is a
     * different recording from the unnumbered one.
     */
    private fun titleSimilarity(expected: String, candidate: String): Double =
        similarity(titleCore(expected), titleCore(candidate))

    private fun titleCore(title: String): String {
        var core = BRACKETED.replace(title) { match ->
            val inside = normalize(match.groupValues[1])
            val words = inside.split(' ')
            val packaging = words.any { it in PACKAGING_WORDS } ||
                words.any { it in VERSION_WORDS } ||
                inside.startsWith("from ") || inside == "from" ||
                words.firstOrNull() in CREDIT_WORDS ||
                "sped up" in inside || "slowed" in words
            if (packaging) " " else " ${match.groupValues[1]} "
        }
        core = CREDIT_TAIL.replace(core, " ")
        val words = normalize(core).split(' ').filter { it.isNotEmpty() }.toMutableList()
        // Unbracketed trailing version/packaging: "Song Remix",
        // "Song - Live", "Song Remastered 2011".
        while (words.isNotEmpty()) {
            val last = words.last()
            val pair = if (words.size >= 2) "${words[words.size - 2]} $last" else ""
            when {
                pair == "sped up" || pair == "speed up" || pair == "slowed down" -> {
                    words.removeAt(words.lastIndex)
                    words.removeAt(words.lastIndex)
                }
                last in VERSION_WORDS || last == "slowed" || last in REMASTER_WORDS -> {
                    words.removeAt(words.lastIndex)
                }
                last.length == 4 && last.all { it.isDigit() } &&
                    words.getOrNull(words.size - 2) in REMASTER_WORDS -> {
                    words.removeAt(words.lastIndex)
                }
                else -> break
            }
        }
        if (words.firstOrNull() == "the" && words.size > 1) words.removeAt(0)
        return words.joinToString(" ")
    }

    /**
     * Artist similarity allowing for how credits are written: the full
     * credit, the primary artist before any "feat."/"&"/"," joiner, and
     * the token overlap, whichever reads best. "Ariana Grande" against
     * "Ariana Grande, The Weeknd" is the same lead artist; against
     * "The Weeknd" alone it is not.
     */
    private fun artistSimilarity(expected: String, candidate: String): Double {
        val full = similarity(expected, candidate)
        val primary = similarity(primaryArtist(expected), primaryArtist(candidate))
        return max(full, primary)
    }

    private fun primaryArtist(artist: String): String {
        var name = CREDIT_TAIL.replace(artist, " ")
        name = name.split(',', '&', '/').firstOrNull().orEmpty()
        val words = normalize(name).split(' ').filter { it.isNotEmpty() }.toMutableList()
        if (words.firstOrNull() == "the" && words.size > 1) words.removeAt(0)
        return words.joinToString(" ")
    }

    /** Classic two-row Levenshtein; titles are short, so no early exit. */
    private fun levenshtein(a: String, b: String): Int {
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in 1..a.length) {
            current[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                current[j] = min(
                    min(previous[j] + 1, current[j - 1] + 1),
                    previous[j - 1] + cost,
                )
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length]
    }

    private const val TITLE_WEIGHT = 0.50
    private const val ARTIST_WEIGHT = 0.35
    private const val DURATION_WEIGHT = 0.15
    private const val VERSION_MISMATCH_CAP = 0.40

    private val VERSION_WORDS = setOf(
        "remix", "live", "cover", "acoustic", "instrumental", "karaoke",
    )

    private val PACKAGING_WORDS = setOf(
        "official", "video", "audio", "visualizer", "visualiser",
        "lyrics", "lyric", "remaster", "remastered", "explicit",
    )

    private val REMASTER_WORDS = setOf("remaster", "remastered")

    private val CREDIT_WORDS = setOf("feat", "ft", "featuring", "with")

    private val BRACKETED = Regex("""[(\[]([^)\]]*)[)\]]""")

    private val CREDIT_TAIL = Regex(
        """\b(?:feat|ft|featuring)\b.*$""",
        RegexOption.IGNORE_CASE,
    )

    private val WHITESPACE = Regex("""\s+""")

    /** Combining diacritical marks, the blocks that sit on Latin-type letters. */
    private val COMBINING_DIACRITICS: Set<Int> = buildSet {
        addAll(0x0300..0x036F)
        addAll(0x1AB0..0x1AFF)
        addAll(0x1DC0..0x1DFF)
        addAll(0x20D0..0x20FF)
        addAll(0xFE20..0xFE2F)
    }

    /** Letters NFKD leaves whole that catalogues file under their plain form. */
    private val FOLDED = mapOf(
        'ø' to "o", 'Ø' to "O",
        'æ' to "ae", 'Æ' to "AE",
        'œ' to "oe", 'Œ' to "OE",
        'ß' to "ss",
        'đ' to "d", 'Đ' to "D",
        'ł' to "l", 'Ł' to "L",
        'þ' to "th", 'Þ' to "TH",
        'ð' to "d", 'Ð' to "D",
    )
}
