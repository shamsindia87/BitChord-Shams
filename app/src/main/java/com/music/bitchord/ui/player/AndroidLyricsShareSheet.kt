package com.music.bitchord.ui.player

import android.content.Intent; import android.net.Uri
import android.graphics.Bitmap
import androidx.annotation.StringRes
import androidx.compose.ui.draw.blur
import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CanvasRepository
import com.music.bitchord.data.canvas.CanvasSource
import com.music.bitchord.ui.screens.SegmentedControl
import java.io.File
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.IosShare
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text; import androidx.compose.material3.Slider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.components.IosSwitch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.music.bitchord.R
import com.music.bitchord.ui.haptics.Haptic
import com.music.bitchord.ui.haptics.rememberHaptics
import com.music.bitchord.ui.replay.ShareAction
import com.music.bitchord.ui.replay.cacheForSharing
import com.music.bitchord.ui.replay.saveToGallery
import com.music.bitchord.ui.replay.sendIntent
import dev.chrisbanes.haze.HazeState
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.platform.LocalConfiguration
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.mutableFloatStateOf

/**
 * The picked lines, drawn, with the two things you can do to the picture.
 *
 * Built on [PlayerDrawer] rather than on a `ModalBottomSheet` for the same reason
 * as every other sheet in this package: it is inside the player, which is itself
 * already a modal sheet, and nesting the two leaves the inner one with nothing
 * to be modal over. It also means this drawer gets the player's own frosted
 * material, the drag-to-dismiss gesture and the scrim fade for free.
 *
 * The render happens on a background dispatcher and the preview is a plain
 * `Image` of the result — no second layout pass, no offscreen Compose, and the
 * identical pixels that the Save and Share buttons then write to disk.
 */
@Composable
internal fun AndroidLyricsShareSheet(
    hazeState: HazeState,
    request: LyricsShareRequest,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberHaptics()

    var image by remember(request) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(request) { mutableStateOf(false) }
    var saved by remember(request) { mutableStateOf(false) }
    // The 9:16 story is what these are mostly made for, so it is where the
    // sheet opens; the card cut to its lines is one tap away.
    var story by remember(request) { mutableStateOf(true) }
    // Remembered across shares: someone who takes the mark off wants it off.
    val showLogo by AppSettings.lyricsCardLogo.collectAsStateWithLifecycle()

    // The song's animated covers, each offered as a background when it exists.
    // The player's own gradient is the default, and all there is until these
    // come back (or when neither does).
    // The player's own clip is in hand already, so it is offered from the
    // first frame; the other source fills in when its search comes back.
    var clips by remember(request) {
        mutableStateOf(
            CanvasRepository.cached(request.song)?.let { mapOf(it.source to it) }.orEmpty(),
        )
    }
    LaunchedEffect(request) {
        clips = clips + runCatching { CanvasRepository.shareClipsFor(request.song) }.getOrDefault(emptyMap())
    }
    var background by remember(request) { mutableStateOf(ShareBackground.GRADIENT) }
    var style by remember(request) { mutableStateOf(ShareStyle.CLASSIC) }
    var pattern by remember(request) { mutableStateOf(SharePattern.TOPO_BLUE) }
    var shareFont by remember(request) { mutableStateOf(ShareFont.DEFAULT) }
    var colours by remember(request) { mutableStateOf(ShareColours.CREAM_RED) }
    var aspect by remember(request) { mutableStateOf(ShareAspect.PORTRAIT) }
    var tier by remember(request) { mutableStateOf(1080) }
    var fps by remember(request) { mutableStateOf(30) }
    var quality by remember(request) { mutableStateOf(2) }
    var textScale by remember(request) { mutableFloatStateOf(1f) }
    var showTranslation by remember(request) { mutableStateOf(true) }
    var content by remember(request) { mutableStateOf(ShareContent.LYRICS_TRANSLATION) }
    var reveal by remember(request) { mutableStateOf(ShareReveal.WORD_BY_WORD) }; var lyricsOffsetMs by remember(request) { mutableStateOf(AppSettings.lyricsOffsetMs.value.coerceIn(-2000, 2000)) }; var songSpeed by remember(request) { mutableStateOf(1f) }; var pitchSemitones by remember(request) { mutableStateOf(0) }; var coverImage by remember(request) { mutableStateOf<Uri?>(null) }
    var visibleLines by remember(request) { mutableStateOf(3) }
    var translationScale by remember(request) { mutableFloatStateOf(1f) }
    var animSpeed by remember(request) { mutableFloatStateOf(1f) }
    var introSeconds by remember(request) { mutableStateOf(0) }
    var introType by remember(request) { mutableStateOf(ShareIntro.STAR_ZOOM) }
    var shareAnimation by remember(request) { mutableStateOf(ShareAnimation.NONE) }
    var fadeSeconds by remember(request) { mutableStateOf(0) }
    val savedPreset by AppSettings.lyricsSharePreset.collectAsStateWithLifecycle()
    var uploadedVideo by remember(request) { mutableStateOf<Uri?>(null) }
    var backgroundImage by remember(request) { mutableStateOf<Uri?>(null) }
    val savedName by AppSettings.lyricsShareName.collectAsStateWithLifecycle()
    var customName by remember(request) { mutableStateOf(savedName) }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) uploadedVideo = uri
    }
    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }; backgroundImage = uri; pattern = SharePattern.OWN_IMAGE } }; val coverPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) { runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }; coverImage = uri } }
    val styleOptions = ShareStyleOptions(
        style = style, pattern = pattern, font = shareFont, colours = colours,
        aspect = aspect, customName = customName, showLogo = showLogo,
        uploadedVideo = uploadedVideo, backgroundImage = backgroundImage, coverImage = coverImage, lyricsOffsetMs = lyricsOffsetMs, songSpeed = songSpeed, pitchSemitones = pitchSemitones,
        textScale = textScale, showTranslation = showTranslation, content = content, reveal = reveal, lyricsOffsetMs = lyricsOffsetMs, visibleLines = visibleLines,
        translationScale = translationScale, animSpeed = animSpeed,
        introSeconds = introSeconds.coerceIn(0, 10), introType = introType, animation = shareAnimation,
    )
    // Video — the song, the words sweeping with it, on the gradient or a
    // Canvas — or Image: the still card, every line lit white. Image has no
    // background choice; the clip only exists in motion.
    var asVideo by remember(request) { mutableStateOf(true) }
    val clip = background.source?.takeIf { asVideo && style == ShareStyle.CLASSIC }?.let(clips::get)?.let { found ->
        // A story is 9:16: the 3:4 rendition crops to it with less thrown away.
        if (story) found.copy(url = found.portraitUrl ?: found.url) else found
    }
    // Synced lines carry where they are sung: the share becomes a video of
    // that stretch of the song, each line lighting up as the vocal reaches it.
    val timeline = remember(request, introSeconds) {
        shareTimeline(request.lines, introSeconds.coerceIn(0, 10) * 1000L)
    }
    // Nothing would move in a video with no vocal to follow and no clip.
    val videoPossible = timeline != null || clips.isNotEmpty()
    val isVideo = asVideo && (clip != null || timeline != null)
    // Saving runs from the tap until the file is in the gallery: the export,
    // then the copy. "Saved!" only once both are done.
    var saving by remember(request) { mutableStateOf(false) }

    // The card laid out once and drawable at any moment of the song: the
    // preview runs it on the song's own clock, so what is shared is what was
    // seen. [image] is the still card, for the frame's shape and for a PNG.
    var painter by remember(request) { mutableStateOf<SharePainter?>(null) }
    LaunchedEffect(request, story, showLogo, background, asVideo, styleOptions) {
        image = null
        painter = null
        failed = false
        saved = false
        runCatching {
            val paint: SharePainter = if (style == ShareStyle.CLASSIC) {
                decorateSharePainter(
                    lyricsCardPainter(
                        context, request.copy(lines = shareContentLines(request.lines, content)),
                        story, showLogo, transparent = clip != null,
                        creditName = customName.trim().ifBlank { "ShamsChord" },
                        oneLinePerCard = styleOptions.oneLinePerCard,
                        reveal = reveal, lyricsOffsetMs = lyricsOffsetMs,
                    ),
                    styleOptions,
                    request.lines.firstOrNull { !it.isGap }?.startMs,
                    title = request.song.title, artist = request.song.artist,
                )
            } else {
                shareStylePainter(context, request, styleOptions)
            }
            image = withContext(Dispatchers.Default) { paint.render(null) }
            painter = paint
        }.onFailure { failed = true }
    }

    // One export per look, reused by Save and Share alike.
    var exporting by remember(request) { mutableStateOf(false) }
    var exportProgress by remember(request) { mutableStateOf<Int?>(null) }
    var exported by remember(request) { mutableStateOf<Pair<Any, File>?>(null) }
    suspend fun videoFile(): File? {
        val look = listOf(clip, story, showLogo, styleOptions, tier, fps, quality, fadeSeconds)
        exported?.takeIf { it.first == look && it.second.exists() && it.second.length() > 0 }?.let { return it.second }
        exporting = true
        exportProgress = 0
        return try {
            // The export lays its own background — the clip, or the backdrop —
            // so the card it is handed is always the bare one.
            val overlay: SharePainter = if (style == ShareStyle.CLASSIC) {
                decorateSharePainter(
                    lyricsCardPainter(
                        context, request.copy(lines = shareContentLines(request.lines, content)),
                        story, showLogo, transparent = true,
                        creditName = customName.trim().ifBlank { "ShamsChord" },
                        oneLinePerCard = styleOptions.oneLinePerCard,
                        reveal = reveal, lyricsOffsetMs = lyricsOffsetMs,
                    ),
                    styleOptions,
                    request.lines.firstOrNull { !it.isGap }?.startMs,
                    title = request.song.title, artist = request.song.artist,
                )
            } else {
                shareStylePainter(context, request, styleOptions)
            }
            exportLyricsVideo(
                context, request, clip, overlay, portrait = story,
                tier = tier, fps = fps, quality = quality,
                preRollMs = introSeconds.coerceIn(0, 10) * 1000L,
                fadeMs = fadeSeconds * 1000L, songSpeed = songSpeed, pitchSemitones = pitchSemitones,
            ) { progress ->
                exportProgress = progress
            }?.also { exported = look to it }
        } finally {
            exporting = false
            exportProgress = null
        }
    }

    PlayerDrawer(
        hazeState = hazeState,
        title = stringResource(R.string.lyrics_share_title),
        onDismiss = onDismiss,
        modifier = modifier,
        titleGap = 2.dp,
        // Tall enough that Save and Share are on screen without a scroll.
        maxHeight = (LocalConfiguration.current.screenHeightDp * DRAWER_SCREEN_SHARE).dp,
    ) {
        // No verticalScroll here: PlayerDrawer's own column already scrolls,
        // and a scrollable inside it is measured with infinite height (crash).
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.lyrics_share_description),
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.7f),
                textAlign = TextAlign.Start,
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
            )

            SegmentedControl(
                options = listOf(
                    stringResource(R.string.lyrics_share_video),
                    stringResource(R.string.lyrics_share_image),
                ),
                selectedIndex = if (asVideo && videoPossible) 0 else 1,
                onSelect = {
                    haptics.play(Haptic.Tap)
                    asVideo = it == 0
                },
                disabled = if (videoPossible) emptySet() else setOf(0),
            )

            if (asVideo && videoPossible) {
                // Apple and Spotify are always shown, greyed out when the song
                // has none; the other providers' clip only when there is one.
                val choices = ShareBackground.entries.filter {
                    it != ShareBackground.OTHER || CanvasSource.OTHER in clips
                }
                SegmentedControl(
                    options = choices.map { stringResource(it.label) },
                    selectedIndex = choices.indexOf(background).coerceAtLeast(0),
                    onSelect = { background = choices[it] },
                    disabled = choices.withIndex()
                        .filter { (_, choice) -> choice.source != null && choice.source !in clips }
                        .mapTo(HashSet()) { it.index },
                )
            }

            // Style: the classic card (Gradient/Apple/Spotify above) plus the
            // newer layouts. Classic keeps every control it always had.
            ChipRow(
                labels = listOf(
                    stringResource(R.string.lyrics_share_style_classic),
                    stringResource(R.string.lyrics_share_style_landscape),
                    stringResource(R.string.lyrics_share_style_kinetic),
                    stringResource(R.string.lyrics_share_style_mv_window),
                    stringResource(R.string.lyrics_share_style_full_card),
                    stringResource(R.string.lyrics_share_style_retro),
                    stringResource(R.string.lyrics_share_style_landscape_minimal),
                    stringResource(R.string.lyrics_share_style_notebook),
                    stringResource(R.string.lyrics_share_style_mono_flash),
                stringResource(R.string.lyrics_share_style_word_flip),
                ),
                selected = style.ordinal,
                onSelect = {
                    style = ShareStyle.entries[it]
                    if (style == ShareStyle.KINETIC) aspect = ShareAspect.SQUARE
                    haptics.play(Haptic.Tap)
                },
            )
            ChipRow(
                labels = listOf(
                    stringResource(R.string.lyrics_share_content_both),
                    stringResource(R.string.lyrics_share_content_lyrics),
                    stringResource(R.string.lyrics_share_content_translation),
                ),
                selected = content.ordinal,
                onSelect = { content = ShareContent.entries[it]; haptics.play(Haptic.Tap) },
        )
        ChipRow(
            labels = listOf("3 lines", "5 lines", "7 lines"),
                selected = listOf(3, 5, 7).indexOf(visibleLines),
                onSelect = { visibleLines = listOf(3, 5, 7)[it]; haptics.play(Haptic.Tap) },
            )
            ChipRow(
                labels = listOf("Word by word", "Full line"),
            selected = reveal.ordinal,
            onSelect = { reveal = ShareReveal.entries[it]; haptics.play(Haptic.Tap) },
        )
            Text(
                text = when { lyricsOffsetMs > 0 -> "Lyrics offset +${lyricsOffsetMs}ms later"; lyricsOffsetMs < 0 -> "Lyrics offset ${lyricsOffsetMs}ms earlier"; else -> "Lyrics offset 0ms" }, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.fillMaxWidth().padding(start = 4.dp), ); Slider(value = lyricsOffsetMs.toFloat(), onValueChange = { lyricsOffsetMs = (it / 100f).toInt() * 100 }, valueRange = -2000f..2000f, steps = 39, modifier = Modifier.fillMaxWidth()); Text(text = "Song speed", style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.fillMaxWidth().padding(start = 4.dp)); ChipRow(labels = listOf("0.5x", "0.75x", "0.9x", "1x", "1.1x", "1.25x"), selected = listOf(0.5f, 0.75f, 0.9f, 1f, 1.1f, 1.25f).indexOf(songSpeed), onSelect = { songSpeed = listOf(0.5f, 0.75f, 0.9f, 1f, 1.1f, 1.25f)[it]; haptics.play(Haptic.Tap) }); Text(text = when { pitchSemitones > 0 -> "Pitch +$pitchSemitones semitones"; pitchSemitones < 0 -> "Pitch $pitchSemitones semitones"; else -> "Pitch 0 semitones" }, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.fillMaxWidth().padding(start = 4.dp)); Slider(value = pitchSemitones.toFloat(), onValueChange = { pitchSemitones = it.toInt() }, valueRange = -6f..6f, steps = 11, modifier = Modifier.fillMaxWidth()); Text(text = stringResource(R.string.lyrics_share_intro),
                style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
            )
            Slider(value = lyricsOffsetMs.toFloat(), onValueChange = { lyricsOffsetMs = (it / 100f).toInt() * 100 }, valueRange = -2000f..2000f, steps = 39, modifier = Modifier.fillMaxWidth()); Text(text = "Song speed", style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.fillMaxWidth().padding(start = 4.dp)); ChipRow(labels = listOf("0.5x", "0.75x", "0.9x", "1x", "1.1x", "1.25x"), selected = listOf(0.5f, 0.75f, 0.9f, 1f, 1.1f, 1.25f).indexOf(songSpeed), onSelect = { songSpeed = listOf(0.5f, 0.75f, 0.9f, 1f, 1.1f, 1.25f)[it]; haptics.play(Haptic.Tap) }); Text(text = when { pitchSemitones > 0 -> "Pitch +" + pitchSemitones + " semitones"; pitchSemitones < 0 -> "Pitch " + pitchSemitones + " semitones"; else -> "Pitch 0 semitones" }, style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.fillMaxWidth().padding(start = 4.dp)); Slider(value = pitchSemitones.toFloat(), onValueChange = { pitchSemitones = it.toInt() }, valueRange = -6f..6f, steps = 11, modifier = Modifier.fillMaxWidth()); Text(text = stringResource(R.string.lyrics_share_intro), style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f), modifier = Modifier.fillMaxWidth().padding(start = 4.dp)); ChipRow(labels = listOf("Off") + (1..10).map { "${it}s" },
                selected = introSeconds.coerceIn(0, 10),
                onSelect = { introSeconds = it; haptics.play(Haptic.Tap) },
            )
            if (introSeconds > 0) {
                ChipRow(
                    labels = listOf(
                        "Star zoom", "Circle zoom", "Multi-star zoom", "Rose bloom", "Orb rise", "Window moon", "Birds fly-in",
                        "Petals burst", "Vinyl spin-in", "Aurora sweep", "Hearts float-up",
                        "Title card",
                    ),
                    selected = introType.ordinal,
                    onSelect = { introType = ShareIntro.entries[it]; haptics.play(Haptic.Tap) },
                )
            }
            Text(
                text = stringResource(R.string.lyrics_share_animation),
                style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
            )
            ChipRow(
                labels = listOf(
                    "Off", "Night birds", "Glass orb", "White rose", "Pink sky",
                    "Pink roses", "Window moon", "Rain window", "Falling petals",
                    "Snow", "Fireflies", "Ocean waves", "Aurora", "Floating hearts",
                    "Butterflies", "Shooting stars", "Vinyl",
                ),
                selected = shareAnimation.ordinal,
                onSelect = { shareAnimation = ShareAnimation.entries[it]; haptics.play(Haptic.Tap) },
            )
            if (style != ShareStyle.CLASSIC) {
                ChipRow(
                    labels = listOf("Topo Blue", "Topo Black", "Topo Red", "Topo Green", "Wavy",
                        "Blurred art", "Purple", "Sunset", "Teal", "Mono", "My image"),
                    selected = pattern.ordinal,
                    onSelect = { pattern = SharePattern.entries[it] },
                )
                ChipRow(
                    labels = listOf(
                        stringResource(R.string.lyrics_share_font_default), "Serif", "Sans",
                        stringResource(R.string.lyrics_share_font_handwritten),
                        "Bold Serif", "Extra Bold", "Rounded", "Condensed", "Mono", "Pixel",
                    ),
                    selected = shareFont.ordinal,
                    onSelect = { shareFont = ShareFont.entries[it] },
                )
                ChipRow(
                    labels = listOf(
                        "Cream/Red", "White/Black", "Black/Gold", "Navy", "Green", "Pink",
                        "Maroon", "Sage", "Lavender", "Peach", "Teal/Sand", "Charcoal/Gold",
                        "Rose", "Sky", "Butter", "Mint", "Coral", "Indigo", "Olive", "Berry",
                    ),
                    selected = colours.ordinal,
                    onSelect = { colours = ShareColours.entries[it] },
                )
                if (style != ShareStyle.LANDSCAPE && style != ShareStyle.LANDSCAPE_MINIMAL) {
                    ChipRow(
                        labels = listOf("9:16", "1:1"),
                        selected = if (aspect == ShareAspect.SQUARE) 1 else 0,
                        onSelect = { aspect = if (it == 1) ShareAspect.SQUARE else ShareAspect.PORTRAIT },
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    ShareAction(
                        label = stringResource(
                            if (uploadedVideo == null) R.string.lyrics_share_upload_video
                            else R.string.lyrics_share_change_video,
                        ),
                        icon = Icons.Rounded.Image, accent = false, enabled = true,
                        plainFill = PlainFill, modifier = Modifier.weight(1f),
                        onClick = { videoPicker.launch("video/*") },
                    )
                    ShareAction(
                        label = stringResource(R.string.lyrics_share_background_image),
                        icon = Icons.Rounded.Image, accent = false, enabled = true,
                        plainFill = PlainFill, modifier = Modifier.weight(1f),
                        onClick = { imagePicker.launch(arrayOf("image/*")) },
                    )
                }
                if (style == ShareStyle.LANDSCAPE || style == ShareStyle.LANDSCAPE_MINIMAL) Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) { ShareAction(label = "Background photo (full frame)", icon = Icons.Rounded.Image, accent = false, enabled = true, plainFill = PlainFill, modifier = Modifier.weight(1f), onClick = { imagePicker.launch(arrayOf("image/*")) }); ShareAction(label = "Album cover photo (left cover)", icon = Icons.Rounded.Image, accent = false, enabled = true, plainFill = PlainFill, modifier = Modifier.weight(1f), onClick = { coverPicker.launch(arrayOf("image/*")) }) }; OptionSlider(stringResource(R.string.lyrics_share_text_size), textScale, 0.7f..1.4f) { textScale = it }
                Row(
                    modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
                        .background(PlainFill)
                        .toggleable(value = showTranslation, role = Role.Switch, onValueChange = { showTranslation = it })
                        .padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.lyrics_share_translation),
                        style = MaterialTheme.typography.bodyLarge, color = Color.White,
                        modifier = Modifier.weight(1f),
                    )
                    IosSwitch(checked = showTranslation, onCheckedChange = null)
                }
                if (showTranslation && content != ShareContent.LYRICS_ONLY) {
                    OptionSlider(
                        stringResource(R.string.lyrics_share_translation_size),
                        translationScale, 0.7f..1.5f,
                    ) { translationScale = it }
                }
                OptionSlider(stringResource(R.string.lyrics_share_anim_speed), animSpeed, 0.5f..2f) { animSpeed = it }
                Text(
                    text = stringResource(R.string.lyrics_share_audio_fade),
                    style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = 0.7f),
                    modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
                )
                ChipRow(
                    labels = listOf("Off", "1s", "2s", "3s"),
                    selected = fadeSeconds.coerceIn(0, 3),
                    onSelect = { fadeSeconds = it },
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    ShareAction(
                        label = stringResource(R.string.lyrics_share_preset_save),
                        icon = Icons.Rounded.Download, accent = false, enabled = true,
                        plainFill = PlainFill, modifier = Modifier.weight(1f),
                        onClick = {
                            AppSettings.setLyricsSharePreset(
                                listOf(
                                    style.name, pattern.name, shareFont.name, colours.name, aspect.name,
                                    textScale, showTranslation, translationScale, animSpeed,
                                    introSeconds, fadeSeconds, tier, fps, quality, content.name, shareAnimation.name, introType.name, visibleLines, reveal.name, Uri.encode(backgroundImage?.toString().orEmpty()), Uri.encode(coverImage?.toString().orEmpty()), lyricsOffsetMs, songSpeed, pitchSemitones,
                                ).joinToString("|"),
                            )
                            haptics.play(Haptic.Tap)
                        },
                    )
                    ShareAction(
                        label = stringResource(R.string.lyrics_share_preset_apply),
                        icon = Icons.Rounded.Image, accent = false, enabled = savedPreset.isNotBlank(),
                        plainFill = PlainFill, modifier = Modifier.weight(1f),
                        onClick = {
                            val parts = savedPreset.split("|")
                            runCatching {
                                style = ShareStyle.valueOf(parts[0])
                                pattern = SharePattern.valueOf(parts[1])
                                shareFont = ShareFont.valueOf(parts[2])
                                colours = ShareColours.valueOf(parts[3])
                                aspect = ShareAspect.valueOf(parts[4])
                                textScale = parts[5].toFloat()
                                showTranslation = parts[6].toBoolean()
                                translationScale = parts[7].toFloat()
                                animSpeed = parts[8].toFloat()
                                introSeconds = parts[9].toInt().coerceIn(0, 10)
                                fadeSeconds = parts[10].toInt()
                                tier = parts[11].toInt(); fps = parts[12].toInt(); quality = parts[13].toInt()
                                parts.getOrNull(14)?.let { content = ShareContent.valueOf(it) }
                                parts.getOrNull(15)?.let { shareAnimation = ShareAnimation.valueOf(it) }
                                parts.getOrNull(16)?.let { introType = ShareIntro.valueOf(it) }
                                    parts.getOrNull(17)?.let { visibleLines = it.toInt().coerceIn(3, 7) }
                                    parts.getOrNull(18)?.let { reveal = ShareReveal.valueOf(it) }; parts.getOrNull(19)?.takeIf { it.isNotEmpty() }?.let { backgroundImage = Uri.parse(Uri.decode(it)); pattern = SharePattern.OWN_IMAGE }; parts.getOrNull(20)?.takeIf { it.isNotEmpty() }?.let { coverImage = Uri.parse(Uri.decode(it)) }; parts.getOrNull(21)?.let { lyricsOffsetMs = it.toInt().coerceIn(-2000, 2000) }; parts.getOrNull(22)?.let { songSpeed = it.toFloat() }; parts.getOrNull(23)?.let { pitchSemitones = it.toInt().coerceIn(-6, 6) }
                            }
                            haptics.play(Haptic.Tap)
                        },
                    )
                }
            }

            val bitmap = image
            // The card is only as tall as its lines, so the frame follows it:
            // a strip comes out wide, a full verse narrow. Sized off the
            // screen's height so the whole drawer, actions and all, fits.
            val ratio = bitmap?.let { it.width.toFloat() / it.height } ?: (9f / 16f)
            val previewH = (LocalConfiguration.current.screenHeightDp * PREVIEW_SCREEN_SHARE).dp
            val preview = Modifier
                .fillMaxWidth(0.92f)
                .wrapContentWidth()
                .height(previewH)
                .aspectRatio(ratio, matchHeightConstraintsFirst = true)
                .clip(RoundedCornerShape(18.dp))
            if (bitmap == null) {
                Box(
                    modifier = preview
                        .background(Color.White.copy(alpha = 0.06f)),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(26.dp),
                        strokeWidth = 2.5.dp,
                        color = Color.White.copy(alpha = 0.75f),
                    )
                }
            } else if (clip != null) {
                // The clip live under the card, blurred and dimmed the way the
                // export draws it.
                Box(modifier = preview, contentAlignment = Alignment.Center) {
                    CanvasArtworkPlayer(
                        canvas = clip,
                        isPlaying = true,
                        modifier = Modifier.matchParentSize().blur(PREVIEW_BLUR),
                    )
                    // As dark as the export's: about the player's own backdrop.
                    Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = CLIP_SCRIM)))
                    CardPreview(painter, bitmap, timeline.takeIf { isVideo }, songSpeed, Modifier.matchParentSize())
                    if (exporting) ExportSpinner(exportProgress)
                }
            } else {
                Box(modifier = preview, contentAlignment = Alignment.Center) {
                    CardPreview(painter, bitmap, timeline.takeIf { isVideo }, songSpeed, Modifier.matchParentSize())
                    if (exporting) ExportSpinner(exportProgress)
                }
            }

            // A pick longer than one card turns through several in the
            // video; the preview already plays that turn. Say how many, so
            // the first card alone doesn't read as lines having been lost.
            // (Image mode saves this first card.)
            val pageCount = remember(request, styleOptions.oneLinePerCard) {
                paginateShareLines(request.lines, if (styleOptions.oneLinePerCard) 1 else SHARE_CARD_MAX_LINES).size
            }
            if (pageCount > 1) {
                Text(
                    text = stringResource(R.string.lyrics_share_pages, pageCount),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.7f),
                    textAlign = TextAlign.Center,
                )
            }

            // Opens as a story; this switches between the two shapes.
            ShareAction(
                label = stringResource(if (story) R.string.lyrics_share_story_revert else R.string.lyrics_share_story),
                icon = if (story) Icons.Rounded.Image else ImageVector.vectorResource(R.drawable.ic_instagram),
                accent = false,
                enabled = image != null,
                plainFill = PlainFill,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    haptics.play(Haptic.Tap)
                    story = !story
                },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(PlainFill)
                    .toggleable(
                        value = showLogo,
                        role = Role.Switch,
                        onValueChange = {
                            haptics.play(Haptic.Tap)
                            AppSettings.setLyricsCardLogo(it)
                        },
                    )
                    .padding(start = 18.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.lyrics_share_show_logo),
                    style = MaterialTheme.typography.bodyLarge,
                    color = Color.White,
                    modifier = Modifier.weight(1f),
                )
                // The row is the toggle; the switch only shows its state.
                IosSwitch(checked = showLogo, onCheckedChange = null)
            }

            OutlinedTextField(
                value = customName,
                onValueChange = {
                    customName = it
                    AppSettings.setLyricsShareName(it)
                },
                label = { Text(stringResource(R.string.lyrics_share_custom_name)) },
                placeholder = { Text("ShamsChord") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            if (isVideo) {
                ChipRow(
                    labels = listOf("720p", "1080p", "1440p"),
                    selected = listOf(720, 1080, 1440).indexOf(tier).coerceAtLeast(0),
                    onSelect = { tier = listOf(720, 1080, 1440)[it] },
                )
                ChipRow(
                    labels = listOf("30 fps", "60 fps"),
                    selected = if (fps == 60) 1 else 0,
                    onSelect = { fps = if (it == 1) 60 else 30 },
                )
                ChipRow(
                    labels = listOf(
                        stringResource(R.string.lyrics_share_quality_standard),
                        stringResource(R.string.lyrics_share_quality_high),
                        stringResource(R.string.lyrics_share_quality_max),
                    ),
                    selected = quality,
                    onSelect = { quality = it },
                )
            }

            if (failed) {
                Text(
                    text = stringResource(if (isVideo) R.string.couldnt_save_video else R.string.couldnt_draw_picture),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ShareAction(
                    label = stringResource(R.string.save),
                    icon = Icons.Rounded.Download,
                    accent = false,
                    enabled = image != null && !exporting && !saving,
                    plainFill = PlainFill,
                    modifier = Modifier.weight(1f),
                    // Once the file is in the gallery the button says so
                    // itself — a check and "Saved!" — so the line under the
                    // card does not have to. Until then it says it's working.
                    saved = saved,
                    savedLabel = stringResource(R.string.saved_bang),
                    busy = saving,
                    busyLabel = if (exportProgress != null && exportProgress!! > 0) {
                        stringResource(R.string.save)
                    } else {
                        stringResource(R.string.lyrics_share_saving)
                    },
                    progress = if (saving) exportProgress else null,
                    onClick = {
                        val drawn = image
                        if (drawn != null) {
                            haptics.play(Haptic.Tap)
                            saved = false; failed = false
                            saving = true
                            scope.launch {
                                val done = try {
                                    if (isVideo) {
                                        val video = videoFile()
                                        video != null && saveVideoToGallery(context, video, request.song.title)
                                    } else {
                                        saveToGallery(context, drawn, request.song.title, LYRICS_FILE_PREFIX)
                                    }
                                } finally {
                                    saving = false
                                }
                                if (!done) failed = true
                                saved = done
                            }
                        }
                    },
                )
                ShareAction(
                    label = stringResource(R.string.share),
                    icon = Icons.Rounded.IosShare,
                    accent = true,
                    enabled = image != null && !exporting && !saving,
                    modifier = Modifier.weight(1f),
                    busy = exporting && !saving,
                    busyLabel = if (exportProgress != null && exportProgress!! > 0) {
                        stringResource(R.string.share)
                    } else {
                        stringResource(R.string.lyrics_share_saving)
                    },
                    progress = if (exporting && !saving) exportProgress else null,
                    onClick = {
                        val drawn = image
                        if (drawn != null) {
                            haptics.play(Haptic.Tap)
                            scope.launch {
                                val send = if (isVideo) {
                                    videoFile()?.let { shareVideoIntent(context, it) }
                                } else {
                                    cacheForSharing(context, drawn, LYRICS_FILE_NAME)?.let(::sendIntent)
                                }
                                if (send == null) {
                                    failed = true
                                    saved = false
                                } else {
                                    context.startActivity(
                                        Intent.createChooser(send, context.getString(R.string.share_your_lyrics)),
                                    )
                                }
                            }
                        }
                    },
                )
            }
        }
    }
}

/**
 * Two names, deliberately not the Replay's.
 *
 * The cache name so a replay share and a lyrics share cannot overwrite each
 * other while the receiving app is still reading the first, and the gallery
 * prefix so a saved card in the pictures folder says which feature produced it.
 */
private const val LYRICS_FILE_NAME = "lyrics.png"

/**
 * What the card sits on: the player's gradient, or one of the song's animated
 * covers — which turns Save and Share into a video.
 */
private enum class ShareBackground(@param:StringRes val label: Int, val source: CanvasSource?) {
    GRADIENT(R.string.lyrics_share_gradient, null),
    APPLE(R.string.lyrics_share_apple_canvas, CanvasSource.APPLE),
    SPOTIFY(R.string.lyrics_share_spotify_canvas, CanvasSource.SPOTIFY),

    /** The player's clip when it came from Tidal or the community index: offered only then. */
    OTHER(R.string.lyrics_share_canvas, CanvasSource.OTHER),
}

/** Over the preview while the video is being made. */
@Composable
private fun ExportSpinner(progress: Int? = null) {
    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(Color.Black.copy(alpha = 0.55f)),
        contentAlignment = Alignment.Center,
    ) {
        if (progress != null && progress > 0) {
            CircularProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.size(36.dp),
                strokeWidth = 3.dp,
                color = Color.White,
            )
            Text(
                text = "$progress%",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = Color.White,
            )
        } else {
            CircularProgressIndicator(
                modifier = Modifier.size(26.dp),
                strokeWidth = 2.5.dp,
                color = Color.White.copy(alpha = 0.85f),
            )
        }
    }
}

/**
 * The card as the video will play it: [painter] drawn every frame at the
 * moment of the song the loop has reached — the syllable sweep, the lifts and
 * the held words, as in the player. The still [card] when there's no vocal to
 * follow, or until the painter is ready.
 */
@Composable
private fun CardPreview(
    painter: SharePainter?,
    card: Bitmap,
    timeline: ShareTimeline?, songSpeed: Float = 1f,
    modifier: Modifier,
) {
    val description = stringResource(R.string.your_lyrics_card)
    if (painter == null || timeline == null) {
        Image(bitmap = card.asImageBitmap(), contentDescription = description, modifier = modifier)
        return
    }
    var playing by remember(painter, timeline) { mutableStateOf(true) }
    var positionMs by remember(painter, timeline) { mutableLongStateOf(0L) }
    val lengthMs = (timeline.durationMs + PREVIEW_REST_MS).coerceAtLeast(1L)
    LaunchedEffect(painter, timeline, playing, songSpeed) {
        if (!playing) return@LaunchedEffect
        var last = withFrameNanos { it }
        var lastDraw = 0L
        while (true) {
            withFrameNanos { now ->
                // Preview capped at ~30fps (lag fix); export untouched.
                if (now - lastDraw >= 33_000_000L) {
                    positionMs = (positionMs + ((now - last) / 1_000_000L * songSpeed).toLong()) % lengthMs
                    lastDraw = now
                }
                last = now
            }
        }
    }
    val previewBitmap = remember(painter) {
        Bitmap.createBitmap(painter.width, painter.height, Bitmap.Config.ARGB_8888)
    }
    Column(modifier) {
        Canvas(
            Modifier.fillMaxWidth().weight(1f).semantics { contentDescription = description },
        ) {
            val at = timeline.trackMsAt(positionMs * 1000L)
            painter.render(at, previewBitmap)
            drawImage(
                image = previewBitmap.asImageBitmap(),
                dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()),
                filterQuality = FilterQuality.Medium,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = { playing = !playing }) {
                Icon(
                    imageVector = if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                    contentDescription = if (playing) "Pause preview" else "Play preview",
                    tint = Color.White,
                )
            }
            Slider(
                value = positionMs.toFloat() / lengthMs,
                onValueChange = { positionMs = (it * lengthMs).toLong() },
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun OptionSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.7f),
        )
        Slider(value = value, onValueChange = onChange, valueRange = range)
    }
}

/** How much of the screen the drawer may take: enough for every control. */
private const val DRAWER_SCREEN_SHARE = 0.92f

/** The preview's height, as a share of the screen's. */
private const val PREVIEW_SCREEN_SHARE = 0.3f

/** A beat on the finished verse before the preview loops back to the start. */
private const val PREVIEW_REST_MS = 1_200L

/** The black over the Canvas clip in the preview: the export's 60% dim. */
private const val CLIP_SCRIM = 0.4f

/** About the blur the export draws, at the preview's size. */
private val PREVIEW_BLUR = 10.dp

/** One fill for the sheet's plain controls: the story button, Save and the logo row. */
private val PlainFill = Color.White.copy(alpha = 0.10f)
private const val LYRICS_FILE_PREFIX = "bitchord-lyrics"


/** A horizontally scrolling row of option chips, for the style controls. */
@Composable
private fun ChipRow(labels: List<String>, selected: Int, onSelect: (Int) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        labels.forEachIndexed { index, label ->
            val isSelected = index == selected
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (isSelected) Color.White else Color.White.copy(alpha = 0.10f))
                    .toggleable(value = isSelected, role = Role.RadioButton) { onSelect(index) }
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                    color = if (isSelected) Color.Black else Color.White,
                )
            }
        }
    }
}
