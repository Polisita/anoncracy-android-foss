package com.anoncracy.android

import android.content.SharedPreferences
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal enum class Appearance(val wire: String, val title: String) {
    Black("dark", "Black"), Purple("purple", "Purple"), Light("light", "Light");

    companion object {
        fun from(value: String?) = entries.firstOrNull { it.wire == value } ?: Purple
    }

    fun colors(): ColorScheme {
        val light = this == Light
        val base = if (light) lightColorScheme() else darkColorScheme()
        fun swatch(black: Long, purple: Long, white: Long) = Color(when (this) {
            Black -> black
            Purple -> purple
            Light -> white
        })
        val page = swatch(0xFF000000, 0xFF15131B, 0xFFF6F5F9)
        val card = swatch(0xFF0F0F10, 0xFF1C1A24, 0xFFFFFFFF)
        val muted = swatch(0xFF1D1D20, 0xFF26232F, 0xFFEEECF4)
        val text = swatch(0xFFF4F4F5, 0xFFEBE8F2, 0xFF16141E)
        val secondary = swatch(0xFFB4B4BB, 0xFFABA5BD, 0xFF5D596C)
        val ink = swatch(0xFFB980FF, 0xFFB8A4FF, 0xFF5937C8)
        val selected = swatch(0xFF2D1948, 0xFF2B2445, 0xFFECE6FC)
        return base.copy(
            primary = ink, onPrimary = swatch(0xFF120623, 0xFF1A1033, 0xFFFFFFFF),
            primaryContainer = selected, onPrimaryContainer = ink,
            secondaryContainer = selected, onSecondaryContainer = text,
            surface = page, background = page, onSurface = text, onBackground = text,
            surfaceContainerLowest = page, surfaceContainerLow = card, surfaceContainer = card,
            surfaceContainerHigh = muted, surfaceContainerHighest = muted, surfaceTint = ink,
            surfaceVariant = muted, onSurfaceVariant = secondary,
            outline = secondary, outlineVariant = swatch(0xFF2F2F32, 0xFF2E2A3A, 0xFFE2DFEB),
        )
    }
}

internal class ThemeSelection(private val preferences: SharedPreferences) {
    var current by mutableStateOf(Appearance.from(preferences.getString("theme", null)))
        private set

    fun localPurple(memberId: Int) = preferences.getBoolean("purple.$memberId", false)

    fun choose(memberId: Int, value: Appearance) {
        val key = "purple.$memberId"
        val edit = preferences.edit()
        if (value == Appearance.Purple) edit.putBoolean(key, true) else edit.remove(key)
        edit.putString("theme", value.wire).apply()
        current = value
    }

    fun apply(value: Appearance) {
        current = value
        preferences.edit().putString("theme", value.wire).apply()
    }
}

internal val LocalThemeSelection = staticCompositionLocalOf<ThemeSelection> { error("Missing appearance") }

// Called within the member-keyed reader. Leaving that reader cancels its preference work.
@Composable
internal fun AppearancePicker(api: PublicReader, member: Member?, open: Boolean, dismiss: () -> Unit) {
    val selection = LocalThemeSelection.current
    var edited by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(member?.id) {
        if (member != null) {
            if (selection.localPurple(member.id)) {
                selection.apply(Appearance.Purple)
                return@LaunchedEffect
            }
            try {
                val saved = api.call("me/preferences").optString("theme")
                if (!edited && saved.isNotBlank()) selection.apply(Appearance.from(saved))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Keep the last device choice while offline.
            }
        }
    }
    if (!open) return
    AlertDialog(
        onDismissRequest = { if (!saving) dismiss() },
        title = { Text("Appearance") },
        text = {
            Column(Modifier.selectableGroup()) {
                Appearance.entries.forEach { item ->
                    val chosen = selection.current == item
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 52.dp)
                            .selectable(chosen, enabled = !saving, role = Role.RadioButton) {
                                edited = true
                                failed = false
                                if (member == null) {
                                    selection.apply(item)
                                    dismiss()
                                } else if (item == Appearance.Purple) {
                                    selection.choose(member.id, item)
                                    dismiss()
                                } else {
                                    saving = true
                                    scope.launch {
                                        try {
                                            val result = api.call("me/preferences",
                                                body = JSONObject().put("theme", item.wire), method = "PUT")
                                            selection.choose(member.id, Appearance.from(result.optString("theme", item.wire)))
                                            dismiss()
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            failed = true
                                        } finally { saving = false }
                                    }
                                }
                            },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(chosen, onClick = null)
                        Spacer(Modifier.width(12.dp))
                        Text(item.title)
                    }
                }
                if (saving) LinearProgressIndicator()
                if (failed) Text("Couldn’t save appearance. Try again.", color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = { TextButton(enabled = !saving, onClick = dismiss) { Text("Close") } },
    )
}
