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

internal enum class ShareStyle { CLASSIC, LANDSCAPE, KINETIC, MV_WINDOW, FULL_CARD }

internal enum class SharePattern {
    TOPO_BLUE, TOPO_BLACK, TOPO_RED, TOPO_GREEN, WAVY, BLURRED_ART,
    GRADIENT_PURPLE, GRADIENT_SUNSET, GRADIENT_TEAL, GRADIENT_MONO, OWN_IMAGE,
}

internal enum class ShareFont { DEFAULT, SERIF, SANS, HANDWRITTEN }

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
) {
    val credit: String get() = customName.trim().ifBlank { "BitChord" }
    /** Landscape style is fixed 16:9; portrait styles may go square. */
    val frame: ShareAspect
        get() = when (style) {
            ShareStyle.LANDSCAPE -> ShareAspect.LANDSCAPE
            ShareStyle.KINETIC, ShareStyle.MV_WINDOW, ShareStyle.FULL_CARD ->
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
    private val lines = request.lines.filter { !it.isGap }
    private val chunks = kineticChunks(request.lines)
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
    private var cachedFrame: Bitmap? = null
    private var cachedFrameAt: Long = Long.MIN_VALUE

    override fun render(positionMs: Long?, into: Bitmap?): Bitmap {
        val bitmap = into ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val at = positionMs ?: lines.firstOrNull()?.startMs ?: 0L
        when (options.style) {
            ShareStyle.LANDSCAPE -> drawLandscape(canvas, at, positionMs == null)
            ShareStyle.KINETIC -> drawKinetic(canvas, at, positionMs == null)
            ShareStyle.MV_WINDOW -> drawMvWindow(canvas, at, positionMs == null)
            ShareStyle.FULL_CARD -> drawFullCard(canvas, at, positionMs == null)
            ShareStyle.CLASSIC -> drawFullCard(canvas, at, positionMs == null)
        }
        return bitmap
    }

    // ── helpers ──────────────────────────────────────────────────────────
    private fun typeface(): Typeface = when (options.font) {
        ShareFont.SERIF -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
        ShareFont.SANS -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        ShareFont.HANDWRITTEN -> Typeface.create("cursive", Typeface.BOLD)
        ShareFont.DEFAULT -> when (options.style) {
            ShareStyle.KINETIC -> Typeface.create(Typeface.SERIF, Typeface.BOLD)
            else -> Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        }
    }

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
        if (!sub.isNullOrBlank() && sub != line.text) {
            val sp = textPaint(size * 0.52f, color)
            for (row in wrap(sub, sp, maxW)) {
                val baseline = y - sp.ascent()
                sp.alpha = (255 * baseAlpha * 0.85f).roundToInt()
                sp.textAlign = if (alignCenter) Paint.Align.CENTER else Paint.Align.LEFT
                canvas.drawText(row, if (alignCenter) x + maxW / 2 else x, baseline, sp)
                y = baseline + sp.descent() + size * 0.12f
            }
        }
        return y - top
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
        if (cover != null) drawCoverFill(canvas, cover, cx, cy, coverSize, coverSize)
        else drawArtwork(canvas, null, request.song.title, cx, cy, coverSize, false)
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
        lines.forEachIndexed { i, line ->
            val offset = i - frac
            if (offset < -1.2f || offset > 4.5f) return@forEachIndexed
            val y = anchorY + offset * height * 0.21f
            val dist = abs(offset)
            val alpha = when { dist < 0.5f -> 1f; dist < 1.5f -> 0.55f; else -> 0.32f }
            canvas.saveLayerAlpha(lx - 10f, y - 90f, width - 40f, y + height * 0.21f, (alpha * 255).roundToInt())
            drawLyricBlock(canvas, line, lx, y, lw, 64f, Color.WHITE, at, still || i == active)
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
        val p = (into / 450f).coerceIn(0f, 1f)
        val eased = p * p * (3 - 2 * p)
        return if (active == 0) 0f else (active - 1) + eased
    }

    // ── 2. Kinetic card ──────────────────────────────────────────────────
    private fun drawKinetic(canvas: Canvas, at: Long, still: Boolean) {
        drawBackground(canvas)
        val chunkIndex = chunks.indexOfLast { chunk ->
            (chunk.firstOrNull()?.startMs ?: Long.MAX_VALUE) <= at
        }.coerceAtLeast(0)
        val chunk = chunks.getOrNull(chunkIndex).orEmpty()
        val (cardColor, textColor) = kineticColours(options.colours, chunkIndex)
        val margin = width * 0.09f
        val cardW = width - margin * 2
        val cardH = height * 0.52f
        val card = RectF(margin, (height - cardH) / 2, margin + cardW, (height + cardH) / 2)
        rounded(canvas, card, 44f, cardColor)
        // Star under the card.
        val star = textPaint(44f, 0xCCFFFFFF.toInt()).apply { textAlign = Paint.Align.CENTER }
        canvas.drawText("★", width / 2f, card.bottom + 78f, star)
        credit(canvas, width / 2f, height - 52f, 30f, 0x99FFFFFF.toInt(), Paint.Align.CENTER)

        // Words pop in one by one (fade + scale ease). Word timing when the
        // provider has it; otherwise spread evenly across the line.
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
        val size = if (popWords.size <= 3) 120f else if (popWords.size <= 6) 96f else 78f
        val p = textPaint(size, textColor)
        val maxW = cardW - 110f
        // Lay out wrapped, centred.
        val rows = mutableListOf<List<PopWord>>(); var row = mutableListOf<PopWord>(); var rowW = 0f
        val space = p.measureText(" ")
        for (w in popWords) {
            val ww = p.measureText(w.text)
            if (rowW + ww > maxW && row.isNotEmpty()) { rows += row; row = mutableListOf(); rowW = 0f }
            row += w; rowW += ww + space
        }
        if (row.isNotEmpty()) rows += row
        val rowH = size * 1.24f
        var y = card.centerY() - rows.size * rowH / 2
        for (r in rows) {
            val totalW = r.sumOf { p.measureText(it.text).toDouble() }.toFloat() + space * (r.size - 1)
            var x = card.centerX() - totalW / 2
            val baseline = y - p.ascent()
            for (w in r) {
                val ww = p.measureText(w.text)
                val progress = if (still) 1f else ((at - w.startMs) / 320f).coerceIn(0f, 1f)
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
        // Translation small under the words, inside the card foot.
        val subs = chunk.mapNotNull { it.subText }.filter { it.isNotBlank() }
        if (subs.isNotEmpty()) {
            val sp = textPaint(38f, textColor, 205).apply { textAlign = Paint.Align.CENTER }
            var sy = card.bottom - 44f - (subs.size - 1) * 50f
            for (sub in subs) {
                canvas.drawText(ellipsised(sub, sp, maxW), card.centerX(), sy, sp)
                sy += 50f
            }
        }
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
        lines.forEachIndexed { i, line ->
            val offset = i - frac
            if (offset < -2.6f || offset > 2.6f) return@forEachIndexed
            val y = anchorY + offset * areaH * 0.30f
            drawLyricBlock(canvas, line, card.left + pad, y, card.width() - pad * 2, 62f, Color.WHITE, at, still)
        }
        canvas.restore()
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return "%d:%02d".format(s / 60, s % 60)
    }
}
