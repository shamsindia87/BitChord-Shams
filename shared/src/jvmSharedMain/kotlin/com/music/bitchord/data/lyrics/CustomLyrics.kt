package com.music.bitchord.data.lyrics

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Lyrics and translations the listener typed or pasted themselves, kept per
 * song so reopening it brings their words back. Either half may be present
 * alone: custom lyrics replace the fetched sheet; a custom translation is
 * drawn under the original lines, advancing on the same clock.
 *
 * Text may be LRC (`[mm:ss.xx]line`, enhanced word stamps too) or plain
 * lines. Plain translation lines map onto the originals by order; stamped
 * ones map by nearest timestamp.
 */
object CustomLyrics {
    @Serializable
    data class Entry(
        val lyrics: String = "",
        val translation: String = "",
    ) {
        val isEmpty: Boolean get() = lyrics.isBlank() && translation.isBlank()
    }

    /** Where entries live — the app's files/cache dir. Null disables storage. */
    @Volatile
    var storeDir: File? = null

    private val json = Json { ignoreUnknownKeys = true }
    private val stampRegex = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")

    fun get(trackId: String): Entry? {
        val file = fileFor(trackId) ?: return null
        if (!file.isFile) return null
        return runCatching { json.decodeFromString<Entry>(file.readText()) }
            .getOrNull()?.takeUnless { it.isEmpty }
    }

    fun save(trackId: String, entry: Entry) {
        val file = fileFor(trackId) ?: return
        runCatching {
            if (entry.isEmpty) {
                file.delete()
            } else {
                file.parentFile?.mkdirs()
                file.writeText(json.encodeToString(entry))
            }
        }
    }

    fun clear(trackId: String) = save(trackId, Entry())

    private fun fileFor(trackId: String): File? {
        val root = storeDir ?: return null
        if (trackId.isBlank()) return null
        val name = MessageDigest.getInstance("SHA-256")
            .digest(trackId.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        return File(File(root, "custom_lyrics"), "$name.json")
    }

    /**
     * Parses pasted text into timed lines. Enhanced LRC keeps its word
     * stamps; ordinary LRC lines keep their line stamps (several stamps on
     * one line repeat it, as LRC allows); metadata tags are skipped. Text
     * with no stamps at all comes back as untimed lines at time 0 in order —
     * callers map those by position.
     */
    fun parse(text: String): List<LyricLine> {
        val enhanced = EnhancedLrc.parse(text)
        if (enhanced.isNotEmpty()) return enhanced
        val stamped = mutableListOf<LyricLine>()
        val plain = mutableListOf<String>()
        text.lineSequence().forEach { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@forEach
            // Stamps only count at the start of the line, possibly repeated.
            val leading = mutableListOf<MatchResult>()
            var rest = line
            while (true) {
                val match = stampRegex.matchAt(rest, 0) ?: break
                leading += match
                rest = rest.substring(match.range.last + 1)
            }
            when {
                leading.isNotEmpty() -> {
                    val words = rest.trim()
                    if (words.isNotEmpty()) {
                        leading.forEach { stamped += LyricLine(stampMs(it), words) }
                    }
                }
                // [ti:...], [ar:...] and friends are metadata, not lyrics.
                line.startsWith("[") && line.contains(':') && line.endsWith("]") -> Unit
                else -> plain += line
            }
        }
        if (stamped.isNotEmpty()) return stamped.sortedBy { it.timeMs }
        return plain.map { LyricLine(0L, it) }
    }

    fun hasTimestamps(text: String): Boolean =
        text.lineSequence().any { stampRegex.matchAt(it.trim(), 0) != null }

    private fun stampMs(match: MatchResult): Long {
        val minutes = match.groupValues[1].toLong()
        val seconds = match.groupValues[2].toLong()
        val fraction = match.groupValues[3]
        val fractionMs = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 100
            2 -> fraction.toLong() * 10
            else -> fraction.take(3).toLong()
        }
        return (minutes * 60 + seconds) * 1000 + fractionMs
    }

    /**
     * Lays a custom translation under [original]: one output line per
     * original line, same timestamps, so the sub-line advances with the song.
     * Stamped translations match by nearest timestamp (within 2s, else the
     * original text stands); plain ones map by order, extra lines dropped
     * and missing ones left as the original.
     */
    fun mapTranslation(original: List<LyricLine>, translationText: String): List<LyricLine>? {
        if (original.isEmpty() || translationText.isBlank()) return null
        val parsed = parse(translationText)
        if (parsed.isEmpty()) return null
        val texts: List<String?> = if (hasTimestamps(translationText)) {
            original.map { line ->
                parsed.minByOrNull { kotlin.math.abs(it.timeMs - line.timeMs) }
                    ?.takeIf { kotlin.math.abs(it.timeMs - line.timeMs) <= 2_000L }
                    ?.text
            }
        } else {
            original.indices.map { parsed.getOrNull(it)?.text }
        }
        if (texts.all { it.isNullOrBlank() }) return null
        return original.mapIndexed { index, line ->
            val text = texts[index]?.takeIf { it.isNotBlank() } ?: line.text
            line.copy(
                text = text,
                words = if (line.words.isEmpty() || text.isEmpty()) {
                    emptyList()
                } else {
                    listOf(LyricWord(line.words.first().startMs, line.words.last().endMs, text))
                },
                timingSource = line.takeIf { it.isWordSynced },
                background = null,
            )
        }
    }
}
