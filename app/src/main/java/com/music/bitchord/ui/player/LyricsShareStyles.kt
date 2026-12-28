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
    /** Kinetic intro: seconds of star-zoom before the first line (0 = off). */
    val introSeconds: Int = 0,
) {
    val credit: String get() = customName.trim().ifBlank { "BitChord" }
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
    private val chunks = kineticChunks(contentLines)
    override val pageCount: Int = chunks.size
    private val timeline = shareTimeline(request.lines)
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
                canvas.drawColor(Color.BLACK)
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
        paint.style = Paint.Style.FILL; paint.color = color; paint.alpha = alpha; paint.shader = null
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
            // Own clear space under the (possibly two-row) original: gap first,
            // then bold translation at a readable size — never merged/hidden.
            y += size * 0.22f
            val sp = textPaint(size * 0.58f * options.translationScale, color).apply {
                typeface = translationTypeface()
            }
            for (row in wrap(sub, sp, maxW)) {
                val baseline = y - sp.ascent()
                sp.alpha = (255 * baseAlpha * 0.85f).roundToInt()
                sp.textAlign = if (alignCenter) Paint.Align.CENTER else Paint.Align.LEFT
                canvas.drawText(row, if (alignCenter) x + maxW / 2 else x, baseline, sp)
                y = baseline + sp.descent() + size * 0.20f
            }
        }
        return y - top
    }

    /** Height [drawLyricBlock] will use, so neighbours never overlap it. */
    private fun measureLyricBlock(line: LyricsShareLine, maxW: Float, size: Float): Float {
        val p = textPaint(size, Color.WHITE)
        var h = wrap(line.text, p, maxW).size * (size * 1.38f)
        val sub = line.subText
        if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION && !sub.isNullOrBlank() && sub != line.text) {
            val sp = textPaint(size * 0.58f * options.translationScale, Color.WHITE).apply {
                typeface = translationTypeface()
            }
            h += size * 0.22f + wrap(sub, sp, maxW).size * (size * 0.58f * options.translationScale * 1.42f)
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
        canvas.drawColor(0xFF101014.toInt())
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
        val frac = fractionalIndex(at, active)
        val anchorY = height * 0.30f
        canvas.save(); canvas.clipRect(lx - 10f, 60f, width - 40f, height - 60f)
        val size = 64f * options.textScale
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
            val y = tops[i] - scrollShift
            if (y < -heights[i] || y > height) return@forEachIndexed
            val dist = abs(i - frac)
            val alpha = when { dist < 0.5f -> 1f; dist < 1.5f -> 0.55f; else -> 0.32f }
            canvas.saveLayerAlpha(lx - 10f, y - 90f, width - 40f, y + heights[i], (alpha * 255).roundToInt())
            drawLyricBlock(canvas, line, lx, y, lw, size, Color.WHITE, at, still || i == active)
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
        val firstStart = lines.firstOrNull()?.startMs ?: at
        val introMs = options.introSeconds * 1000L
        // Intro: small star on pale ground zooms until its colour fills the
        // frame, then lyrics begin. Runs in the pre-roll before line one.
        if (!still && introMs > 0 && at < firstStart) {
            val progress = ((at - (firstStart - introMs)).toFloat() / introMs).coerceIn(0f, 1f)
            val (cardColor, textColor) = kineticColours(options.colours, 0)
            canvas.drawColor(0xFFDCE9F5.toInt())
            val eased = progress * progress
            val radius = 26f + eased * max(width, height) * 0.85f
            drawStar(canvas, width / 2f, height / 2f, radius, cardColor)
            if (progress < 0.85f) {
                drawStar(canvas, width / 2f, height - 120f, 30f, textColor)
                credit(canvas, width / 2f, height - 44f, 30f, 0x99000000.toInt(), Paint.Align.CENTER)
            }
            return
        }
        val chunkIndex = chunks.indexOfLast { chunk ->
            (chunk.firstOrNull()?.startMs ?: Long.MAX_VALUE) <= at
        }.coerceAtLeast(0)
        val chunk = chunks.getOrNull(chunkIndex).orEmpty()
        val (cardColor, textColor) = kineticColours(options.colours, chunkIndex)
        // Full-bleed card: the colour IS the frame (1:1 type by default).
        canvas.drawColor(cardColor)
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
        val subs = if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION) {
            chunk.mapNotNull { it.subText }.filter { it.isNotBlank() }
        } else emptyList()
        val subH = subs.size * 62f * options.translationScale
        var y = card.centerY() - (rows.size * rowH + subH) / 2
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
        if (subs.isNotEmpty()) {
            val sp = textPaint(46f * options.translationScale, textColor, 230).apply {
                textAlign = Paint.Align.CENTER; typeface = translationTypeface()
            }
            var sy = y + 58f * options.translationScale
            for (sub in subs) {
                for (rowText in wrap(sub, sp, maxW)) {
                    canvas.drawText(rowText, card.centerX(), sy, sp)
                    sy += 58f * options.translationScale
                }
            }
        }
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
        canvas.drawColor(0xFF0A0A0C.toInt())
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
        canvas.drawColor(Color.BLACK)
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
        val frac = fractionalIndex(at, active)
        val areaTop = card.top + pad
        val areaH = footer.top - areaTop - 20f
        val anchorY = areaTop + areaH * 0.42f
        canvas.save()
        canvas.clipRect(card.left + 8f, areaTop - 30f, card.right - 8f, footer.top - 8f)
        val size = 62f * options.textScale
        val heights = lines.map { measureLyricBlock(it, card.width() - pad * 2, size) + 40f }
        val tops = FloatArray(lines.size)
        var acc = anchorY
        for (i in active until lines.size) { tops[i] = acc; acc += heights[i] }
        acc = anchorY
        for (i in active - 1 downTo 0) { acc -= heights[i]; tops[i] = acc }
        val shift = (frac - active) * (heights.getOrNull(active) ?: 0f)
        lines.forEachIndexed { i, line ->
            val y = tops[i] - shift
            if (y < areaTop - heights[i] || y > footer.top) return@forEachIndexed
            drawLyricBlock(canvas, line, card.left + pad, y, card.width() - pad * 2, size, Color.WHITE, at, still)
        }
        canvas.restore()
    }


    // ── 5. Retro phone ───────────────────────────────────────────────────
    private fun drawRetro(canvas: Canvas, at: Long, still: Boolean) {
        canvas.drawColor(Color.BLACK)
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
            val size = 84f * options.textScale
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
                val sp = textPaint(52f * options.translationScale, ink, 235).apply {
                    typeface = translationTypeface()
                }
                y += 26f
                for (rowText in wrap(sub, sp, rect.width() - 170f)) {
                    canvas.drawText(rowText, rect.left + 72f, y - sp.ascent(), sp)
                    y += 52f * options.translationScale * 1.35f
                }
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
        canvas.drawColor(Color.BLACK)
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
        val size = 72f * options.textScale
        val lp = textPaint(size, Color.WHITE, (255 * fade).roundToInt())
        var y = height * 0.72f
        for (rowText in wrap(line.text, lp, room)) {
            canvas.drawText(rowText, tx, y, lp); y += size * 1.3f
        }
        val sub = line.subText
        if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION && !sub.isNullOrBlank() && sub != line.text) {
            val sp = textPaint(48f * options.translationScale, 0xE6FFFFFF.toInt(), (235 * fade).roundToInt()).apply {
                typeface = translationTypeface()
            }
            y += 14f
            for (rowText in wrap(sub, sp, room)) {
                canvas.drawText(rowText, tx, y, sp); y += 48f * options.translationScale * 1.4f
            }
        }
    }

    // ── 7. Notebook ──────────────────────────────────────────────────────
    private fun drawNotebook(canvas: Canvas, at: Long, still: Boolean) {
        canvas.drawColor(0xFF2A2A30.toInt())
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
        val subs = if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION) {
            chunk.mapNotNull { it.subText }.filter { it.isNotBlank() }
        } else emptyList()
        if (subs.isNotEmpty()) {
            val sp = textPaint(54f * options.translationScale, 0xFF4A3F28.toInt()).apply {
                typeface = translationTypeface()
            }
            var sy = baseline + 150f
            for (sub in subs) {
                for (rowText in wrap(sub, sp, maxW)) {
                    canvas.drawText(rowText, left, sy, sp)
                    sy += 54f * options.translationScale * 1.4f
                }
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
        canvas.drawColor(bg)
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
        val subs = if (options.showTranslation && options.content == ShareContent.LYRICS_TRANSLATION) {
            chunk.mapNotNull { it.subText }.filter { it.isNotBlank() }
        } else emptyList()
        val rowH = size * 1.35f
        var y = height / 2f - (rows.size * rowH + subs.size * 72f) / 2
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
        if (subs.isNotEmpty()) {
            val sp = textPaint(52f * options.translationScale, ink, 235).apply {
                textAlign = Paint.Align.CENTER; typeface = translationTypeface()
            }
            var sy = y + 76f
            for (sub in subs) {
                for (rowText in wrap(sub, sp, maxW)) {
                    canvas.drawText(rowText, width / 2f, sy, sp)
                    sy += 52f * options.translationScale * 1.4f
                }
            }
        }
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }
}
