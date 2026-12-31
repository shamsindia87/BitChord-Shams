package com.music.bitchord

import com.music.bitchord.ui.player.LyricsShareLine
import com.music.bitchord.ui.player.ShareAspect
import com.music.bitchord.ui.player.ShareColours
import com.music.bitchord.ui.player.ShareContent
import com.music.bitchord.ui.player.shareContentLines
import com.music.bitchord.ui.player.ShareStyle
import com.music.bitchord.ui.player.ShareStyleOptions
import com.music.bitchord.ui.player.exportBitrate
import com.music.bitchord.ui.player.exportSize
import com.music.bitchord.ui.player.kineticChunks
import com.music.bitchord.ui.player.shareChunks
import org.junit.Assert.assertFalse
import com.music.bitchord.ui.player.ShareAnimation
import com.music.bitchord.ui.player.ShareIntro
import com.music.bitchord.ui.player.fitScaleFactor
import com.music.bitchord.ui.player.introProgress
import com.music.bitchord.ui.player.kineticColours
import com.music.bitchord.ui.player.subRevealFraction; import com.music.bitchord.ui.player.shiftedLyricPosition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsShareStylesTest {
    private fun line(text: String) = LyricsShareLine(text, null)

    @Test fun kineticPairsShortLinesOnly() {
        val chunks = kineticChunks(listOf(line("oh whoa"), line("oh whoa"), line("a much longer lyric line here"), line("short")))
        assertEquals(listOf(2, 1, 1), chunks.map { it.size })
    }

    @Test fun kineticDropsNothingAndSkipsGaps() {
        val lines = listOf(line("one"), LyricsShareLine("(...)", null, isGap = true), line("two"), line("three"))
        val chunks = kineticChunks(lines)
        assertEquals(listOf("one", "two", "three"), chunks.flatten().map { it.text })
    }

    @Test fun animationOrIntroMeansOneLinePerCard() {
        // Neither selected: standard multi-line layout.
        assertFalse(ShareStyleOptions().oneLinePerCard)
        // Any of the 16 background animations, or any intro, selects it.
        assertTrue(ShareStyleOptions(animation = ShareAnimation.NIGHT_BIRDS).oneLinePerCard)
        assertTrue(ShareStyleOptions(animation = ShareAnimation.VINYL).oneLinePerCard)
        assertTrue(ShareStyleOptions(introSeconds = 1).oneLinePerCard)
        assertTrue(ShareStyleOptions(introSeconds = 10, introType = ShareIntro.TITLE_CARD).oneLinePerCard)
    }

    @Test fun oneLineChunksKeepBengaliWithItsLine() {
        val lines = listOf(
            LyricsShareLine("oh whoa", "ওহো"),
            LyricsShareLine("(...)", null, isGap = true),
            LyricsShareLine("oh whoa", "ওহো আবার"),
            LyricsShareLine("short", "ছোট"),
        )
        // Standard: short lines pair up. One-line: never, gap is no page.
        assertEquals(listOf(2, 1), shareChunks(lines, oneLinePerCard = false).map { it.size })
        val pages = shareChunks(lines, oneLinePerCard = true)
        assertEquals(listOf(1, 1, 1), pages.map { it.size })
        assertEquals(listOf("ওহো", "ওহো আবার", "ছোট"), pages.map { it.single().subText })
    }

    @Test fun kineticColoursAlternate() {
        val pair = ShareColours.CREAM_RED
        assertEquals(pair.card to pair.text, kineticColours(pair, 0))
        assertEquals(pair.text to pair.card, kineticColours(pair, 1))
        assertEquals(pair.card to pair.text, kineticColours(pair, 2))
    }

    @Test fun exportSizes() {
        assertEquals(1080 to 1920, exportSize(1080, 1920, 1080))
        assertEquals(1920 to 1080, exportSize(1920, 1080, 1080))
        assertEquals(1080 to 1080, exportSize(1080, 1080, 1080))
        assertEquals(720 to 1280, exportSize(1080, 1920, 720))
        assertEquals(1440 to 2560, exportSize(1080, 1920, 1440))
    }

    @Test fun bitrateLadder() {
        assertTrue(exportBitrate(1080, 30, 1) >= 12_000_000)
        assertTrue(exportBitrate(1080, 60, 1) > exportBitrate(1080, 30, 1))
        assertTrue(exportBitrate(1440, 30, 2) > exportBitrate(1080, 30, 1))
        assertTrue(exportBitrate(720, 30, 0) < exportBitrate(1080, 30, 1))
    }

    @Test fun frameRules() {
        assertEquals(ShareAspect.LANDSCAPE, ShareStyleOptions(style = ShareStyle.LANDSCAPE, aspect = ShareAspect.PORTRAIT).frame)
        assertEquals(ShareAspect.SQUARE, ShareStyleOptions(style = ShareStyle.KINETIC, aspect = ShareAspect.SQUARE).frame)
        assertEquals(ShareAspect.PORTRAIT, ShareStyleOptions(style = ShareStyle.MV_WINDOW, aspect = ShareAspect.LANDSCAPE).frame)
        assertEquals("BitChord", ShareStyleOptions().credit)
        assertEquals("Shams", ShareStyleOptions(customName = " Shams ").credit)
    }

    @Test fun kineticDefaultsSquareAndNewStyleFrames() {
        // Kinetic fills the frame, 1:1 type by default; aspect choice kept.
        assertEquals(
            ShareAspect.SQUARE,
            ShareStyleOptions(style = ShareStyle.KINETIC, aspect = ShareAspect.SQUARE).frame,
        )
        assertEquals(
            ShareAspect.PORTRAIT,
            ShareStyleOptions(style = ShareStyle.KINETIC, aspect = ShareAspect.PORTRAIT).frame,
        )
        assertEquals(ShareAspect.LANDSCAPE, ShareStyleOptions(style = ShareStyle.LANDSCAPE_MINIMAL).frame)
        assertEquals(ShareAspect.PORTRAIT, ShareStyleOptions(style = ShareStyle.RETRO, aspect = ShareAspect.LANDSCAPE).frame)
        assertEquals(ShareAspect.SQUARE, ShareStyleOptions(style = ShareStyle.NOTEBOOK, aspect = ShareAspect.SQUARE).frame)
        assertEquals(ShareAspect.SQUARE, ShareStyleOptions(style = ShareStyle.MONO_FLASH, aspect = ShareAspect.SQUARE).frame)
    }

    @Test fun manyColoursAndFonts() {
        assertTrue(ShareColours.entries.size >= 18)
        assertTrue(com.music.bitchord.ui.player.ShareFont.entries.size >= 9)
    }

    @Test fun contentSelection() {
        val lines = listOf(
            LyricsShareLine(text = "Hello", subText = "হ্যালো", startMs = 0L, endMs = 1000L),
            LyricsShareLine(text = "No sub", subText = null, startMs = 1000L, endMs = 2000L),
        )
        assertEquals(lines, shareContentLines(lines, ShareContent.LYRICS_TRANSLATION))
        val lyricsOnly = shareContentLines(lines, ShareContent.LYRICS_ONLY)
        assertEquals(listOf("Hello", "No sub"), lyricsOnly.map { it.text })
        assertTrue(lyricsOnly.all { it.subText == null })
        val translationOnly = shareContentLines(lines, ShareContent.TRANSLATION_ONLY)
        // Bengali becomes the main line; a line without translation keeps its original.
        assertEquals(listOf("হ্যালো", "No sub"), translationOnly.map { it.text })
        assertTrue(translationOnly.all { it.subText == null })
        assertEquals(0L, translationOnly[0].startMs)
    }

    @Test fun introAllStylesDuration() {
        assertEquals(1f, introProgress(20_000L, 0, 15_000L))
        assertEquals(0f, introProgress(20_000L, 10, 10_000L))
        assertEquals(0.5f, introProgress(20_000L, 10, 15_000L), 0.001f)
        assertEquals(1f, introProgress(20_000L, 3, 20_000L))
        // Clamped to 10s max.
        assertEquals(0f, introProgress(20_000L, 99, 10_000L))
    }

    @Test fun bengaliRevealSyncsWithWords() {
        val words = listOf(1000L, 1500L, 2000L, 2500L)
        assertEquals(0f, subRevealFraction(1000L, 3000L, words, 500L))
        assertEquals(0.3f, subRevealFraction(1000L, 3000L, words, 1600L), 0.001f)
        assertEquals(0.8f, subRevealFraction(1000L, 3000L, words, 2600L), 0.001f); assertEquals(1.0f, subRevealFraction(1000L, 3000L, words, 3000L), 0.001f)
        // No word timings: proportional to line time.
        assertEquals(0.5f, subRevealFraction(1000L, 3000L, emptyList(), 2000L), 0.001f)
    }

    @Test fun lyricsOffsetShiftsLaterAndEarlier() { assertEquals(4500L, shiftedLyricPosition(5000L, 500)); assertEquals(5500L, shiftedLyricPosition(5000L, -500)); assertEquals(5000L, shiftedLyricPosition(5000L, 0)) } @Test fun fitAndAnimationCount() {
        assertEquals(1f, fitScaleFactor(100f, 200f))
        assertEquals(0.5f, fitScaleFactor(400f, 200f), 0.001f)
        // Off + 16 animations.
        assertEquals(17, ShareAnimation.entries.size)
        assertEquals(10, ShareIntro.entries.size)
        assertEquals(ShareIntro.STAR_ZOOM, ShareStyleOptions().introType)
    }
}
