package com.anoncracy.android

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun MessagePrivacy(api: PublicReader, close: () -> Unit) {
    val path = "me/message-settings"
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("Message privacy") },
        text = {
            DataPage(api, path) { initial ->
                var audience by remember { mutableStateOf(initial.getString("who_can_message")) }
                val originalMessages = initial.string("email_messages") == "batched"
                val originalModmail =
                    if (initial.isNull("email_modmail")) originalMessages
                    else initial.string("email_modmail") == "batched"
                var emails by remember { mutableStateOf(originalMessages) }
                var modmail by remember { mutableStateOf(originalModmail) }
                var error by remember { mutableStateOf("") }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text("Who can message you?", style = MaterialTheme.typography.titleMedium)
                    for ((key, label) in
                        mapOf(
                            "everyone" to "Everyone",
                            "established" to "Established accounts",
                            "nobody" to "Nobody",
                        )) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            RadioButton(
                                selected = key == audience,
                                enabled = !busy,
                                onClick = { audience = key },
                            )
                            TextButton(enabled = !busy, onClick = { audience = key }) {
                                Text(label)
                            }
                        }
                    }
                    Text("Email notifications", style = MaterialTheme.typography.titleMedium)
                    for ((label, checked, toggle) in
                        listOf(
                            Triple("Member messages", emails, { emails = !emails }),
                            Triple("Moderator messages", modmail, { modmail = !modmail }),
                        )) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            Checkbox(checked, enabled = !busy, onCheckedChange = { toggle() })
                            TextButton(enabled = !busy, onClick = toggle) { Text(label) }
                        }
                    }
                    if (error.isNotBlank()) Text(error)
                    val changed =
                        audience != initial.string("who_can_message") ||
                            emails != originalMessages ||
                            modmail != originalModmail
                    Button(
                        enabled = changed && !busy,
                        onClick = {
                            busy = true
                            scope.launch {
                                try {
                                    val changes = JSONObject()
                                    if (audience != initial.string("who_can_message"))
                                        changes.put("who_can_message", audience)
                                    if (emails != originalMessages)
                                        changes.put(
                                            "email_messages",
                                            if (emails) "batched" else "off",
                                        )
                                    if (emails != originalMessages || modmail != originalModmail)
                                        changes.put(
                                            "email_modmail",
                                            if (modmail) "batched" else "off",
                                        )
                                    api.call(path, body = changes, method = "PUT")
                                    close()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = "Couldn’t save message settings. Try again."
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    ) {
                        Text("Save settings")
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } },
    )
}
