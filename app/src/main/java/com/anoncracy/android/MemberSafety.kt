package com.anoncracy.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal class MemberFilters(private val api: PublicReader) {
    private var blocked by mutableStateOf(emptySet<Int>())
    private var hidden by mutableStateOf(emptySet<Int>())
    private var revision = 0

    fun blocks(id: Int) = id in blocked
    fun hides(post: Post) = post.id in hidden || blocks(post.authorId)
    fun allowsSearch(kind: String, row: JSONObject) = allowedSearchRow(
        kind, row.optInt("user_id"), row.optInt("author_id"), row.optInt("post_id"),
        ::blocks, hidden::contains,
    )

    suspend fun refresh() {
        val start = revision
        val rows = api.call("me/filters", arrayResponse = true).items()
        if (revision != start) return
        fun ids(kind: String) = rows.filter { it.string("kind") == kind }
            .map { it.getInt("target_id") }.toSet()
        blocked = ids("block")
        hidden = ids("hide")
    }

    suspend fun update(kind: String, id: Int, enable: Boolean) {
        api.call("me/filters/$kind/$id", body = JSONObject(), method = if (enable) "PUT" else "DELETE")
        revision++
        fun changed(ids: Set<Int>) = if (enable) ids + id else ids - id
        if (kind == "block") blocked = changed(blocked) else hidden = changed(hidden)
    }
}

internal val LocalFilters = staticCompositionLocalOf<MemberFilters> { error("Missing reader filters") }

@Composable
internal fun SafetyDialog(
    title: String,
    description: String,
    reporting: Boolean = false,
    close: () -> Unit,
    submit: suspend (String, String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    val requestKey = remember(reason) { UUID.randomUUID().toString() }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(if (sent) "Report sent" else title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (sent) Text("Thank you. The team will review your report.")
                else {
                    Text(description)
                    if (reporting) OutlinedTextField(
                        value = reason,
                        onValueChange = { reason = it.take(2000) },
                        enabled = !busy,
                        label = { Text("What happened?") },
                        maxLines = 5,
                    )
                    if (failed) Text("Couldn’t complete this action. Try again.")
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && (!reporting || reason.isNotBlank()),
                onClick = {
                    if (sent) close()
                    else {
                        busy = true
                        scope.launch {
                            try {
                                submit(reason.trim(), requestKey)
                                if (reporting) sent = true else close()
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                failed = true
                            } finally {
                                busy = false
                            }
                        }
                    }
                },
            ) { Text(if (sent) "Done" else if (reporting) "Send report" else title) }
        },
        dismissButton = {
            if (!sent) TextButton(enabled = !busy, onClick = close) { Text("Cancel") }
        },
    )
}

@Composable
internal fun ProfileSafety(api: PublicReader, id: Int, name: String) {
    val filters = LocalFilters.current
    val blocked = filters.blocks(id)
    val action = if (blocked) "Unblock account" else "Block account"
    var dialog by remember(id) { mutableStateOf("") }
    Row {
        TextButton(onClick = { dialog = "block" }) { Text(action) }
        TextButton(onClick = { dialog = "report" }) { Text("Report account") }
    }
    when (dialog) {
        "block" -> SafetyDialog(
            action,
            if (blocked) "Allow messages and show posts and comments from u/$name again?"
            else "Hide posts and comments from u/$name and block direct messages?",
            close = { dialog = "" },
        ) { _, _ -> filters.update("block", id, !blocked) }
        "report" -> SafetyDialog(
            "Report account", "Send a private report about u/$name to Anoncracy support.",
            reporting = true, close = { dialog = "" },
        ) { reason, requestKey ->
            val payload = JSONObject()
                .put("request_key", requestKey)
                .put("category", "problem")
                .put("subject", "Account report for u/$name")
                .put("steps", "Reported from member profile, user ID $id")
                .put("actual", reason)
            api.call("support/requests", body = payload)
        }
    }
}
