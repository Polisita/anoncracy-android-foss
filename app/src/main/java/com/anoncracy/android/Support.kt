package com.anoncracy.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun Submissions(api: PublicReader, open: (Int) -> Unit) {
    var revision by remember { mutableIntStateOf(0) }
    var cancel by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Row {
        Text(
            "Submissions",
            Modifier.weight(1f).padding(12.dp),
            style = MaterialTheme.typography.titleLarge,
        )
        TextButton(onClick = { revision++ }) { Text("Refresh") }
    }
    if (error.isNotEmpty()) Text(error)
    key(revision) {
        Pages(api, "me/submissions", mapOf("limit" to "30"), "No submissions") { r ->
            Column(Modifier.padding(12.dp)) {
                Text(
                    r.string("title").ifBlank { r.string("kind").replace('_', ' ') },
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(r.string("message").ifBlank { r.string("state") })
                if (r.string("state") == "published" && r.optInt("post_id") > 0)
                    TextButton(onClick = { open(r.getInt("post_id")) }) { Text("Open discussion") }
                if (r.string("state") in listOf("processing", "service_delay", "review_required"))
                    TextButton(onClick = { cancel = r }) { Text("Cancel submission") }
            }
        }
    }
    cancel?.let { r ->
        AlertDialog(
            onDismissRequest = { cancel = null },
            title = { Text("Cancel this submission?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        cancel = null
                        scope.launch {
                            try {
                                api.call(
                                    "me/submissions/" + UUID.fromString(r.getString("id")),
                                    body = JSONObject(),
                                    method = "DELETE",
                                )
                                revision++
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = "Couldn’t cancel submission"
                            }
                        }
                    }
                ) {
                    Text("Cancel submission")
                }
            },
            dismissButton = { TextButton(onClick = { cancel = null }) { Text("Keep submission") } },
        )
    }
}

@Composable
internal fun Support(api: PublicReader, member: Member?) {
    var tab by rememberSaveable {
        mutableStateOf(if (member == null) "Report a problem" else "My requests")
    }
    var request by rememberSaveable { mutableIntStateOf(0) }
    if (request > 0) {
        BackHandler { request = 0 }
        TextButton(onClick = { request = 0 }) { Text("My requests") }
        SupportDetail(api, request)
        return
    }
    Text("Support", Modifier.padding(12.dp), style = MaterialTheme.typography.titleLarge)
    if (member != null)
        TabStrip(
            listOf("My requests", "Report a problem", "Data request", "Account deletion"),
            tab,
        ) {
            tab = it
        }
    if (tab == "My requests") {
        Pages(api, "support/requests", mapOf("limit" to "25"), "No support requests") { r ->
            Column(Modifier.fillMaxWidth().clickable { request = r.getInt("id") }.padding(12.dp)) {
                Text(r.string("subject"))
                Text(r.string("status"))
            }
        }
    } else
        key(tab) {
            var subject by remember { mutableStateOf("") }
            var details by remember { mutableStateOf("") }
            var actual by remember { mutableStateOf("") }
            var password by remember { mutableStateOf("") }
            var confirm by remember { mutableStateOf(false) }
            var status by remember { mutableStateOf("") }
            var received by remember { mutableStateOf(false) }
            var busy by remember { mutableStateOf(false) }
            val scope = rememberCoroutineScope()
            val token = remember(subject, details, actual) { UUID.randomUUID().toString() }
            val problem = tab == "Report a problem"
            val deletion = tab == "Account deletion"
            fun send() {
                scope.launch {
                    busy = true
                    try {
                        val payload = JSONObject().put("request_key", token)
                        val path =
                            when {
                                deletion -> {
                                    payload
                                        .put("password", password)
                                        .put("confirm", true)
                                        .put("details", details.trim())
                                    "support/account-deletion"
                                }
                                else -> {
                                    payload
                                        .put("subject", subject.trim())
                                        .put("steps", details.trim())
                                        .put("actual", actual.trim())
                                    if (member == null) "support/guest"
                                    else {
                                        payload
                                            .put(
                                                "category",
                                                if (problem) "problem" else "data_request",
                                            )
                                            .put("expected", "")
                                            .put("page", "")
                                        "support/requests"
                                    }
                                }
                            }
                        val response = api.call(path, body = payload)
                        password = ""
                        received = true
                        status = "Request received"
                        if (member != null && response.optInt("id") > 0)
                            request = response.getInt("id")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        status = "Request failed. Try again."
                    } finally {
                        busy = false
                    }
                }
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
                if (!received) {
                    if (deletion) {
                        Text(
                            "Ask staff to permanently delete your account and associated contributions. Your account stays open while staff review the request."
                        )
                        OutlinedTextField(
                            password,
                            { password = it.take(128) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            label = { Text("Current password") },
                            enabled = !busy,
                        )
                    } else
                        OutlinedTextField(
                            subject,
                            { subject = it.take(160) },
                            label = { Text("Subject") },
                            enabled = !busy,
                        )
                    OutlinedTextField(
                        details,
                        { details = it.take(if (deletion) 3500 else 4000) },
                        label = { Text(if (problem) "Steps to reproduce" else "Details") },
                        enabled = !busy,
                    )
                    if (problem)
                        OutlinedTextField(
                            actual,
                            { actual = it.take(2000) },
                            label = { Text("What happened") },
                            enabled = !busy,
                        )
                    TextButton(
                        enabled =
                            !busy &&
                                (if (deletion) password.isNotBlank()
                                else
                                    subject.isNotBlank() &&
                                        (!problem || actual.isNotBlank() && details.isNotBlank())),
                        onClick = { if (deletion) confirm = true else send() },
                    ) {
                        Text(if (deletion) "Request permanent deletion" else "Send request")
                    }
                }
                Text(status)
            }
            if (confirm)
                AlertDialog(
                    onDismissRequest = { confirm = false },
                    title = { Text("Send permanent deletion request?") },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                confirm = false
                                send()
                            }
                        ) {
                            Text("Send request")
                        }
                    },
                    dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
                )
        }
}

@Composable
private fun SupportDetail(api: PublicReader, id: Int) {
    val path = "support/requests/$id"
    var version by remember { mutableIntStateOf(0) }
    var text by remember { mutableStateOf("") }
    val token = remember(text) { UUID.randomUUID().toString() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    key(version) {
        DataPage(api, path) { r ->
            Column(Modifier.padding(horizontal = 12.dp)) {
                Text(r.string("subject"), style = MaterialTheme.typography.titleLarge)
                Text(r.string("status"))
                Text(r.string("steps"))
                if (r.string("status") == "open") {
                    OutlinedTextField(
                        text,
                        { text = it.take(4000) },
                        label = { Text("Reply") },
                        enabled = !busy,
                    )
                    TextButton(
                        enabled = !busy && text.isNotBlank(),
                        onClick = {
                            scope.launch {
                                busy = true
                                try {
                                    api.call(
                                        "$path/replies",
                                        body =
                                            JSONObject()
                                                .put("body", text.trim())
                                                .put("expected_version", r.getInt("version"))
                                                .put("request_key", token),
                                    )
                                    text = ""
                                    version++
                                    error = ""
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = "Couldn’t send reply"
                                    if (e is HttpFailure && e.status == 409) version++
                                } finally {
                                    busy = false
                                }
                            }
                        },
                    ) {
                        Text("Send reply")
                    }
                }
                if (error.isNotBlank()) Text(error)
                Pages(api, "$path/replies", mapOf("limit" to "25"), "No replies") {
                    Text(it.string("body"), Modifier.padding(8.dp))
                }
            }
        }
    }
}
