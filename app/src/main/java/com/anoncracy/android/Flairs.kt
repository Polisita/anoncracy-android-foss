package com.anoncracy.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal data class PostingPolicy(
    val id: Int, val settings: JSONObject, val rules: List<JSONObject>, val flairs: List<JSONObject>,
) {
    fun allows(kind: String): Boolean {
        val flag = when (kind) {
            "Text" -> "allow_text"
            "Images" -> "allow_images"
            "Link" -> "allow_link"
            "Poll" -> "allow_polls"
            else -> return false
        }
        return settings.optBoolean(flag, true)
    }
    val requiresFlair get() = settings.optBoolean("require_post_flair")
}

internal suspend fun PublicReader.postingPolicy(name: String): PostingPolicy {
    val id = call("communities/by-name/$name").getInt("community_id")
    val prefix = "communities/$id"
    val settings = call("$prefix/post-rules")
    val rules = call("$prefix/rules").items("rules")
    val flairs = call("$prefix/flairs", mapOf("kind" to "post"), arrayResponse = true).items()
    val moderator = flairs.any { it.optBoolean("mod_only") } &&
        call("me/moderating", arrayResponse = true).items().any { it.optInt("community_id") == id }
    return PostingPolicy(id, settings, rules, flairs.filter { moderator || !it.optBoolean("mod_only") })
}

@Composable
internal fun PostingOptions(policy: PostingPolicy, selected: Int, enabled: Boolean, choose: (String, Int) -> Unit) {
    var dialog by remember(policy.id) { mutableStateOf("") }
    val flairTitle = if (policy.requiresFlair) "Post flair (required)" else "Post flair"
    Row {
        if (policy.flairs.isNotEmpty() || policy.requiresFlair || selected > 0)
            TextButton(enabled = enabled, onClick = { dialog = "flair" }) {
                Text(policy.flairs.find { it.optInt("id") == selected }?.string("text") ?: flairTitle)
            }
        if (policy.rules.isNotEmpty())
            TextButton(onClick = { dialog = "rules" }) { Text("Community rules") }
    }
    if (dialog.isNotEmpty()) AlertDialog(
        onDismissRequest = { dialog = "" },
        title = { Text(if (dialog == "rules") "Community rules" else flairTitle) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (dialog == "rules") for (rule in policy.rules) {
                    Text(rule.string("title"), style = MaterialTheme.typography.titleMedium)
                    Text(rule.string("description"))
                } else {
                    TextButton(onClick = { choose("", 0); dialog = "" }) { Text("No flair") }
                    for (flair in policy.flairs) TextButton(onClick = {
                        choose(flair.string("text"), flair.getInt("id"))
                        dialog = ""
                    }) { Text(flair.string("text")) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { dialog = "" }) { Text("Close") } },
    )
}

@Composable
internal fun ManageFlairs(api: PublicReader, id: Int, denied: () -> Unit) {
    val path = "communities/$id/mod/flairs"
    var kind by remember { mutableStateOf("Post") }
    var revision by remember { mutableIntStateOf(0) }
    var list by remember { mutableStateOf(emptyList<JSONObject>()) }
    var busy by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<JSONObject?>(null) }
    var remove by remember { mutableStateOf<JSONObject?>(null) }
    val scope = rememberCoroutineScope()
    fun fail(e: Exception) {
        if (e is HttpFailure && e.status in listOf(401, 403)) denied()
        else notice = "Request failed"
    }
    LaunchedEffect(revision) {
        busy = true
        try {
            list = api.call(path, arrayResponse = true).items()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(e)
        } finally {
            busy = false
        }
    }
    fun update(block: suspend () -> JSONObject) {
        if (!busy) {
            busy = true
            scope.launch {
                try {
                    val result = block()
                    notice = result.string("message").ifBlank { "Flairs updated" }
                    revision++
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail(e)
                } finally {
                    busy = false
                }
            }
        }
    }
    TabStrip(listOf("Post", "User"), kind) { if (!busy) kind = it }
    TextButton(enabled = !busy, onClick = { selected = JSONObject() }) { Text("Add flair") }
    if (notice.isNotBlank()) Text(notice)
    val rows =
        list.filter { it.string("kind") == kind.lowercase() }.sortedBy { it.optInt("position") }
    LazyColumn {
        items(rows, key = { it.getInt("id") }) { row ->
            val index = rows.indexOf(row)
            Row {
                TextButton(
                    modifier = Modifier.weight(1f),
                    enabled = !busy,
                    onClick = { selected = row },
                ) {
                    Text(row.string("text"))
                }
                if (index > 0)
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            val ids = rows.map { it.getInt("id") }.toMutableList()
                            ids.add(index - 1, ids.removeAt(index))
                            update {
                                api.call(
                                    "$path/order",
                                    body =
                                        JSONObject()
                                            .put("kind", kind.lowercase())
                                            .put("ids", JSONArray(ids)),
                                    method = "PUT",
                                    arrayResponse = true,
                                )
                            }
                        },
                    ) {
                        Text("Move up")
                    }
                TextButton(enabled = !busy, onClick = { remove = row }) { Text("Delete") }
            }
        }
    }
    selected?.let { f ->
        val existing = f.optInt("id")
        var text by remember(f) { mutableStateOf(f.string("text")) }
        var hue by remember(f) { mutableStateOf(f.string("hue")) }
        var modOnly by remember(f) { mutableStateOf(f.optBoolean("mod_only")) }
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(if (existing > 0) "Edit flair" else "Add flair") },
            text = {
                Column {
                    OutlinedTextField(text, { text = it }, label = { Text("Label") })
                    OutlinedTextField(hue, { hue = it.take(3) }, label = { Text("Hue (optional)") })
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Checkbox(modOnly, { modOnly = it })
                        Text("Moderators only")
                    }
                }
            },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(
                    enabled = text.isNotBlank() && (hue.isBlank() || hue.toIntOrNull() in 0..359),
                    onClick = {
                        val body =
                            JSONObject()
                                .put("text", text.trim())
                                .put("mod_only", modOnly)
                                .put("hue", hue.toIntOrNull() ?: JSONObject.NULL)
                        selected = null
                        update {
                            if (existing > 0)
                                api.call("$path/$existing", body = body, method = "PUT")
                            else api.call(path, body = body.put("kind", kind.lowercase()))
                        }
                    },
                ) {
                    Text("Save")
                }
            },
        )
    }
    remove?.let { f ->
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text("Delete " + f.string("text") + "?") },
            text = { Text("Used " + f.optInt("used") + " times") },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Cancel") } },
            confirmButton = {
                TextButton(
                    onClick = {
                        remove = null
                        update {
                            api.call(
                                path + "/" + f.getInt("id"),
                                body = JSONObject(),
                                method = "DELETE",
                            )
                        }
                    }
                ) {
                    Text("Delete")
                }
            },
        )
    }
}
