package com.anoncracy.android

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun Reactions(
    api: PublicReader,
    kind: String,
    id: Int,
    initial: JSONObject?,
    member: Member?,
    login: () -> Unit,
) {
    if (initial == null) return
    var value by remember(initial) { mutableStateOf(initial) }
    var show by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val choices =
        mapOf(
            "love" to "❤️",
            "laugh" to "😂",
            "wow" to "😮",
            "celebrate" to "🎉",
            "insightful" to "💡",
            "thinking" to "🤔",
            "clap" to "👏",
            "high_five" to "🙌",
            "pray" to "🙏",
            "rip" to "🪦",
            "cry" to "😢",
            "skull" to "💀",
        )
    val mine = value?.optJSONArray("mine")
    val selected =
        if (mine == null) emptySet() else (0 until mine.length()).map { mine.getString(it) }.toSet()
    Box {
        TextButton(enabled = !busy, onClick = { if (member == null) login() else show = true }) {
            Text(if (error) "Retry reaction" else "React")
        }
        DropdownMenu(expanded = show, onDismissRequest = { show = false }) {
            choices.forEach { (key, symbol) ->
                DropdownMenuItem(
                    enabled = key in selected || selected.size < 3,
                    text = {
                        Text(
                            symbol +
                                " " +
                                key.replace('_', ' ') +
                                " " +
                                (value?.optJSONObject("counts")?.optInt(key) ?: 0) +
                                (if (key in selected) " ✓" else "")
                        )
                    },
                    onClick = {
                        show = false
                        scope.launch {
                            busy = true
                            try {
                                value =
                                    api.call(
                                        "$kind/$id/reactions/$key",
                                        body = JSONObject().put("active", key !in selected),
                                        method = "PUT",
                                    )
                                error = false
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = true
                            } finally {
                                busy = false
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
internal fun PostPoll(api: PublicReader, post: Post, member: Member?, login: () -> Unit) {
    var poll by remember(post.poll) { mutableStateOf(post.poll) }
    val value = poll ?: return
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    Column {
        value.items("options").forEach { option ->
            val id = option.getInt("id")
            TextButton(
                enabled = !busy && !value.optBoolean("closed"),
                onClick = {
                    if (member == null) login()
                    else
                        scope.launch {
                            busy = true
                            try {
                                poll =
                                    api.call(
                                        "posts/${post.id}/poll/vote",
                                        body = JSONObject().put("option_id", id),
                                    )
                                error = false
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = true
                            } finally {
                                busy = false
                            }
                        }
                },
            ) {
                Text(
                    (if (value.optInt("my_option_id") == id) "✓ " else "") +
                        option.string("text") +
                        if (value.optBoolean("results_visible")) " · " + option.optInt("vote_count")
                        else ""
                )
            }
        }
        if (error) Text("Couldn’t submit poll vote")
    }
}
