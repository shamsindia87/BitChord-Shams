package com.music.bitchord.data.lyrics

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl

/**
 * Lyrics from LRCLIB — a free, key-less, community lyrics database.
 *
 * Two calls: an exact `get` keyed on artist + title + duration (and album
 * where the player knows it), and a fuzzy `search` when that misses
 * (YouTube Music titles carry "(From ...)" and "| Official Video" noise
 * that the exact endpoint won't match).
 *
 * A record carries up to three forms of the words, best first: a
 * `lyricsfile` — YAML with per-word timing where the contributor timed
 * words, per-line where they did not — then line-synced `[mm:ss.xx]`
 * `syncedLyrics`, then untimed `plainLyrics`. All three are read here;
 * plain is a fallback, never a reason to stop looking for timing.
 *
 * Every record, exact or searched, is validated by [LyricsMatcher]
 * against the playing track before its words are used. Search in
 * particular answers with near misses — another artist's song of the
 * same name, the karaoke cut, a sped-up edit filed under the plain
 * title — and the closest duration among them is not evidence enough.
 */
object LrcLib {

    private const val BASE = "https://lrclib.net/api"

    /**
     * Lyrics for a track, or null when nothing usable is published.
     * Word-synced where LRCLIB has it, line-synced next, plain last.
     */
    suspend fun lyrics(
        title: String,
        artist: String,
        durationMs: Long,
        album: String? = null,
    ): List<LyricLine>? = withContext(Dispatchers.IO) {
        val cleanTitle = title.clean()
        val cleanArtist = artist.clean()
        val cleanAlbum = album?.trim()?.takeIf { it.isNotEmpty() }
        val seconds = (durationMs / 1000).toInt()
        val expectedSeconds = (durationMs / 1000.0).takeIf { it > 0.0 }

        val exact = runCatching {
            exactMatch(cleanTitle, cleanArtist, seconds, cleanAlbum)
        }.getOrNull()
        val exactRecord = exact?.let {
            validated(it, cleanTitle, cleanArtist, expectedSeconds, cleanAlbum)
        }
        // Timed words from the exact record settle it. Plain words do
        // not: search may hold a timed copy of the same recording.
        exactRecord?.let { timedLines(it.record) }?.let { return@withContext it }

        val searched = runCatching {
            search(cleanTitle, cleanArtist, cleanAlbum)
        }.getOrNull().orEmpty()
        selectLines(searched, cleanTitle, cleanArtist, expectedSeconds, cleanAlbum)
            ?: exactRecord?.let { plainLines(it.record) }
    }

    private fun exactMatch(
        title: String,
        artist: String,
        seconds: Int,
        album: String?,
    ): JsonObject? {
        val url = "$BASE/get".toHttpUrl().newBuilder()
            .addQueryParameter("track_name", title)
            .addQueryParameter("artist_name", artist)
            .apply { if (album != null) addQueryParameter("album_name", album) }
            .addQueryParameter("duration", seconds.toString())
            .build()
        val body = get(url.toString()) ?: return null
        return lyricsJson.parseToJsonElement(body) as? JsonObject
    }

    /**
     * Fuzzy fallback hits. The album narrows the search where known; a
     * search that answers empty with it is retried without, since the
     * same recording is filed under singles and compilations too. A
     * failed request is not retried — see [get].
     */
    private fun search(title: String, artist: String, album: String?): List<JsonObject> {
        fun hits(forAlbum: String?): List<JsonObject>? {
            val url = "$BASE/search".toHttpUrl().newBuilder()
                .addQueryParameter("track_name", title)
                .addQueryParameter("artist_name", artist)
                .apply { if (forAlbum != null) addQueryParameter("album_name", forAlbum) }
                .build()
            val body = get(url.toString()) ?: return null
            val array = lyricsJson.parseToJsonElement(body) as? JsonArray ?: return null
            return array.mapNotNull { it as? JsonObject }
        }
        val narrowed = hits(album) ?: return emptyList()
        if (narrowed.isNotEmpty() || album == null) return narrowed
        return hits(null).orEmpty()
    }

    /**
     * One GET through the shared lyrics client, with its short timeout.
     *
     * [lyricsGet] collapses every failure to null, a `429` with its
     * `Retry-After` included, and null is the whole answer here: no
     * retry loop, no hammering a rate-limited free service. At most the
     * exact call and one search are made per lookup, and under a rate
     * limit the second is refused the same way and the lookup returns
     * null for another source to answer.
     */
    private fun get(url: String): String? = lyricsGet(url)

    /** A record that passed [LyricsMatcher], with its ranking score. */
    private class Validated(val record: JsonObject, val rank: Double)

    private fun validated(
        record: JsonObject,
        title: String,
        artist: String,
        expectedSeconds: Double?,
        album: String?,
    ): Validated? {
        if (record.boolean("instrumental") == true) return null
        val candidate = LyricsMatcher.Candidate(
            title = record.string("trackName") ?: record.string("name") ?: return null,
            artist = record.string("artistName") ?: return null,
            album = record.string("albumName"),
            durationSeconds = record["duration"]?.jsonPrimitive?.doubleOrNull,
        )
        val match = LyricsMatcher.score(title, artist, expectedSeconds, album, candidate)
        if (!match.accepted) return null
        // Among equally good matches of the same recording, the richer
        // timing wins: word-synced over line-synced over plain. Small
        // enough never to promote a worse match over a better one.
        val richness = when {
            record.boolean("hasWordSync") == true &&
                !record.string("lyricsfile").isNullOrBlank() -> 0.03
            !record.string("syncedLyrics").isNullOrBlank() -> 0.015
            !record.string("lyricsfile").isNullOrBlank() -> 0.01
            else -> 0.0
        }
        return Validated(record, match.score + richness)
    }

    /**
     * The words of the best validated hit: timed forms first, in rank
     * order, plain only when no accepted hit carries timing. Internal
     * so tests can drive the selection without the network.
     */
    internal fun selectLines(
        hits: List<JsonObject>,
        title: String,
        artist: String,
        expectedSeconds: Double?,
        album: String?,
    ): List<LyricLine>? {
        val accepted = hits
            .mapNotNull { validated(it, title, artist, expectedSeconds, album) }
            .sortedByDescending { it.rank }
        for (hit in accepted) {
            timedLines(hit.record)?.let { return it }
        }
        for (hit in accepted) {
            plainLines(hit.record)?.let { return it }
        }
        return null
    }

    /**
     * Timed words from one record: the lyricsfile's word timing where
     * it has any, else the synced LRC, else the lyricsfile's line
     * timing (which at least states each line's end). Null when the
     * record carries no timing at all.
     */
    private fun timedLines(record: JsonObject): List<LyricLine>? {
        val fromFile = record.string("lyricsfile")
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { parseLyricsfile(it) }.getOrNull() }
            ?.takeIf { lines -> lines.any { it.text.isNotBlank() } }
        if (fromFile != null && fromFile.any { it.isWordSynced }) return fromFile
        val synced = record.string("syncedLyrics")
            ?.takeIf { it.isNotBlank() }
            ?.let(::parseLrc)
            ?.takeIf { lines -> lines.any { it.text.isNotBlank() } }
        return synced ?: fromFile
    }

    /** Untimed words, stamped zero like every plain source here. */
    private fun plainLines(record: JsonObject): List<LyricLine>? {
        val plain = record.string("plainLyrics")?.takeIf { it.isNotBlank() } ?: return null
        return plain.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { LyricLine(timeMs = 0L, text = it) }
            .toList()
            .takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.string(key: String): String? =
        this[key]?.jsonPrimitive?.contentOrNull

    private fun JsonObject.boolean(key: String): Boolean? =
        this[key]?.jsonPrimitive?.booleanOrNull

    /**
     * LRCLIB's `lyricsfile`: YAML, version 1.0, a `metadata` block and
     * a `lines` list whose entries carry `text`, `start_ms`, `end_ms`
     * and, where the contributor timed them, `words` of the same shape.
     * A word's `end_ms` is optional — it ends where the next word
     * starts, or where its line ends. A trailing `plain: |` block
     * repeats the words untimed and is not read; the record's
     * `plainLyrics` field says the same thing.
     *
     * Written by hand for this one shape rather than pulling in a YAML
     * library: the format is a fixed two-level list of scalars, and the
     * variations that matter are indentation (line items at column 0
     * or indented, word items under their `words:` key) and quoting
     * (plain, single-quoted with `''` for an apostrophe, double-quoted
     * with backslash escapes). Anything outside that shape is skipped
     * rather than guessed at, and a version other than 1.0 is refused
     * outright — the synced LRC beside it is the safer read.
     *
     * Null when there is nothing timed to read.
     */
    internal fun parseLyricsfile(yaml: String): List<LyricLine>? {
        if (yaml.isBlank()) return null

        class Word {
            var text: String? = null
            var startMs: Long? = null
            var endMs: Long? = null
        }

        class Line {
            var text: String? = null
            var startMs: Long? = null
            var endMs: Long? = null
            val words = mutableListOf<Word>()
        }

        val lines = mutableListOf<Line>()
        var section = ""
        var lineItemIndent = -1
        var wordItemIndent = -1
        var currentLine: Line? = null
        var currentWord: Word? = null
        var inWords = false

        fun field(target: Line?, word: Word?, key: String, value: String) {
            when (key) {
                "text" -> if (word != null) word.text = unquoteYaml(value) else target?.text = unquoteYaml(value)
                "start_ms" -> if (word != null) word.startMs = yamlLong(value) else target?.startMs = yamlLong(value)
                "end_ms" -> if (word != null) word.endMs = yamlLong(value) else target?.endMs = yamlLong(value)
            }
        }

        for (raw in yaml.lineSequence()) {
            if (raw.isBlank()) continue
            val indent = raw.indexOfFirst { it != ' ' }.takeIf { it >= 0 } ?: continue
            val content = raw.trim()
            if (content.startsWith("#")) continue

            // A top-level key ends whatever block came before it,
            // the plain-text block included.
            if (indent == 0 && !content.startsWith("-")) {
                val key = content.substringBefore(':').trim()
                val value = content.substringAfter(':', "").trim()
                when (key) {
                    "version" -> if (unquoteYaml(value) != "1.0") return null
                    "metadata", "lines", "plain" -> section = key
                    else -> section = ""
                }
                currentLine = null
                currentWord = null
                inWords = false
                continue
            }

            when (section) {
                "metadata" -> {
                    if (content.startsWith("instrumental:") &&
                        content.substringAfter(':').trim() == "true"
                    ) {
                        return null
                    }
                }
                "lines" -> {
                    if (content == "-" || content.startsWith("- ")) {
                        val rest = content.drop(1).trim()
                        // Word items sit deeper than line items: their
                        // `words:` key is inside the line's mapping.
                        if (inWords && currentLine != null && indent > lineItemIndent) {
                            val word = Word()
                            currentLine?.words?.add(word)
                            currentWord = word
                            wordItemIndent = indent
                            val (key, value) = yamlKeyValue(rest)
                            if (key != null) field(null, word, key, value)
                        } else {
                            val line = Line()
                            lines += line
                            currentLine = line
                            currentWord = null
                            inWords = false
                            lineItemIndent = indent
                            val (key, value) = yamlKeyValue(rest)
                            if (key != null) field(line, null, key, value)
                        }
                        continue
                    }
                    val (key, value) = yamlKeyValue(content)
                    if (key == null) continue
                    when {
                        key == "words" -> {
                            inWords = true
                            currentWord = null
                        }
                        // A word's fields sit deeper than its item dash;
                        // anything shallower belongs to the line again.
                        inWords && currentWord != null && indent > wordItemIndent ->
                            field(null, currentWord, key, value)
                        else -> {
                            inWords = false
                            currentWord = null
                            field(currentLine, null, key, value)
                        }
                    }
                }
                // "plain" and unknown sections: content, not structure.
                else -> Unit
            }
        }

        val built = lines.mapNotNull { line ->
            val lineStart = line.startMs ?: return@mapNotNull null
            val timedWords = line.words
                .filter { !it.text.isNullOrEmpty() && it.startMs != null }
                .sortedBy { it.startMs }
            val runs = timedWords.mapIndexed { index, word ->
                val start = word.startMs ?: lineStart
                val end = word.endMs?.takeIf { it >= start }
                    ?: timedWords.getOrNull(index + 1)?.startMs?.takeIf { it > start }
                    ?: line.endMs?.takeIf { it > start }
                    ?: start + WORD_FALLBACK_MS
                // Raw text, trailing space and all: the spacing is
                // what tells [wordsFromRuns] where words end and
                // syllables carry on.
                TimedRun(start, end, word.text.orEmpty())
            }
            val words = wordsFromRuns(runs)
            val text = line.text?.trim()?.takeIf { it.isNotEmpty() }
                ?: words.joinToString(" ") { it.text }.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            LyricLine(
                timeMs = minOf(lineStart, words.firstOrNull()?.startMs ?: lineStart),
                text = text,
                words = words,
                sungUntilMs = line.endMs?.takeIf { it > lineStart },
            )
        }.sortedBy { it.timeMs }
        if (built.isEmpty()) return null
        return built.withInstrumentalGaps()
    }

    /** `key: value` split at the first colon, or nulls when there is none. */
    private fun yamlKeyValue(content: String): Pair<String?, String> {
        val colon = content.indexOf(':')
        if (colon <= 0) return null to ""
        val key = content.substring(0, colon).trim()
        if (key.any { it.isWhitespace() }) return null to ""
        return key to content.substring(colon + 1).trim()
    }

    private fun yamlLong(value: String): Long? =
        value.trim().toLongOrNull() ?: value.trim().toDoubleOrNull()?.toLong()

    /** A YAML scalar: plain, single-quoted, or double-quoted. */
    private fun unquoteYaml(value: String): String {
        val scalar = value.trim()
        if (scalar.length >= 2 && scalar.first() == '\'' && scalar.last() == '\'') {
            return scalar.substring(1, scalar.length - 1).replace("''", "'")
        }
        if (scalar.length >= 2 && scalar.first() == '"' && scalar.last() == '"') {
            val inner = scalar.substring(1, scalar.length - 1)
            val out = StringBuilder(inner.length)
            var index = 0
            while (index < inner.length) {
                val char = inner[index]
                if (char != '\\' || index + 1 >= inner.length) {
                    out.append(char)
                    index++
                    continue
                }
                when (val escaped = inner[index + 1]) {
                    'n' -> { out.append('\n'); index += 2 }
                    't' -> { out.append('\t'); index += 2 }
                    'r' -> { out.append('\r'); index += 2 }
                    'u' -> {
                        val hex = inner.substring(index + 2, minOf(index + 6, inner.length))
                        val code = hex.toIntOrNull(16)
                        if (code != null && hex.length == 4) {
                            out.append(code.toChar())
                            index += 6
                        } else {
                            out.append(escaped)
                            index += 2
                        }
                    }
                    else -> { out.append(escaped); index += 2 }
                }
            }
            return out.toString()
        }
        return scalar
    }

    private const val WORD_FALLBACK_MS = 500L

    /**
     * `[mm:ss.xx] words`. Metadata tags carry no timestamp and fall out on
     * their own. A stamp with no words marks an instrumental break; those are
     * kept, but only where the silence is long enough to be worth showing —
     * otherwise the line would blink out between two sung phrases. A stamp
     * with nothing after it closes the final line, so it always survives.
     */
    fun parseLrc(lrc: String): List<LyricLine> {
        // `[bg:…]` rows carry no line stamp of their own; each rides on the
        // stamped row above it, see [lrcRows].
        val all = lrcRows(lrc) { STAMP.containsMatchIn(it) }.asSequence().flatMap { row ->
            val line = row.line
            // `[00:12.00][00:45.00]Chorus` is one line sung at each stamp: the
            // compressed form many LRC files use for a repeated chorus.
            // Some writers put a space between the stamps; only words end the run.
            val stamps = generateSequence(STAMP.find(line)) { previous ->
                STAMP.find(line, previous.range.last + 1)?.takeIf {
                    line.substring(previous.range.last + 1, it.range.first).isBlank()
                }
            }.toList()
            if (stamps.isEmpty()) return@flatMap emptySequence()
            val body = line.substring(stamps.last().range.last + 1)
            // Detect the RTL marker that was written by [toEnhancedLrc].
            val (marked, alignment) = stripAlignmentMarker(body)
            // An enhanced-LRC duet names its singer after the stamp — `v1:`,
            // `v2:` — which is not part of the words. Kept read as text, every
            // line of such a file (embedded ones especially) opened with it.
            val voice = VOICE_TAG.find(marked)
            val text = voice?.let { marked.substring(it.range.last + 1) } ?: marked
            val singer = voice?.groupValues?.get(1)?.lowercase()
            val sung = stamps.map { match ->
                val (minutes, seconds, fraction) = match.destructured
                // Two digits mean centiseconds, three mean milliseconds.
                val fractionMs = when (fraction.length) {
                    2 -> fraction.toLong() * 10
                    3 -> fraction.toLong()
                    else -> 0L
                }
                singer to LyricLine(
                    timeMs = minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fractionMs,
                    // Stripped rather than rebuilt from the runs below: the spacing
                    // and punctuation between two words belong to the line, and
                    // re-joining the words with single spaces would quietly rewrite
                    // a line that never had them.
                    text = EnhancedLrc.decodeEntities(text.replace(WORD_STAMP, "")).trim(),
                    words = parseWordRuns(text),
                    alignment = alignment,
                )
            }
            if (row.backgrounds.isEmpty()) return@flatMap sung.asSequence()
            val backed = sung.map { (voice, lyric) -> voice to lyric.withBackgroundRows(row.backgrounds) }
            // A timed backing vocal belongs to one singing of a repeated line,
            // the last one to start before it; untimed, it goes under each.
            val backing = backed.first().second.background
            val owner = if (backing?.isWordSynced == true) {
                backed.indexOfLast { it.second.timeMs <= backing.timeMs }.coerceAtLeast(0)
            } else {
                -1
            }
            backed.mapIndexed { index, pair ->
                if (owner < 0 || index == owner) pair else sung[index]
            }.asSequence()
        }.sortedBy { it.second.timeMs }.toList()
            .let { voiced ->
                if (voiced.none { it.first != null }) return@let voiced.map { it.second }
                // Sides from the singers, the same rule TTML duets are laid out by.
                val sides = lineAlignments(voiced.map { it.first }, emptyMap())
                voiced.mapIndexed { i, (voice, line) -> if (voice == null) line else line.copy(alignment = sides[i]) }
            }

        val kept = all.filterIndexed { index, line ->
            if (!line.isGap) return@filterIndexed true
            // A trailing stamp closes off the last line — that's the outro.
            val next = all.getOrNull(index + 1) ?: return@filterIndexed true
            next.timeMs - line.timeMs >= MIN_GAP_MS
        }

        // Nothing stands for the intro — LRC files start at the first sung
        // word — so give the run-up its own break when it's long enough.
        val first = kept.firstOrNull() ?: return kept
        return if (!first.isGap && first.timeMs >= MIN_GAP_MS) {
            listOf(LyricLine(0L, "")) + kept
        } else {
            kept
        }
    }

    /**
     * Strip the alignment marker written by [toEnhancedLrc] and return the
     * clean body along with the recovered alignment.
     *
     * The marker is `<R>` — a word-stamp-looking token that never appears in
     * genuine A2 output (word stamps use `<mm:ss.xx>`, not bare `<R>`). It sits
     * at the very start of the body, before the first real stamp.
     */
    private fun stripAlignmentMarker(body: String): Pair<String, LyricAlignment> {
        if (body.startsWith(ALIGNMENT_MARKER)) {
            return body.substringAfter(ALIGNMENT_MARKER) to LyricAlignment.End
        }
        return body to LyricAlignment.Start
    }

    private const val ALIGNMENT_MARKER = "<R>"

    /**
     * YouTube Music titles are noisy — "(From "Raees")", "| Official Video",
     * "(Lyrical)" — and LRCLIB matches on the plain song name.
     */
    private fun String.clean(): String = this
        .replace(NOISE, " ")
        .substringBefore(" | ")
        .replace(Regex("\\s+"), " ")
        .trim()
        .ifBlank { this }

    /**
     * The `<mm:ss.xx>` runs of an "enhanced" A2 line, as words.
     *
     * Each run ends where the next one starts, which is why a line written by
     * [toEnhancedLrc] closes with a bare stamp: that last one names no word, it
     * just states where the previous one stopped. A run with no text is
     * therefore a terminator rather than a word, here and in the files other
     * A2 writers produce.
     *
     * Empty for a plain line, which is what keeps [LyricLine.isWordSynced]
     * honest — a line-synced source stays line-synced through this.
     */
    private fun parseWordRuns(body: String): List<LyricWord> {
        val marks = WORD_STAMP.findAll(body).toList()
        if (marks.isEmpty()) return emptyList()
        val runs = marks.mapIndexed { index, mark ->
            val until = marks.getOrNull(index + 1)?.range?.first ?: body.length
            msOf(mark) to body.substring(mark.range.last + 1, until)
        }
        // The next run's stamp is this one's end — including when that run is
        // the closing terminator, which is the only thing that gives the last
        // word of a line an end at all. A run with no space after it is one
        // syllable of a word that carries on, which is how [toEnhancedLrc]
        // writes a word whose syllables were timed apart.
        return wordsFromRuns(
            runs.mapIndexed { index, (startMs, text) ->
                TimedRun(startMs, runs.getOrNull(index + 1)?.first ?: startMs, EnhancedLrc.decodeEntities(text))
            }.withoutClosingStamps(),
        )
    }

    /**
     * The body of a `[bg:…]` row as the backing line it is: its own words and
     * stamps where it has them, else its text at [leadMs], the stamp of the
     * line it answers. Null when it carries no words.
     */
    internal fun backgroundLine(body: String, leadMs: Long): LyricLine? {
        val text = EnhancedLrc.decodeEntities(body.replace(WORD_STAMP, "")).trim()
        if (text.isEmpty()) return null
        val words = parseWordRuns(body)
        return LyricLine(timeMs = words.firstOrNull()?.startMs ?: leadMs, text = text, words = words)
    }

    private fun msOf(mark: MatchResult): Long {
        val (minutes, seconds, fraction) = mark.destructured
        val fractionMs = when (fraction.length) {
            2 -> fraction.toLong() * 10
            3 -> fraction.toLong()
            else -> 0L
        }
        return minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fractionMs
    }

    private val STAMP = Regex("""\[(\d{1,2}):(\d{2})[.:](\d{2,3})]""")
    private val VOICE_TAG = Regex("""^\s*(v\d+):\s*""", RegexOption.IGNORE_CASE)
    private val WORD_STAMP = Regex("""<(\d{1,3}):(\d{2})[.:](\d{2,3})>""")
    // Packaging only. A version bracket — "(Remix)", "[Live]" — stays:
    // it names a different recording, and [LyricsMatcher] needs it to
    // tell that recording's hits from the original's.
    private val NOISE = Regex(
        """[(\[]\s*(?:from|feat\.?|official|lyrical|video|audio)[^)\]]*[)\]]|""" +
            """\b(?:official (?:video|audio|music video)|lyrical|full song|4k video)\b""",
        RegexOption.IGNORE_CASE,
    )
}
