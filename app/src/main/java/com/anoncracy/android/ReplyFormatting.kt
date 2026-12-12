package com.anoncracy.android

import androidx.compose.animation.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

private enum class ReplyTool(
    val label: String,
    val prefix: String,
    val fallback: String,
    val suffix: String? = null,
) {
    Bold("Bold", "**", "bold text", "**"),
    Italic("Italic", "*", "italic text", "*"),
    Strike("Strikethrough", "~~", "text", "~~"),
    Heading("Heading", "## ", "Heading"),
    Spoiler("Spoiler", ">!", "spoiler", "!<"),
    Link("Insert link", "", ""),
    Quote("Quote", "> ", "Quote"),
    Bullet("Bulleted list", "- ", "List item"),
    Numbered("Numbered list", "1. ", "List item"),
    Code("Inline code", "`", "code", "`"),
}

private fun TextFieldValue.formatted(tool: ReplyTool): TextFieldValue {
    val start = selection.min
    val end = selection.max
    val content = text.substring(start, end).ifEmpty { tool.fallback }
    val replacement: String
    val selected: TextRange
    if (tool.suffix != null) {
        replacement = tool.prefix + content + tool.suffix
        selected =
            TextRange(start + tool.prefix.length, start + tool.prefix.length + content.length)
    } else {
        val block = buildString {
            if (start > 0 && text[start - 1] != '\n') append('\n')
            val lines = content.split('\n')
            lines.forEachIndexed { index, line ->
                if (index > 0) append('\n')
                if (line.isNotEmpty() || index < lines.lastIndex) {
                    append(
                        if (tool == ReplyTool.Numbered) (index + 1).toString() + ". "
                        else tool.prefix
                    )
                    append(line)
                }
            }
        }
        replacement =
            if (!block.endsWith('\n') && end < text.length && text[end] != '\n') block + "\n"
            else block
        selected =
            if (start == end) TextRange(start + block.length - content.length, start + block.length)
            else TextRange(start + block.length)
    }
    return TextFieldValue(text.replaceRange(start, end, replacement), selected)
}

@Composable
internal fun ReplyFormatting(
    field: TextFieldValue,
    enabled: Boolean,
    edit: (TextFieldValue) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    var link by remember { mutableStateOf<TextFieldValue?>(null) }
    Row {
        TextButton(enabled = enabled, onClick = { open = !open }) { Text(if (open) "×" else "Aa") }
        AnimatedVisibility(
            open,
            enter = fadeIn() + slideInHorizontally { it / 8 },
            exit = fadeOut(),
        ) {
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                ReplyTool.entries.forEach { tool ->
                    TextButton(
                        enabled = enabled && field.composition == null,
                        onClick = {
                            if (tool == ReplyTool.Link) link = field
                            else edit(field.formatted(tool))
                        },
                    ) {
                        Text(tool.label, maxLines = 1)
                    }
                }
            }
        }
    }
    link?.let { original ->
        val start = original.selection.min
        val end = original.selection.max
        var label by remember { mutableStateOf(original.text.substring(start, end)) }
        var address by remember { mutableStateOf("") }
        val url = address.trim().toHttpUrlOrNull()
        AlertDialog(
            onDismissRequest = { link = null },
            title = { Text("Insert link") },
            text = {
                Column {
                    OutlinedTextField(
                        label,
                        { label = it },
                        label = { Text("Link text") },
                        singleLine = true,
                    )
                    OutlinedTextField(
                        address,
                        { address = it },
                        label = { Text("Web address") },
                        singleLine = true,
                    )
                }
            },
            confirmButton = {
                TextButton(
                    enabled = url != null && enabled,
                    onClick = {
                        if (field.text == original.text && url != null) {
                            val destination = url.toString().replace("(", "%28").replace(")", "%29")
                            val caption =
                                label
                                    .trim()
                                    .ifEmpty { url.toString() }
                                    .replace("\\", "\\\\")
                                    .replace("[", "\\[")
                                    .replace("]", "\\]")
                            val markup = "[$caption]($destination)"
                            edit(
                                TextFieldValue(
                                    original.text.replaceRange(start, end, markup),
                                    TextRange(start + markup.length),
                                )
                            )
                        }
                        link = null
                    },
                ) {
                    Text("Insert")
                }
            },
            dismissButton = { TextButton(onClick = { link = null }) { Text("Cancel") } },
        )
    }
}
