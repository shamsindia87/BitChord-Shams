package com.music.bitchord.data.lyrics

import com.music.bitchord.data.Http
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.async
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Lightweight, on-demand lyric translation.
 *
 * Translation models are deliberately not installed on the device. A model for
 * every app language would cost tens of megabytes each; translated lyric text
 * is normally only a few kilobytes. Requests are batched and the compact result
 * is kept in a bounded cache under [Context.getCacheDir], so Android may reclaim
 * it and the feature can never grow without limit.
 */
object LyricsTranslation {
    sealed interface Result {
        data class Translated(
            val lines: List<LyricLine>,
            val sourceLanguage: String,
            val fromCache: Boolean,
        ) : Result

        data class SameLanguage(val language: String) : Result
        data object Unavailable : Result
    }

    sealed interface RomanizationResult {
        data class Romanized(
            val lines: List<LyricLine>,
            val sourceLanguage: String,
            val fromCache: Boolean,
        ) : RomanizationResult

        data object AlreadyRomanized : RomanizationResult
        data object Unavailable : RomanizationResult
    }

    private const val ENDPOINT = "https://translate.googleapis.com/translate_a/single"

    // Optional Gemini translation (user's own API key, set in Settings).
    // Blank key = the Google web endpoint below, exactly as before.
    // Active free-tier Flash models (checked against Google's model docs
    // 2026-12-28; the 2.5 Flash line is deprecated/routed, so it is not used).
    const val GEMINI_MODEL_FLASH_LITE = "gemini-3.5-flash-lite"
    const val GEMINI_MODEL_FLASH = "gemini-3.8-flash"
    const val GEMINI_MODEL_FLASH_36 = "gemini-3.6-flash"
    const val GEMINI_MODEL_FLASH_LITE_31 = "gemini-3.1-flash-lite"

    /** Fallback order after the listener's chosen model. */
    val GEMINI_MODEL_CHAIN: List<String> = listOf(
        GEMINI_MODEL_FLASH_LITE,
        GEMINI_MODEL_FLASH,
        GEMINI_MODEL_FLASH_36,
        GEMINI_MODEL_FLASH_LITE_31,
    )

    /** Chosen model first, then the rest of the active free chain. */
    internal fun geminiModelChain(selected: String): List<String> {
        val first = selected.trim().takeIf { it in GEMINI_MODEL_CHAIN }
            ?: GEMINI_MODEL_FLASH_LITE
        return listOf(first) + GEMINI_MODEL_CHAIN.filter { it != first }
    }

    /**
     * Cache namespace for a Gemini answer. Deliberately not per-model: a
     * translation produced by a fallback model must hit the cache next time
     * instead of spending another API call.
     */
    internal fun geminiCacheTarget(target: String): String = "$target|gemini"
    private const val GEMINI_ENDPOINT =
        "https://generativelanguage.googleapis.com/v1beta/models/%s:generateContent"

    enum class Provider { GOOGLE, GEMINI, CUSTOM }

    /** Which translator the listener picked in Settings. */
    @Volatile
    var provider: Provider = Provider.GOOGLE

    /** The listener's own Gemini API key; never logged, never bundled. */
    @Volatile
    var geminiApiKey: String = ""

    @Volatile
    var geminiModel: String = GEMINI_MODEL_FLASH_LITE
    private const val INPUT_TOOLS_ENDPOINT = "https://inputtools.google.com/request"
    // Version 3 invalidates answers cached before the Latin-script retry existed;
    // otherwise a song that once came back untranslated would never take the
    // repaired path after the app is updated.
    private const val CACHE_VERSION = 3
    private const val CACHE_DIRECTORY = "lyrics_translation_v3"
    private const val MAX_CACHE_BYTES = 2L * 1024L * 1024L
    private const val MAX_BATCH_CHARS = 3_500
    private const val MAX_PARALLEL_REQUESTS = 2
    // Input Tools changes ASCII digits to the destination script, so match the
    // private-use wrapper rather than assuming the counter remains ASCII.
    // Either private-use character closes it: a Chinese answer (zh-CN, zh-TW)
    // comes back with the closing U+E001 turned into a second U+E000, and a
    // marker that never closed left the whole song as one part, so every
    // translation into Chinese came back Unavailable.
    private val markerRegex = Regex("\\uE000[^\\uE000\\uE001]*[\\uE000\\uE001]")

    /** A batch's answer, cut back into one string per line it was sent. */
    internal fun splitMarked(body: String): List<String> = body.split(markerRegex).map(String::trim)
    private val json = Json { ignoreUnknownKeys = true }
    private val diskMutex = Mutex()
    private val memory = object {
        private val entries = object : LinkedHashMap<String, CachedTranslation>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: Map.Entry<String, CachedTranslation>) = size > 12
        }

        @Synchronized fun get(key: String): CachedTranslation? = entries[key]

        @Synchronized fun put(key: String, value: CachedTranslation) {
            entries[key] = value
        }
    }

    /**
     * Where translated lyrics are kept between runs — the phone's cache
     * directory, the desktop's media cache. Null keeps them in memory only.
     */
    @Volatile
    var cacheDir: File? = null
    private val client by lazy {
        Http.client.newBuilder()
            .callTimeout(12, TimeUnit.SECONDS)
            .connectTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    // A whole song in one Gemini request takes longer than a Google batch.
    private val geminiClient by lazy {
        Http.client.newBuilder()
            .callTimeout(45, TimeUnit.SECONDS)
            .connectTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    @Serializable
    private data class CachedTranslation(
        val version: Int = CACHE_VERSION,
        val sourceLanguage: String,
        val targetLanguage: String,
        val texts: List<String>,
    )

    private data class TextSlot(
        val lineIndex: Int,
        val background: Boolean,
        val text: String,
        val sectionHeader: Boolean,
    )

    private data class Batch(
        val slots: List<TextSlot>,
        val payload: String,
    )

    internal data class BatchAnswer(
        val translations: List<String>,
        val sourceLanguage: String,
        val sourceWeight: Int,
    )

    suspend fun translate(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageTag: String,
    ): Result {
        // Sent as given rather than reduced to a base language: zh-CN and
        // zh-TW are the same language in two scripts, and canonicalising either
        // to "zh" hands back Simplified whichever one was asked for. The
        // narrowing is still done, but only where it belongs — in
        // [sameLanguage], which is asking a different question.
        val target = targetLanguageTag.trim()
        if (target.isBlank() || lines.isEmpty()) return Result.Unavailable

        val slots = flatten(lines)
        if (slots.isEmpty()) return Result.Unavailable

        // Gemini first when the listener supplied a key. Its cache key is
        // namespaced by provider (not model), so a Google answer cached
        // earlier is never served as a Gemini one (or the reverse), while a
        // fallback model's answer still hits the cache. Only when every
        // model in the chain fails does this fall through to Google.
        // The listener's own translation, when they picked Custom and saved
        // one for this song. No custom text saved: fall through to Google
        // rather than showing nothing.
        if (provider == Provider.CUSTOM) {
            val custom = CustomLyrics.get(trackId)?.translation.orEmpty()
            CustomLyrics.mapTranslation(lines, custom)?.let { mapped ->
                return Result.Translated(mapped, sourceLanguage = "custom", fromCache = true)
            }
        }

        val apiKey = geminiApiKey.trim()
        if (provider == Provider.GEMINI && apiKey.isNotEmpty()) {
            val chain = geminiModelChain(geminiModel)
            val geminiKey = cacheKey(trackId, geminiCacheTarget(target), slots)
            cachedResult(lines, slots, target, geminiKey)?.let { return it }
            // Answers cached by the earlier per-model key still count; the
            // first hit is re-stored under the shared key below via memory.
            for (legacyModel in chain) {
                val legacyKey = cacheKey(trackId, "$target|gemini:$legacyModel", slots)
                val legacy = memory.get(legacyKey) ?: readCache(legacyKey)
                if (legacy != null && legacy.version == CACHE_VERSION &&
                    legacy.texts.size == slots.size
                ) {
                    memory.put(geminiKey, legacy)
                    writeCache(geminiKey, legacy)
                    cachedResult(lines, slots, target, geminiKey)?.let { return it }
                    break
                }
            }
            val answer = requestGeminiChain(apiKey, chain, slots, target)
            if (answer != null) {
                val entry = CachedTranslation(
                    sourceLanguage = answer.sourceLanguage,
                    targetLanguage = target,
                    texts = answer.translations,
                )
                memory.put(geminiKey, entry)
                writeCache(geminiKey, entry)
                return if (sameLanguage(answer.sourceLanguage, target)) {
                    Result.SameLanguage(answer.sourceLanguage)
                } else {
                    Result.Translated(
                        lines = rebuild(lines, slots, answer.translations),
                        sourceLanguage = answer.sourceLanguage,
                        fromCache = false,
                    )
                }
            }
        }

        val cacheKey = cacheKey(trackId, target, slots)
        val cached = memory.get(cacheKey) ?: readCache(cacheKey)?.also {
            memory.put(cacheKey, it)
        }
        if (cached != null && cached.version == CACHE_VERSION && cached.texts.size == slots.size) {
            return if (sameLanguage(cached.sourceLanguage, target)) {
                Result.SameLanguage(cached.sourceLanguage)
            } else {
                Result.Translated(
                    lines = rebuild(lines, slots, cached.texts),
                    sourceLanguage = cached.sourceLanguage,
                    fromCache = true,
                )
            }
        }

        val batches = batches(slots)
        val answers = coroutineScope {
            // Two short requests at a time keeps a long lyric fast without
            // competing with playback for every connection in the pool.
            batches.chunked(MAX_PARALLEL_REQUESTS).flatMap { group ->
                group.map { batch -> async { requestBatch(batch, target) } }.awaitAll()
            }
        }
        if (answers.any { it == null }) return Result.Unavailable
        val complete = answers.filterNotNull()
        val source = complete
            .groupBy { canonicalLanguage(it.sourceLanguage) }
            .maxByOrNull { (_, values) -> values.sumOf { it.sourceWeight } }
            ?.key
            .orEmpty()
        if (source.isBlank()) return Result.Unavailable

        var translated = complete.flatMap { it.translations }
        if (translated.size != slots.size) return Result.Unavailable

        // Google's ordinary auto-detection understands many Latin-script
        // Hindi/Urdu/Punjabi lyrics, but its NMT occasionally returns whole
        // phrases unchanged ("tera hone laga hoon" is a common example). If a
        // sizeable part of a Latin-script source survived untouched, use
        // Google's Input Tools to restore the detected language's native script
        // and translate that. Keep the first answer unless the retry actually
        // transforms more of the song, so names and genuinely bilingual lyrics
        // do not get worse merely because they contain Latin text.
        if (
            !sameLanguage(source, target) &&
            predominantlyLatin(slots) &&
            unchangedWeight(slots, translated) * 3 >= slots.sumOf { it.text.length }
        ) {
            val retried = retryRomanizedTranslation(batches, source, target)
            if (
                retried != null &&
                retried.size == slots.size &&
                unchangedWeight(slots, retried) < unchangedWeight(slots, translated)
            ) {
                translated = retried
            }
        }
        val entry = CachedTranslation(
            sourceLanguage = source,
            targetLanguage = target,
            texts = translated,
        )
        memory.put(cacheKey, entry)
        writeCache(cacheKey, entry)

        return if (sameLanguage(source, target)) {
            Result.SameLanguage(source)
        } else {
            Result.Translated(
                lines = rebuild(lines, slots, translated),
                sourceLanguage = source,
                fromCache = false,
            )
        }
    }

    suspend fun romanize(
        trackId: String,
        lines: List<LyricLine>,
        targetLanguageTag: String,
    ): RomanizationResult {
        if (lines.isEmpty()) return RomanizationResult.Unavailable
        val slots = flatten(lines)
        if (slots.isEmpty()) return RomanizationResult.Unavailable
        if (!hasNonLatinLetters(slots)) return RomanizationResult.AlreadyRomanized

        // Romanization always ends in Latin script. The translation destination
        // is still sent as `tl` because the web endpoint requires it, but it is
        // deliberately excluded from this cache key: changing "translate to"
        // cannot change how the source language is pronounced.
        val cacheKey = cacheKey(trackId, "romanize", slots)
        val cached = memory.get(cacheKey) ?: readCache(cacheKey)?.also {
            memory.put(cacheKey, it)
        }
        if (cached != null && cached.version == CACHE_VERSION && cached.texts.size == slots.size) {
            return RomanizationResult.Romanized(
                lines = rebuild(lines, slots, cached.texts),
                sourceLanguage = cached.sourceLanguage,
                fromCache = true,
            )
        }

        val target = targetLanguageTag.trim().ifBlank { "en" }
        val batches = batches(slots)
        val answers = coroutineScope {
            batches.chunked(MAX_PARALLEL_REQUESTS).flatMap { group ->
                group.map { batch -> async { requestRomanizationBatch(batch, target) } }.awaitAll()
            }
        }
        if (answers.any { it == null }) return RomanizationResult.Unavailable
        val complete = answers.filterNotNull()
        val source = complete
            .groupBy { canonicalLanguage(it.sourceLanguage) }
            .maxByOrNull { (_, values) -> values.sumOf { it.sourceWeight } }
            ?.key
            .orEmpty()
        val romanized = complete.flatMap { it.translations }
        if (source.isBlank() || romanized.size != slots.size) return RomanizationResult.Unavailable
        if (unchangedWeight(slots, romanized) == slots.sumOf { it.text.length }) {
            // Non-Latin input reached this point, so an unchanged response is
            // an unsupported/failed romanization rather than an already-Latin
            // lyric. The fast all-Latin check above handles the real no-op case.
            return RomanizationResult.Unavailable
        }

        val entry = CachedTranslation(
            sourceLanguage = source,
            targetLanguage = "Latn",
            texts = romanized,
        )
        memory.put(cacheKey, entry)
        writeCache(cacheKey, entry)
        return RomanizationResult.Romanized(
            lines = rebuild(lines, slots, romanized),
            sourceLanguage = source,
            fromCache = false,
        )
    }

    private suspend fun cachedResult(
        lines: List<LyricLine>,
        slots: List<TextSlot>,
        target: String,
        key: String,
    ): Result? {
        val cached = memory.get(key) ?: readCache(key)?.also { memory.put(key, it) }
            ?: return null
        if (cached.version != CACHE_VERSION || cached.texts.size != slots.size) return null
        return if (sameLanguage(cached.sourceLanguage, target)) {
            Result.SameLanguage(cached.sourceLanguage)
        } else {
            Result.Translated(rebuild(lines, slots, cached.texts), cached.sourceLanguage, true)
        }
    }

    /**
     * Whole song in one request as a JSON array, so the model sees the full
     * context and can translate sense rather than word-for-word. The reply
     * must carry exactly one string per slot sent — anything else (count
     * mismatch, blank line, malformed JSON) is unusable and the next model
     * is tried; only when the whole chain fails does the caller fall back
     * to the Google endpoint. Timestamps are never sent; [rebuild]
     * reattaches them by position, as with Google, so timing is preserved.
     */
    internal sealed interface GeminiAttempt {
        data class Success(val answer: BatchAnswer) : GeminiAttempt
        /** HTTP 429: this model's free quota is exhausted; try the next. */
        data object RateLimited : GeminiAttempt
        /** Network error, timeout, 408 or 5xx: worth one retry. */
        data object Transient : GeminiAttempt
        /** Bad/unusable answer or model unavailable (404): next model. */
        data object Unusable : GeminiAttempt
        /** 401/403 etc.: the key itself is the problem; stop the chain. */
        data object Fatal : GeminiAttempt
    }

    private class HttpStatusException(val code: Int) :
        IOException("Translation HTTP $code")

    internal fun geminiAttemptForStatus(code: Int): GeminiAttempt = when {
        code == 429 -> GeminiAttempt.RateLimited
        code == 408 || code >= 500 -> GeminiAttempt.Transient
        code == 404 -> GeminiAttempt.Unusable
        else -> GeminiAttempt.Fatal
    }

    /**
     * Walks the model chain: 429 moves to the next free model, a transient
     * failure retries the same model once after ~1.5s, an unusable answer
     * (including line-count mismatch, so timestamps can never shift) moves
     * on, and a fatal key error stops. Null only when every model failed —
     * the caller then falls back to Google Translate.
     */
    internal suspend fun runGeminiChain(
        models: List<String>,
        attempt: suspend (String) -> GeminiAttempt,
        pause: suspend () -> Unit = { delay(GEMINI_RETRY_DELAY_MS) },
    ): BatchAnswer? {
        for ((index, model) in models.withIndex()) {
            var result = attempt(model)
            if (result == GeminiAttempt.Transient) {
                pause()
                result = attempt(model)
            }
            when (result) {
                is GeminiAttempt.Success -> return result.answer
                GeminiAttempt.Fatal -> return null
                GeminiAttempt.RateLimited, GeminiAttempt.Transient,
                GeminiAttempt.Unusable -> {
                    if (index < models.lastIndex) pause()
                }
            }
        }
        return null
    }

    private suspend fun requestGeminiChain(
        apiKey: String,
        models: List<String>,
        slots: List<TextSlot>,
        target: String,
    ): BatchAnswer? = runGeminiChain(models, attempt = { model ->
        requestGeminiOnce(apiKey, model, slots, target)
    })

    private suspend fun requestGeminiOnce(
        apiKey: String,
        model: String,
        slots: List<TextSlot>,
        target: String,
    ): GeminiAttempt {
        val request = Request.Builder()
            .url(GEMINI_ENDPOINT.format(model))
            .header("x-goog-api-key", apiKey)
            .header("Content-Type", "application/json")
            .post(geminiRequestBody(slots.map { it.text }, target).toRequestBody(JSON_MEDIA))
            .build()
        val response = try {
            geminiClient.newCall(request).awaitBody()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (status: HttpStatusException) {
            return geminiAttemptForStatus(status.code)
        } catch (_: IOException) {
            return GeminiAttempt.Transient
        }
        val answer = parseGeminiResponse(response, slots.size)
        return if (answer != null) {
            GeminiAttempt.Success(answer)
        } else {
            GeminiAttempt.Unusable
        }
    }

    internal fun geminiRequestBody(texts: List<String>, target: String): String =
        buildJsonObject {
            putJsonObject("systemInstruction") {
                putJsonArray("parts") {
                    add(buildJsonObject {
                        put(
                            "text",
                            "You translate song lyrics. The user message is a JSON array of lyric " +
                                "lines. Translate every line into the language with BCP-47 tag " +
                                "\"$target\", preserving the meaning, imagery and emotional sense " +
                                "of each line rather than translating word for word. Use the whole " +
                                "song as context. Return a JSON object with \"sourceLanguage\" " +
                                "(BCP-47 tag of the original lyrics) and \"lines\": a JSON array " +
                                "of strings with EXACTLY the same number of entries as the input " +
                                "array, in the same order, one translation per input line. Never " +
                                "merge, split, drop or add lines. If a line is already in the " +
                                "target language, repeat it unchanged.",
                        )
                    })
                }
            }
            putJsonArray("contents") {
                add(buildJsonObject {
                    put("role", "user")
                    putJsonArray("parts") {
                        add(buildJsonObject { put("text", json.encodeToString(texts)) })
                    }
                })
            }
            putJsonObject("generationConfig") {
                put("responseMimeType", "application/json")
                put("temperature", 0.3)
                putJsonObject("responseSchema") {
                    put("type", "OBJECT")
                    putJsonObject("properties") {
                        putJsonObject("sourceLanguage") { put("type", "STRING") }
                        putJsonObject("lines") {
                            put("type", "ARRAY")
                            putJsonObject("items") { put("type", "STRING") }
                        }
                    }
                    putJsonArray("required") {
                        add(kotlinx.serialization.json.JsonPrimitive("sourceLanguage"))
                        add(kotlinx.serialization.json.JsonPrimitive("lines"))
                    }
                }
            }
        }.toString()

    /**
     * Parses a generateContent reply. Null on any shape/count problem, so a
     * bad answer can never be shown against the wrong timestamps.
     */
    internal fun parseGeminiResponse(body: String, expectedLines: Int): BatchAnswer? =
        runCatching {
            val root = json.parseToJsonElement(body).jsonObject
            val text = root["candidates"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("content")?.jsonObject
                ?.get("parts")?.jsonArray
                ?.joinToString("") {
                    it.jsonObject["text"]?.jsonPrimitive?.contentOrNull.orEmpty()
                }
                ?.takeIf { it.isNotBlank() } ?: return@runCatching null
            val answer = json.parseToJsonElement(text).jsonObject
            val source = answer["sourceLanguage"]?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.isNotBlank() } ?: return@runCatching null
            val lines = answer["lines"]?.jsonArray?.map {
                it.jsonPrimitive.contentOrNull?.trim().orEmpty()
            } ?: return@runCatching null
            if (lines.size != expectedLines || lines.any { it.isBlank() }) {
                return@runCatching null
            }
            BatchAnswer(lines, source, lines.sumOf { it.length })
        }.getOrNull()

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private const val GEMINI_RETRY_DELAY_MS = 1_500L

    private fun flatten(lines: List<LyricLine>): List<TextSlot> = buildList {
        lines.forEachIndexed { index, line ->
            if (line.text.isNotBlank()) {
                val header = Genius.isSectionHeader(line.text)
                add(
                    TextSlot(
                        lineIndex = index,
                        background = false,
                        text = if (header) line.text.removePrefix("[").removeSuffix("]").trim() else line.text,
                        sectionHeader = header,
                    ),
                )
            }
            line.background?.takeIf { it.text.isNotBlank() }?.let { background ->
                add(TextSlot(index, background = true, background.text, sectionHeader = false))
            }
        }
    }

    private fun batches(slots: List<TextSlot>): List<Batch> {
        val result = mutableListOf<Batch>()
        var current = mutableListOf<TextSlot>()
        var length = 0

        fun flush() {
            if (current.isEmpty()) return
            result += Batch(current.toList(), payload(current))
            current = mutableListOf()
            length = 0
        }

        slots.forEach { slot ->
            val added = slot.text.length + if (current.isEmpty()) 0 else 8
            if (current.isNotEmpty() && length + added > MAX_BATCH_CHARS) flush()
            current += slot
            length += added
        }
        flush()
        return result
    }

    private fun payload(slots: List<TextSlot>): String = buildString {
        slots.forEachIndexed { index, slot ->
            if (index > 0) append('\n').append(marker(index)).append('\n')
            append(slot.text)
        }
    }

    private fun marker(index: Int): String = "\uE000${index.toString().padStart(4, '0')}\uE001"

    private suspend fun requestBatch(
        batch: Batch,
        target: String,
        sourceLanguage: String = "auto",
    ): BatchAnswer? {
        val body = FormBody.Builder()
            .add("client", "dict-chrome-ex")
            .add("sl", sourceLanguage)
            .add("tl", target)
            .add("dt", "t")
            .add("q", batch.payload)
            .build()
        val request = Request.Builder()
            .url(ENDPOINT)
            .header("User-Agent", "BitChord/1.7.1")
            .header("Accept", "application/json")
            .post(body)
            .build()
        val response = try {
            client.newCall(request).awaitBody()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            return null
        }
        return runCatching {
            val root = json.parseToJsonElement(response).jsonArray
            val translatedBody = root[0].jsonArray.joinToString(separator = "") { segment ->
                segment.jsonArray.getOrNull(0)?.jsonPrimitive?.contentOrNull.orEmpty()
            }
            val source = root.getOrNull(2)?.jsonPrimitive?.contentOrNull.orEmpty()
            val parts = splitMarked(translatedBody)
            if (parts.size != batch.slots.size || parts.any { it.isBlank() }) return@runCatching null
            BatchAnswer(parts, source, batch.payload.length)
        }.getOrNull()
    }

    private suspend fun requestRomanizationBatch(batch: Batch, target: String): BatchAnswer? {
        val body = FormBody.Builder()
            .add("client", "dict-chrome-ex")
            .add("sl", "auto")
            .add("tl", target)
            .add("dt", "rm")
            .add("q", batch.payload)
            .build()
        val request = Request.Builder()
            .url(ENDPOINT)
            .header("User-Agent", "BitChord/1.7.1")
            .header("Accept", "application/json")
            .post(body)
            .build()
        val response = try {
            client.newCall(request).awaitBody()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            return null
        }
        return runCatching {
            val root = json.parseToJsonElement(response).jsonArray
            val romanizedBody = root[0].jsonArray.joinToString(separator = "") { segment ->
                segment.jsonArray.getOrNull(3)?.jsonPrimitive?.contentOrNull.orEmpty()
            }
            val source = root.getOrNull(2)?.jsonPrimitive?.contentOrNull.orEmpty()
            val parts = splitMarked(romanizedBody)
            if (source.isBlank() || parts.size != batch.slots.size || parts.any { it.isBlank() }) {
                return@runCatching null
            }
            BatchAnswer(parts, source, batch.payload.length)
        }.getOrNull()
    }

    private suspend fun retryRomanizedTranslation(
        batches: List<Batch>,
        sourceLanguage: String,
        target: String,
    ): List<String>? = coroutineScope {
        val source = canonicalLanguage(sourceLanguage)
        if (source.isBlank() || source == "en") return@coroutineScope null
        val answers = batches.chunked(MAX_PARALLEL_REQUESTS).flatMap { group ->
            group.map { batch ->
                async {
                    val nativePayload = requestNativeScript(batch.payload, source) ?: return@async null
                    requestBatch(batch.copy(payload = nativePayload), target, source)
                }
            }.awaitAll()
        }
        if (answers.any { it == null }) null else answers.filterNotNull().flatMap { it.translations }
    }

    private suspend fun requestNativeScript(text: String, sourceLanguage: String): String? {
        val body = FormBody.Builder()
            .add("text", text)
            .add("itc", "$sourceLanguage-t-i0-und")
            .add("num", "1")
            .add("cp", "0")
            .add("cs", "1")
            .add("ie", "utf-8")
            .add("oe", "utf-8")
            .build()
        val request = Request.Builder()
            .url(INPUT_TOOLS_ENDPOINT)
            .header("User-Agent", "BitChord/1.7.1")
            .header("Accept", "application/json")
            .post(body)
            .build()
        val response = try {
            client.newCall(request).awaitBody()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            return null
        }
        return runCatching {
            val root = json.parseToJsonElement(response).jsonArray
            if (root.getOrNull(0)?.jsonPrimitive?.contentOrNull != "SUCCESS") return@runCatching null
            root[1].jsonArray[0].jsonArray[1].jsonArray[0].jsonPrimitive.contentOrNull
                ?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    private fun predominantlyLatin(slots: List<TextSlot>): Boolean {
        var latin = 0
        var other = 0
        slots.forEach { slot ->
            slot.text.codePoints().forEach { codePoint ->
                if (Character.isLetter(codePoint)) {
                    if (Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN) latin++
                    else other++
                }
            }
        }
        return latin > 0 && latin >= other * 4
    }

    private fun hasNonLatinLetters(slots: List<TextSlot>): Boolean = slots.any { slot ->
        slot.text.codePoints().anyMatch { codePoint ->
            Character.isLetter(codePoint) &&
                Character.UnicodeScript.of(codePoint) != Character.UnicodeScript.LATIN
        }
    }

    private fun unchangedWeight(slots: List<TextSlot>, transformed: List<String>): Int =
        slots.zip(transformed).sumOf { (slot, text) ->
            if (comparable(slot.text) == comparable(text)) slot.text.length else 0
        }

    private fun comparable(text: String): String = text
        .trim()
        .lowercase(Locale.ROOT)
        .replace(Regex("\\s+"), " ")

    private suspend fun Call.awaitBody(): String = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(error)
            }

            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val body = if (it.isSuccessful) it.body?.string() else null
                    if (!continuation.isActive) return
                    if (body != null) continuation.resume(body)
                    else continuation.resumeWithException(HttpStatusException(it.code))
                }
            }
        })
    }

    private fun rebuild(
        original: List<LyricLine>,
        slots: List<TextSlot>,
        translated: List<String>,
    ): List<LyricLine> {
        val byLine = slots.zip(translated).groupBy { it.first.lineIndex }
        return original.mapIndexed { index, line ->
            val entries = byLine[index].orEmpty()
            val lead = entries.firstOrNull { !it.first.background }
            val backing = entries.firstOrNull { it.first.background }
            val leadText = lead?.let { (slot, text) -> if (slot.sectionHeader) "[$text]" else text }
                ?: line.text
            line.copy(
                text = leadText,
                words = retimeWords(line, leadText),
                timingSource = line.takeIf { it.isWordSynced },
                background = line.background?.let { source ->
                    val text = backing?.second ?: source.text
                    source.copy(
                        text = text,
                        words = retimeWords(source, text),
                        timingSource = source.takeIf { it.isWordSynced },
                    )
                },
            )
        }
    }

    /**
     * Keep the source vocal bounds without inventing translated word timings.
     * LyricLine.timingSource projects the original non-uniform character sweep
     * onto the new text, preserving holds, pauses and the original glow envelope.
     */
    private fun retimeWords(source: LyricLine, translated: String): List<LyricWord> {
        if (source.words.isEmpty()) return emptyList()
        if (translated.isEmpty()) return emptyList()
        val start = source.words.first().startMs
        return listOf(LyricWord(start, source.words.last().endMs, translated))
    }

    private fun canonicalLanguage(tag: String): String = when (
        Locale.forLanguageTag(tag.replace('_', '-')).language.lowercase(Locale.ROOT)
    ) {
        "iw" -> "he"
        "in" -> "id"
        "ji" -> "yi"
        else -> Locale.forLanguageTag(tag.replace('_', '-')).language.lowercase(Locale.ROOT)
    }

    private fun sameLanguage(first: String, second: String): Boolean =
        canonicalLanguage(first) == canonicalLanguage(second)

    private fun cacheKey(trackId: String, target: String, slots: List<TextSlot>): String {
        val source = buildString {
            append(trackId).append('\u0000').append(target)
            slots.forEach { append('\u0000').append(it.text) }
        }
        return MessageDigest.getInstance("SHA-256")
            .digest(source.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private suspend fun readCache(key: String): CachedTranslation? =
        withContext(Dispatchers.IO) {
            diskMutex.withLock {
                val root = cacheDir ?: return@withLock null
                val file = File(File(root, CACHE_DIRECTORY), "$key.json.gz")
                if (!file.isFile) return@withLock null
                runCatching {
                    val value = GZIPInputStream(FileInputStream(file)).bufferedReader().use {
                        json.decodeFromString<CachedTranslation>(it.readText())
                    }
                    file.setLastModified(System.currentTimeMillis())
                    value.takeIf { it.version == CACHE_VERSION }
                }.getOrNull()
            }
        }

    private suspend fun writeCache(key: String, value: CachedTranslation) =
        withContext(Dispatchers.IO) {
            diskMutex.withLock {
                val root = cacheDir ?: return@withLock
                val directory = File(root, CACHE_DIRECTORY)
                if (!directory.exists() && !directory.mkdirs()) return@withLock
                val destination = File(directory, "$key.json.gz")
                val temporary = File(directory, "$key.tmp")
                runCatching {
                    GZIPOutputStream(FileOutputStream(temporary)).bufferedWriter().use {
                        it.write(json.encodeToString(value))
                    }
                    if (!temporary.renameTo(destination)) {
                        temporary.copyTo(destination, overwrite = true)
                        temporary.delete()
                    }
                    trimCache(directory)
                }.onFailure { temporary.delete() }
            }
        }

    private fun trimCache(directory: File) {
        val files = directory.listFiles { file -> file.extension == "gz" }
            ?.sortedByDescending(File::lastModified)
            .orEmpty()
        var kept = 0L
        files.forEach { file ->
            kept += file.length()
            if (kept > MAX_CACHE_BYTES) file.delete()
        }
    }
}
