package com.music.bitchord.ui.player


import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/**
 * User-chosen solid colours for the lyrics player and lockscreen player.
 *
 * A value of [AUTO] keeps the original artwork-driven look. Any other value
 * is a fixed #RRGGBB (or #AARRGGBB) colour: it never changes with the album
 * cover. Persistence lives in AppSettings, which pushes values in here.
 */
object PlayerColours {
    fun contrastColour(): Color = readableOn(manualBackgroundColour() ?: solidBackground ?: Color.Black)
    const val AUTO = "AUTO"

    enum class Target(val label: String) {
        BACKGROUND("Background"),
        ACTIVE_LYRICS("Active lyrics"),
        INACTIVE_LYRICS("Inactive lyrics"),
        PROGRESS("Progress bar"),
        CONTROLS("Controls / icons"),
    }

    data class Palette(
        val background: String = AUTO,
        val activeLyrics: String = AUTO,
        val inactiveLyrics: String = AUTO,
        val progress: String = AUTO,
        val controls: String = AUTO,
    )

    var palette by mutableStateOf(Palette())
    var solidBackground by mutableStateOf<Color?>(null)

    /** The 16 solid preset colours offered for every target. */
    val presets: List<Pair<String, String>> = listOf(
        "Black" to "#000000",
        "White" to "#FFFFFF",
        "Red" to "#FF0000",
        "Green" to "#00C853",
        "Blue" to "#2979FF",
        "Purple" to "#AA00FF",
        "Orange" to "#FF6D00",
        "Yellow" to "#FFD600",
        "Pink" to "#FF4081",
        "Lavender" to "#B39DDB",
        "Teal" to "#00BFA5",
        "Mint" to "#69F0AE",
        "Navy" to "#1A237E",
        "Maroon" to "#800000",
        "Dark green" to "#1B5E20",
        "Grey" to "#808080",
    )

    fun value(target: Target): String = when (target) {
        Target.BACKGROUND -> palette.background
        Target.ACTIVE_LYRICS -> palette.activeLyrics
        Target.INACTIVE_LYRICS -> palette.inactiveLyrics
        Target.PROGRESS -> palette.progress
        Target.CONTROLS -> palette.controls
    }

    fun update(target: Target, value: String) {
        palette = when (target) {
            Target.BACKGROUND -> palette.copy(background = value)
            Target.ACTIVE_LYRICS -> palette.copy(activeLyrics = value)
            Target.INACTIVE_LYRICS -> palette.copy(inactiveLyrics = value)
            Target.PROGRESS -> palette.copy(progress = value)
            Target.CONTROLS -> palette.copy(controls = value)
        }
    }

    fun setAll(
        background: String,
        activeLyrics: String,
        inactiveLyrics: String,
        progress: String,
        controls: String,
    ) {
        palette = Palette(background, activeLyrics, inactiveLyrics, progress, controls)
    }

    /** True once the user has picked any fixed colour. */
    fun hasCustom(): Boolean = palette != Palette()

    /** Parses AUTO / blank / invalid to null; accepts #RGB, #RRGGBB, #AARRGGBB, with or without #. */
    fun parse(value: String?): Color? {
        val raw = value?.trim()?.removePrefix("#") ?: return null
        if (raw.isEmpty() || raw.equals(AUTO, ignoreCase = true)) return null
        val hex = when (raw.length) {
            3 -> raw.map { "$it$it" }.joinToString("")
            6, 8 -> raw
            else -> return null
        }
        val parsed = hex.toLongOrNull(16) ?: return null
        return if (hex.length == 6) Color(0xFF000000L or parsed) else Color(parsed)
    }

    fun isValidHex(value: String): Boolean = parse(value) != null

    fun manualBackgroundColour(): Color? = parse(palette.background)
    val isAutoBackground: Boolean get() = manualBackgroundColour() == null
    fun backgroundColour(autoDominant: Color? = null): Color =
        manualBackgroundColour() ?: autoDominant ?: solidBackground ?: Color.Black

    fun activeColour(alpha: Float = 1f): Color =
        parse(palette.activeLyrics) ?: contrastColour().copy(alpha = alpha)

    fun hasChosenInactiveLyrics(): Boolean = parse(palette.inactiveLyrics) != null
    fun hasChosenControls(): Boolean = parse(palette.controls) != null
    fun chosenControlsColour(): Color? = parse(palette.controls)
    fun inactiveColour(alpha: Float = 1f): Color =
        parse(palette.inactiveLyrics) ?: contrastColour().copy(alpha = alpha)

    fun progressColour(alpha: Float = 1f): Color =
        parse(palette.progress) ?: contrastColour().copy(alpha = alpha)

    fun controlsColour(alpha: Float = 1f): Color =
        parse(palette.controls) ?: readableOn(solidBackground ?: Color.Black).copy(alpha = alpha)
}


fun readableOn(background: Color): Color {
    fun lin(c: Float): Double {
        val v = c.toDouble()
        return if (v <= 0.03928) v / 12.92
        else Math.pow((v + 0.055) / 1.055, 2.4)
    }
    val lum = 0.2126 * lin(background.red) +
        0.7152 * lin(background.green) + 0.0722 * lin(background.blue)
    return if (lum > 0.179) Color.Black else Color.White
}

fun contrastingCardSurface(background: Color, ink: Color?): Color {
    val surface = readableOn(background)
    if (ink == null) return surface
    return if (readableOn(surface) == readableOn(ink) || ink == surface)
        readableOn(ink) else surface
}
