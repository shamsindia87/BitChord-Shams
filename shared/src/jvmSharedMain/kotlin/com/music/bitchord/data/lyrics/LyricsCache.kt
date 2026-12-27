package com.music.bitchord.data.lyrics

import kotlinx.serialization.Serializable
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Lyrics kept on disk, so a song played twice is fetched once — and a song
 * played offline still has its words.
 *
 * One file per track under [dir], which the caller chooses: this class knows
 * nothing of Android contexts or desktop data folders, only [File], so the
 * same cache serves both applications and a test can point it at a temporary
 * directory. Reads never touch the network; that is the point of them.
 *
 * A lookup has three answers, and they are kept distinct because they call
 * for different behaviour. [Lookup.Hit] is lyrics in hand. [Lookup.Negative]
 * is a remembered "nobody had this" — worth remembering, since every source
 * being raced again for a track none of them carry is the commonest waste
 * in the whole lookup. And null is no memory at all: never asked, or asked
 * so long ago the answer has expired. Positive answers keep for
 * [positiveTtlMs] (thirty days by default — lyrics rarely improve, and when
 * a better entry appears a month is soon enough to find it), negative ones
 * for [negativeTtlMs] (seven days — a missing song is likelier to turn up
 * than a found one is to change).
 *
 * The key is the video id together with the normalised title and artist.
 * The id alone would be steadier, but the same id is occasionally re-titled,
 * and two different recordings can share a title; the three together name
 * what was actually asked for. Normalising — case folded, punctuation and
 * spacing set aside — means "Bohemian Rhapsody" and "bohemian  rhapsody!"
 * are one entry, not two.
 *
 * [LyricLine] itself is not serializable and carries lazy layout state that
 * should not be written down, so lines are stored through small mirror
 * types below and rebuilt on read, words, syllables, answering vocals and
 * alignment included. A file that will not decode is deleted and reported
 * as no memory: a corrupt cache must never be worse than an empty one.
 *
 * Every operation takes the same lock. Lookups race by design in this
 * codebase, and two writers renaming over one file — or a prune deleting a
 * file mid-read — are exactly the failures a cache is supposed to prevent,
 * not cause. Writes go to a temporary file first and are renamed into
 * place, so a process killed mid-write leaves the old entry or none, never
 * half of one.
 */
class LyricsCache(
    private val dir: File,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    private val positiveTtlMs: Long = DEFAULT_POSITIVE_TTL_MS,
    private val negativeTtlMs: Long = DEFAULT_NEGATIVE_TTL_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive" }
        require(positiveTtlMs >= 0) { "positiveTtlMs must not be negative" }
        require(negativeTtlMs >= 0) { "negativeTtlMs must not be negative" }
    }

    /** What the cache remembers about a track. See the class note. */
    sealed interface Lookup {
        /** Lyrics, and the name of the source that supplied them. */
        data class Hit(val source: String, val lines: List<LyricLine>) : Lookup

        /** Every source was asked recently and none had this track. */
        data object Negative : Lookup
    }

    private val lock = ReentrantLock()

    /**
     * The remembered answer for this track, or null when there is none worth
     * acting on — never stored, expired (and now forgotten), or unreadable.
     */
    fun get(videoId: String?, title: String, artist: String): Lookup? = lock.withLock {
        val file = fileFor(videoId, title, artist)
        if (!file.isFile) return null
        val stored = decode(file)
        if (stored == null) {
            file.delete()
            return null
        }
        val ttl = if (stored.negative) negativeTtlMs else positiveTtlMs
        val age = (clock() - stored.storedAtMs).coerceAtLeast(0)
        if (age > ttl) {
            file.delete()
            return null
        }
        if (stored.negative) {
            Lookup.Negative
        } else {
            val lines = stored.lines.map { it.toLyricLine() }
            if (lines.isEmpty()) {
                file.delete()
                null
            } else {
                Lookup.Hit(source = stored.source.orEmpty(), lines = lines)
            }
        }
    }

    /** Remembers [lines] from [source] for this track, replacing any older answer. */
    fun put(
        videoId: String?,
        title: String,
        artist: String,
        source: String,
        lines: List<LyricLine>,
    ) {
        if (lines.isEmpty()) {
            putNegative(videoId, title, artist)
            return
        }
        lock.withLock {
            write(
                fileFor(videoId, title, artist),
                Stored(
                    storedAtMs = clock(),
                    negative = false,
                    source = source,
                    lines = lines.map { StoredLine.of(it) },
                ),
            )
            pruneOverflowLocked()
        }
    }

    /** Remembers that nobody had this track, for [negativeTtlMs]. */
    fun putNegative(videoId: String?, title: String, artist: String) {
        lock.withLock {
            write(
                fileFor(videoId, title, artist),
                Stored(storedAtMs = clock(), negative = true),
            )
            pruneOverflowLocked()
        }
    }

    /** Forgets one track, whatever was remembered about it. */
    fun remove(videoId: String?, title: String, artist: String) {
        lock.withLock { fileFor(videoId, title, artist).delete() }
    }

    /** Forgets everything. */
    fun clear() {
        lock.withLock { entryFiles().forEach { it.delete() } }
    }

    /** How many tracks are remembered, expired ones included until pruned. */
    fun size(): Int = lock.withLock { entryFiles().size }

    /**
     * Drops expired entries, then the oldest survivors until at most
     * [maxEntries] remain. The overflow half also runs after every write;
     * this full version is for start-up, when expiry is likeliest to have
     * piled up — it reads every entry, which a write should not have to.
     */
    fun prune() {
        lock.withLock { pruneLocked() }
    }

    /**
     * The cheap half of pruning, after a write: over the cap, the oldest
     * files go. Age is read from the file's modified time, which [write]
     * sets to the moment the entry was stored, so no entry is decoded
     * just to decide whether another may stay.
     */
    private fun pruneOverflowLocked() {
        val files = entryFiles()
        if (files.size <= maxEntries) return
        files.sortedBy { it.lastModified() }
            .take(files.size - maxEntries)
            .forEach { it.delete() }
    }

    private fun pruneLocked() {
        val now = clock()
        val survivors = mutableListOf<Pair<File, Long>>()
        for (file in entryFiles()) {
            val stored = decode(file)
            if (stored == null) {
                file.delete()
                continue
            }
            val ttl = if (stored.negative) negativeTtlMs else positiveTtlMs
            if ((now - stored.storedAtMs).coerceAtLeast(0) > ttl) {
                file.delete()
            } else {
                survivors += file to stored.storedAtMs
            }
        }
        if (survivors.size <= maxEntries) return
        survivors.sortBy { it.second }
        survivors.take(survivors.size - maxEntries).forEach { it.first.delete() }
    }

    private fun entryFiles(): List<File> =
        dir.listFiles { file -> file.isFile && file.name.endsWith(SUFFIX) }?.toList().orEmpty()

    private fun fileFor(videoId: String?, title: String, artist: String): File {
        val key = buildString {
            append("v:").append(videoId?.trim().orEmpty())
            append("|t:").append(normalize(title))
            append("|a:").append(normalize(artist))
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(key.toByteArray(Charsets.UTF_8))
        val name = digest.joinToString("") { "%02x".format(it.toInt() and 0xff) } + SUFFIX
        return File(dir, name)
    }

    /** Case folded, punctuation and spacing set aside, words kept. */
    private fun normalize(text: String): String = text.lowercase(Locale.ROOT)
        .map { if (it.isLetterOrDigit()) it else ' ' }
        .joinToString("")
        .split(' ')
        .filter { it.isNotEmpty() }
        .joinToString(" ")

    private fun decode(file: File): Stored? = runCatching {
        val stored = lyricsJson.decodeFromString<Stored>(file.readText(Charsets.UTF_8))
        stored.takeIf { it.version == VERSION }
    }.getOrNull()

    private fun write(file: File, stored: Stored) {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val temp = File(dir, file.name + ".tmp")
            temp.writeText(lyricsJson.encodeToString(Stored.serializer(), stored), Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                // Some filesystems will not rename over an existing file.
                file.delete()
                if (!temp.renameTo(file)) temp.delete()
            }
            // The stored moment, not the write moment, is the entry's age
            // for pruning — and with an injected clock the two differ.
            file.setLastModified(stored.storedAtMs)
        }
    }

    @Serializable
    private data class Stored(
        val version: Int = VERSION,
        val storedAtMs: Long,
        val negative: Boolean,
        val source: String? = null,
        val lines: List<StoredLine> = emptyList(),
    )

    /**
     * [LyricLine] as written down. [background] and [timingSource] nest, but
     * only so deep — a background line never carries its own background, and
     * the depth cap is there so a pathological line cannot make the file
     * (or the rebuild) recurse without end.
     */
    @Serializable
    private data class StoredLine(
        val timeMs: Long,
        val text: String,
        val words: List<StoredWord> = emptyList(),
        val sungUntilMs: Long? = null,
        val background: StoredLine? = null,
        val alignment: String = LyricAlignment.Start.name,
        val timingSource: StoredLine? = null,
    ) {
        fun toLyricLine(): LyricLine = LyricLine(
            timeMs = timeMs,
            text = text,
            words = words.map { it.toLyricWord() },
            sungUntilMs = sungUntilMs,
            background = background?.toLyricLine(),
            alignment = LyricAlignment.entries.firstOrNull { it.name == alignment }
                ?: LyricAlignment.Start,
            timingSource = timingSource?.toLyricLine(),
        )

        companion object {
            fun of(line: LyricLine, depth: Int = 0): StoredLine = StoredLine(
                timeMs = line.timeMs,
                text = line.text,
                words = line.words.map { StoredWord.of(it) },
                sungUntilMs = line.sungUntilMs,
                background = line.background
                    ?.takeIf { depth < MAX_DEPTH }
                    ?.let { of(it, depth + 1) },
                alignment = line.alignment.name,
                timingSource = line.timingSource
                    ?.takeIf { depth < MAX_DEPTH }
                    ?.let { of(it, depth + 1) },
            )
        }
    }

    @Serializable
    private data class StoredWord(
        val startMs: Long,
        val endMs: Long,
        val text: String,
        val syllables: List<StoredSyllable> = emptyList(),
    ) {
        fun toLyricWord(): LyricWord = LyricWord(
            startMs = startMs,
            endMs = endMs,
            text = text,
            syllables = syllables.map {
                LyricSyllable(it.startMs, it.endMs, it.startChar, it.endChar)
            },
        )

        companion object {
            fun of(word: LyricWord): StoredWord = StoredWord(
                startMs = word.startMs,
                endMs = word.endMs,
                text = word.text,
                syllables = word.syllables.map {
                    StoredSyllable(it.startMs, it.endMs, it.startChar, it.endChar)
                },
            )
        }
    }

    @Serializable
    private data class StoredSyllable(
        val startMs: Long,
        val endMs: Long,
        val startChar: Int,
        val endChar: Int,
    )

    companion object {
        const val DEFAULT_MAX_ENTRIES = 500
        const val DEFAULT_POSITIVE_TTL_MS = 30L * 24 * 60 * 60 * 1000
        const val DEFAULT_NEGATIVE_TTL_MS = 7L * 24 * 60 * 60 * 1000

        private const val VERSION = 1
        private const val SUFFIX = ".lyrics.json"
        private const val MAX_DEPTH = 4
    }
}
