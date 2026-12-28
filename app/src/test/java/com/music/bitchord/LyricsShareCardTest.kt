package com.music.bitchord

import com.music.bitchord.ui.player.LyricsShareLine
import com.music.bitchord.ui.player.SHARE_CARD_CHAR_BUDGET
import com.music.bitchord.ui.player.fitsOnCard
import com.music.bitchord.ui.player.isRtl
import com.music.bitchord.ui.player.paginateShareLines
import com.music.bitchord.ui.player.shareTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The rule that keeps a share card from being handed a verse it could only set
 * in type too small to read — the card draws everything it is given, so the
 * pick is the one place a limit can sit.
 */
class LyricsShareCardTest {
    private fun line(text: String) = LyricsShareLine(text = text, subText = null)

    @Test fun aShortPickIsOneCard() {
        val pages = paginateShareLines(listOf(line("one"), line("two"), line("three")))
        assertEquals(1, pages.size)
        assertEquals(3, pages[0].size)
    }

    @Test fun aLongPickDealsOverCardsWithoutDroppingLines() {
        val lines = (1..20).map { line("line number $it of the song, sung out loud") }
        val pages = paginateShareLines(lines)
        assertTrue(pages.size > 1)
        assertEquals(lines, pages.flatten())
        for (page in pages) {
            assertTrue(page.sumOf { it.text.length } <= SHARE_CARD_CHAR_BUDGET)
        }
    }

    @Test fun shortLinesStillChunkFiveToACard() {
        val pages = paginateShareLines((1..12).map { line("la $it") })
        assertEquals(listOf(5, 5, 2), pages.map { it.size })
    }

    @Test fun oneVeryLongLineGetsACardOfItsOwn() {
        val long = line("x".repeat(SHARE_CARD_CHAR_BUDGET + 50))
        val pages = paginateShareLines(listOf(line("before"), long, line("after")))
        assertEquals(listOf(listOf("before"), listOf(long.text), listOf("after")), pages.map { page -> page.map { it.text } })
    }

    @Test fun oneLinePerCardDealsEveryLineToItsOwnCard() {
        val lines = listOf(
            LyricsShareLine(text = "one", subText = "এক"),
            LyricsShareLine(text = "", subText = null, isGap = true),
            LyricsShareLine(text = "two", subText = "দুই"),
            line("three"),
        )
        val pages = paginateShareLines(lines, maxLines = 1)
        // Gap travels with "two"; each sung line + its Bengali alone per card.
        assertEquals(3, pages.size)
        assertEquals(listOf("one"), pages[0].map { it.text })
        assertEquals("এক", pages[0].single().subText)
        assertTrue(pages[1].first().isGap)
        assertEquals("দুই", pages[1].last().subText)
        assertEquals(listOf("three"), pages[2].map { it.text })
        // Standard pagination unchanged.
        assertEquals(1, paginateShareLines(lines).size)
    }

    @Test fun aGapMarkerTravelsWithTheLineAfterIt() {
        val gap = LyricsShareLine(text = "", subText = null, isGap = true)
        val filler = line("y".repeat(SHARE_CARD_CHAR_BUDGET - 5))
        val pages = paginateShareLines(listOf(filler, gap, line("next verse")))
        assertEquals(2, pages.size)
        assertTrue(pages[1].first().isGap)
        assertEquals("next verse", pages[1].last().text)
    }

    /** At the length a line of a song usually has. */
    private val shortLine = "Nie dzwoń do mnie teraz, nie przeszkadzaj mi"

    @Test fun fiveShortLinesStillFit() {
        var taken = 0
        repeat(5) {
            assertTrue("line ${it + 1} must be pickable", fitsOnCard(taken, shortLine))
            taken += shortLine.length
        }
    }

    @Test fun theSixthLineIsRefusedRatherThanShrinkingTheType() {
        val taken = shortLine.length * 5
        assertFalse(fitsOnCard(taken, shortLine))
    }

    @Test fun aLineOverTheBudgetOnItsOwnIsRefused() {
        assertFalse(fitsOnCard(0, "x".repeat(SHARE_CARD_CHAR_BUDGET + 1)))
    }

    @Test fun theBudgetIsInclusiveByOneCharacter() {
        assertTrue(fitsOnCard(SHARE_CARD_CHAR_BUDGET, ""))
        assertFalse(fitsOnCard(SHARE_CARD_CHAR_BUDGET, "x"))
    }

    @Test fun aLineThePanelHasNoWordsForCostsNothing() {
        assertTrue(fitsOnCard(SHARE_CARD_CHAR_BUDGET, null))
    }

    @Test fun arabicAndRtlScriptDetectedCorrectly() {
        assertTrue("Arabic text must be detected as RTL", isRtl("حبيبي يا نور العين"))
        assertTrue("Hebrew text must be detected as RTL", isRtl("שלום עולם"))
        assertTrue("Arabic with leading numbers must be detected as RTL", isRtl("1. حبيبي يا نور العين"))
        assertTrue("Arabic with brackets must be detected as RTL", isRtl("(حبيبي)"))
        assertFalse("Latin text must be detected as LTR", isRtl("Hello world"))
        assertFalse("Empty string must not be detected as RTL", isRtl(""))
    }

    @Test fun arabicWordSyncedLineFitsAndDetected() {
        val arabicText = "حبيبي يا نور العين يا ساكن خيالي"
        assertTrue(fitsOnCard(0, arabicText))
        assertTrue(isRtl(arabicText))
    }

    @Test fun clipTimelineNotLimitedToOneMinuteAndIncludesAllPickedLines() {
        val lines = listOf(
            LyricsShareLine(text = "Line 1", subText = null, startMs = 0L, endMs = 40_000L),
            LyricsShareLine(text = "Line 2", subText = null, startMs = 40_000L, endMs = 80_000L),
            LyricsShareLine(text = "Line 3", subText = null, startMs = 80_000L, endMs = 110_000L),
        )
        val timeline = shareTimeline(lines)
        assertNotNull(timeline)
        assertEquals(110_000L, timeline!!.durationMs)
        assertEquals(3, timeline.windows.size)
        assertEquals(0L, timeline.windows[0].fromUs)
        assertEquals(40_000_000L, timeline.windows[0].toUs)
        assertEquals(40_000_000L, timeline.windows[1].fromUs)
        assertEquals(80_000_000L, timeline.windows[1].toUs)
        assertEquals(80_000_000L, timeline.windows[2].fromUs)
        assertEquals(110_000_000L, timeline.windows[2].toUs)
    }

    @Test fun englishPronunciationOrTranslationUnderArabicLineIsNotRtl() {
        val arabicLine = "حبيبي يا نور العين"
        val englishPronunciation = "Habibi ya nour el ain"
        val englishTranslation = "My darling, you are the light of my eyes"
        assertTrue(isRtl(arabicLine))
        assertFalse(isRtl(englishPronunciation))
        assertFalse(isRtl(englishTranslation))
    }

    /**
     * Short lines picked across a whole song each bring a break of their own,
     * so nothing else bounds the clip: a pick spread wide enough stops at ten
     * minutes rather than exporting on and on.
     */
    @Test fun aClipSpreadAcrossTheWholeSongStopsAtTenMinutes() {
        val lines = buildList {
            repeat(20) { i ->
                if (i > 0) add(LyricsShareLine(text = "", subText = null, isGap = true, startMs = i * 30_000L - 20_000L, endMs = i * 30_000L))
                add(LyricsShareLine(text = "la", subText = null, startMs = i * 30_000L, endMs = i * 30_000L + 5_000L))
            }
        }
        val timeline = shareTimeline(lines)!!
        assertTrue("was ${timeline.durationMs} ms", timeline.durationMs <= 600_000L)
    }
}
