package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class GeminiTranslationTest {
    private fun reply(inner: String): String =
        """{"candidates":[{"content":{"parts":[{"text":${quoted(inner)}}]}}]}"""

    private fun quoted(text: String): String =
        "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""

    @Test
    fun parsesMatchingLineCount() {
        val answer = LyricsTranslation.parseGeminiResponse(
            reply("""{"sourceLanguage":"en","lines":["আমি তোমাকে ভালোবাসি","আজ রাতে কেঁদো না"]}"""),
            expectedLines = 2,
        )
        assertEquals("en", answer?.sourceLanguage)
        assertEquals(listOf("আমি তোমাকে ভালোবাসি", "আজ রাতে কেঁদো না"), answer?.translations)
    }

    @Test
    fun rejectsLineCountMismatch() {
        // One line dropped: must fall back, never shift timestamps.
        assertNull(
            LyricsTranslation.parseGeminiResponse(
                reply("""{"sourceLanguage":"en","lines":["শুধু এক লাইন"]}"""),
                expectedLines = 2,
            ),
        )
        assertNull(
            LyricsTranslation.parseGeminiResponse(
                reply("""{"sourceLanguage":"en","lines":["এক","দুই","তিন"]}"""),
                expectedLines = 2,
            ),
        )
    }

    @Test
    fun rejectsBlankLinesAndMalformedBodies() {
        assertNull(
            LyricsTranslation.parseGeminiResponse(
                reply("""{"sourceLanguage":"en","lines":["এক",""]}"""),
                expectedLines = 2,
            ),
        )
        assertNull(LyricsTranslation.parseGeminiResponse("not json", 2))
        assertNull(LyricsTranslation.parseGeminiResponse("""{"error":{"code":429}}""", 2))
        assertNull(
            LyricsTranslation.parseGeminiResponse(
                reply("""{"lines":["এক","দুই"]}"""),
                expectedLines = 2,
            ),
        )
    }

    @Test
    fun requestCarriesWholeSongAsJsonArrayAndAsksForJson() {
        val body = LyricsTranslation.geminiRequestBody(listOf("line one", "line \"two\""), "bn")
        assertTrue(body.contains("application/json"))
        assertTrue(body.contains("bn"))
        assertTrue(body.contains("EXACTLY the same number"))
        // The lines travel as one JSON array inside the user part.
        assertTrue(body.contains("line one"))
        assertTrue(body.contains("line \\\"two\\\""))
    }

    @Test
    fun chainStartsWithChosenModelThenActiveFreeModels() {
        assertEquals(
            listOf(
                "gemini-3.5-flash-lite",
                "gemini-3.8-flash",
                "gemini-3.6-flash",
                "gemini-3.1-flash-lite",
            ),
            LyricsTranslation.geminiModelChain(LyricsTranslation.GEMINI_MODEL_FLASH_LITE),
        )
        assertEquals(
            "gemini-3.8-flash",
            LyricsTranslation.geminiModelChain(LyricsTranslation.GEMINI_MODEL_FLASH).first(),
        )
        // A deprecated/unknown saved name falls back to the active default.
        assertEquals(
            "gemini-3.5-flash-lite",
            LyricsTranslation.geminiModelChain("gemini-2.5-flash").first(),
        )
    }

    @Test
    fun cacheKeyDoesNotDependOnWhichModelAnswered() {
        // One shared namespace, so a fallback model's answer is reused
        // instead of spending another API call on the same song.
        assertEquals("bn|gemini", LyricsTranslation.geminiCacheTarget("bn"))
    }

    @Test
    fun rateLimitMovesToNextModelAndTransientRetriesOnce() = runBlocking {
        val tried = mutableListOf<String>()
        var pauses = 0
        val outcomes = ArrayDeque(
            listOf(
                LyricsTranslation.GeminiAttempt.RateLimited,
                LyricsTranslation.GeminiAttempt.Transient,
                LyricsTranslation.GeminiAttempt.Success(
                    LyricsTranslation.BatchAnswer(listOf("এক"), "en", 2),
                ),
            ),
        )
        val answer = LyricsTranslation.runGeminiChain(
            models = listOf("m1", "m2", "m3"),
            attempt = { model -> tried += model; outcomes.removeFirst() },
            pause = { pauses++ },
        )
        assertEquals(listOf("এক"), answer?.translations)
        // m1 rate-limited -> m2; m2 transient -> retried once, succeeds.
        assertEquals(listOf("m1", "m2", "m2"), tried)
        assertEquals(2, pauses)
    }

    @Test
    fun allModelsFailingReturnsNullForGoogleFallback() = runBlocking {
        val tried = mutableListOf<String>()
        val answer = LyricsTranslation.runGeminiChain(
            models = listOf("m1", "m2"),
            attempt = { model ->
                tried += model
                LyricsTranslation.GeminiAttempt.RateLimited
            },
            pause = {},
        )
        assertNull(answer)
        assertEquals(listOf("m1", "m2"), tried)
    }

    @Test
    fun fatalKeyErrorStopsChain() = runBlocking {
        val tried = mutableListOf<String>()
        val answer = LyricsTranslation.runGeminiChain(
            models = listOf("m1", "m2"),
            attempt = { model ->
                tried += model
                LyricsTranslation.GeminiAttempt.Fatal
            },
            pause = {},
        )
        assertNull(answer)
        assertEquals(listOf("m1"), tried)
        assertEquals(
            LyricsTranslation.GeminiAttempt.RateLimited,
            LyricsTranslation.geminiAttemptForStatus(429),
        )
        assertEquals(
            LyricsTranslation.GeminiAttempt.Transient,
            LyricsTranslation.geminiAttemptForStatus(503),
        )
        assertEquals(
            LyricsTranslation.GeminiAttempt.Fatal,
            LyricsTranslation.geminiAttemptForStatus(403),
        )
    }
}
