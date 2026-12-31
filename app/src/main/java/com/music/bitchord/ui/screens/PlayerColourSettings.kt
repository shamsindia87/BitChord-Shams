package com.music.bitchord.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.ui.player.PlayerColours

/**
 * Settings > Lyrics > Player colours.
 *
 * Each target is persisted separately. Background AUTO follows the album
 * cover; a picked lyric colour is solid and never changes with the cover.
 */
@Composable
fun PlayerColourSettings() {
    val background by AppSettings.playerBackgroundColour.collectAsState()
    val active by AppSettings.playerActiveLyricsColour.collectAsState()
    val inactive by AppSettings.playerInactiveLyricsColour.collectAsState()
    val progress by AppSettings.playerProgressColour.collectAsState()
    val controls by AppSettings.playerControlsColour.collectAsState()
    val values = mapOf(
        PlayerColours.Target.BACKGROUND to background,
        PlayerColours.Target.ACTIVE_LYRICS to active,
        PlayerColours.Target.INACTIVE_LYRICS to inactive,
        PlayerColours.Target.PROGRESS to progress,
        PlayerColours.Target.CONTROLS to controls,
    )
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Text(
            "Solid colours for the main player and lockscreen. " +
                "Background Auto is a flat solid in the exact dominant album colour; lyric, progress and control colours stay fixed.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        PlayerColours.Target.entries.forEach { target ->
            ColourTargetRow(target, values.getValue(target)) { value ->
                AppSettings.setPlayerColour(target, value)
            }
        }
        TextButton(onClick = {
            PlayerColours.Target.entries.forEach {
                AppSettings.setPlayerColour(it, PlayerColours.AUTO)
            }
        }) { Text("Reset all to Auto") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColourTargetRow(
    target: PlayerColours.Target,
    value: String,
    onValue: (String) -> Unit,
) {
    var hex by remember(target, value) {
        mutableStateOf(if (value == PlayerColours.AUTO) "" else value)
    }
    val hexValid = hex.isBlank() || PlayerColours.isValidHex(hex)
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(22.dp).clip(CircleShape)
                    .background(PlayerColours.parse(value) ?: MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.dp, MaterialTheme.colorScheme.outline, CircleShape)
            )
            Spacer(Modifier.width(10.dp))
            Column {
                Text(target.label, fontWeight = FontWeight.SemiBold)
                Text(
                    if (value == PlayerColours.AUTO) {
                        if (target == PlayerColours.Target.BACKGROUND) "Auto (album cover)" else "Auto"
                    } else value,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AutoSwatch(selected = value == PlayerColours.AUTO) { onValue(PlayerColours.AUTO) }
            PlayerColours.presets.forEach { (name, preset) ->
                Swatch(name, preset, selected = value.equals(preset, ignoreCase = true)) {
                    onValue(preset)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = hex,
                onValueChange = { hex = it.trim() },
                label = { Text("Custom HEX") },
                placeholder = { Text("#RRGGBB") },
                singleLine = true,
                isError = !hexValid,
                supportingText = {
                    if (!hexValid) Text("Enter #RGB, #RRGGBB or #AARRGGBB")
                },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Button(
                enabled = hex.isNotBlank() && hexValid,
                onClick = {
                    val clean = hex.removePrefix("#").uppercase()
                    onValue("#$clean")
                },
            ) { Text("Apply") }
        }
    }
}

@Composable
private fun Swatch(name: String, hex: String, selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(36.dp).clip(CircleShape)
            .background(PlayerColours.parse(hex) ?: Color.Transparent)
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outline,
                shape = CircleShape,
            )
            .clickable(onClick = onClick)
            .semantics { contentDescription = "$name $hex" }
    )
}

@Composable
private fun AutoSwatch(selected: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.height(36.dp).clip(RoundedCornerShape(18.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(
                width = if (selected) 3.dp else 1.dp,
                color = if (selected) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.outline,
                shape = RoundedCornerShape(18.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp)
            .semantics { contentDescription = "Auto" },
        contentAlignment = Alignment.Center,
    ) { Text("Auto", style = MaterialTheme.typography.labelLarge) }
}
