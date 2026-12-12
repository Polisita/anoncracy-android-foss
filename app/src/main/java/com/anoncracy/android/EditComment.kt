package com.anoncracy.android

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.*
import androidx.compose.runtime.*
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun EditComment(
    api: PublicReader,
    original: Comment,
    close: () -> Unit,
    reload: () -> Unit,
    saved: (JSONObject) -> Unit,
) {
    var text by remember { mutableStateOf(original.body) }
    var busy by remember { mutableStateOf(false) }
    var conflict by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val key = remember(text) { UUID.randomUUID().toString() }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("Edit comment") },
        text = {
            Column {
                OutlinedTextField(
                    text,
                    { text = it },
                    enabled = !busy,
                    label = { Text("Comment text") },
                    maxLines = 8,
                )
                if (error.isNotEmpty()) Text(error)
            }
        },
        confirmButton = {
            if (conflict) TextButton(onClick = reload) { Text("Reload discussion") }
            else
                TextButton(
                    enabled =
                        !busy &&
                            text != original.body &&
                            text.isNotBlank() &&
                            text.codePointCount(0, text.length) <= 10000,
                    onClick = {
                        busy = true
                        scope.launch {
                            try {
                                val result =
                                    api.call(
                                        "comments/" + original.id,
                                        body =
                                            JSONObject()
                                                .put("content", text)
                                                .put(
                                                    "expected_edited_at",
                                                    original.editedAt ?: JSONObject.NULL,
                                                )
                                                .put("client_key", key),
                                        method = "PATCH",
                                    )
                                check(
                                    result.optInt("comment_id") == original.id ||
                                        result.has("state") && result.has("id")
                                )
                                saved(result)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                conflict = e is HttpFailure && e.status == 409
                                error =
                                    if (conflict)
                                        "This comment changed. Copy any edits you want to keep before reloading."
                                    else "Couldn’t save the edit. Try again."
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text("Save changes")
                }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } },
    )
}
