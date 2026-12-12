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
import org.json.JSONArray
import org.json.JSONObject

// The server fills omitted optional fields with null and can reorder JSON object keys.
private fun draftValue(value: Any?): Any? = when (value) {
    is JSONObject -> value.keys().asSequence().filterNot { value.isNull(it) }
        .associateWith { draftValue(value.get(it)) }
    is JSONArray -> (0 until value.length()).map { draftValue(value.get(it)) }
    JSONObject.NULL -> null
    else -> value
}

private fun websitePayload(draft: JSONObject, communityId: Int?): JSONObject {
    val images = draft.items("images")
    val kind = draft.string("kind").ifBlank { if (images.isEmpty()) "Text" else "Images" }
    require(kind != "Poll") { "Poll drafts are saved on this device." }
    return JSONObject()
        .put("kind", if (kind == "Images") "image" else kind.lowercase())
        .put("title", draft.string("title")).put("content", draft.string("content"))
        .put("communityQ", draft.string("community")).put("selectedCommunity", communityId?.toString().orEmpty())
        .put("urls", JSONArray(images.map { it.getString("url") })).put("image_descriptions", JSONArray(images))
        .put("linkUrl", draft.string("link")).put("is_sensitive", draft.optBoolean("is_sensitive"))
        .put("is_spoiler", draft.optBoolean("is_spoiler"))
        .put("flair_id", draft.optInt("flair_id").takeIf { it > 0 && communityId == draft.optInt("flair_community") })
        .put("client_key", draft.string("client_key").ifBlank { null })
}

private suspend fun restoreDraft(api: PublicReader, record: JSONObject): JSONObject {
    val payload = record.getJSONObject("payload")
    val communityId = payload.optInt("selectedCommunity")
    val name = if (communityId > 0) api.call("communities/$communityId").getString("community_name")
        else payload.string("communityQ")
    val urls = payload.optJSONArray("urls") ?: JSONArray()
    val metadata = payload.items("image_descriptions").associateBy { it.string("url") }
    val images = (0 until urls.length()).map { urls.getString(it) }.map { metadata[it] ?: JSONObject().put("url", it) }
    return JSONObject()
        .put("website_id", UUID.fromString(record.getString("id")).toString()).put("website_version", record.getInt("version"))
        .put("title", payload.string("title")).put("content", payload.string("content"))
        .put("community", name).put("images", JSONArray(images)).put("link", payload.string("linkUrl"))
        .put("kind", when (payload.string("kind")) { "image" -> "Images"; "link" -> "Link"; else -> "Text" })
        .put("flair_id", payload.optInt("flair_id")).put("flair_community", communityId)
        .put("is_sensitive", payload.optBoolean("is_sensitive")).put("is_spoiler", payload.optBoolean("is_spoiler"))
        .put("client_key", payload.string("client_key").ifBlank { UUID.randomUUID().toString() })
}

@Composable
internal fun WebsiteDrafts(api: PublicReader, draft: JSONObject, persist: (JSONObject) -> Unit, close: () -> Unit) {
    var rows by remember { mutableStateOf(emptyList<JSONObject>()) }
    var busy by remember { mutableStateOf(true) }
    var issue by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<JSONObject?>(null) }
    val scope = rememberCoroutineScope()
    fun perform(action: suspend () -> Unit) {
        busy = true
        issue = ""
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                issue = if (e is HttpFailure && e.status == 409)
                    "The website draft changed or the draft list is full. Reload the list before continuing."
                else "Couldn’t update website drafts. Your local draft is still available."
            } finally { busy = false }
        }
    }
    fun reload() = perform { rows = api.call("drafts").items() }
    LaunchedEffect(Unit) { reload() }
    fun save(copy: Boolean) = perform {
        val id = if (copy || !draft.has("website_id")) UUID.randomUUID().toString() else draft.getString("website_id")
        val version = if (copy) 0 else draft.optInt("website_version")
        val local = JSONObject(draft.toString()).put("website_id", id).put("website_version", version)
        persist(local)
        val name = draft.string("community").trim().removePrefix("a/")
        val community = if (name.matches(Regex("[A-Za-z0-9_-]+"))) {
            try { api.call("communities/by-name/$name").getInt("community_id") }
            catch (e: HttpFailure) { if (e.status == 404) null else throw e }
        } else null
        val body = JSONObject().put("version", version).put("payload", websitePayload(local, community))
        val saved = try {
            api.call("drafts/$id", body = body, method = "PUT")
        } catch (e: HttpFailure) {
            if (e.status != 409) throw e
            api.call("drafts").items().firstOrNull { record ->
                record.string("id") == id && record.optInt("version") > version &&
                    draftValue(record.optJSONObject("payload")) == draftValue(body.getJSONObject("payload"))
            } ?: throw e
        }
        require(saved.string("id") == id && saved.getInt("version") > version)
        persist(JSONObject(local.toString()).put("website_version", saved.getInt("version")))
        close()
    }
    val row = selected
    if (row != null) {
        AlertDialog(onDismissRequest = { selected = null },
            title = { Text(if (confirmation == "delete") "Delete website draft?" else "Replace the draft on this device?") },
            text = { Text(row.getJSONObject("payload").string("title").ifBlank { "Untitled draft" }) },
            confirmButton = { TextButton(onClick = {
                selected = null
                perform {
                    if (confirmation == "delete") {
                        val id = UUID.fromString(row.getString("id")).toString()
                        api.call("drafts/$id", mapOf("version" to row.getInt("version").toString()), JSONObject(), "DELETE")
                        rows = rows.filter { it.string("id") != id }
                        if (draft.string("website_id") == id) persist(JSONObject(draft.toString()).apply {
                            remove("website_id")
                            remove("website_version")
                        })
                    } else {
                        persist(restoreDraft(api, row))
                        close()
                    }
                }
            }) { Text(if (confirmation == "delete") "Delete" else "Replace") } },
            dismissButton = { TextButton(onClick = { selected = null }) { Text("Cancel") } })
        return
    }
    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("Website drafts") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            if (busy) LinearProgressIndicator()
            if (issue.isNotEmpty()) {
                Text(issue)
                TextButton(enabled = !busy, onClick = { reload() }) { Text("Reload list") }
            }
            if (draft.has("client_key") && draft.string("kind") != "Poll") {
                TextButton(enabled = !busy, onClick = { save(false) }) { Text("Save to website") }
                if (draft.has("website_id"))
                    TextButton(enabled = !busy, onClick = { save(true) }) { Text("Save new copy") }
            }
            if (!busy && rows.isEmpty() && issue.isEmpty()) Text("No website drafts")
            for (entry in rows) Row {
                TextButton(modifier = Modifier.weight(1f), enabled = !busy, onClick = {
                    if (draft.has("client_key")) {
                        confirmation = "restore"
                        selected = entry
                    } else perform { persist(restoreDraft(api, entry)); close() }
                }) { Text(entry.getJSONObject("payload").string("title").ifBlank { "Untitled draft" }) }
                TextButton(enabled = !busy, onClick = { confirmation = "delete"; selected = entry }) { Text("Delete") }
            }
        } },
        confirmButton = { TextButton(enabled = !busy, onClick = close) { Text("Close") } })
}
