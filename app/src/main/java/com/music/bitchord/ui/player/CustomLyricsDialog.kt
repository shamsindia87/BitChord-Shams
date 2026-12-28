package com.music.bitchord.ui.player

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.music.bitchord.R
import com.music.bitchord.data.lyrics.CustomLyrics
import com.music.bitchord.data.lyrics.LyricLine
import com.music.bitchord.data.lyrics.toLrc
import com.music.bitchord.data.lyrics.LyricsTranslation
import com.music.bitchord.data.settings.AppSettings

/**
 * The listener's own lyrics and/or translation for this song. LRC timestamps
 * (`[mm:ss.xx]line`) keep everything synced; plain lines map by order.
 * Saving a translation also selects Custom as the translation provider, so
 * the translate button shows it under the original lines.
 */
@Composable
internal fun CustomLyricsEditor(trackId: String, lines: List<LyricLine>, onDismiss: () -> Unit) {
    val existing = remember(trackId) { CustomLyrics.get(trackId) }
    var lyricsInput by remember(trackId) { mutableStateOf(existing?.lyrics.orEmpty()) }
    var translationInput by remember(trackId) { mutableStateOf(existing?.translation.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.custom_lyrics_title)) },
        text = {
            Column {
                Text(stringResource(R.string.custom_lyrics_description))
                // Copy the loaded lyrics as LRC, translate them anywhere,
                // paste back below — the format round-trips through the
                // same parser that reads the custom fields.
                val clipboard = LocalClipboardManager.current
                var copied by remember { mutableStateOf(false) }
                if (lines.isNotEmpty()) {
                    TextButton(onClick = {
                        clipboard.setText(AnnotatedString(lines.toLrc()))
                        copied = true
                    }) {
                        Text(
                            stringResource(
                                if (copied) R.string.lyrics_copied else R.string.copy_lyrics_lrc,
                            ),
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = lyricsInput,
                    onValueChange = { lyricsInput = it },
                    label = { Text(stringResource(R.string.custom_lyrics_label)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp, max = 180.dp),
                )
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(
                    value = translationInput,
                    onValueChange = { translationInput = it },
                    label = { Text(stringResource(R.string.custom_translation_label)) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 90.dp, max = 180.dp),
                )
            }
        },
        confirmButton = {
            TextButton(onClick = {
                CustomLyrics.save(
                    trackId,
                    CustomLyrics.Entry(lyrics = lyricsInput.trim(), translation = translationInput.trim()),
                )
                if (translationInput.isNotBlank()) {
                    AppSettings.setTranslationProvider(LyricsTranslation.Provider.CUSTOM)
                }
                AppSettings.customLyricsVersion.value += 1
                onDismiss()
            }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(onClick = {
                CustomLyrics.clear(trackId)
                AppSettings.customLyricsVersion.value += 1
                onDismiss()
            }) {
                Text(stringResource(R.string.clear))
            }
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.cancel))
            }
        },
    )
}
