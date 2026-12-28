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

internal enum class ShareStyle { CLASSIC, LANDSCAPE, KINETIC, MV_WINDOW, FULL_CARD, RETRO, LANDSCAPE_MINIMAL, NOTEBOOK, MONO_FLASH }

internal enum class SharePattern {
    TOPO_BLUE, TOPO_BLACK, TOPO_RED, TOPO_GREEN, WAVY, BLURRED_ART,
    GRADIENT_PURPLE, GRADIENT_SUNSET, GRADIENT_TEAL, GRADIENT_MONO, OWN_IMAGE,
}

/** What text the share video shows: original, translation, or both. */
internal enum class ShareContent { LYRICS_TRANSLATION, LYRICS_ONLY, TRANSLATION_ONLY }

/**
 * Kinetic scene: the animated backdrop + intro motif. Animation lives ONLY
 * in Kinetic mode — every other style is untouched by it. Star is the main
 * original; the rest follow the user's demo videos.
 */
internal enum class KineticScene {
    STAR, GLASS_ORB, WINDOW_MOON, PINK_ROSES, PINK_SKY, WHITE_ROSE,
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
internal fun subRevealFraction(
    startMs: Long?, endMs: Long?, wordStartsMs: List<Long>, atMs: Long,
): Float {
    val start = startMs ?: return 1f
    if (atMs < start) return 0f
    if (wordStartsMs.isNotEmpty()) {
        val sung = wordStartsMs.count { atMs >= it }
        return (sung.toFloat() / wordStartsMs.size).coerceIn(0f, 1f)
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
    CREAM_RED(0xFFF3E9D2.toInt(), 0xFF7A1220.toInt(), 0xFFB02A37.toInt()),
    WHITE_BLACK(0xFFFFFFFF.toInt(), 0xFF111111.toInt(), 0xFF555555.toInt()),
    BLACK_GOLD(0xFF141414.toInt(), 0xFFF2C14E.toInt(), 0xFFFFE29A.toInt()),
    NAVY_CREAM(0xFF14213D.toInt(), 0xFFF3E9D2.toInt(), 0xFF9DB4E8.toInt()),
    GREEN_CREAM(0xFF173F2C.toInt(), 0xFFF3E9D2.toInt(), 0xFF9AD1B0.toInt()),
    PINK_PLUM(0xFFF7D6E0.toInt(), 0xFF5B1F3D.toInt(), 0xFFB04A7A.toInt()),
    MAROON_CREAM(0xFF4A0E18.toInt(), 0xFFF3E9D2.toInt(), 0xFFD98A94.toInt()),
    SAGE_CREAM(0xFF9CAF88.toInt(), 0xFF22301C.toInt(), 0xFF4E6B45.toInt()),
    LAVENDER_PLUM(0xFFD8C7E8.toInt(), 0xFF3B2358.toInt(), 0xFF7A5CA8.toInt()),
    PEACH_BROWN(0xFFF6C9A0.toInt(), 0xFF5A2E14.toInt(), 0xFFB06A35.toInt()),
    TEAL_SAND(0xFF0F4C4C.toInt(), 0xFFF0DFC0.toInt(), 0xFF7FC8BC.toInt()),
    CHARCOAL_GOLD(0xFF232323.toInt(), 0xFFF2C14E.toInt(), 0xFFFFE29A.toInt()),
    ROSE_CREAM(0xFFF4C6C6.toInt(), 0xFF6E1F2A.toInt(), 0xFFC25E6E.toInt()),
    SKY_NAVY(0xFFBFE0F2.toInt(), 0xFF12365E.toInt(), 0xFF3E7CB1.toInt()),
    BUTTER_INK(0xFFF7E7A1.toInt(), 0xFF2A2410.toInt(), 0xFF9A7B1E.toInt()),
    MINT_FOREST(0xFFCDEAC0.toInt(), 0xFF17402A.toInt(), 0xFF4E9464.toInt()),
    CORAL_CREAM(0xFFFF7F66.toInt(), 0xFFFFF3E2.toInt(), 0xFFFFD9C2.toInt()),
    INDIGO_MIST(0xFF2E2A6E.toInt(), 0xFFE4E1FF.toInt(), 0xFF9D97E8.toInt()),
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
    val backgroundImage: Uri? = null,
    /** Lyric text size multiplier (0.7–1.4). */
    val textScale: Float = 1f,
    val showTranslation: Boolean = true,
    val content: ShareContent = ShareContent.LYRICS_TRANSLATION,
    /** Translation size multiplier relative to its base (0.7–1.5). */
    val translationScale: Float = 1f,
    /** Word-pop / scroll animation speed multiplier. */
    val animSpeed: Float = 1f,
    /** Kinetic only: intro seconds before the first line (0 = off, max 10). */
    val introSeconds: Int = 0,
    /** Kinetic only: which scene animates behind the line + in the intro. */
    val kineticScene: KineticScene = KineticScene.STAR,
) {
    val credit: String get() = customName.trim().ifBlank { "BitChord" }
    /** Kinetic shows one line + its Bengali per card; other styles standard. */
    val oneLinePerCard: Boolean get() = style == ShareStyle.KINETIC
    /** Landscape style is fixed 16:9; portrait styles may go square. */
    val frame: ShareAspect
        get() = when (style) {
            ShareStyle.LANDSCAPE, ShareStyle.LANDSCAPE_MINIMAL -> ShareAspect.LANDSCAPE
            // Kinetic fills the whole frame (no outer background); 1:1 type.
            // Sheet selects SQUARE when Kinetic is picked; 9:16 stays choosable.
            ShareStyle.KINETIC -> if (aspect == ShareAspect.LANDSCAPE) ShareAspect.SQUARE else aspect
            ShareStyle.MV_WINDOW, ShareStyle.FULL_CARD, ShareStyle.RETRO,
            ShareStyle.NOTEBOOK, ShareStyle.MONO_FLASH ->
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
    val base = when (tier) { 720 -> 6_000_000; 1440 -> 24_000_000; else -> 12_000_000 }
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
    StylePainter(context.applicationContext, request, options, cover, bgImage)
}

private class StylePainter(
    private val context: Context,
    private val request: LyricsShareRequest,
    private val options: ShareStyleOptions,
    private val cover: Bitmap?,
    private val bgImage: Bitmap?,
) : SharePainter {
    override val width: Int = options.frame.w
    override val height: Int = options.frame.h
    private val contentLines = shareContentLines(request.lines, options.content)
    private val lines = contentLines.filter { !it.isGap }
    private val chunks = shareChunks(contentLines, options.oneLinePerCard)
    override val pageCount: Int = chunks.size
    private val timeline = shareTimeline(request.lines, if (options.style == ShareStyle.KINETIC) options.introSeconds.coerceIn(0, 10) * 1000L else 0L)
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
        val at = positionMs ?: lines.firstOrNull()?.startMs ?: 0L
        val still = positionMs == null
        val firstStart = lines.firstOrNull()?.startMs
        // Intro + animated scene live ONLY in Kinetic mode.
        if (!still && options.style == ShareStyle.KINETIC && firstStart != null &&
            options.introSeconds > 0 && at < firstStart
        ) {
            drawKinetic(canvas, at, still = false,
                intro = introProgress(firstStart, options.introSeconds, at))
            return bitmap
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
    private fun translationTypeface(): Typeface = weighted("sans-serif", 700)

    private fun textPaint(size: Float, color: Int, alpha: Int = 255): Paint = Paint(paint).apply {
        typeface = typeface(); textSize = size; this.color = color; this.alpha = alpha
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

    private fun fillFrame(canvas: Canvas, color: Int) {
        canvas.drawColor(color)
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
        alignCenter: Boolean = false,
    ): Float {
        val sub = line.subText?.takeIf { it.isNotBlank() } ?: return 0f
        val sp = textPaint(subSize, color).apply { typeface = translationTypeface(); setShadowLayer(subSize * 0.16f, 0f, subSize * 0.05f, 0x66000000) }
        val reveal = subReveal(line, at, still)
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
                val a = when {
                    reveal >= wordFrac -> 0.95f
                    reveal > i.toFloat() / words.size -> 0.65f
                    else -> 0.20f
                }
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
        val sp = textPaint(subSize, Color.WHITE).apply { typeface = translationTypeface() }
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
        paint.alpha = alpha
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
        size: Float, color: Int, at: Long, still: Boolean, alignCenter: Boolean = false,
    ): Float {
        val baseAlpha = lineAlpha(line, at, still)
        val p = textPaint(size, color)
        var y = top
        val words = line.timing?.words.orEmpty()
        if (words.isNotEmpty() && !still && alignCenter.not()) {
            // Word-by-word on wrapped lines: lay words out, dim unsung ones.
            var cx = x; var baseline = y - p.ascent()
            val space = p.measureText(" ")
            for (word in words) {
                val ww = p.measureText(word.text)
                if (cx + ww > x + maxW && cx > x) { cx = x; baseline += size * 1.22f }
                val sung = at >= word.startMs
                val partial = if (sung && at < word.endMs) 0.75f else 1f
                p.alpha = (255 * baseAlpha * (if (sung) partial else 0.35f)).roundToInt()
                canvas.drawText(word.text, cx, baseline, p)
                cx += ww + space
            }
            y = baseline + p.descent() + size * 0.18f
        } else {
            for (row in wrap(line.text, p, maxW)) {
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
                canvas, line, x, y, maxW, size * 0.58f * options.translationScale,
                color, baseAlpha, at, still, alignCenter,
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
        val title = textPaint(46f, if (dark) Color.WHITE else 0xFF111111.toInt())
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
            coverFrame != null -> drawCoverFill(canvas, coverFrame, cx, cy, coverSize, coverSize)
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
        val anchorY = if (options.oneLinePerCard) height * 0.38f else height * 0.30f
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
        val tops = FloatArray(lines.size)
        var acc = anchorY
        for (i in active until lines.size) { tops[i] = acc; acc += heights[i] }
        acc = anchorY
        for (i in active - 1 downTo 0) { acc -= heights[i]; tops[i] = acc }
        val scrollShift = (frac - active) * (heights.getOrNull(active) ?: 0f)
        lines.forEachIndexed { i, line ->
            if (options.oneLinePerCard && i != active) return@forEachIndexed
            val y = tops[i] - scrollShift
            if (y < -heights[i] || y > height) return@forEachIndexed
            val dist = abs(i - frac)
            val alpha = when { dist < 0.5f -> 1f; dist < 1.5f -> 0.55f; else -> 0.32f }
            canvas.saveLayerAlpha(lx - 10f, y - 90f, width - 40f, y + heights[i], (alpha * 255).roundToInt())
            // Active line sweeps word-by-word with the vocal (was forced still,
            // which broke landscape time-sync); Bengali reveals with it.
            drawLyricBlock(canvas, line, lx, y, lw, size, Color.WHITE, at, still)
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
    private fun drawKinetic(canvas: Canvas, at: Long, still: Boolean, intro: Float? = null) {
        val chunkIndex = chunks.indexOfLast { chunk ->
            (chunk.firstOrNull()?.startMs ?: Long.MAX_VALUE) <= at
        }.coerceAtLeast(0)
        val chunk = chunks.getOrNull(chunkIndex).orEmpty()
        val (cardColor, pairText) = kineticColours(options.colours, chunkIndex)
        // Scene first (subtle, behind everything), lyrics last at full
        // strength. Ink is chosen for contrast against the scene while the
        // chosen colour pair still tints/alternates the card.
        val textColor = kineticInk(options.kineticScene, cardColor, pairText)
        drawKineticScene(canvas, options.kineticScene, elapsedMs(at), width, height,
            cardColor, pairText, options.colours.accent, introE = intro?.let { eased(it) } ?: 1f)
        if (intro != null) {
            // Intro: motif only, credit fades in near the end, no lyrics yet.
            if (intro > 0.55f) {
                val cp = textPaint(34f, textColor, (200f * (intro - 0.55f) / 0.43f).roundToInt().coerceIn(0, 200))
                    .apply { textAlign = Paint.Align.CENTER }
                canvas.drawText(options.credit, width / 2f, height - 52f, cp)
            }
            drawStar(canvas, width / 2f, height - 128f, 30f, textColor)
            return
        }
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
        val p = textPaint(size, textColor).apply { setShadowLayer(size * 0.14f, 0f, size * 0.04f, if (luminance(textColor) > 0.5f) 0x88000000.toInt() else 0x55FFFFFF) }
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
        if (options.kineticScene != KineticScene.STAR) {
            // Soft scrim so the line + Bengali stay crisp over the scene.
            val scrim = if (luminance(textColor) > 0.5f) Color.BLACK else Color.WHITE
            rounded(canvas, RectF(48f, y - 34f, width - 48f, y + rows.size * rowH + subH + 30f),
                48f, scrim, 74)
        }
        canvas.save(); canvas.scale(fit, fit, card.centerX(), card.centerY())
        for (r in rows) {
            val totalW = r.sumOf { p.measureText(it.text).toDouble() }.toFloat() + space * (r.size - 1)
            var x = card.centerX() - totalW / 2
            val baseline = y - p.ascent()
            for (w in r) {
                val ww = p.measureText(w.text)
                val progress = if (still) 1f else ((at - w.startMs) * options.animSpeed / 320f).coerceIn(0f, 1f)
                if (progress > 0f) {
                    val eased = 1f - (1f - progress) * (1f - progress)
                    val scale = 0.82f + 0.18f * eased
                    canvas.save()
                    canvas.scale(scale, scale, x + ww / 2, baseline - size * 0.35f)
                    p.alpha = (255 * eased).roundToInt()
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
        val anchorY = areaTop + areaH * 0.42f
        canvas.save()
        canvas.clipRect(card.left + 8f, areaTop - 30f, card.right - 8f, footer.top - 8f)
        var size = 62f * options.textScale
        val tallestBlock = lines.maxOfOrNull { measureLyricBlock(it, card.width() - pad * 2, size) } ?: 0f
        size *= fitScaleFactor(tallestBlock, areaH * 0.72f)
        val heights = lines.map { measureLyricBlock(it, card.width() - pad * 2, size) + 40f }
        val tops = FloatArray(lines.size)
        var acc = anchorY
        for (i in active until lines.size) { tops[i] = acc; acc += heights[i] }
        acc = anchorY
        for (i in active - 1 downTo 0) { acc -= heights[i]; tops[i] = acc }
        val shift = (frac - active) * (heights.getOrNull(active) ?: 0f)
        lines.forEachIndexed { i, line ->
            if (options.oneLinePerCard && i != active) return@forEachIndexed
            val y = tops[i] - shift
            if (y < areaTop - heights[i] || y > footer.top) return@forEachIndexed
            drawLyricBlock(canvas, line, card.left + pad, y, card.width() - pad * 2, size, Color.WHITE, at, still)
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
            val fade = if (still) 1f else ((at - (line.startMs ?: at)) * options.animSpeed / 400f).coerceIn(0f, 1f)
            lp.alpha = (255 * (0.25f + 0.75f * fade)).roundToInt()
            var y = rect.top + rect.height() * 0.34f
            for (rowText in wrap(line.text, lp, rect.width() - 170f)) {
                canvas.drawText(rowText, rect.left + 72f, y - lp.ascent(), lp)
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
            artFrame != null -> drawCoverFill(canvas, artFrame, ax, ay, art, art)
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
        val fade = if (still) 1f else ((at - (line.startMs ?: at)) * options.animSpeed / 450f).coerceIn(0f, 1f)
        var size = 72f * options.textScale
        size *= fitScaleFactor(measureLyricBlock(line, room, size), height * 0.30f)
        val lp = textPaint(size, Color.WHITE, (255 * fade).roundToInt())
        var y = height * 0.72f
        for (rowText in wrap(line.text, lp, room)) {
            canvas.drawText(rowText, tx, y, lp); y += size * 1.3f
        }
        val sub = line.subText
        if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION && !sub.isNullOrBlank() && sub != line.text) {
            y += 14f
            drawSubText(canvas, line, tx, y, room, 48f * options.translationScale,
                Color.WHITE, fade, at, still)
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
            val progress = if (still) 1f else ((at - word.startMs) * options.animSpeed / 300f).coerceIn(0f, 1f)
            if (progress > 0f) {
                p.alpha = (255 * progress).roundToInt()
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
                val progress = if (still) 1f else ((at - w.startMs) * options.animSpeed / 260f).coerceIn(0f, 1f)
                if (progress > 0f) {
                    p.alpha = (255 * progress).roundToInt()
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


/* ── Kinetic scenes ──────────────────────────────────────────────────────
 * Drawn carefully like the original star: gradients, soft glow, detailed
 * shapes, kept subtle behind the lyrics (text is drawn last, full
 * strength, with a scrim + shadow). Only Kinetic mode uses these.
 */

internal fun eased(x: Float): Float = x.coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

internal fun luminance(color: Int): Float =
    (0.299f * Color.red(color) + 0.587f * Color.green(color) + 0.114f * Color.blue(color)) / 255f

private fun blend(a: Int, b: Int, f: Float): Int {
    val g = f.coerceIn(0f, 1f)
    return Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * g).roundToInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * g).roundToInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * g).roundToInt(),
    )
}

/** Readable ink for a scene, preferring the user's colour pair. Pure, tested. */
internal fun kineticInk(scene: KineticScene, card: Int, text: Int): Int = when (scene) {
    KineticScene.STAR -> text
    KineticScene.PINK_SKY ->
        if (luminance(text) < 0.45f) text else if (luminance(card) < 0.45f) card else 0xFF5B1F3D.toInt()
    else ->
        if (luminance(text) > 0.55f) text else if (luminance(card) > 0.55f) card else 0xFFF6EDE2.toInt()
}

private fun hash01(i: Int, salt: Int): Float {
    var x = (i * 374761393 + salt * 668265263)
    x = (x xor (x shr 13)) * 1274126177
    return ((x xor (x shr 16)) and 0xFFFF) / 65535f
}

private class ScenePen(val canvas: Canvas, val w: Float, val h: Float) {
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    fun fill(color: Int, alpha: Float = 1f) {
        p.style = Paint.Style.FILL; p.color = color; p.shader = null
        p.alpha = (255 * alpha).roundToInt().coerceIn(0, 255)
    }
    fun stroke(color: Int, alpha: Float, widthPx: Float) {
        p.style = Paint.Style.STROKE; p.color = color; p.strokeWidth = widthPx; p.shader = null
        p.alpha = (255 * alpha).roundToInt().coerceIn(0, 255)
    }
    fun vGradient(top: Int, bottom: Int) {
        p.shader = LinearGradient(0f, 0f, 0f, h, top, bottom, Shader.TileMode.CLAMP)
        p.style = Paint.Style.FILL; p.alpha = 255
        canvas.drawRect(0f, 0f, w, h, p); p.shader = null
    }
    /** Soft glowing disc (radial gradient, no hard edge — never a blob). */
    fun glow(cx: Float, cy: Float, r: Float, color: Int, alpha: Float) {
        p.shader = android.graphics.RadialGradient(
            cx, cy, r,
            intArrayOf(color, color and 0x00FFFFFF),
            floatArrayOf(0f, 1f), Shader.TileMode.CLAMP,
        )
        p.style = Paint.Style.FILL
        p.alpha = (255 * alpha).roundToInt().coerceIn(0, 255)
        canvas.drawCircle(cx, cy, r, p); p.shader = null; p.alpha = 255
    }
    fun sparkles(count: Int, t: Float, color: Int, salt: Int, alpha: Float = 0.8f) {
        for (i in 0 until count) {
            val x = hash01(i, salt) * w; val y = hash01(i, salt + 7) * h * 0.85f
            val tw = 0.3f + 0.7f * abs(sin(t * (0.6f + hash01(i, salt + 3)) + i * 1.7f))
            val r = 3f + hash01(i, salt + 5) * 7f
            fill(color, alpha * tw)
            // Four-point sparkle, not a plain dot.
            val path = Path().apply {
                moveTo(x, y - r); quadTo(x, y, x + r, y); quadTo(x, y, x, y + r)
                quadTo(x, y, x - r, y); quadTo(x, y, x, y - r); close()
            }
            canvas.drawPath(path, p)
        }
    }
    /** One detailed petal: bezier teardrop from (cx,cy) pointing [angle]. */
    fun petal(cx: Float, cy: Float, len: Float, wid: Float, angle: Float,
              color: Int, edge: Int, alpha: Float) {
        canvas.save(); canvas.translate(cx, cy); canvas.rotate(angle)
        val path = Path().apply {
            moveTo(0f, 0f)
            cubicTo(wid, -len * 0.35f, wid * 0.72f, -len * 0.92f, 0f, -len)
            cubicTo(-wid * 0.72f, -len * 0.92f, -wid, -len * 0.35f, 0f, 0f)
            close()
        }
        p.shader = LinearGradient(0f, 0f, 0f, -len, blend(color, Color.BLACK, 0.18f), color,
            Shader.TileMode.CLAMP)
        p.style = Paint.Style.FILL
        p.alpha = (255 * alpha).roundToInt().coerceIn(0, 255)
        canvas.drawPath(path, p); p.shader = null
        stroke(edge, alpha * 0.55f, max(1.5f, len * 0.012f))
        canvas.drawPath(path, p)
        // Centre vein.
        stroke(edge, alpha * 0.35f, max(1f, len * 0.008f))
        canvas.drawLine(0f, -len * 0.12f, 0f, -len * 0.82f, p)
        canvas.restore()
    }
    fun leaf(cx: Float, cy: Float, len: Float, angle: Float, color: Int, alpha: Float) =
        petal(cx, cy, len, len * 0.34f, angle, color, blend(color, Color.BLACK, 0.35f), alpha)

    /** A proper rose: leaves behind, three petal rings, spiral heart. */
    fun rose(cx: Float, cy: Float, r: Float, t: Float, seed: Int,
             petalLight: Int, petalMid: Int, petalDeep: Int, alpha: Float = 1f) {
        val sway = sin(t * 0.4f + seed) * 3f
        for (k in 0 until 5) {
            leaf(cx, cy, r * 1.25f, k * 72f + seed * 20f + sway,
                blend(0xFF2E5B3A.toInt(), petalDeep, 0.25f), alpha * 0.9f)
        }
        val rings = listOf(
            Triple(1.0f, 8, petalMid), Triple(0.72f, 7, petalLight), Triple(0.46f, 6, petalMid),
        )
        rings.forEachIndexed { ring, (scale, count, color) ->
            for (k in 0 until count) {
                val a = k * 360f / count + ring * 26f + seed * 13f + sway
                val rad = Math.toRadians(a.toDouble())
                val px = cx + (sin(rad) * r * scale * 0.34f).toFloat()
                val py = cy - (cos(rad) * r * scale * 0.34f).toFloat()
                petal(px, py, r * scale * 0.78f, r * scale * 0.46f, a, color, petalDeep, alpha)
            }
        }
        // Spiral heart.
        stroke(petalDeep, alpha * 0.85f, max(2f, r * 0.035f))
        val spiral = Path()
        var a = 0f
        while (a < 12.6f) {
            val rr = r * 0.20f * (a / 12.6f)
            val x = cx + cos(a + seed) * rr; val y = cy + sin(a + seed) * rr * 0.9f
            if (a == 0f) spiral.moveTo(x, y) else spiral.lineTo(x, y)
            a += 0.35f
        }
        canvas.drawPath(spiral, p)
        glow(cx, cy, r * 0.5f, petalLight, alpha * 0.18f)
    }

    /** Layered soft cloud with pink-lit tops and shaded belly. */
    fun cloud(cx: Float, cy: Float, scale: Float, top: Int, belly: Int, alpha: Float) {
        val puffs = listOf(
            Triple(-1.5f, 0.18f, 0.62f), Triple(-0.8f, -0.22f, 0.85f),
            Triple(0f, -0.42f, 1.0f), Triple(0.85f, -0.2f, 0.82f), Triple(1.55f, 0.16f, 0.58f),
        )
        for ((dx, dy, s) in puffs) {
            glow(cx + dx * scale, cy + dy * scale, scale * s * 1.25f, belly, alpha * 0.55f)
        }
        for ((dx, dy, s) in puffs) {
            glow(cx + dx * scale, cy + dy * scale - scale * 0.12f, scale * s, top, alpha * 0.85f)
        }
    }

    /** Demo-style floral corner flourish (curls + leaves), kept in corners. */
    fun corner(x: Float, y: Float, flipX: Float, flipY: Float, color: Int, alpha: Float, s: Float) {
        canvas.save(); canvas.translate(x, y); canvas.scale(flipX, flipY)
        stroke(color, alpha, s * 0.045f)
        for (i in 0 until 3) {
            val r = s * (0.55f - i * 0.15f)
            canvas.drawArc(RectF(-r, -r, r, r), 20f + i * 28f, 240f, false, p)
        }
        leaf(s * 0.30f, s * 0.10f, s * 0.85f, 52f, color, alpha)
        leaf(s * 0.10f, s * 0.34f, s * 0.7f, 118f, color, alpha * 0.85f)
        leaf(s * 0.52f, s * 0.42f, s * 0.55f, 82f, color, alpha * 0.7f)
        canvas.restore()
    }
    fun corners(color: Int, alpha: Float) {
        val s = min(w, h) * 0.20f
        corner(0f, 0f, 1f, 1f, color, alpha, s)
        corner(w, 0f, -1f, 1f, color, alpha, s)
        corner(0f, h, 1f, -1f, color, alpha, s)
        corner(w, h, -1f, -1f, color, alpha, s)
    }
    fun fallingPetals(count: Int, t: Float, color: Int, edge: Int, salt: Int, alpha: Float) {
        for (i in 0 until count) {
            val x = hash01(i, salt) * w + sin(t * 0.8f + i * 1.9f) * 34f
            val y = ((hash01(i, salt + 1) + t * 0.028f * (0.6f + hash01(i, salt + 2))) % 1.12f) * h - h * 0.06f
            val s = 16f + hash01(i, salt + 4) * 20f
            petal(x, y, s, s * 0.55f, (t * 36f + i * 47f) % 360f, color, edge, alpha)
        }
    }
}

internal fun drawKineticScene(
    canvas: Canvas, scene: KineticScene, tMs: Long, w: Int, h: Int,
    card: Int, text: Int, accent: Int, introE: Float,
) {
    val t = tMs / 1000f
    val wf = w.toFloat(); val hf = h.toFloat()
    val pen = ScenePen(canvas, wf, hf)
    val e = introE.coerceIn(0f, 1f)
    when (scene) {
        KineticScene.STAR -> {
            // The main original: colour card, corner leaves, star intro zoom.
            pen.vGradient(blend(card, Color.WHITE, 0.10f), blend(card, Color.BLACK, 0.14f))
            pen.corners(text, 0.42f)
            pen.sparkles(26, t, text, 11, 0.35f)
            if (e < 1f) {
                // Small star zooms until its colour fills the frame.
                val r = 26f + e * max(wf, hf) * 0.88f
                drawStarPath(canvas, wf / 2f, hf / 2f, r, text, 255)
                drawStarPath(canvas, wf / 2f, hf / 2f, r * 0.82f, blend(text, card, 0.25f), 255)
            }
        }
        KineticScene.GLASS_ORB -> {
            pen.vGradient(0xFF0A1128.toInt(), 0xFF04060F.toInt())
            pen.sparkles(64, t, 0xFFDCE8FF.toInt(), 31, 0.85f)
            val cx = wf / 2f + sin(t * 0.32f) * 22f
            val cy = hf * 0.40f + sin(t * 0.5f) * 20f + (1f - e) * hf * 0.30f
            val r = min(wf, hf) * 0.295f * (0.72f + 0.28f * e)
            pen.glow(cx, cy, r * 2.1f, 0xFF4A6FD6.toInt(), 0.34f * e)
            // Sphere body.
            pen.p.shader = android.graphics.RadialGradient(
                cx - r * 0.38f, cy - r * 0.44f, r * 1.65f,
                intArrayOf(0xEAF4FF.toInt(), 0xFF7FA6E8.toInt(), 0xFF2A3F7E.toInt(), 0xFF0D1738.toInt()),
                floatArrayOf(0f, 0.32f, 0.72f, 1f), Shader.TileMode.CLAMP,
            )
            pen.p.style = Paint.Style.FILL; pen.p.alpha = (242 * e).roundToInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, r, pen.p); pen.p.shader = null
            // Nebula wisps + tiny stars inside, slowly rotating.
            canvas.save()
            canvas.clipPath(Path().apply { addCircle(cx, cy, r * 0.985f, Path.Direction.CW) })
            for (i in 0 until 5) {
                val a = t * 0.16f + i * 1.26f
                pen.glow(cx + cos(a) * r * 0.44f, cy + sin(a) * r * 0.34f, r * 0.52f,
                    if (i % 2 == 0) 0xFFB9D2FF.toInt() else 0xFFF2C6DE.toInt(), 0.30f * e)
            }
            pen.sparkles(22, t, Color.WHITE, 37, 0.7f * e)
            // Bottom shade for roundness.
            pen.glow(cx, cy + r * 0.95f, r * 1.05f, 0xFF060B22.toInt(), 0.55f * e)
            canvas.restore()
            // Rim + specular highlight + reflection.
            pen.stroke(0xFFDCEBFF.toInt(), 0.75f * e, 3.5f); canvas.drawCircle(cx, cy, r, pen.p)
            pen.glow(cx - r * 0.40f, cy - r * 0.48f, r * 0.34f, Color.WHITE, 0.95f * e)
            pen.fill(Color.WHITE, 0.9f * e)
            canvas.drawCircle(cx - r * 0.42f, cy - r * 0.50f, r * 0.055f, pen.p)
            pen.glow(cx, cy + r * 1.28f, r * 0.85f, 0xFF5A7BD6.toInt(), 0.28f * e)
            pen.corners(0xFFB9D2FF.toInt(), 0.30f * e)
        }
        KineticScene.WINDOW_MOON -> {
            pen.vGradient(0xFF101A36.toInt(), 0xFF070C1E.toInt())
            val zoom = 1.10f - 0.10f * e
            canvas.save(); canvas.scale(zoom, zoom, wf / 2f, hf / 2f)
            val wx = wf * 0.13f; val wy = hf * 0.055f
            val ww = wf * 0.74f; val wh = hf * 0.89f
            // Night sky inside the arched window.
            val arch = Path().apply {
                moveTo(wx, wy + wh); lineTo(wx, wy + ww * 0.5f)
                arcTo(RectF(wx, wy, wx + ww, wy + ww), 180f, 180f)
                lineTo(wx + ww, wy + wh); close()
            }
            canvas.save(); canvas.clipPath(arch)
            pen.p.shader = LinearGradient(0f, wy, 0f, wy + wh,
                0xFF1B2A52.toInt(), 0xFF0A1228.toInt(), Shader.TileMode.CLAMP)
            pen.p.style = Paint.Style.FILL; pen.p.alpha = 255
            canvas.drawRect(wx, wy, wx + ww, wy + wh, pen.p); pen.p.shader = null
            pen.sparkles(58, t, Color.WHITE, 61, 0.9f)
            // Crescent moon with glow, top right.
            val mx = wx + ww * 0.72f; val my = wy + wh * 0.20f; val mr = min(wf, hf) * 0.085f
            pen.glow(mx, my, mr * 3.2f, 0xFFF2DFA8.toInt(), 0.38f)
            pen.fill(0xFFF8EBC2.toInt(), 0.98f); canvas.drawCircle(mx, my, mr, pen.p)
            pen.fill(0xFF16244A.toInt(), 1f); canvas.drawCircle(mx + mr * 0.42f, my - mr * 0.30f, mr * 0.86f, pen.p)
            // Drifting clouds.
            for (i in 0 until 4) {
                val cx = wx + (((hash01(i, 62) + t * 0.008f * (1f + i * 0.3f)) % 1.35f) - 0.18f) * ww
                pen.cloud(cx, wy + wh * (0.30f + i * 0.17f), min(wf, hf) * 0.085f,
                    0xFFC9D6F2.toInt(), 0xFF5A6E9E.toInt(), 0.42f)
            }
            canvas.restore()
            // Frame, mullions, sill.
            pen.stroke(0xFF3A2A1A.toInt(), 0.98f, 24f); canvas.drawPath(arch, pen.p)
            pen.stroke(0xFF4A3620.toInt(), 0.95f, 13f)
            canvas.drawLine(wf / 2f, wy + 8f, wf / 2f, wy + wh, pen.p)
            canvas.drawLine(wx, wy + wh * 0.52f, wx + ww, wy + wh * 0.52f, pen.p)
            pen.fill(0xFF2E2013.toInt(), 1f)
            canvas.drawRoundRect(RectF(wx - 34f, wy + wh - 6f, wx + ww + 34f, wy + wh + 30f), 14f, 14f, pen.p)
            // Curtains with folds, gently swaying, tied at the sides.
            for (side in 0..1) {
                val dir = if (side == 0) 1f else -1f
                val baseX = if (side == 0) wx - 6f else wx + ww + 6f
                val sway = sin(t * 0.7f + side * 2f) * 12f
                val curtain = Path().apply {
                    moveTo(baseX, wy - 8f)
                    cubicTo(baseX + dir * (ww * 0.24f + sway), wy + wh * 0.30f,
                        baseX + dir * ww * 0.10f, wy + wh * 0.62f,
                        baseX + dir * (ww * 0.17f + sway), wy + wh + 18f)
                    lineTo(baseX - dir * 16f, wy + wh + 18f)
                    lineTo(baseX - dir * 16f, wy - 8f); close()
                }
                pen.p.shader = LinearGradient(baseX, 0f, baseX + dir * ww * 0.24f, 0f,
                    0xFF5E1220.toInt(), 0xFF9E2A3E.toInt(), Shader.TileMode.CLAMP)
                pen.p.style = Paint.Style.FILL; pen.p.alpha = 248
                canvas.drawPath(curtain, pen.p); pen.p.shader = null
                pen.stroke(0xFF3E0A14.toInt(), 0.55f, 5f)
                for (f in 1..3) {
                    val fx = baseX + dir * ww * 0.055f * f
                    val fold = Path().apply {
                        moveTo(fx, wy)
                        cubicTo(fx + dir * (30f + sway), wy + wh * 0.35f,
                            fx - dir * 8f, wy + wh * 0.65f, fx + dir * 22f, wy + wh)
                    }
                    canvas.drawPath(fold, pen.p)
                }
                // Tie-back band.
                pen.fill(0xFFD9A84E.toInt(), 0.95f)
                canvas.drawOval(RectF(
                    min(baseX, baseX + dir * ww * 0.13f), wy + wh * 0.60f,
                    max(baseX, baseX + dir * ww * 0.13f), wy + wh * 0.645f), pen.p)
            }
            // Valance across the top.
            pen.fill(0xFF7E1B2E.toInt(), 0.98f)
            val valance = Path().apply {
                moveTo(wx - 22f, wy - 26f); lineTo(wx + ww + 22f, wy - 26f)
                lineTo(wx + ww + 22f, wy + wh * 0.055f)
                var x = wx + ww + 22f
                while (x > wx - 22f) {
                    quadTo(x - ww * 0.07f, wy + wh * 0.115f, x - ww * 0.14f, wy + wh * 0.055f)
                    x -= ww * 0.14f
                }
                close()
            }
            canvas.drawPath(valance, pen.p)
            canvas.restore()
        }
        KineticScene.PINK_ROSES -> {
            pen.vGradient(0xFF38101F.toInt(), 0xFF1C0812.toInt())
            pen.glow(wf * 0.5f, hf * 0.42f, min(wf, hf) * 0.75f, 0xFF8E2A4A.toInt(), 0.30f)
            pen.sparkles(30, t, 0xFFF7C6D9.toInt(), 71, 0.5f)
            // Bouquet framing the corners; centre stays clear for lyrics.
            val bloom = 0.55f + 0.45f * e
            val spots = listOf(
                Triple(0.10f, 0.10f, 0.150f), Triple(0.30f, 0.045f, 0.105f),
                Triple(0.92f, 0.09f, 0.165f), Triple(0.72f, 0.04f, 0.10f),
                Triple(0.07f, 0.90f, 0.175f), Triple(0.30f, 0.96f, 0.11f),
                Triple(0.93f, 0.91f, 0.155f), Triple(0.70f, 0.97f, 0.105f),
                Triple(0.045f, 0.52f, 0.095f), Triple(0.96f, 0.50f, 0.095f),
            )
            spots.forEachIndexed { i, (fx, fy, fr) ->
                pen.rose(wf * fx, hf * fy + sin(t * 0.45f + i * 1.3f) * 8f,
                    min(wf, hf) * fr * bloom, t, i + 1,
                    0xFFF9C9DA.toInt(), 0xFFF28BB4.toInt(), 0xFFB02A5E.toInt(), 0.96f)
            }
            pen.fallingPetals(16, t, 0xFFF7C6D9.toInt(), 0xFFD94F7E.toInt(), 81, 0.55f)
            pen.corners(0xFFF2A7C3.toInt(), 0.35f)
        }
        KineticScene.PINK_SKY -> {
            pen.p.shader = LinearGradient(0f, 0f, 0f, hf,
                intArrayOf(0xFFF9C9DE.toInt(), 0xFFF2A7C3.toInt(), 0xFFC99BD8.toInt(), 0xFF8E7CC3.toInt()),
                floatArrayOf(0f, 0.42f, 0.74f, 1f), Shader.TileMode.CLAMP)
            pen.p.style = Paint.Style.FILL; pen.p.alpha = 255
            canvas.drawRect(0f, 0f, wf, hf, pen.p); pen.p.shader = null
            pen.glow(wf * 0.82f, hf * 0.12f, min(wf, hf) * 0.42f, 0xFFFFE9B8.toInt(), 0.75f)
            pen.sparkles(46, t, Color.WHITE, 51, 0.85f)
            // Clouds along top and bottom, drifting; middle kept clear.
            val drift = (1f - e) * -wf * 0.2f
            for (i in 0 until 6) {
                val topBand = i % 2 == 0
                val cx = (((hash01(i, 52) + t * 0.007f * (1f + i * 0.25f)) % 1.35f) - 0.18f) * wf + drift
                val cy = if (topBand) hf * (0.05f + hash01(i, 53) * 0.13f)
                         else hf * (0.84f + hash01(i, 53) * 0.12f)
                pen.cloud(cx, cy, min(wf, hf) * (0.10f + hash01(i, 54) * 0.06f),
                    0xFFFFF2F7.toInt(), 0xFFE88AB4.toInt(), 0.92f)
            }
            pen.corners(0xFFB04A7A.toInt(), 0.40f)
        }
        KineticScene.WHITE_ROSE -> {
            pen.vGradient(0xFF17171C.toInt(), 0xFF050506.toInt())
            pen.sparkles(34, t, 0xFFE8E2D2.toInt(), 91, 0.55f)
            val cx = wf * 0.50f; val cy = hf * 0.30f
            val r = min(wf, hf) * 0.235f * (0.55f + 0.45f * e)
            pen.glow(cx, cy, r * 2.5f, 0xFFF2E8D2.toInt(), 0.26f * e)
            // Curved stem with leaves down to the lower corner.
            pen.stroke(0xFF2E5B3A.toInt(), 0.95f, 11f)
            val stem = Path().apply {
                moveTo(cx, cy + r * 0.7f)
                cubicTo(cx - wf * 0.10f, hf * 0.55f, cx + wf * 0.06f, hf * 0.72f,
                    wf * 0.24f, hf * 0.97f)
            }
            canvas.drawPath(stem, pen.p)
            pen.leaf(cx - wf * 0.055f, hf * 0.58f, min(wf, hf) * 0.13f, -58f, 0xFF3E7A4C.toInt(), 0.95f)
            pen.leaf(cx + wf * 0.045f, hf * 0.70f, min(wf, hf) * 0.11f, 62f, 0xFF356B42.toInt(), 0.95f)
            pen.rose(cx, cy, r, t, 7, 0xFFFFFFFF.toInt(), 0xFFF1EAD9.toInt(), 0xFFB8AC92.toInt(), 0.99f)
            // Small bud, bottom right.
            pen.rose(wf * 0.86f, hf * 0.88f, min(wf, hf) * 0.085f * (0.55f + 0.45f * e), t, 12,
                0xFFFFFFFF.toInt(), 0xFFF1EAD9.toInt(), 0xFFB8AC92.toInt(), 0.95f)
            pen.fallingPetals(13, t, 0xFFFFFFFF.toInt(), 0xFFCFC4A8.toInt(), 97, 0.6f)
            pen.corners(0xFFE8E2D2.toInt(), 0.32f)
        }
    }
    pen.p.alpha = 255; pen.p.shader = null
}

private fun drawStarPath(canvas: Canvas, cx: Float, cy: Float, radius: Float, color: Int, alpha: Int) {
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
