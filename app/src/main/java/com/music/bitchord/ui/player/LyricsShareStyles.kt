package com.music.bitchord.ui.player

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import com.music.bitchord.ui.replay.drawArtwork
import com.music.bitchord.ui.replay.ellipsised
import com.music.bitchord.ui.replay.loadBitmap
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Anything the share sheet can preview and the exporter can overlay. */
internal interface SharePainter {
    val width: Int
    val height: Int
    val pageCount: Int get() = 1
    fun render(positionMs: Long?, into: Bitmap? = null): Bitmap
}

internal enum class ShareStyle { CLASSIC, LANDSCAPE, KINETIC, MV_WINDOW, FULL_CARD, RETRO, LANDSCAPE_MINIMAL, NOTEBOOK, MONO_FLASH, WORD_FLIP }

internal enum class SharePattern {
    TOPO_BLUE, TOPO_BLACK, TOPO_RED, TOPO_GREEN, WAVY, BLURRED_ART,
    GRADIENT_PURPLE, GRADIENT_SUNSET, GRADIENT_TEAL, GRADIENT_MONO, OWN_IMAGE,
}

/** What text the share video shows: original, translation, or both. */
internal enum class ShareContent { LYRICS_TRANSLATION, LYRICS_ONLY, TRANSLATION_ONLY }

internal enum class ShareReveal { WORD_BY_WORD, FULL_LINE }

/** Intro animation type before the first line (duration chosen separately, 1–10s). */
internal enum class ShareIntro {
    STAR_ZOOM, CIRCLE_ZOOM, MULTI_STAR_ZOOM, ROSE_BLOOM, ORB_RISE, WINDOW_MOON, BIRDS_FLY_IN,
    PETALS_BURST, VINYL_SPIN, AURORA_SWEEP, HEARTS_FLOAT, TITLE_CARD,
}

/** Background animation running behind the lyrics (Off + 16). */
internal enum class ShareAnimation {
    NONE, NIGHT_BIRDS, GLASS_ORB, WHITE_ROSE, PINK_SKY, PINK_ROSES, WINDOW_MOON,
    RAIN_WINDOW, FALLING_PETALS, SNOW, FIREFLIES, OCEAN_WAVES, AURORA,
    FLOATING_HEARTS, BUTTERFLIES, SHOOTING_STARS, VINYL,
}

/** Intro progress 0..1 in the pre-roll before [firstStartMs]; 1 once lyrics start. Pure, tested. */
internal fun introProgress(firstStartMs: Long, introSeconds: Int, atMs: Long): Float {
    if (introSeconds <= 0) return 1f
    val introMs = introSeconds.coerceIn(1, 10) * 1000L
    return ((atMs - (firstStartMs - introMs)).toFloat() / introMs).coerceIn(0f, 1f)
}

/**
 * How much of the Bengali translation is revealed at [atMs], in step with the
 * original: by sung-word count when word timings exist, else by line time.
 * Pure, tested.
 */
internal fun flowAlpha(progress: Float): Float { val t = progress.coerceIn(0f, 1f); return 0.40f + 0.60f * t * t * (3f - 2f * t) }; internal fun shiftedLyricPosition(positionMs: Long, offsetMs: Int): Long = positionMs - offsetMs; internal fun subRevealFraction(
    startMs: Long?, endMs: Long?, wordStartsMs: List<Long>, atMs: Long,
): Float {
    val start = startMs ?: return 1f
    if (atMs < start) return 0f
    if (wordStartsMs.isNotEmpty()) {
        val idx = wordStartsMs.indexOfLast { atMs >= it }; if (idx < 0) return 0f; val wStart = wordStartsMs[idx]; val wEnd = wordStartsMs.getOrNull(idx + 1) ?: endMs ?: (wStart + 500); val within = if (wEnd > wStart) ((atMs - wStart).toFloat() / (wEnd - wStart)).coerceIn(0f, 1f) else 1f
        return ((idx + within) / wordStartsMs.size).coerceIn(0f, 1f)
    }
    val end = endMs ?: (start + 3000)
    if (end <= start) return 1f
    return ((atMs - start).toFloat() / (end - start)).coerceIn(0f, 1f)
}

/** Uniform shrink factor so measured content fits its box; never grows. Pure, tested. */
internal fun fitScaleFactor(needed: Float, available: Float): Float =
    if (needed <= 0f || available <= 0f) 1f else min(1f, available / needed)

/**
 * Lines as the chosen content shows them. Translation-only promotes the
 * Bengali sub-line to the main line (falling back to the original where a
 * line has no translation) and drops original word timings, which belong
 * to the original words. Pure, tested.
 */
internal fun shareContentLines(lines: List<LyricsShareLine>, content: ShareContent): List<LyricsShareLine> =
    when (content) {
        ShareContent.LYRICS_TRANSLATION -> lines
        ShareContent.LYRICS_ONLY -> lines.map { it.copy(subText = null) }
        ShareContent.TRANSLATION_ONLY -> lines.map { line ->
            val sub = line.subText?.takeIf { it.isNotBlank() }
            if (line.isGap || sub == null) line.copy(subText = null)
            else line.copy(text = sub, subText = null, timing = null)
        }
    }

internal enum class ShareFont { DEFAULT, SERIF, SANS, HANDWRITTEN, BOLD_SERIF, EXTRA_BOLD, ROUNDED, CONDENSED, MONO, PIXEL }

internal enum class ShareAspect(val w: Int, val h: Int) {
    PORTRAIT(1080, 1920), SQUARE(1080, 1080), LANDSCAPE(1920, 1080),
}

/** Card colour / text colour pairs; kinetic alternates a pair with its inverse. */
internal enum class ShareColours(val card: Int, val text: Int, val accent: Int) {
    CREAM_RED(0xFFF3E9D2.toInt(), 0xFF5E0A18.toInt(), 0xFFB02A37.toInt()),
    WHITE_BLACK(0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF555555.toInt()),
    BLACK_GOLD(0xFF141414.toInt(), 0xFFFFB800.toInt(), 0xFFFFE29A.toInt()),
    NAVY_CREAM(0xFF14213D.toInt(), 0xFFF3E9D2.toInt(), 0xFF9DB4E8.toInt()),
    GREEN_CREAM(0xFF173F2C.toInt(), 0xFFF3E9D2.toInt(), 0xFF9AD1B0.toInt()),
    PINK_PLUM(0xFFF7D6E0.toInt(), 0xFF47142E.toInt(), 0xFFB04A7A.toInt()),
    MAROON_CREAM(0xFF4A0E18.toInt(), 0xFFF3E9D2.toInt(), 0xFFD98A94.toInt()),
    SAGE_CREAM(0xFF9CAF88.toInt(), 0xFF16220F.toInt(), 0xFF4E6B45.toInt()),
    LAVENDER_PLUM(0xFFD8C7E8.toInt(), 0xFF2C1745.toInt(), 0xFF7A5CA8.toInt()),
    PEACH_BROWN(0xFFF6C9A0.toInt(), 0xFF451F0A.toInt(), 0xFFB06A35.toInt()),
    TEAL_SAND(0xFF0F4C4C.toInt(), 0xFFF0DFC0.toInt(), 0xFF7FC8BC.toInt()),
    CHARCOAL_GOLD(0xFF232323.toInt(), 0xFFFFB800.toInt(), 0xFFFFE29A.toInt()),
    ROSE_CREAM(0xFFF4C6C6.toInt(), 0xFF55131E.toInt(), 0xFFC25E6E.toInt()),
    SKY_NAVY(0xFFBFE0F2.toInt(), 0xFF0A2849.toInt(), 0xFF3E7CB1.toInt()),
    BUTTER_INK(0xFFF7E7A1.toInt(), 0xFF1C1708.toInt(), 0xFF9A7B1E.toInt()),
    MINT_FOREST(0xFFCDEAC0.toInt(), 0xFF0D2E1D.toInt(), 0xFF4E9464.toInt()),
    CORAL_CREAM(0xFFFF7F66.toInt(), 0xFFFFF3E2.toInt(), 0xFFFFD9C2.toInt()),
    INDIGO_MIST(0xFF2E2A6E.toInt(), 0xFFF2F0FF.toInt(), 0xFF9D97E8.toInt()),
    OLIVE_SAND(0xFF5B6236.toInt(), 0xFFF0E6CC.toInt(), 0xFFC2C98F.toInt()),
    BERRY_PINK(0xFF6E1438.toInt(), 0xFFFBDCEB.toInt(), 0xFFE88AB4.toInt()),
}

internal data class ShareStyleOptions(
    val style: ShareStyle = ShareStyle.CLASSIC,
    val pattern: SharePattern = SharePattern.TOPO_BLUE,
    val font: ShareFont = ShareFont.DEFAULT,
    val colours: ShareColours = ShareColours.CREAM_RED,
    val aspect: ShareAspect = ShareAspect.PORTRAIT,
    val customName: String = "",
    val showLogo: Boolean = true,
    val uploadedVideo: Uri? = null,
    val backgroundImage: Uri? = null, val coverImage: Uri? = null, val lyricsOffsetMs: Int = 0, val songSpeed: Float = 1f, val pitchSemitones: Int = 0,
    /** Lyric text size multiplier (0.7–1.4). */
    val textScale: Float = 1f,
    val showTranslation: Boolean = true,
    val content: ShareContent = ShareContent.LYRICS_TRANSLATION,
    val reveal: ShareReveal = ShareReveal.WORD_BY_WORD,
    val visibleLines: Int = 3,
    /** Translation size multiplier relative to its base (0.7–1.5). */
    val translationScale: Float = 1f,
    /** Word-pop / scroll animation speed multiplier. */
    val animSpeed: Float = 1f,
    /** Intro: seconds before the first line, all styles (0 = off, max 10). */
    val introSeconds: Int = 0,
    /** Which intro animation plays during that pre-roll. */
    val introType: ShareIntro = ShareIntro.STAR_ZOOM,
    /** Background animation behind the lyrics while they play. */
    val animation: ShareAnimation = ShareAnimation.NONE,
) {
    val credit: String get() = customName.trim().ifBlank { "ShamsChord" }
    /**
     * Animation templates show one line per card/page: whenever a background
     * animation (the 16) or an intro (the 10 types, 1–10s) is selected, the
     * page holds only the active line and its Bengali, and the next line
     * turns to the next page. With neither selected, every style keeps its
     * standard multi-line layout.
     */
    val oneLinePerCard: Boolean get() = animation != ShareAnimation.NONE || introSeconds > 0
    /** Landscape style is fixed 16:9; portrait styles may go square. */
    val frame: ShareAspect
        get() = when (style) {
            ShareStyle.LANDSCAPE, ShareStyle.LANDSCAPE_MINIMAL -> ShareAspect.LANDSCAPE
            // Kinetic fills the whole frame (no outer background); 1:1 type.
            // Sheet selects SQUARE when Kinetic is picked; 9:16 stays choosable.
            ShareStyle.KINETIC -> if (aspect == ShareAspect.LANDSCAPE) ShareAspect.SQUARE else aspect
            ShareStyle.MV_WINDOW, ShareStyle.FULL_CARD, ShareStyle.RETRO,
            ShareStyle.NOTEBOOK, ShareStyle.MONO_FLASH, ShareStyle.WORD_FLIP ->
                if (aspect == ShareAspect.LANDSCAPE) ShareAspect.PORTRAIT else aspect
            ShareStyle.CLASSIC -> aspect
        }
}

/** Kinetic chunking: one line per card unless very short, then two. Pure, tested. */
internal fun kineticChunks(lines: List<LyricsShareLine>): List<List<LyricsShareLine>> {
    val sung = lines.filter { !it.isGap }
    if (sung.isEmpty()) return listOf(emptyList())
    val chunks = mutableListOf<List<LyricsShareLine>>()
    var i = 0
    while (i < sung.size) {
        val line = sung[i]
        val next = sung.getOrNull(i + 1)
        if (line.text.length <= 18 && next != null && next.text.length <= 18) {
            chunks += listOf(line, next); i += 2
        } else {
            chunks += listOf(line); i += 1
        }
    }
    return chunks
}

/**
 * Pages for a share: one sung line (with its translation riding on the same
 * line) per page when [oneLinePerCard], else the standard kinetic chunking.
 * Gaps never become a page of their own. Pure, tested.
 */
internal fun shareChunks(
    lines: List<LyricsShareLine>,
    oneLinePerCard: Boolean,
): List<List<LyricsShareLine>> =
    if (!oneLinePerCard) kineticChunks(lines)
    else lines.filter { !it.isGap }.map { listOf(it) }.ifEmpty { listOf(emptyList()) }

/** Alternating card colours: even chunk = pair, odd chunk = inverted pair. Pure, tested. */
internal fun kineticColours(pair: ShareColours, chunkIndex: Int): Pair<Int, Int> =
    if (chunkIndex % 2 == 0) pair.card to pair.text else pair.text to pair.card

/** Export size for a painter frame at a chosen resolution tier. Pure, tested. */
internal fun exportSize(frameW: Int, frameH: Int, tier: Int): Pair<Int, Int> {
    val longSide = when (tier) { 720 -> 1280; 1440 -> 2560; else -> 1920 }
    val scale = longSide.toFloat() / max(frameW, frameH)
    fun even(v: Float) = (v.roundToInt() and 1.inv()).coerceAtLeast(2)
    return even(frameW * scale) to even(frameH * scale)
}

/** Bitrate for tier/fps/quality (0 standard, 1 high, 2 max). Pure, tested. */
internal fun exportBitrate(tier: Int, fps: Int, quality: Int): Int {
    val base = when (tier) { 720 -> 12_000_000; 1440 -> 48_000_000; else -> 24_000_000 }
    val q = when (quality) { 0 -> 0.6; 2 -> 1.5; else -> 1.0 }
    val f = if (fps >= 60) 1.4 else 1.0
    return (base * q * f).roundToInt()
}

internal suspend fun shareStylePainter(
    context: Context,
    request: LyricsShareRequest,
    options: ShareStyleOptions,
): SharePainter = withContext(Dispatchers.Default) {
    val cover = request.artworkUrl?.let { loadBitmap(context, it) }
    val bgImage = options.backgroundImage?.let { uri ->
        runCatching {
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull()
    }
    val coverOverride = options.coverImage?.let { uri -> runCatching { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } }.getOrNull() }; StylePainter(context.applicationContext, request, options, cover, bgImage, coverOverride)
}

private class StylePainter(
    private val context: Context,
    private val request: LyricsShareRequest,
    private val options: ShareStyleOptions,
    private val cover: Bitmap?,
    private val bgImage: Bitmap?, private val coverOverride: Bitmap? = null,
) : SharePainter {
    override val width: Int = options.frame.w
    override val height: Int = options.frame.h
    private val contentLines = shareContentLines(request.lines, options.content)
    private val lines = contentLines.filter { !it.isGap }
    private val chunks = shareChunks(contentLines, options.oneLinePerCard)
    override val pageCount: Int = chunks.size
    private val timeline = shareTimeline(request.lines, options.introSeconds.coerceIn(0, 10) * 1000L)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    private val retriever: MediaMetadataRetriever? = options.uploadedVideo?.let { uri ->
        runCatching {
            MediaMetadataRetriever().apply { setDataSource(context, uri) }
        }.getOrNull()
    }
    private val videoDurationMs: Long = retriever
        ?.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
    private var cachedBackground: Bitmap? = null
    private var cachedFrame: Bitmap? = null
    private var cachedFrameAt: Long = Long.MIN_VALUE

    override fun render(positionMs: Long?, into: Bitmap?): Bitmap {
        val bitmap = into ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        // Draw at the target's own resolution (scaled coordinates), so a
        // 1440p export re-renders text crisply instead of upscaling 1080p.
        if (bitmap.width != width || bitmap.height != height) {
            canvas.scale(bitmap.width / width.toFloat(), bitmap.height / height.toFloat())
        }
        val at = positionMs?.let { shiftedLyricPosition(it, options.lyricsOffsetMs) } ?: lines.firstOrNull()?.startMs ?: 0L
        val still = positionMs == null
        val firstStart = lines.firstOrNull()?.startMs
        // Intro in every style: star zooms, its colour fills the frame over
        // the chosen 1–10s, then lyrics begin.
        if (!still && firstStart != null && options.introSeconds > 0 && at < firstStart) {
            drawIntro(canvas, introProgress(firstStart, options.introSeconds, at), at)
            return bitmap
        }
        // Background animation behind the lyrics: drawn first, style fills
        // go on at reduced alpha (see fillFrame/rounded) so it shows through
        // subtly while text is drawn last at full strength.
        if (!still && options.animation != ShareAnimation.NONE) {
            fillFrame(canvas, Color.BLACK)
            drawShareAnimation(canvas, options.animation, elapsedMs(at), width, height, 1f)
        }
        when (options.style) {
            ShareStyle.LANDSCAPE -> drawLandscape(canvas, at, positionMs == null)
            ShareStyle.KINETIC -> drawKinetic(canvas, at, positionMs == null)
            ShareStyle.MV_WINDOW -> drawMvWindow(canvas, at, positionMs == null)
            ShareStyle.FULL_CARD -> drawFullCard(canvas, at, positionMs == null)
            ShareStyle.RETRO -> drawRetro(canvas, at, positionMs == null)
            ShareStyle.LANDSCAPE_MINIMAL -> drawLandscapeMinimal(canvas, at, positionMs == null)
            ShareStyle.NOTEBOOK -> drawNotebook(canvas, at, positionMs == null)
            ShareStyle.MONO_FLASH -> drawMonoFlash(canvas, at, positionMs == null)
            ShareStyle.WORD_FLIP -> drawWordFlip(canvas, at, positionMs == null)
            ShareStyle.CLASSIC -> drawFullCard(canvas, at, positionMs == null)
        }
        return bitmap
    }

    // ── helpers ──────────────────────────────────────────────────────────
    private fun weighted(family: String, weight: Int): Typeface =
        // API 28 weighted overload is create(Typeface?, weight, italic) —
        // there is no create(String, weight, italic), so resolve the family
        // name to a Typeface first.
        if (Build.VERSION.SDK_INT >= 28) {
            Typeface.create(Typeface.create(family, Typeface.NORMAL), weight, false)
        } else Typeface.create(family, Typeface.BOLD)

    private fun typeface(): Typeface = when (options.font) {
        ShareFont.SERIF -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
        ShareFont.SANS -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        ShareFont.HANDWRITTEN -> Typeface.create("cursive", Typeface.BOLD)
        ShareFont.BOLD_SERIF -> weighted("serif", 900)
        ShareFont.EXTRA_BOLD -> weighted("sans-serif", 900)
        ShareFont.ROUNDED -> weighted("sans-serif-rounded", 800)
        ShareFont.CONDENSED -> weighted("sans-serif-condensed", 800)
        ShareFont.MONO -> Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        ShareFont.PIXEL -> weighted("monospace", 900)
        ShareFont.DEFAULT -> when (options.style) {
            ShareStyle.KINETIC, ShareStyle.NOTEBOOK -> weighted("serif", 800)
            ShareStyle.RETRO -> weighted("monospace", 900)
            else -> weighted("sans-serif", 800)
        }
    }

    /** Bengali/translation always bold sans for crisp, prominent rendering. */
    private val cachedTypeface: Typeface by lazy { typeface() }; private val cachedTranslationTypeface: Typeface by lazy { translationTypeface() }; private fun translationTypeface(): Typeface = weighted("sans-serif", 800)

    private fun textPaint(size: Float, color: Int, alpha: Int = 255): Paint = Paint(paint).apply {
        typeface = cachedTypeface; textSize = size; this.color = color; this.alpha = alpha; setShadowLayer(size * 0.045f, 0f, size * 0.02f, 0x59000000)
    }

    private fun activeIndex(at: Long): Int {
        var idx = 0
        lines.forEachIndexed { i, line -> if (at >= (line.startMs ?: Long.MAX_VALUE)) idx = i }
        return idx
    }

    /** Clip elapsed/total for progress + uploaded-video sync. */
    private fun elapsedMs(at: Long): Long {
        val first = timeline?.segments?.firstOrNull()?.first ?: lines.firstOrNull()?.startMs ?: 0L
        var elapsed = 0L
        for ((start, end) in timeline?.segments ?: listOf(first to at)) {
            if (at <= end) return elapsed + (at - start).coerceAtLeast(0)
            elapsed += end - start
        }
        return elapsed
    }

    private fun wrap(text: String, p: Paint, maxW: Float): List<String> {
        val words = text.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return listOf(text)
        val out = mutableListOf<String>(); var cur = ""
        for (w in words) {
            val trial = if (cur.isEmpty()) w else "$cur $w"
            if (p.measureText(trial) <= maxW || cur.isEmpty()) cur = trial
            else { out += cur; cur = w }
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    /** Frame fill; translucent when a background animation must show through. */
    private fun fillFrame(canvas: Canvas, color: Int) {
        if (options.animation == ShareAnimation.NONE) canvas.drawColor(color)
        else {
            paint.style = Paint.Style.FILL; paint.shader = null
            paint.color = color; paint.alpha = 218
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.alpha = 255
        }
    }

    private fun drawIntro(canvas: Canvas, progress: Float, at: Long) {
        if (options.animation != ShareAnimation.NONE) {
            // Background animation still runs under the intro.
            canvas.drawColor(0xFF0B1026.toInt())
            drawShareAnimation(canvas, options.animation, elapsedMs(at), width, height, 0.55f)
        }
        drawShareIntro(
            canvas, options.introType, progress, width, height, options.colours,
            request.song.title, request.song.artist, options.credit, cover,
            overBackground = options.animation != ShareAnimation.NONE,
        )
    }

    private fun subReveal(line: LyricsShareLine, at: Long, still: Boolean): Float =
        if (still) 1f else subRevealFraction(
            line.startMs, line.endMs, line.timing?.words.orEmpty().map { it.startMs }, at,
        )

    /**
     * Bengali translation revealed word by word in step with the original
     * (proportional reveal), never the whole line at once. Returns height.
     */
    private fun drawSubText(
        canvas: Canvas, line: LyricsShareLine, x: Float, top: Float, maxW: Float,
        subSize: Float, color: Int, baseAlpha: Float, at: Long, still: Boolean,
        alignCenter: Boolean = false, nextLineFull: Boolean = false,
    ): Float {
        val sub = line.subText?.takeIf { it.isNotBlank() } ?: return 0f
        val sp = textPaint(subSize, color).apply { typeface = cachedTranslationTypeface; setShadowLayer(subSize * 0.07f, 0f, subSize * 0.03f, 0x80000000) }
        val reveal = if (options.reveal == ShareReveal.FULL_LINE || (nextLineFull && !still && lines.indexOf(line) in (activeIndex(at) + 1)..(activeIndex(at) + options.visibleLines / 2))) 1f else subReveal(line, at, still)
        val words = sub.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return 0f
        val space = sp.measureText(" ")
        // Lay out wrapped rows of word indices first (measured, no overlap).
        val rows = mutableListOf<List<Int>>(); var row = mutableListOf<Int>(); var rowW = 0f
        words.forEachIndexed { i, w ->
            val ww = sp.measureText(w)
            if (rowW + ww > maxW && row.isNotEmpty()) { rows += row; row = mutableListOf(); rowW = 0f }
            row += i; rowW += ww + space
        }
        if (row.isNotEmpty()) rows += row
        var y = top
        for (r in rows) {
            val totalW = r.sumOf { sp.measureText(words[it]).toDouble() }.toFloat() + space * (r.size - 1)
            var cx = if (alignCenter) x + (maxW - totalW) / 2 else x
            val baseline = y - sp.ascent()
            for (i in r) {
                val ww = sp.measureText(words[i])
                val wordFrac = (i + 1).toFloat() / words.size
                val a = 0.95f * flowAlpha(reveal * words.size - i)
                sp.alpha = (255 * baseAlpha * a).roundToInt().coerceIn(0, 255)
                canvas.drawText(words[i], cx, baseline, sp)
                cx += ww + space
            }
            y = baseline + sp.descent() + subSize * 0.34f
        }
        return y - top
    }

    private fun measureSubHeight(line: LyricsShareLine, maxW: Float, subSize: Float): Float {
        val sub = line.subText?.takeIf { it.isNotBlank() } ?: return 0f
        val sp = textPaint(subSize, Color.WHITE).apply { typeface = cachedTranslationTypeface }
        return wrap(sub, sp, maxW).size * subSize * 1.55f
    }

    private fun drawBackground(canvas: Canvas) {
        // Patterns are static: draw once, blit after (preview lag fix;
        // export pixels identical).
        cachedBackground?.let { canvas.drawBitmap(it, 0f, 0f, null); return }
        val bg = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        drawBackgroundInto(Canvas(bg))
        cachedBackground = bg
        canvas.drawBitmap(bg, 0f, 0f, null)
    }

    private fun drawBackgroundInto(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        when (options.pattern) {
            SharePattern.BLURRED_ART -> {
                canvas.drawColor(0xFF101014.toInt())
                cover?.let { drawCoverFill(canvas, it, 0f, 0f, w, h, dim = 0.55f) }
            }
            SharePattern.OWN_IMAGE -> {
                fillFrame(canvas, Color.BLACK)
                (bgImage ?: cover)?.let { drawCoverFill(canvas, it, 0f, 0f, w, h, dim = 0.75f) }
            }
            SharePattern.WAVY -> {
                gradient(canvas, 0xFF2A1A5E.toInt(), 0xFF12102E.toInt())
                wavyLines(canvas, 0x33FFFFFF)
            }
            SharePattern.GRADIENT_PURPLE -> gradient(canvas, 0xFF3B1D6E.toInt(), 0xFF12082B.toInt())
            SharePattern.GRADIENT_SUNSET -> gradient(canvas, 0xFF8E2A3C.toInt(), 0xFF2B0F1E.toInt())
            SharePattern.GRADIENT_TEAL -> gradient(canvas, 0xFF0E4D4A.toInt(), 0xFF06201F.toInt())
            SharePattern.GRADIENT_MONO -> gradient(canvas, 0xFF2B2B30.toInt(), 0xFF0A0A0C.toInt())
            else -> {
                val base = when (options.pattern) {
                    SharePattern.TOPO_BLACK -> 0xFF0B0B10.toInt()
                    SharePattern.TOPO_RED -> 0xFF2B0D14.toInt()
                    SharePattern.TOPO_GREEN -> 0xFF0C241A.toInt()
                    else -> 0xFF0D1B33.toInt()
                }
                canvas.drawColor(base)
                topoLines(canvas, 0x2EFFFFFF)
            }
        }
    }

    private fun gradient(canvas: Canvas, top: Int, bottom: Int) {
        paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), top, bottom, Shader.TileMode.CLAMP)
        paint.style = Paint.Style.FILL
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null
    }

    private fun topoLines(canvas: Canvas, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 2.2f; this.color = color
        }
        val step = height / 22f
        for (row in -2..24) {
            val path = Path()
            var x = -40f
            while (x <= width + 40f) {
                val y = row * step + sin((x / width) * 6.28f + row * 0.9f) * step * 0.55f +
                    sin((x / width) * 17f + row * 2.1f) * step * 0.18f
                if (x == -40f) path.moveTo(x, y) else path.lineTo(x, y)
                x += 24f
            }
            canvas.drawPath(path, p)
        }
    }

    private fun wavyLines(canvas: Canvas, color: Int) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = width * 0.055f; this.color = color
        }
        for (row in 0..7) {
            val path = Path(); var x = -60f
            val baseY = height * (row / 7f)
            while (x <= width + 60f) {
                val y = baseY + sin((x / width) * 9.4f + row * 1.7f) * height * 0.045f
                if (x == -60f) path.moveTo(x, y) else path.lineTo(x, y)
                x += 28f
            }
            canvas.drawPath(path, p)
        }
    }

    private fun drawCoverFill(canvas: Canvas, bmp: Bitmap, x: Float, y: Float, w: Float, h: Float, dim: Float = 1f) {
        val scale = max(w / bmp.width, h / bmp.height)
        val dw = bmp.width * scale; val dh = bmp.height * scale
        val dst = RectF(x + (w - dw) / 2, y + (h - dh) / 2, x + (w + dw) / 2, y + (h + dh) / 2)
        canvas.save(); canvas.clipRect(x, y, x + w, y + h)
        canvas.drawBitmap(bmp, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
        if (dim < 1f) {
            paint.color = Color.BLACK; paint.alpha = ((1f - dim) * 255).roundToInt(); paint.style = Paint.Style.FILL
            canvas.drawRect(x, y, x + w, y + h, paint); paint.alpha = 255
        }
        canvas.restore()
    }

    private fun rounded(canvas: Canvas, rect: RectF, radius: Float, color: Int, alpha: Int = 255) {
        paint.style = Paint.Style.FILL; paint.color = color; paint.shader = null
        // Big card fills let the background animation show through subtly.
        paint.alpha = if (options.animation != ShareAnimation.NONE && rect.width() > width * 0.5f) {
            min(alpha, 222)
        } else alpha
        canvas.drawRoundRect(rect, radius, radius, paint); paint.alpha = 255
    }

    private fun credit(canvas: Canvas, x: Float, y: Float, size: Float, color: Int, align: Paint.Align = Paint.Align.LEFT) {
        if (!options.showLogo && options.customName.isBlank()) return
        val p = textPaint(size, color, 200).apply { textAlign = align }
        canvas.drawText(options.credit, x, y, p)
    }

    /** Word sweep alpha for a line: sung words full, current partial, rest dim. */
    private fun lineAlpha(line: LyricsShareLine, at: Long, still: Boolean): Float {
        if (still) return 1f
        val start = line.startMs ?: return 1f
        val end = line.endMs ?: (start + 3000)
        return when {
            at < start -> 0.38f
            at > end -> 0.55f
            else -> 1f
        }
    }

    /**
     * Draws one lyric line + translation wrapped in [maxW] from [top].
     * Returns height used. Word-by-word: when word timings exist, words not
     * yet sung are dimmed individually.
     */
    private fun drawLyricBlock(
        canvas: Canvas, line: LyricsShareLine, x: Float, top: Float, maxW: Float,
        size: Float, color: Int, at: Long, still: Boolean, alignCenter: Boolean = false, nextLineFull: Boolean = false,
    ): Float {
        val baseAlpha = lineAlpha(line, at, still)
        val p = textPaint(size, color)
        var y = top
        val words = line.timing?.words.orEmpty()
        if (words.isNotEmpty() && !still && alignCenter.not() && options.reveal == ShareReveal.WORD_BY_WORD) {
            // Word-by-word on wrapped lines: lay words out, dim unsung ones.
            var cx = x; var baseline = y - p.ascent()
            val space = p.measureText(" ")
            for (word in words) {
                val ww = p.measureText(word.text)
                if (cx + ww > x + maxW && cx > x) { cx = x; baseline += size * 1.22f }
                val span = (word.endMs - word.startMs).coerceAtLeast(1); val flow = if (lines.indexOf(line) == activeIndex(at)) flowAlpha((at - word.startMs).toFloat() / span) else 1f; p.alpha = (255 * baseAlpha * flow).roundToInt()
                canvas.drawText(word.text, cx, baseline, p)
                cx += ww + space
            }
            y = baseline + p.descent() + size * 0.18f
        } else if (!still && options.reveal == ShareReveal.WORD_BY_WORD && lines.indexOf(line) == activeIndex(at) && line.startMs != null) { val ws = line.text.split(Regex("\s+")).filter { it.isNotEmpty() }; val reveal = subReveal(line, at, still); val space = p.measureText(" "); val rows = mutableListOf<MutableList<Int>>(); var cur = mutableListOf<Int>(); var curW = 0f; for ((i, w) in ws.withIndex()) { val ww = p.measureText(w); if (cur.isNotEmpty() && curW + space + ww > maxW) { rows.add(cur); cur = mutableListOf(); curW = 0f }; if (cur.isNotEmpty()) curW += space; cur.add(i); curW += ww }; if (cur.isNotEmpty()) rows.add(cur); var baseline = y - p.ascent(); for (row in rows) { var cx = if (alignCenter) x + (maxW - row.sumOf { p.measureText(ws[it]).toDouble() }.toFloat() - space * (row.size - 1)) / 2 else x; for (i in row) { p.alpha = (255 * baseAlpha * flowAlpha(reveal * ws.size - i)).roundToInt(); p.textAlign = Paint.Align.LEFT; canvas.drawText(ws[i], cx, baseline, p); cx += p.measureText(ws[i]) + space }; baseline += size * 1.22f }; y = baseline - size * 1.22f + p.descent() + size * 0.18f; p.textAlign = Paint.Align.LEFT } else { for (row in wrap(line.text, p, maxW)) {
                val baseline = y - p.ascent()
                p.alpha = (255 * baseAlpha).roundToInt()
                p.textAlign = if (alignCenter) Paint.Align.CENTER else Paint.Align.LEFT
                canvas.drawText(row, if (alignCenter) x + maxW / 2 else x, baseline, p)
                y = baseline + p.descent() + size * 0.16f
            }
            p.textAlign = Paint.Align.LEFT
        }
        val sub = line.subText
        if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION && !sub.isNullOrBlank() && sub != line.text) {
            // Own clear space under the (possibly two-row) original, revealed
            // in step with the sung words — never merged, hidden, or instant.
            y += size * 0.22f
            y += drawSubText(
                canvas, line, x, y, maxW, size * 0.58f * options.translationScale, color, baseAlpha, at, still, alignCenter, nextLineFull,
            )
        }
        return y - top
    }

    /** Height [drawLyricBlock] will use, so neighbours never overlap it. */
    private fun measureLyricBlock(line: LyricsShareLine, maxW: Float, size: Float): Float {
        val p = textPaint(size, Color.WHITE)
        var h = wrap(line.text, p, maxW).size * (size * 1.38f)
        val sub = line.subText
        if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION && !sub.isNullOrBlank() && sub != line.text) {
            h += size * 0.22f + measureSubHeight(line, maxW, size * 0.58f * options.translationScale)
        }
        return h
    }

    private fun footer(canvas: Canvas, rect: RectF, dark: Boolean = true) {
        val thumb = rect.height() - 44f
        drawArtwork(canvas, cover, request.song.title, rect.left + 34f, rect.top + 22f, thumb, false)
        val tx = rect.left + 34f + thumb + 30f
        val room = rect.right - 30f - tx
        val title = textPaint(46f, if (dark) Color.WHITE else 0xFF000000.toInt())
        canvas.drawText(ellipsised(request.song.title, title, room), tx, rect.top + rect.height() / 2 - 6f, title)
        val artist = textPaint(38f, if (dark) 0xB3FFFFFF.toInt() else 0x99000000.toInt())
        canvas.drawText(ellipsised(request.song.artist, artist, room), tx, rect.top + rect.height() / 2 + 48f, artist)
        credit(canvas, rect.right - 30f, rect.bottom - 18f, 26f, if (dark) 0x99FFFFFF.toInt() else 0x66000000.toInt(), Paint.Align.RIGHT)
    }

    private fun videoFrame(at: Long): Bitmap? {
        val r = retriever ?: return null
        if (videoDurationMs <= 0) return null
        val pos = elapsedMs(at) % videoDurationMs
        val bucket = pos / 100 * 100
        if (bucket == cachedFrameAt) return cachedFrame
        cachedFrameAt = bucket
        cachedFrame = runCatching {
            r.getFrameAtTime(bucket * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
        }.getOrNull() ?: cachedFrame
        return cachedFrame
    }

    private fun drawWindow(canvas: Canvas, rect: RectF, at: Long) {
        canvas.save()
        canvas.clipPath(Path().apply { addRoundRect(rect, 36f, 36f, Path.Direction.CW) })
        val frame = videoFrame(at)
        when {
            frame != null -> drawCoverFill(canvas, frame, rect.left, rect.top, rect.width(), rect.height())
            cover != null -> drawCoverFill(canvas, cover, rect.left, rect.top, rect.width(), rect.height())
            else -> { paint.color = 0xFF222228.toInt(); paint.style = Paint.Style.FILL; canvas.drawRect(rect, paint) }
        }
        canvas.restore()
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 2f; paint.color = 0x33FFFFFF
        canvas.drawRoundRect(rect, 36f, 36f, paint); paint.style = Paint.Style.FILL
    }

    // ── 1. Landscape scrolling ───────────────────────────────────────────
    private fun drawLandscape(canvas: Canvas, at: Long, still: Boolean) {
        fillFrame(canvas, 0xFF101014.toInt())
        cover?.let { drawCoverFill(canvas, it, 0f, 0f, width.toFloat(), height.toFloat(), dim = 0.42f) }
        val coverSize = height * 0.52f
        val cx = 110f; val cy = (height - coverSize) / 2 - 70f
        canvas.save()
        canvas.clipPath(Path().apply {
            addRoundRect(RectF(cx, cy, cx + coverSize, cy + coverSize), 28f, 28f, Path.Direction.CW)
        })
        val coverFrame = videoFrame(at)
        when {
            coverOverride != null -> drawCoverFill(canvas, coverOverride, cx, cy, coverSize, coverSize); coverFrame != null -> drawCoverFill(canvas, coverFrame, cx, cy, coverSize, coverSize)
            cover != null -> drawCoverFill(canvas, cover, cx, cy, coverSize, coverSize)
            else -> drawArtwork(canvas, null, request.song.title, cx, cy, coverSize, false)
        }
        canvas.restore()
        val title = textPaint(52f, Color.WHITE)
        canvas.drawText(ellipsised(request.song.title, title, coverSize), cx, cy + coverSize + 72f, title)
        val artist = textPaint(42f, 0xB3FFFFFF.toInt())
        canvas.drawText(ellipsised(request.song.artist, artist, coverSize), cx, cy + coverSize + 128f, artist)
        credit(canvas, cx, height - 44f, 30f, 0x99FFFFFF.toInt())

        val lx = cx + coverSize + 110f
        val lw = width - lx - 90f
        val active = activeIndex(at)
        // Smooth scroll: fractional index easing into the active line.
        // One-line (animation/intro) mode: no scroll, only the active line.
        val frac = if (options.oneLinePerCard) active.toFloat() else fractionalIndex(at, active)
        
        // Dark scrim behind the lyrics column so text/Bengali stay readable
        // over bright cover art at any size.
        rounded(canvas, RectF(lx - 36f, 48f, width - 40f, height - 48f), 36f, 0xFF000000.toInt(), 150)
        canvas.save(); canvas.clipRect(lx - 10f, 60f, width - 40f, height - 60f)
        // Auto-fit: enlarging English/Bengali shrinks uniformly to fit the
        // column height instead of covering the translation.
        var size = 64f * options.textScale
        val tallest = lines.maxOfOrNull { measureLyricBlock(it, lw, size) } ?: 0f
        size *= fitScaleFactor(tallest, height * 0.66f)
        // Cumulative stacking by measured height: a two-row line plus its
        // translation pushes the next line down instead of overlapping it.
        val heights = lines.map { measureLyricBlock(it, lw, size) + 34f }
        val anchorY = height / 2f - (heights.getOrNull(active) ?: 0f) / 2f
        val tops = FloatArray(lines.size)
        var acc = anchorY
        for (i in active until lines.size) { tops[i] = acc; acc += heights[i] }
        acc = anchorY
        for (i in active - 1 downTo 0) { acc -= heights[i]; tops[i] = acc }
        
        
        
        
        val scrollShift = (frac - active) * (heights.getOrNull(active) ?: 0f)
        lines.forEachIndexed { i, line ->
            if (options.oneLinePerCard && i != active) return@forEachIndexed
            if (i !in (active - options.visibleLines / 2)..(active + options.visibleLines / 2)) return@forEachIndexed
            val y = tops[i] - scrollShift
            if (y < -heights[i] || y > height) return@forEachIndexed
            val dist = abs(i - frac)
            val alpha = when { dist < 0.5f -> 1f; dist < 1.5f -> 0.55f; else -> 0.32f }
            canvas.saveLayerAlpha(lx - 10f, y - 90f, width - 40f, y + heights[i], (alpha * 255).roundToInt())
            // Active line sweeps word-by-word with the vocal (was forced still,
            // which broke landscape time-sync); Bengali reveals with it.
            drawLyricBlock(canvas, line, lx, y, lw, size, Color.WHITE, at, still, nextLineFull = true)
            canvas.restore()
        }
        canvas.restore()
    }

    private fun fractionalIndex(at: Long, active: Int): Float {
        val cur = lines.getOrNull(active) ?: return 0f
        val start = cur.startMs ?: return active.toFloat()
        val prev = lines.getOrNull(active - 1) ?: return active.toFloat()
        val span = (start - (prev.startMs ?: start)).coerceAtLeast(1)
        val into = (at - start).toFloat()
        // Ease the scroll over the first 450ms of the line.
        val p = (into * options.animSpeed / 450f).coerceIn(0f, 1f)
        val eased = p * p * (3 - 2 * p)
        return if (active == 0) 0f else (active - 1) + eased
    }

    // ── 2. Kinetic card: card fills the whole frame, no outer background ──
    private fun drawKinetic(canvas: Canvas, at: Long, still: Boolean) {
        // Intro is handled in render() for every style.
        val chunkIndex = chunks.indexOfLast { chunk ->
            (chunk.firstOrNull()?.startMs ?: Long.MAX_VALUE) <= at
        }.coerceAtLeast(0)
        val chunk = chunks.getOrNull(chunkIndex).orEmpty()
        val (cardColor, textColor) = kineticColours(options.colours, chunkIndex)
        // Full-bleed card: the colour IS the frame (1:1 type by default).
        fillFrame(canvas, cardColor)
        val card = RectF(0f, 0f, width.toFloat(), height.toFloat())
        drawStar(canvas, width / 2f, height - 128f, 30f, textColor)
        credit(canvas, width / 2f, height - 52f, 30f, textColor, Paint.Align.CENTER)

        data class PopWord(val text: String, val startMs: Long, val line: LyricsShareLine)
        val popWords = mutableListOf<PopWord>()
        for (line in chunk) {
            val timed = line.timing?.words.orEmpty()
            if (timed.isNotEmpty()) {
                timed.forEach { popWords += PopWord(it.text, it.startMs, line) }
            } else {
                val start = line.startMs ?: at
                val end = line.endMs ?: (start + 3000)
                val ws = line.text.split(' ').filter { it.isNotEmpty() }
                ws.forEachIndexed { i, w ->
                    popWords += PopWord(w, start + (end - start) * i / max(1, ws.size), line)
                }
            }
        }
        val size = (if (popWords.size <= 3) 132f else if (popWords.size <= 6) 104f else 84f) * options.textScale
        val p = textPaint(size, textColor)
        val maxW = width - 150f
        val rows = mutableListOf<List<PopWord>>(); var row = mutableListOf<PopWord>(); var rowW = 0f
        val space = p.measureText(" ")
        for (w in popWords) {
            val ww = p.measureText(w.text)
            if (rowW + ww > maxW && row.isNotEmpty()) { rows += row; row = mutableListOf(); rowW = 0f }
            row += w; rowW += ww + space
        }
        if (row.isNotEmpty()) rows += row
        val rowH = size * 1.24f
        val subLines = if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION) {
            chunk.filter { !it.subText.isNullOrBlank() }
        } else emptyList()
        val subSize = 46f * options.translationScale
        val subH = subLines.sumOf { measureSubHeight(it, maxW, subSize).toDouble() }.toFloat() +
            if (subLines.isEmpty()) 0f else 30f
        var y = card.centerY() - (rows.size * rowH + subH) / 2
        // Auto-fit whole block (English + Bengali) inside the frame.
        val fit = fitScaleFactor(rows.size * rowH + subH, height - 280f)
        canvas.save(); canvas.scale(fit, fit, card.centerX(), card.centerY())
        for (r in rows) {
            val totalW = r.sumOf { p.measureText(it.text).toDouble() }.toFloat() + space * (r.size - 1)
            var x = card.centerX() - totalW / 2
            val baseline = y - p.ascent()
            for (w in r) {
                val ww = p.measureText(w.text)
                val progress = if (still || options.reveal == ShareReveal.FULL_LINE) 1f else ((at - w.startMs) * options.animSpeed / 320f).coerceIn(0f, 1f)
                run {
                    val eased = 1f - (1f - progress) * (1f - progress)
                    val scale = 0.94f + 0.06f * eased
                    canvas.save()
                    canvas.scale(scale, scale, x + ww / 2, baseline - size * 0.35f)
                    p.alpha = (255 * flowAlpha(progress)).roundToInt()
                    canvas.drawText(w.text, x, baseline, p)
                    canvas.restore()
                }
                x += ww + space
            }
            y += rowH
        }
        if (subLines.isNotEmpty()) {
            var sy = y + 30f
            for (line in subLines) {
                sy += drawSubText(canvas, line, 75f, sy, maxW, subSize, textColor, 0.95f, at, still, alignCenter = true)
            }
        }
        canvas.restore()
    }

    private fun drawWordFlip(canvas: Canvas, at: Long, still: Boolean) {
        val active = activeIndex(at)
        val line = lines.getOrNull(active) ?: run { fillFrame(canvas, 0xFF111111.toInt()); return }
        var wordIndex = 0; var current = ""; var currentStart = 0L; var currentEnd = 1L
        for ((i, l) in lines.withIndex()) {
            val timed = l.timing?.words.orEmpty()
            val ws = if (timed.isNotEmpty()) timed.map { it.text to it.startMs } else {
                val start = l.startMs ?: 0L; val end = l.endMs ?: (start + 3000)
                val parts = l.text.split(' ').filter { it.isNotEmpty() }
                parts.mapIndexed { j, w -> w to (start + (end - start) * j / max(1, parts.size)) }
            }
            if (i < active) { wordIndex += ws.size; continue }
            val local = if (still) 0 else ws.indexOfLast { at >= it.second }.coerceAtLeast(0)
            wordIndex += local; current = ws.getOrNull(local)?.first.orEmpty(); currentStart = ws.getOrNull(local)?.second ?: at; currentEnd = ws.getOrNull(local + 1)?.second ?: (l.endMs ?: (currentStart + 500)); break
        }
        val dark = wordIndex % 2 == 0
        val bg = if (dark) 0xFF111111.toInt() else 0xFFF3EAD8.toInt()
        val fg = if (dark) 0xFFF3EAD8.toInt() else 0xFF111111.toInt()
        fillFrame(canvas, bg)
        if (options.reveal == ShareReveal.FULL_LINE) { val fp = textPaint(110f * options.textScale, fg).apply { typeface = weighted("sans-serif-condensed", 900); textAlign = Paint.Align.CENTER; clearShadowLayer() }; var yy = height * 0.38f; for (row in wrap(line.text, fp, width - 150f)) { canvas.drawText(row, width / 2f, yy, fp); yy += 110f * options.textScale * 1.22f }; if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION) drawSubText(canvas, line, 75f, yy + 20f, width - 150f, 52f * options.translationScale, fg, 0.95f, at, still, alignCenter = true); credit(canvas, width / 2f, height - 52f, 30f, fg, Paint.Align.CENTER); return }; val word = current.uppercase()
        var size = 300f * options.textScale
        val p = textPaint(size, fg).apply { typeface = weighted("sans-serif-condensed", 900); textAlign = Paint.Align.CENTER; clearShadowLayer() }
        val maxW = width - 90f
        while (size > 60f && p.measureText(word) > maxW) { size *= 0.92f; p.textSize = size }
        val cy = height * 0.46f
        p.alpha = (255 * flowAlpha(if (still) 1f else (at - currentStart).toFloat() / (currentEnd - currentStart).coerceAtLeast(1))).roundToInt(); canvas.drawText(word, width / 2f, cy - (p.ascent() + p.descent()) / 2, p)
        if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION) {
            drawSubText(canvas, line, 75f, cy + size * 0.75f, width - 150f, 52f * options.translationScale, fg, 0.95f, at, still, alignCenter = true)
        }
        credit(canvas, width / 2f, height - 52f, 30f, fg, Paint.Align.CENTER)
    }

    private fun drawStar(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
        val path = Path()
        for (i in 0 until 10) {
            val r = if (i % 2 == 0) radius else radius * 0.45f
            val angle = -Math.PI / 2 + i * Math.PI / 5
            val x = cx + (r * kotlin.math.cos(angle)).toFloat()
            val y = cy + (r * kotlin.math.sin(angle)).toFloat()
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        paint.style = Paint.Style.FILL; paint.color = color; paint.alpha = 255; paint.shader = null
        canvas.drawPath(path, paint)
    }

    // ── 3. MV window portrait ────────────────────────────────────────────
    private fun drawMvWindow(canvas: Canvas, at: Long, still: Boolean) {
        fillFrame(canvas, 0xFF0A0A0C.toInt())
        val margin = width * 0.07f
        val winH = height * 0.30f
        drawWindow(canvas, RectF(margin, 70f, width - margin, 70f + winH), at)
        val cardTop = 70f + winH + 46f
        val cardBottom = height - 210f
        val card = RectF(margin, cardTop, width - margin, cardBottom)
        rounded(canvas, card, 44f, 0xFF1B1B1F.toInt())
        drawScrollingLines(canvas, card, at, still, footerH = 170f)
        // Progress bar.
        val total = (timeline?.durationMs ?: 0L).coerceAtLeast(1)
        val elapsed = elapsedMs(at).coerceIn(0, total)
        val barY = height - 120f
        val timePaint = textPaint(34f, 0xCCFFFFFF.toInt())
        canvas.drawText(clock(elapsed), margin, barY + 12f, timePaint)
        val totalText = clock(total)
        canvas.drawText(totalText, width - margin - timePaint.measureText(totalText), barY + 12f, timePaint)
        val bx = margin + 110f; val bw = width - margin * 2 - 220f
        rounded(canvas, RectF(bx, barY - 4f, bx + bw, barY + 4f), 4f, 0xFF3A3A40.toInt())
        rounded(canvas, RectF(bx, barY - 4f, bx + bw * elapsed / total, barY + 4f), 4f, 0xFF2E9BFF.toInt())
        val knobX = bx + bw * elapsed / total
        paint.color = 0xFF2E9BFF.toInt(); paint.style = Paint.Style.FILL
        canvas.drawCircle(knobX, barY, 20f, paint)
    }

    // ── 4. Full card portrait ────────────────────────────────────────────
    private fun drawFullCard(canvas: Canvas, at: Long, still: Boolean) {
        fillFrame(canvas, Color.BLACK)
        val margin = width * 0.045f
        val card = RectF(margin, 56f, width - margin, height - 56f)
        rounded(canvas, card, 52f, 0xFF1B1B1F.toInt())
        drawScrollingLines(canvas, card, at, still, footerH = 250f, footerWindow = true, atForWindow = at)
    }

    /** Lines inside [card] with footer; active bright, others dim, smooth scroll. */
    private fun drawScrollingLines(
        canvas: Canvas, card: RectF, at: Long, still: Boolean,
        footerH: Float, footerWindow: Boolean = false, atForWindow: Long = at,
    ) {
        val pad = 56f
        val footer = RectF(card.left, card.bottom - footerH, card.right, card.bottom)
        paint.color = 0x1AFFFFFF; paint.style = Paint.Style.FILL
        canvas.drawRect(footer.left, footer.top, footer.right, footer.bottom, paint)
        if (footerWindow) {
            val winW = footerH * 1.55f
            drawWindow(
                canvas,
                RectF(card.left + 40f, footer.top + 36f, card.left + 40f + winW, footer.bottom - 36f),
                atForWindow,
            )
            val tx = card.left + 40f + winW + 36f
            val room = card.right - 40f - tx
            val title = textPaint(50f, Color.WHITE)
            canvas.drawText(ellipsised(request.song.title, title, room), tx, footer.centerY() - 8f, title)
            val artist = textPaint(42f, 0xB3FFFFFF.toInt())
            canvas.drawText(ellipsised(request.song.artist, artist, room), tx, footer.centerY() + 54f, artist)
            credit(canvas, card.right - 36f, footer.bottom - 20f, 26f, 0x99FFFFFF.toInt(), Paint.Align.RIGHT)
        } else {
            footer(canvas, footer)
        }
        val active = activeIndex(at)
        // One-line (animation/intro) mode: only the active line + Bengali.
        val frac = if (options.oneLinePerCard) active.toFloat() else fractionalIndex(at, active)
        val areaTop = card.top + pad
        val areaH = footer.top - areaTop - 20f
        
        canvas.save()
        canvas.clipRect(card.left + 8f, areaTop - 30f, card.right - 8f, footer.top - 8f)
        var size = 62f * options.textScale
        val tallestBlock = lines.maxOfOrNull { measureLyricBlock(it, card.width() - pad * 2, size) } ?: 0f
        size *= fitScaleFactor(tallestBlock, areaH * 0.72f)
        val heights = lines.map { measureLyricBlock(it, card.width() - pad * 2, size) + 40f }
        val anchorY = areaTop + areaH / 2f - (heights.getOrNull(active) ?: 0f) / 2f
        val step = max(areaH / options.visibleLines, heights.maxOrNull() ?: 0f)
        val tops = FloatArray(lines.size) { anchorY + (it - active) * step }
        val shift = (frac - active) * step
        
        
        
        
        
        lines.forEachIndexed { i, line ->
            if (options.oneLinePerCard && i != active) return@forEachIndexed
            if (i !in (active - options.visibleLines / 2)..(active + options.visibleLines / 2)) return@forEachIndexed
            val y = tops[i] - shift
            if (y < areaTop - heights[i] || y > footer.top) return@forEachIndexed
            drawLyricBlock(canvas, line, card.left + pad, y, card.width() - pad * 2, size, Color.WHITE, at, still, nextLineFull = true)
        }
        canvas.restore()
    }


    // ── 5. Retro phone ───────────────────────────────────────────────────
    private fun drawRetro(canvas: Canvas, at: Long, still: Boolean) {
        fillFrame(canvas, Color.BLACK)
        val (screen, ink) = options.colours.card to options.colours.text
        val margin = width * 0.045f
        val rect = RectF(margin, height * 0.10f, width - margin, height * 0.90f)
        rounded(canvas, rect, 90f, screen)
        val p = textPaint(40f, ink)
        // Status row: signal bars, message, moon/cloud, clock, battery.
        var sx = rect.left + 54f
        for (i in 0..3) {
            val bh = 16f + i * 10f
            paint.style = Paint.Style.FILL; paint.color = ink; paint.alpha = 255
            canvas.drawRect(sx, rect.top + 86f - bh, sx + 12f, rect.top + 86f, paint)
            sx += 20f
        }
        canvas.drawText("✉", sx + 16f, rect.top + 88f, p)
        val moon = textPaint(52f, ink).apply { textAlign = Paint.Align.CENTER }
        canvas.drawText("☾", rect.centerX() - 60f, rect.top + 92f, moon)
        canvas.drawText("☁", rect.centerX() + 30f, rect.top + 96f, moon)
        canvas.drawText("🕊", rect.centerX() + 130f, rect.top + 92f, textPaint(40f, ink))
        val clockText = clock(elapsedMs(at).coerceAtLeast(0))
        val cp = textPaint(42f, ink).apply { textAlign = Paint.Align.RIGHT }
        canvas.drawText(clockText, rect.right - 150f, rect.top + 88f, cp)
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 5f; paint.color = ink
        canvas.drawRect(rect.right - 128f, rect.top + 52f, rect.right - 58f, rect.top + 88f, paint)
        paint.style = Paint.Style.FILL
        canvas.drawRect(rect.right - 122f, rect.top + 58f, rect.right - 82f, rect.top + 82f, paint)
        canvas.drawRect(rect.right - 56f, rect.top + 62f, rect.right - 46f, rect.top + 78f, paint)
        // Decorations.
        canvas.drawText("♥", rect.left + 64f, rect.top + 210f, textPaint(64f, ink))
        drawStar(canvas, rect.right - 110f, rect.top + 190f, 44f, ink)
        canvas.drawText("🐈", rect.left + 60f, rect.bottom - 170f, textPaint(64f, ink))
        val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = ink; alpha = 200 }
        canvas.drawCircle(rect.right - 140f, rect.bottom - 240f, 78f, disc)
        disc.color = screen; canvas.drawCircle(rect.right - 140f, rect.bottom - 240f, 26f, disc)
        // Active line, pixel type, fade in; translation clear underneath.
        val active = activeIndex(at)
        val line = lines.getOrNull(active)
        if (line != null) {
            var size = 84f * options.textScale
            size *= fitScaleFactor(measureLyricBlock(line, rect.width() - 170f, size), rect.height() * 0.42f)
            val lp = textPaint(size, ink)
            val fade = if (still || options.reveal == ShareReveal.FULL_LINE) 1f else ((at - (line.startMs ?: at)) * options.animSpeed / 400f).coerceIn(0f, 1f)
            lp.alpha = (255 * (0.25f + 0.75f * fade)).roundToInt()
            var y = rect.top + rect.height() * 0.34f
            val reveal = if (options.reveal == ShareReveal.FULL_LINE || still) 1f else subReveal(line, at, still)
            val origWords = line.text.split(' ').filter { it.isNotEmpty() }
            val spaceW = lp.measureText(" ")
            val maxW = rect.width() - 170f
            val origRows = mutableListOf<List<Int>>()
            var origRow = mutableListOf<Int>()
            var origRowW = 0f
            origWords.forEachIndexed { i, word ->
                val w = lp.measureText(word)
                val add = if (origRow.isEmpty()) w else spaceW + w
                if (origRow.isNotEmpty() && origRowW + add > maxW) { origRows += origRow; origRow = mutableListOf(); origRowW = 0f }
                if (origRow.isNotEmpty()) origRowW += spaceW
                origRow += i; origRowW += w
            }
            if (origRow.isNotEmpty()) origRows += origRow
            val baseAlpha = 0.55f + 0.45f * fade
            for (indices in origRows) {
                var x = rect.left + 72f
                for (i in indices) {
                    val a = flowAlpha(reveal * origWords.size - i)
                    lp.alpha = (255 * baseAlpha * a).roundToInt()
                    canvas.drawText(origWords[i], x, y - lp.ascent(), lp)
                    x += lp.measureText(origWords[i]) + spaceW
                }
                y += size * 1.28f
            }
            val sub = line.subText
            if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION && !sub.isNullOrBlank() && sub != line.text) {
                y += 26f
                drawSubText(canvas, line, rect.left + 72f, y, rect.width() - 170f,
                    52f * options.translationScale, ink, 0.95f, at, still)
            }
        }
        // Footer: menu / name / clear.
        val fp = textPaint(44f, ink)
        canvas.drawText("menu", rect.left + 54f, rect.bottom - 54f, fp)
        val nameP = textPaint(40f, ink).apply { textAlign = Paint.Align.CENTER }
        canvas.drawText(options.credit, rect.centerX(), rect.bottom - 54f, nameP)
        val clearP = textPaint(44f, ink).apply { textAlign = Paint.Align.RIGHT }
        canvas.drawText("clear", rect.right - 54f, rect.bottom - 54f, clearP)
    }

    // ── 6. Landscape minimal ─────────────────────────────────────────────
    private fun drawLandscapeMinimal(canvas: Canvas, at: Long, still: Boolean) {
        fillFrame(canvas, Color.BLACK)
        val art = height * 0.78f
        val ax = 90f; val ay = (height - art) / 2
        canvas.save()
        canvas.clipPath(Path().apply {
            addRoundRect(RectF(ax, ay, ax + art, ay + art), 36f, 36f, Path.Direction.CW)
        })
        val artFrame = videoFrame(at)
        when {
            coverOverride != null -> drawCoverFill(canvas, coverOverride, ax, ay, art, art); artFrame != null -> drawCoverFill(canvas, artFrame, ax, ay, art, art)
            cover != null -> drawCoverFill(canvas, cover, ax, ay, art, art)
            else -> drawArtwork(canvas, null, request.song.title, ax, ay, art, false)
        }
        canvas.restore()
        val tx = ax + art + 100f
        val room = width - tx - 90f
        val title = textPaint(76f, Color.WHITE)
        var ty = height * 0.24f
        for (rowText in wrap(request.song.title, title, room).take(2)) {
            canvas.drawText(rowText, tx, ty, title); ty += 92f
        }
        val artist = textPaint(50f, 0xB3FFFFFF.toInt())
        canvas.drawText(ellipsised(request.song.artist, artist, room), tx, ty + 16f, artist)
        credit(canvas, tx, ty + 86f, 40f, 0x99FFFFFF.toInt())
        val active = activeIndex(at)
        val line = lines.getOrNull(active) ?: return
        val fade = if (still || options.reveal == ShareReveal.FULL_LINE) 1f else ((at - (line.startMs ?: at)) * options.animSpeed / 450f).coerceIn(0f, 1f)
        var size = 72f * options.textScale
        size *= fitScaleFactor(measureLyricBlock(line, room, size), height * 0.30f)
        val lp = textPaint(size, Color.WHITE, (255 * fade).roundToInt())
        var y = height * 0.72f
        val ws = line.text.split(Regex("\s+")).filter { it.isNotEmpty() }; val reveal = if (still || options.reveal == ShareReveal.FULL_LINE) 1f else subReveal(line, at, still); var cx = tx; val space = lp.measureText(" "); for ((i, w) in ws.withIndex()) { val ww = lp.measureText(w); if (cx > tx && cx + ww > tx + room) { cx = tx; y += size * 1.3f }; lp.alpha = (255 * (0.55f + 0.45f * fade) * flowAlpha(reveal * ws.size - i)).roundToInt(); canvas.drawText(w, cx, y, lp); cx += ww + space }; y += size * 1.3f
        val sub = line.subText
        if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION && !sub.isNullOrBlank() && sub != line.text) {
            y += 14f
            drawSubText(canvas, line, tx, y, room, 48f * options.translationScale,
                Color.WHITE, if (options.reveal == ShareReveal.FULL_LINE) 0.95f else fade, at, still)
        }
    }

    // ── 7. Notebook ──────────────────────────────────────────────────────
    private fun drawNotebook(canvas: Canvas, at: Long, still: Boolean) {
        fillFrame(canvas, 0xFF2A2A30.toInt())
        val margin = width * 0.05f
        val page = RectF(margin, height * 0.06f, width - margin, height * 0.94f)
        rounded(canvas, page, 48f, 0xFFFBF7EA.toInt())
        // Ruled lines + red margin line.
        val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 3f; color = 0xFFB9CFE8.toInt()
        }
        var ry = page.top + 190f
        while (ry < page.bottom - 90f) {
            canvas.drawLine(page.left + 36f, ry, page.right - 36f, ry, rule)
            ry += 118f
        }
        rule.color = 0xFFF0A8A8.toInt()
        canvas.drawLine(page.left + 120f, page.top + 36f, page.left + 120f, page.bottom - 36f, rule)
        credit(canvas, page.right - 54f, page.top + 96f, 38f, 0xFF8A7A5A.toInt(), Paint.Align.RIGHT)
        // Words appear one by one, tidy rows, varied typefaces per word.
        val chunkIndex = chunks.indexOfLast { chunk ->
            (chunk.firstOrNull()?.startMs ?: Long.MAX_VALUE) <= at
        }.coerceAtLeast(0)
        val chunk = chunks.getOrNull(chunkIndex).orEmpty()
        data class NBWord(val text: String, val startMs: Long)
        val words = mutableListOf<NBWord>()
        for (line in chunk) {
            val timed = line.timing?.words.orEmpty()
            if (timed.isNotEmpty()) timed.forEach { words += NBWord(it.text, it.startMs) }
            else {
                val start = line.startMs ?: at
                val end = line.endMs ?: (start + 3000)
                val ws = line.text.split(' ').filter { it.isNotEmpty() }
                ws.forEachIndexed { i, w -> words += NBWord(w, start + (end - start) * i / max(1, ws.size)) }
            }
        }
        val families = listOf("serif", "sans-serif", "cursive", "sans-serif-condensed")
        val size = 92f * options.textScale
        val maxW = page.width() - 230f
        val left = page.left + 170f
        var x = left; var baseline = page.top + 330f
        words.forEachIndexed { i, word ->
            val p = textPaint(size, 0xFF22222A.toInt()).apply {
                typeface = weighted(families[i % families.size], 800)
            }
            val ww = p.measureText(word.text)
            if (x + ww > left + maxW && x > left) { x = left; baseline += 118f }
            val progress = if (still || options.reveal == ShareReveal.FULL_LINE) 1f else ((at - word.startMs) * options.animSpeed / 300f).coerceIn(0f, 1f)
            run {
                p.alpha = (255 * flowAlpha(progress)).roundToInt()
                canvas.drawText(word.text, x, baseline, p)
            }
            x += ww + p.measureText(" ")
        }
        val subLines = if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION) {
            chunk.filter { !it.subText.isNullOrBlank() }
        } else emptyList()
        if (subLines.isNotEmpty()) {
            var sy = baseline + 90f
            for (line in subLines) {
                sy += drawSubText(canvas, line, left, sy, maxW, 54f * options.translationScale,
                    0xFF4A3F28.toInt(), 1f, at, still)
            }
        }
    }

    // ── 8. Mono flash ────────────────────────────────────────────────────
    private fun drawMonoFlash(canvas: Canvas, at: Long, still: Boolean) {
        val chunkIndex = chunks.indexOfLast { chunk ->
            (chunk.firstOrNull()?.startMs ?: Long.MAX_VALUE) <= at
        }.coerceAtLeast(0)
        val dark = chunkIndex % 2 == 0
        val bg = if (dark) Color.BLACK else Color.WHITE
        val ink = if (dark) Color.WHITE else Color.BLACK
        fillFrame(canvas, bg)
        credit(canvas, width - 56f, 92f, 36f, ink, Paint.Align.RIGHT)
        val chunk = chunks.getOrNull(chunkIndex).orEmpty()
        data class MWord(val text: String, val startMs: Long)
        val words = mutableListOf<MWord>()
        for (line in chunk) {
            val timed = line.timing?.words.orEmpty()
            if (timed.isNotEmpty()) timed.forEach { words += MWord(it.text, it.startMs) }
            else {
                val start = line.startMs ?: at
                val end = line.endMs ?: (start + 3000)
                val ws = line.text.split(' ').filter { it.isNotEmpty() }
                ws.forEachIndexed { i, w -> words += MWord(w, start + (end - start) * i / max(1, ws.size)) }
            }
        }
        val size = 66f * options.textScale
        val p = textPaint(size, ink)
        val maxW = width - 220f
        val rows = mutableListOf<List<MWord>>(); var row = mutableListOf<MWord>(); var rowW = 0f
        val space = p.measureText(" ")
        for (w in words) {
            val ww = p.measureText(w.text)
            if (rowW + ww > maxW && row.isNotEmpty()) { rows += row; row = mutableListOf(); rowW = 0f }
            row += w; rowW += ww + space
        }
        if (row.isNotEmpty()) rows += row
        val subLines = if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION) {
            chunk.filter { !it.subText.isNullOrBlank() }
        } else emptyList()
        val rowH = size * 1.35f
        val subH = subLines.sumOf { measureSubHeight(it, maxW, 52f * options.translationScale).toDouble() }.toFloat()
        var y = height / 2f - (rows.size * rowH + subH) / 2
        val fit = fitScaleFactor(rows.size * rowH + subH, height - 240f)
        canvas.save(); canvas.scale(fit, fit, width / 2f, height / 2f)
        for (r in rows) {
            val totalW = r.sumOf { p.measureText(it.text).toDouble() }.toFloat() + space * (r.size - 1)
            var x = width / 2f - totalW / 2
            val baseline = y - p.ascent()
            for (w in r) {
                val ww = p.measureText(w.text)
                val progress = if (still || options.reveal == ShareReveal.FULL_LINE) 1f else ((at - w.startMs) * options.animSpeed / 260f).coerceIn(0f, 1f)
                run {
                    p.alpha = (255 * flowAlpha(progress)).roundToInt()
                    canvas.drawText(w.text, x, baseline, p)
                }
                x += ww + space
            }
            y += rowH
        }
        if (subLines.isNotEmpty()) {
            var sy = y + 40f
            for (line in subLines) {
                sy += drawSubText(canvas, line, 110f, sy, maxW, 52f * options.translationScale,
                    ink, 0.95f, at, still, alignCenter = true)
            }
        }
        canvas.restore()
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }
}

/**
 * Wraps the classic card painter so intro + background animation apply to
 * Classic too. Animation is a subtle overlay there (the classic card owns
 * its backdrop); intro replaces the frame until lyrics start.
 */
internal fun decorateSharePainter(
    delegate: SharePainter,
    options: ShareStyleOptions,
    firstStartMs: Long?,
    title: String = "",
    artist: String = "",
): SharePainter = object : SharePainter {
    override val width: Int = delegate.width
    override val height: Int = delegate.height
    override val pageCount: Int = delegate.pageCount
    override fun render(positionMs: Long?, into: Bitmap?): Bitmap {
        val bitmap = delegate.render(positionMs, into)
        if (positionMs == null) return bitmap
        val canvas = Canvas(bitmap)
        if (bitmap.width != width || bitmap.height != height) {
            canvas.scale(bitmap.width / width.toFloat(), bitmap.height / height.toFloat())
        }
        val first = firstStartMs
        if (first != null && options.introSeconds > 0 && positionMs < first) {
            val progress = introProgress(first, options.introSeconds, positionMs)
            if (options.animation != ShareAnimation.NONE) {
                canvas.drawColor(0xFF0B1026.toInt())
                drawShareAnimation(canvas, options.animation, positionMs, width, height, 0.55f)
            }
            drawShareIntro(
                canvas, options.introType, progress, width, height, options.colours,
                title, artist, options.credit, null,
                overBackground = options.animation != ShareAnimation.NONE,
            )
            return bitmap
        }
        if (options.animation != ShareAnimation.NONE) {
            drawShareAnimation(canvas, options.animation, positionMs, width, height, 0.5f)
        }
        return bitmap
    }
}


/**
 * Intro animations before the first line. [progress] 0..1 spans exactly the
 * chosen 1–10s, so every type stretches/compresses smoothly to that length.
 * Same painter for preview and export, all templates incl. Classic.
 */
internal fun drawShareIntro(
    canvas: Canvas, type: ShareIntro, progress: Float, w: Int, h: Int,
    colours: ShareColours, title: String, artist: String, credit: String,
    cover: Bitmap?, overBackground: Boolean,
) {
    val wf = w.toFloat(); val hf = h.toFloat()
    val e = progress.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
    val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG)
    fun bg(color: Int) { if (!overBackground) canvas.drawColor(color) }
    fun scaled(scale: Float, dy: Float = 0f, block: () -> Unit) {
        canvas.save()
        canvas.translate(0f, dy)
        canvas.scale(scale, scale, wf / 2f, hf / 2f)
        block()
        canvas.restore()
    }
    // Mapped clock: motion completes exactly with the chosen duration.
    val tMs = (e * 6000f).toLong()
    when (type) {
        ShareIntro.STAR_ZOOM -> {
            bg(0xFFDCE9F5.toInt())
            val (cardColor, textColor) = kineticColours(colours, 0)
            drawStarPath(canvas, wf / 2f, hf / 2f, 26f + e * max(w, h) * 0.85f, cardColor, 255)
            if (progress < 0.85f) drawStarPath(canvas, wf / 2f, hf - 120f, 30f, textColor, 255)
        }
        ShareIntro.CIRCLE_ZOOM -> { bg(0xFFDCE9F5.toInt()); val (cardColor, textColor) = kineticColours(colours, 0); drawCirclePath(canvas, wf / 2f, hf / 2f, 26f + e * max(w, h) * 0.85f, cardColor, 255); if (progress < 0.85f) drawCirclePath(canvas, wf / 2f, hf - 120f, 30f, textColor, 255) } ShareIntro.MULTI_STAR_ZOOM -> {
            bg(0xFFDCE9F5.toInt())
            val (cardColor, textColor) = kineticColours(colours, 0)
            val radius = 26f + e * max(w, h) * 0.85f
            drawStarPath(canvas, wf / 2f, hf / 2f, radius, cardColor, 255)
            drawStarPath(canvas, wf * 0.24f, hf * 0.28f, radius * 0.42f, cardColor, 220)
            drawStarPath(canvas, wf * 0.76f, hf * 0.28f, radius * 0.42f, cardColor, 220)
            drawStarPath(canvas, wf / 2f, hf * 0.78f, radius * 0.42f, cardColor, 220)
            if (progress < 0.85f) drawStarPath(canvas, wf / 2f, hf - 120f, 30f, textColor, 255)
        }
        ShareIntro.ROSE_BLOOM -> {
            bg(0xFF12060C.toInt())
            scaled(0.55f + 0.45f * e) {
                drawShareAnimation(canvas, ShareAnimation.WHITE_ROSE, tMs, w, h, 0.35f + 0.65f * e)
            }
        }
        ShareIntro.ORB_RISE -> {
            bg(0xFF05070F.toInt())
            scaled(0.8f + 0.2f * e, (1f - e) * hf * 0.38f) {
                drawShareAnimation(canvas, ShareAnimation.GLASS_ORB, tMs, w, h, 1f)
            }
        }
        ShareIntro.WINDOW_MOON -> {
            bg(0xFF0B1026.toInt())
            scaled(1.18f - 0.18f * e) {
                drawShareAnimation(canvas, ShareAnimation.WINDOW_MOON, tMs, w, h, 0.4f + 0.6f * e)
            }
        }
        ShareIntro.BIRDS_FLY_IN -> {
            bg(0xFF0B1026.toInt())
            drawShareAnimation(canvas, ShareAnimation.NIGHT_BIRDS, tMs, w, h, 0.4f + 0.6f * e)
        }
        ShareIntro.PETALS_BURST -> {
            bg(0xFF2A0E18.toInt())
            drawShareAnimation(canvas, ShareAnimation.FALLING_PETALS, tMs, w, h, 0.8f)
            // Petals burst outward from the centre as the intro progresses.
            for (i in 0 until 42) {
                val a = i * 6.283f / 42f + hash01(i, 201) * 0.5f
                val dist = e * (0.18f + hash01(i, 202) * 0.42f) * max(wf, hf)
                val x = wf / 2f + cos(a) * dist
                val y = hf / 2f + sin(a) * dist * 0.8f
                p.style = Paint.Style.FILL
                p.color = if (i % 3 == 0) 0xFFF7C6D9.toInt() else 0xFFF2A7C3.toInt()
                p.alpha = (230f * (1f - e * 0.55f)).roundToInt().coerceIn(0, 255)
                canvas.save(); canvas.rotate(a * 57.3f + e * 160f, x, y)
                val s = 12f + hash01(i, 203) * 22f
                canvas.drawOval(RectF(x - s, y - s * 0.5f, x + s, y + s * 0.5f), p)
                canvas.restore()
            }
            drawStarPath(canvas, wf / 2f, hf / 2f, 24f + 30f * (1f - e), 0xFFF7C6D9.toInt(), 255)
        }
        ShareIntro.VINYL_SPIN -> {
            bg(0xFF0A0A0E.toInt())
            scaled(0.45f + 0.55f * e, (1f - e) * hf * 0.12f) {
                drawShareAnimation(canvas, ShareAnimation.VINYL, tMs, w, h, 1f)
            }
        }
        ShareIntro.AURORA_SWEEP -> {
            bg(0xFF04101C.toInt())
            canvas.save()
            canvas.clipRect(0f, 0f, wf * (0.08f + 0.92f * e), hf)
            drawShareAnimation(canvas, ShareAnimation.AURORA, tMs, w, h, 1f)
            canvas.restore()
        }
        ShareIntro.HEARTS_FLOAT -> {
            bg(0xFF1C0812.toInt())
            drawShareAnimation(canvas, ShareAnimation.FLOATING_HEARTS, tMs, w, h, 0.4f + 0.6f * e)
        }
        ShareIntro.TITLE_CARD -> {
            bg(colours.card)
            val alpha = (255f * min(1f, e * 1.6f)).roundToInt().coerceIn(0, 255)
            val rise = (1f - e) * 70f
            val size = min(wf, hf) * (0.42f + 0.08f * e)
            if (cover != null) {
                p.alpha = alpha
                canvas.drawBitmap(
                    cover, null,
                    RectF(wf / 2f - size / 2f, hf * 0.30f - size / 2f + rise,
                        wf / 2f + size / 2f, hf * 0.30f + size / 2f + rise), p,
                )
            } else {
                drawStarPath(canvas, wf / 2f, hf * 0.30f + rise, size * 0.32f, colours.accent, alpha)
            }
            p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
            p.color = colours.text; p.alpha = alpha; p.textSize = 64f
            canvas.drawText(ellipsised(title, p, wf * 0.86f), wf / 2f, hf * 0.30f + size / 2f + 110f + rise, p)
            p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
            p.textSize = 42f; p.alpha = (alpha * 0.8f).roundToInt()
            canvas.drawText(ellipsised(artist, p, wf * 0.86f), wf / 2f, hf * 0.30f + size / 2f + 176f + rise, p)
        }
    }
    // Credit fades in near the end of every intro (title card already has it below).
    if (progress in 0.55f..0.98f && credit.isNotBlank()) {
        p.style = Paint.Style.FILL; p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        p.textSize = 34f
        p.color = if (type == ShareIntro.TITLE_CARD || type == ShareIntro.STAR_ZOOM || type == ShareIntro.CIRCLE_ZOOM || type == ShareIntro.MULTI_STAR_ZOOM) colours.text else Color.WHITE
        p.alpha = (200f * ((progress - 0.55f) / 0.43f)).roundToInt().coerceIn(0, 200)
        canvas.drawText(credit, wf / 2f, hf - 52f, p)
    }
    p.alpha = 255
}

private fun drawCirclePath(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int, alpha: Int) { canvas.drawCircle(cx, cy, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; this.color = color; this.alpha = alpha }) } private fun drawStarPath(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int, alpha: Int) {
    val path = Path()
    for (i in 0 until 10) {
        val r = if (i % 2 == 0) radius else radius * 0.45f
        val angle = -Math.PI / 2 + i * Math.PI / 5
        val x = cx + (r * cos(angle)).toFloat()
        val y = cy + (r * sin(angle)).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    canvas.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL; this.color = color; this.alpha = alpha
    })
}

/** Deterministic pseudo-random in 0..1 from an index (stable across frames). */
private fun hash01(i: Int, salt: Int): Float {
    var x = (i * 374761393 + salt * 668265263)
    x = (x xor (x shr 13)) * 1274126177
    return ((x xor (x shr 16)) and 0xFFFF) / 65535f
}

/**
 * The 16 background animations, drawn programmatically (no assets) behind
 * the lyrics at subtle opacity. [tMs] is clip elapsed time so preview and
 * export agree; particle fields are deterministic, static shapes cheap.
 */
internal fun drawShareAnimation(
    canvas: Canvas, anim: ShareAnimation, tMs: Long, w: Int, h: Int, strength: Float,
) {
    val t = tMs / 1000f
    val wf = w.toFloat(); val hf = h.toFloat()
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun fill(color: Int, alpha: Float) {
        p.style = Paint.Style.FILL; p.color = color
        p.alpha = (255 * alpha * strength).roundToInt().coerceIn(0, 255); p.shader = null
    }
    fun stroke(color: Int, alpha: Float, widthPx: Float) {
        p.style = Paint.Style.STROKE; p.color = color; p.strokeWidth = widthPx
        p.alpha = (255 * alpha * strength).roundToInt().coerceIn(0, 255); p.shader = null
    }
    fun stars(count: Int, color: Int, salt: Int) {
        for (i in 0 until count) {
            val x = hash01(i, salt) * wf; val y = hash01(i, salt + 7) * hf * 0.8f
            val tw = 0.35f + 0.65f * abs(sin(t * (0.7f + hash01(i, salt + 3)) + i))
            fill(color, 0.75f * tw)
            canvas.drawCircle(x, y, 2.5f + hash01(i, salt + 5) * 4f, p)
        }
    }
    fun falling(count: Int, salt: Int, speed: Float, draw: (Float, Float, Float, Int) -> Unit) {
        for (i in 0 until count) {
            val x0 = hash01(i, salt) * wf
            val y = ((hash01(i, salt + 1) + t * speed * (0.5f + hash01(i, salt + 2))) % 1f) * (hf + 120f) - 60f
            val x = x0 + sin(t * 0.9f + i * 1.7f) * 36f
            draw(x, y, hash01(i, salt + 4), i)
        }
    }
    when (anim) {
        ShareAnimation.NONE -> Unit
        ShareAnimation.NIGHT_BIRDS -> {
            stars(70, Color.WHITE, 11)
            fill(0xFFF6E7B8.toInt(), 0.9f)
            canvas.drawCircle(wf * 0.80f, hf * 0.16f, 54f, p)
            fill(0xFF0B1026.toInt(), 0.85f)
            canvas.drawCircle(wf * 0.83f, hf * 0.145f, 48f, p)
            // Branch sweeping in from the left, gently swaying.
            stroke(0xFF1A120B.toInt(), 0.9f, 16f)
            val sway = sin(t * 0.5f) * 8f
            val branch = Path().apply {
                moveTo(-20f, hf * 0.30f + sway)
                quadTo(wf * 0.28f, hf * 0.22f + sway, wf * 0.52f, hf * 0.30f + sway)
            }
            canvas.drawPath(branch, p)
            // White birds gliding across.
            for (i in 0 until 5) {
                val bx = ((hash01(i, 21) + t * 0.018f * (1f + i * 0.12f)) % 1.25f) * wf - wf * 0.12f
                val by = hf * (0.14f + hash01(i, 22) * 0.3f) + sin(t * 1.4f + i * 2f) * 16f
                val flap = sin(t * 7f + i * 1.9f) * 14f
                stroke(Color.WHITE, 0.85f, 6f)
                val bird = Path().apply {
                    moveTo(bx - 34f, by + flap)
                    quadTo(bx - 12f, by - 16f, bx, by)
                    quadTo(bx + 12f, by - 16f, bx + 34f, by + flap)
                }
                canvas.drawPath(bird, p)
            }
        }
        ShareAnimation.GLASS_ORB -> {
            stars(40, 0xFFBFD4FF.toInt(), 31)
            val cx = wf / 2 + sin(t * 0.35f) * 30f
            val cy = hf * 0.42f + sin(t * 0.55f) * 26f
            val r = min(wf, hf) * 0.30f
            p.shader = android.graphics.RadialGradient(
                cx - r * 0.35f, cy - r * 0.4f, r * 1.5f,
                intArrayOf(0xCCFFFFFF.toInt(), 0x665A7BD6.toInt(), 0x22101A3A.toInt()),
                floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP,
            )
            p.style = Paint.Style.FILL; p.alpha = (230 * strength).roundToInt()
            canvas.drawCircle(cx, cy, r, p); p.shader = null
            // Rotating cloud wisps inside the orb.
            canvas.save(); canvas.clipPath(Path().apply { addCircle(cx, cy, r, Path.Direction.CW) })
            for (i in 0 until 4) {
                val a = t * 0.25f + i * 1.57f
                fill(Color.WHITE, 0.20f)
                canvas.drawOval(
                    RectF(cx + cos(a) * r * 0.45f - r * 0.42f, cy + sin(a) * r * 0.3f - r * 0.16f,
                        cx + cos(a) * r * 0.45f + r * 0.42f, cy + sin(a) * r * 0.3f + r * 0.16f), p,
                )
            }
            canvas.restore()
            stroke(Color.WHITE, 0.55f, 3f); canvas.drawCircle(cx, cy, r, p)
            fill(Color.WHITE, 0.8f); canvas.drawCircle(cx - r * 0.38f, cy - r * 0.44f, r * 0.10f, p)
        }
        ShareAnimation.WHITE_ROSE, ShareAnimation.PINK_ROSES -> {
            val pink = anim == ShareAnimation.PINK_ROSES
            if (pink) {
                fill(0xFF2A0E18.toInt(), 0.55f); canvas.drawRect(0f, 0f, wf, hf, p)
            }
            val roses = if (pink) 7 else 3
            for (i in 0 until roses) {
                val cx = wf * (0.16f + 0.68f * hash01(i, 41))
                val cy = hf * (0.14f + 0.66f * hash01(i, 42)) + sin(t * 0.4f + i) * 10f
                val r = min(wf, hf) * (0.10f + hash01(i, 43) * 0.10f)
                // Petal rings spiralling inward, slowly opening.
                for (ring in 5 downTo 1) {
                    val rr = r * ring / 5f
                    val petals = 5 + ring
                    for (k in 0 until petals) {
                        val a = k * 6.283f / petals + ring * 0.7f + sin(t * 0.3f + i) * 0.05f
                        fill(
                            if (pink) 0xFFF2A7C3.toInt() else Color.WHITE,
                            0.16f + 0.10f * (6 - ring),
                        )
                        canvas.drawCircle(cx + cos(a) * rr * 0.55f, cy + sin(a) * rr * 0.55f, rr * 0.52f, p)
                    }
                }
                fill(if (pink) 0xFFD94F7E.toInt() else 0xFFE8E2D2.toInt(), 0.8f)
                canvas.drawCircle(cx, cy, r * 0.16f, p)
            }
            falling(18, 45, 0.03f) { x, y, s, _ ->
                fill(if (pink) 0xFFF7C6D9.toInt() else Color.WHITE, 0.5f)
                canvas.save(); canvas.rotate(t * 40f + s * 360f, x, y)
                canvas.drawOval(RectF(x - 14f, y - 7f, x + 14f, y + 7f), p); canvas.restore()
            }
        }
        ShareAnimation.PINK_SKY -> {
            p.shader = LinearGradient(0f, 0f, 0f, hf, 0xFFF6B8D0.toInt(), 0xFF7E5AA7.toInt(), Shader.TileMode.CLAMP)
            p.style = Paint.Style.FILL; p.alpha = (200 * strength).roundToInt()
            canvas.drawRect(0f, 0f, wf, hf, p); p.shader = null
            stars(50, Color.WHITE, 51)
            for (i in 0 until 7) {
                val cx = ((hash01(i, 52) + t * 0.008f * (1f + i * 0.2f)) % 1.3f) * wf - wf * 0.15f
                val cy = hf * (0.12f + hash01(i, 53) * 0.7f)
                fill(Color.WHITE, 0.35f)
                for (k in 0 until 4) {
                    canvas.drawCircle(cx + (k - 1.5f) * 62f, cy + sin(k * 2.1f) * 16f, 58f - abs(k - 1.5f) * 12f, p)
                }
            }
        }
        ShareAnimation.WINDOW_MOON -> {
            stars(60, Color.WHITE, 61)
            fill(0xFFF6E7B8.toInt(), 0.95f)
            canvas.drawCircle(wf * 0.72f, hf * 0.22f, 62f, p)
            for (i in 0 until 4) {
                val cx = ((hash01(i, 62) + t * 0.010f) % 1.3f) * wf - wf * 0.15f
                fill(0xFFD8DEEE.toInt(), 0.30f)
                canvas.drawOval(RectF(cx - 150f, hf * (0.18f + i * 0.16f), cx + 150f, hf * (0.18f + i * 0.16f) + 64f), p)
            }
            // Window frame + swaying curtains.
            stroke(0xFF241A12.toInt(), 0.95f, 26f)
            canvas.drawRect(wf * 0.10f, hf * 0.07f, wf * 0.90f, hf * 0.93f, p)
            canvas.drawLine(wf / 2, hf * 0.07f, wf / 2, hf * 0.93f, p)
            canvas.drawLine(wf * 0.10f, hf * 0.50f, wf * 0.90f, hf * 0.50f, p)
            for (side in 0..1) {
                val baseX = if (side == 0) wf * 0.10f else wf * 0.90f
                val dir = if (side == 0) 1f else -1f
                val sway = sin(t * 0.8f + side) * 14f
                fill(0xFF8E2A3C.toInt(), 0.75f)
                val curtain = Path().apply {
                    moveTo(baseX, hf * 0.07f)
                    quadTo(baseX + dir * (120f + sway), hf * 0.45f, baseX + dir * 70f, hf * 0.93f)
                    lineTo(baseX, hf * 0.93f); close()
                }
                canvas.drawPath(curtain, p)
            }
        }
        ShareAnimation.RAIN_WINDOW -> {
            fill(0xFF16202E.toInt(), 0.6f); canvas.drawRect(0f, 0f, wf, hf, p)
            for (i in 0 until 90) {
                val x = hash01(i, 71) * wf
                val y = ((hash01(i, 72) + t * 0.55f * (0.6f + hash01(i, 73))) % 1f) * hf
                stroke(0xFFBFD8EE.toInt(), 0.5f, 3f)
                canvas.drawLine(x, y, x - 8f, y + 44f, p)
            }
            for (i in 0 until 26) { // droplets clinging, sliding slowly
                val x = hash01(i, 74) * wf
                val y = ((hash01(i, 75) + t * 0.02f * (0.4f + hash01(i, 76))) % 1f) * hf
                fill(0xFFDDEBF7.toInt(), 0.55f); canvas.drawCircle(x, y, 5f + hash01(i, 77) * 6f, p)
            }
        }
        ShareAnimation.FALLING_PETALS -> falling(34, 81, 0.045f) { x, y, s, i ->
            fill(if (i % 3 == 0) 0xFFF7C6D9.toInt() else 0xFFF2A7C3.toInt(), 0.65f)
            canvas.save(); canvas.rotate(t * (30f + s * 60f) + i * 40f, x, y)
            canvas.drawOval(RectF(x - 20f, y - 10f, x + 20f, y + 10f), p); canvas.restore()
        }
        ShareAnimation.SNOW -> falling(90, 91, 0.035f) { x, y, s, _ ->
            fill(Color.WHITE, 0.75f); canvas.drawCircle(x, y, 3f + s * 6f, p)
        }
        ShareAnimation.FIREFLIES -> {
            for (i in 0 until 42) {
                val x = wf * hash01(i, 101) + sin(t * (0.3f + hash01(i, 102) * 0.5f) + i * 2.3f) * 70f
                val y = hf * hash01(i, 103) + cos(t * (0.25f + hash01(i, 104) * 0.4f) + i * 1.7f) * 60f
                val glow = 0.25f + 0.75f * abs(sin(t * (0.8f + hash01(i, 105)) + i * 3f))
                fill(0xFFFFE58A.toInt(), 0.22f * glow); canvas.drawCircle(x, y, 22f, p)
                fill(0xFFFFF3B0.toInt(), 0.9f * glow); canvas.drawCircle(x, y, 5f, p)
            }
        }
        ShareAnimation.OCEAN_WAVES -> {
            for (row in 0 until 6) {
                val baseY = hf * (0.55f + row * 0.085f)
                stroke(0xFF7FC8E8.toInt(), 0.28f + row * 0.08f, 7f)
                val path = Path(); var x = -20f
                while (x <= wf + 20f) {
                    val y = baseY + sin(x / wf * 9.4f + t * (0.8f + row * 0.15f) + row) * 22f
                    if (x == -20f) path.moveTo(x, y) else path.lineTo(x, y)
                    x += 26f
                }
                canvas.drawPath(path, p)
            }
            fill(0xFFF6E7B8.toInt(), 0.85f); canvas.drawCircle(wf * 0.78f, hf * 0.18f, 48f, p)
            stars(36, Color.WHITE, 111)
        }
        ShareAnimation.AURORA -> {
            stars(70, Color.WHITE, 121)
            val cols = intArrayOf(0xFF3FE0A8.toInt(), 0xFF3FA8E0.toInt(), 0xFF9A5AE0.toInt())
            for (band in 0 until 3) {
                fill(cols[band], 0.20f)
                val path = Path(); var x = -20f
                while (x <= wf + 20f) {
                    val y = hf * (0.16f + band * 0.13f) + sin(x / wf * 6.28f + t * 0.35f + band * 1.4f) * hf * 0.05f
                    if (x == -20f) path.moveTo(x, y) else path.lineTo(x, y)
                    x += 26f
                }
                var xr = wf + 20f
                while (xr >= -20f) {
                    val y = hf * (0.30f + band * 0.13f) + sin(xr / wf * 6.28f + t * 0.35f + band * 1.4f) * hf * 0.05f
                    path.lineTo(xr, y); xr -= 26f
                }
                path.close(); canvas.drawPath(path, p)
            }
        }
        ShareAnimation.FLOATING_HEARTS -> {
            for (i in 0 until 26) {
                val x = wf * hash01(i, 131) + sin(t * 0.7f + i * 2f) * 30f
                val y = hf - ((hash01(i, 132) + t * 0.035f * (0.6f + hash01(i, 133))) % 1.15f) * hf
                val s = 14f + hash01(i, 134) * 26f
                fill(if (i % 3 == 0) 0xFFF2A7C3.toInt() else 0xFFE85A7E.toInt(), 0.55f)
                val heart = Path().apply {
                    moveTo(x, y + s * 0.9f)
                    cubicTo(x - s * 1.3f, y, x - s * 0.6f, y - s, x, y - s * 0.25f)
                    cubicTo(x + s * 0.6f, y - s, x + s * 1.3f, y, x, y + s * 0.9f)
                    close()
                }
                canvas.drawPath(heart, p)
            }
        }
        ShareAnimation.BUTTERFLIES -> {
            for (i in 0 until 9) {
                val x = wf * (0.12f + 0.76f * hash01(i, 141)) + sin(t * (0.4f + hash01(i, 142) * 0.4f) + i * 2.1f) * 90f
                val y = hf * (0.15f + 0.65f * hash01(i, 143)) + cos(t * 0.6f + i * 1.6f) * 60f
                val flap = 0.35f + 0.65f * abs(sin(t * 9f + i * 2.4f))
                val col = intArrayOf(0xFFF2A7C3.toInt(), 0xFF9DB4E8.toInt(), 0xFFFFD98A.toInt())[i % 3]
                fill(col, 0.75f)
                canvas.drawOval(RectF(x - 44f * flap, y - 30f, x, y + 22f), p)
                canvas.drawOval(RectF(x, y - 30f, x + 44f * flap, y + 22f), p)
                fill(0xFF2A2A30.toInt(), 0.9f)
                canvas.drawOval(RectF(x - 5f, y - 26f, x + 5f, y + 30f), p)
            }
        }
        ShareAnimation.SHOOTING_STARS -> {
            stars(80, Color.WHITE, 151)
            for (i in 0 until 4) {
                val cycle = (t * 0.14f + hash01(i, 152)) % 1f
                if (cycle < 0.35f) {
                    val prog = cycle / 0.35f
                    val x = wf * (0.15f + hash01(i, 153) * 0.6f) + prog * wf * 0.45f
                    val y = hf * (0.08f + hash01(i, 154) * 0.3f) + prog * hf * 0.22f
                    stroke(Color.WHITE, 0.85f * (1f - prog), 5f)
                    canvas.drawLine(x - 150f, y - 72f, x, y, p)
                    fill(Color.WHITE, 0.9f * (1f - prog)); canvas.drawCircle(x, y, 6f, p)
                }
            }
            fill(0xFFF6E7B8.toInt(), 0.9f); canvas.drawCircle(wf * 0.16f, hf * 0.14f, 42f, p)
        }
        ShareAnimation.VINYL -> {
            val cx = wf / 2; val cy = hf * 0.44f; val r = min(wf, hf) * 0.34f
            fill(0xFF101014.toInt(), 0.92f); canvas.drawCircle(cx, cy, r, p)
            for (ring in 1..7) {
                stroke(0xFF3A3A44.toInt(), 0.8f, 3f)
                canvas.drawCircle(cx, cy, r * (0.38f + ring * 0.085f), p)
            }
            // Rotating label + light streak.
            val a = t * 1.6f
            fill(0xFFB02A37.toInt(), 0.95f); canvas.drawCircle(cx, cy, r * 0.34f, p)
            fill(Color.WHITE, 0.9f)
            canvas.drawCircle(cx + cos(a) * r * 0.20f, cy + sin(a) * r * 0.20f, 10f, p)
            fill(0xFF101014.toInt(), 1f); canvas.drawCircle(cx, cy, 12f, p)
            stroke(Color.WHITE, 0.28f, 26f)
            canvas.drawArc(RectF(cx - r * 0.92f, cy - r * 0.92f, cx + r * 0.92f, cy + r * 0.92f),
                (a * 57.3f) % 360f, 52f, false, p)
        }
    }
    p.alpha = 255; p.shader = null
}
