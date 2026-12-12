package com.anoncracy.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

@Composable
internal fun FoundCommunity(api: PublicReader, member: Member, open: (String) -> Unit) {
    val key = "community-draft-" + member.id
    var draft by remember { mutableStateOf(JSONObject(api.vault.get(key) ?: "{}")) }
    fun edit(field: String, value: Any) {
        draft = JSONObject(draft.toString()).put(field, value)
        api.vault.put(key, draft.toString())
    }
    val name = draft.string("community_name").lowercase().trim()
    val validName = Regex("[a-z0-9][a-z0-9_-]{2,39}").matches(name)
    val rules = draft.items("rules")
    val context = LocalContext.current
    var purpose by rememberSaveable { mutableStateOf("icon") }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null)
                scope.launch {
                    busy = true
                    try {
                        val url = api.uploadImage(context, uri, purpose)
                        edit(if (purpose == "icon") "image_url" else "banner_url", url)
                        issue = ""
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        issue = "Couldn’t upload artwork"
                    } finally {
                        busy = false
                    }
                }
        }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Text("Create community", style = MaterialTheme.typography.titleLarge)
        OutlinedTextField(
            draft.string("community_name"),
            { edit("community_name", it.take(40)) },
            label = { Text("Community name") },
            singleLine = true,
            enabled = !busy,
        )
        OutlinedTextField(
            draft.string("description"),
            { edit("description", it.take(5000)) },
            label = { Text("Description") },
            enabled = !busy,
        )
        Text("Political affiliation")
        TabStrip(
            listOf("None", "Independent", "Left", "Right"),
            draft.string("political_affiliation").replaceFirstChar { it.uppercase() },
        ) {
            if (!busy) edit("political_affiliation", it.lowercase())
        }
        listOf("icon" to "image_url", "banner" to "banner_url").forEach { (type, field) ->
            draft
                .string(field)
                .takeIf { it.isNotBlank() }
                ?.let {
                    AsyncImage(
                        model = api.imagePreview(it),
                        imageLoader = api.images,
                        contentDescription = type,
                        modifier = Modifier.height(80.dp),
                    )
                }
            TextButton(
                enabled = !busy,
                onClick = {
                    purpose = type
                    picker.launch(arrayOf("image/png", "image/jpeg", "image/webp"))
                },
            ) {
                Text("Choose $type")
            }
        }
        if (draft.string("banner_url").isNotEmpty()) {
            Text("Banner focus")
            Slider(
                value = draft.optInt("banner_focus_y", 50).toFloat(),
                onValueChange = { edit("banner_focus_y", it.toInt()) },
                valueRange = 0f..100f,
                enabled = !busy,
            )
        }
        Text("Accent hue")
        Slider(
            value = draft.optInt("accent_hue", 252).toFloat(),
            onValueChange = { edit("accent_hue", it.toInt()) },
            valueRange = 0f..359f,
            enabled = !busy,
        )
        rules.forEachIndexed { i, r ->
            key(r.getString("key")) {
                listOf("title" to "Rule title", "description" to "Rule details").forEach {
                    (field, label) ->
                    OutlinedTextField(
                        r.string(field),
                        { t ->
                            val updated = JSONArray(JSONArray(rules).toString())
                            updated
                                .getJSONObject(i)
                                .put(field, t.take(if (field == "title") 120 else 2000))
                            edit("rules", updated)
                        },
                        label = { Text(label) },
                        enabled = !busy,
                    )
                }
                TextButton(
                    enabled = !busy,
                    onClick = { edit("rules", JSONArray(rules.filterIndexed { n, _ -> n != i })) },
                ) {
                    Text("Remove rule")
                }
            }
        }
        TextButton(
            enabled = !busy && rules.size < 20,
            onClick = {
                edit(
                    "rules",
                    JSONArray(rules)
                        .put(
                            JSONObject()
                                .put(
                                    "key",
                                    "rule-" + UUID.randomUUID().toString().replace("-", "").take(25),
                                )
                        ),
                )
            },
        ) {
            Text("Add rule")
        }
        if (issue.isNotBlank()) Text(issue)
        Button(
            enabled =
                !busy &&
                    validName &&
                    draft.string("political_affiliation").isNotBlank() &&
                    rules.all { it.string("title").isNotBlank() },
            onClick = { confirm = true },
        ) {
            Text("Create community")
        }
    }
    if (confirm)
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Create a/$name?") },
            text = { Text(draft.string("description")) },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirm = false
                        scope.launch {
                            busy = true
                            try {
                                val data =
                                    JSONObject(draft.toString())
                                        .put("community_name", name)
                                        .put("description", draft.string("description"))
                                        .put(
                                            "rules",
                                            JSONArray(
                                                rules.map {
                                                    JSONObject(it.toString())
                                                        .put(
                                                            "description",
                                                            it.string("description"),
                                                        )
                                                }
                                            ),
                                        )
                                val created =
                                    api.call("communities", body = data).getString("community_name")
                                api.vault.put(key, null)
                                open(created)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                issue =
                                    if (e is HttpFailure && e.status == 409)
                                        "Community name unavailable"
                                    else "Couldn’t create community"
                            } finally {
                                busy = false
                            }
                        }
                    }
                ) {
                    Text("Create")
                }
            },
        )
}
