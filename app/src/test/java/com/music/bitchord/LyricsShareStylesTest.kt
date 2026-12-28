package com.music.bitchord

import com.music.bitchord.ui.player.LyricsShareLine
import com.music.bitchord.ui.player.ShareAspect
import com.music.bitchord.ui.player.ShareColours
import com.music.bitchord.ui.player.ShareStyle
import com.music.bitchord.ui.player.ShareStyleOptions
import com.music.bitchord.ui.player.exportBitrate
import com.music.bitchord.ui.player.exportSize
import com.music.bitchord.ui.player.kineticChunks
import com.music.bitchord.ui.player.kineticColours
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
}
