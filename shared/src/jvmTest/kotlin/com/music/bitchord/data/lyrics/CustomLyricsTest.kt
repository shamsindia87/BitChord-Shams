package com.music.bitchord.data.lyrics

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CustomLyricsTest {
    @Test
    fun parsesLrcWithMetadataAndRepeatedStamps() {
        val lines = CustomLyrics.parse(
            """
            [ti:Song]
            [ar:Artist]
            [00:12.50]First line
            [01:02.5][02:02.500]Repeated line
            """.trimIndent(),
        )
        assertEquals(listOf(12_500L, 62_500L, 122_500L), lines.map { it.timeMs })
        assertEquals(listOf("First line", "Repeated line", "Repeated line"), lines.map { it.text })
    }

    @Test
    fun plainLinesMapByOrder() {
        val original = listOf(
            LyricLine(1_000, "one"),
            LyricLine(2_000, "two"),
            LyricLine(3_000, "three"),
        )
        val mapped = CustomLyrics.mapTranslation(original, "এক\nদুই")
        assertEquals(listOf("এক", "দুই", "three"), mapped?.map { it.text })
        assertEquals(listOf(1_000L, 2_000L, 3_000L), mapped?.map { it.timeMs })
    }

    @Test
    fun stampedTranslationMapsByNearestTimestamp() {
        val original = listOf(
            LyricLine(10_000, "one"),
            LyricLine(20_000, "two"),
            LyricLine(60_000, "far"),
        )
        val mapped = CustomLyrics.mapTranslation(
            original,
            "[00:10.40]এক\n[00:19.80]দুই",
        )
        assertEquals(listOf("এক", "দুই", "far"), mapped?.map { it.text })
    }

    @Test
    fun copiedLrcRoundTripsThroughParser() {
        val original = listOf(
            LyricLine(12_500, "First line"),
            LyricLine(62_500, "Second line"),
        )
        val reparsed = CustomLyrics.parse(original.toLrc())
        assertEquals(original.map { it.timeMs }, reparsed.map { it.timeMs })
        assertEquals(original.map { it.text }, reparsed.map { it.text })
    }

    @Test
    fun emptyTranslationMapsToNull() {
        assertNull(CustomLyrics.mapTranslation(listOf(LyricLine(0, "one")), "  "))
    }
}
