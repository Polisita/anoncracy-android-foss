package com.anoncracy.android

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
internal fun CreatePost(
    api: PublicReader,
    member: Member,
    community: String,
    open: (Int) -> Unit,
    back: () -> Unit,
) {
    val key = "new-post-" + member.id
    val context = LocalContext.current
    var draft by remember(key) {
        mutableStateOf(
            JSONObject(api.vault.get(key) ?: "{}").apply {
                if (!has("community")) put("community", community)
            }
        )
    }
    fun edit(field: String, value: Any) {
        draft =
            JSONObject(draft.toString())
                .put(field, value)
                .put("client_key", UUID.randomUUID().toString())
        api.vault.put(key, draft.toString())
    }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf("") }
    var websiteDrafts by remember { mutableStateOf(false) }
    var confirmingDiscard by remember { mutableStateOf(false) }
    val receipt = draft.optJSONObject("receipt")
    fun acceptReceipt(result: JSONObject, refreshed: Boolean = false) {
        val id = UUID.fromString(result.getString("id")).toString()
        require(result.string("kind") == "create_post" && (!refreshed || id == receipt?.string("id"))) {
            "Unrecognized publication response"
        }
        val state = result.getString("state")
        val publishedId = result.optInt("published_id").takeIf { it > 0 }
        if (state in listOf("rejected", "cancelled") && publishedId == null) {
            val restored = JSONObject(draft.toString()).apply {
                remove("receipt")
                put("client_key", UUID.randomUUID().toString())
            }
            api.vault.put(key, restored.toString())
            draft = restored
            issue = result.string("message").ifBlank { "Post $state. Your draft is available to edit." }
        } else if (state == "published" && !refreshed && (publishedId ?: result.optInt("post_id")) > 0) {
            api.vault.put(key, null)
            open(publishedId ?: result.getInt("post_id"))
        } else {
            val updated = JSONObject(draft.toString()).put("receipt", result)
            api.vault.put(key, updated.toString())
            draft = updated
            issue = ""
        }
    }
    val communityName = draft.string("community").trim().removePrefix("a/")
    var policy by remember(communityName) { mutableStateOf<PostingPolicy?>(null) }
    var policyFailed by remember(communityName) { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    LaunchedEffect(communityName, reload, receipt != null) {
        if (receipt == null && communityName.matches(Regex("[a-zA-Z0-9_-]+"))) {
            policyFailed = false
            kotlinx.coroutines.delay(250)
            try {
                policy = api.postingPolicy(communityName)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                policyFailed = true
            }
        }
    }
    val allImages = draft.items("images")
    val kind = draft.string("kind").ifBlank { if (allImages.isEmpty()) "Text" else "Images" }
    val pictures = if (kind == "Images") allImages else emptyList()
    val storedOptions = draft.string("options").lines()
    val pollOptions = if (storedOptions.size == 1) storedOptions + "" else storedOptions
    val days = draft.optInt("days", 3).coerceIn(1, 7)
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty())
                scope.launch {
                    busy = true
                    try {
                        if (allImages.size + uris.size > 20)
                            throw IllegalArgumentException("Choose up to 20 images")
                        val attached = allImages.toMutableList()
                        edit("kind", "Images")
                        for (uri in uris) {
                            val url = api.uploadImage(context, uri)
                            attached.add(JSONObject().put("url", url))
                            edit("images", JSONArray(attached))
                        }
                        issue = ""
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        issue = e.localizedMessage ?: "Image upload failed"
                    } finally {
                        busy = false
                    }
                }
        }
    if (websiteDrafts) WebsiteDrafts(api, draft, { updated ->
        api.vault.put(key, updated.toString())
        draft = updated
    }, { websiteDrafts = false })
    if (confirmingDiscard) {
        AlertDialog(
            onDismissRequest = { confirmingDiscard = false },
            title = { Text("Discard this post draft?") },
            text = { Text("This removes the draft from this device.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmingDiscard = false
                    api.vault.put(key, null)
                    back()
                }) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDiscard = false }) { Text("Keep editing") }
            },
        )
    }
    if (receipt != null) {
        Text(receipt.string("message").ifBlank { "Post submitted" }, Modifier.padding(16.dp))
        val post = receipt.optInt("published_id").takeIf { it > 0 } ?: receipt.optInt("post_id")
        if (post > 0 && receipt.string("state") == "published") TextButton(onClick = {
            api.vault.put(key, null)
            open(post)
        }) { Text("Open published post") }
        if (issue.isNotEmpty()) Text(issue)
        TextButton(enabled = !busy, onClick = {
            scope.launch {
                busy = true
                try {
                    val id = UUID.fromString(receipt.getString("id"))
                    acceptReceipt(api.call("me/submissions/$id"), refreshed = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    issue = "Couldn’t check submission status. Try again."
                } finally {
                    busy = false
                }
            }
        }) { Text("Check status") }
        TextButton(enabled = !busy, onClick = {
            api.vault.put(key, null)
            back()
        }) { Text("Done") }
        return
    }
    Column(
        Modifier.fillMaxSize()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
        ) {
            Text("Create post", style = MaterialTheme.typography.headlineSmall)
            if (draft.has("client_key")) {
                TextButton(enabled = !busy, onClick = { confirmingDiscard = true }) {
                    Text("Discard draft")
                }
            }
        }
        listOf("community" to "Community name", "title" to "Title", "content" to "Post body")
            .forEach { (field, label) ->
                OutlinedTextField(
                    draft.string(field),
                    {
                        edit(
                            field,
                            it.take(
                                when (field) {
                                    "title" -> 255
                                    "community" -> 100
                                    else -> 40000
                                }
                            ),
                        )
                    },
                    enabled = !busy,
                    label = { Text(label) },
                    singleLine = field != "content",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        policy?.let { current ->
            if (current.settings.optBoolean("federation_enabled")) RetentionNotice()
            val selected = if (draft.optInt("flair_community") == current.id) draft.optInt("flair_id") else 0
            PostingOptions(current, selected, !busy) { label, id ->
                edit("flair_id", id)
                edit("flair_label", label)
                edit("flair_community", current.id)
            }
        }
        TextButton(enabled = !busy, onClick = { websiteDrafts = true }) { Text("Website drafts") }
        if (policyFailed) TextButton(onClick = { reload++ }) { Text("Reload community rules") }
        val types = listOf("Text", "Images", "Link", "Poll").filter { it == kind || policy?.allows(it) != false }
        if (!busy) TabStrip(types, kind) { edit("kind", it) }
        if (policy?.allows(kind) == false) Text("This community doesn’t accept this post type.")
        if (kind == "Link")
            OutlinedTextField(
                draft.string("link"),
                { edit("link", it.take(2048)) },
                enabled = !busy,
                label = { Text("Link URL") },
                singleLine = true,
            )
        if (kind == "Poll") {
            pollOptions.forEachIndexed { index, option ->
                OutlinedTextField(
                    option,
                    { text ->
                        val updated = pollOptions.toMutableList()
                        updated[index] = text.replace(Regex("[\r\n]+"), " ")
                        edit("options", updated.joinToString("\n"))
                    },
                    label = { Text("Option ${index + 1}") },
                    enabled = !busy,
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Row {
                if (pollOptions.size < 6) {
                    TextButton(enabled = !busy, onClick = {
                        edit("options", (pollOptions + "").joinToString("\n"))
                    }) { Text("Add option") }
                }
                if (pollOptions.size > 2) {
                    TextButton(enabled = !busy, onClick = {
                        edit("options", pollOptions.dropLast(1).joinToString("\n"))
                    }) { Text("Remove last") }
                }
            }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Open for $days " + if (days == 1) "day" else "days", Modifier.weight(1f))
                TextButton(enabled = !busy && days > 1, onClick = { edit("days", days - 1) }) {
                    Text("Shorter")
                }
                TextButton(enabled = !busy && days < 7, onClick = { edit("days", days + 1) }) {
                    Text("Longer")
                }
            }
        }
        pictures.forEachIndexed { i, img ->
            AsyncImage(
                model = api.imagePreview(img.string("url")),
                imageLoader = api.images,
                contentDescription = img.string("alt_text").ifBlank { "Attachment " + (i + 1) },
                modifier = Modifier.height(90.dp),
            )
            listOf("alt_text" to "Alt text", "caption" to "Caption").forEach { (field, label) ->
                OutlinedTextField(
                    img.string(field),
                    { text ->
                        val copy = JSONArray(JSONArray(pictures).toString())
                        copy
                            .getJSONObject(i)
                            .put(field, text.take(if (field == "alt_text") 500 else 1000))
                        edit("images", copy)
                    },
                    label = { Text(label) },
                    enabled = !busy,
                )
            }
            TextButton(
                enabled = !busy,
                onClick = {
                    edit("images", JSONArray(pictures.filterIndexed { index, _ -> index != i }))
                },
            ) {
                Text("Remove image")
            }
        }
        TextButton(
            enabled = !busy && policy?.allows("Images") != false && allImages.size < 20 && kind in listOf("Text", "Images"),
            onClick = {
                picker.launch(arrayOf("image/jpeg", "image/png", "image/webp", "image/gif"))
            },
        ) {
            Text("Add images")
        }
        listOf("is_spoiler" to "Spoiler", "is_sensitive" to "Sensitive").forEach { (flag, label) ->
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(draft.optBoolean(flag), { edit(flag, it) }, enabled = !busy)
                Text(label)
            }
        }
        if (issue.isNotEmpty()) Text(issue)
        if (busy) LinearProgressIndicator()
        Button(
            enabled =
                !busy &&
                    draft.string("title").isNotBlank() &&
                    draft.string("community").isNotBlank(),
            onClick = {
                scope.launch {
                    busy = true
                    try {
                        val name = draft.string("community").trim().removePrefix("a/")
                        require(name.matches(Regex("[a-zA-Z0-9_-]+"))) { "Enter a community name" }
                        val current = policy
                        val id = current?.id ?: api.call("communities/by-name/$name").getInt("community_id")
                        require(current?.allows(kind) != false) { "This community doesn’t accept this post type." }
                        val flair = draft.optInt("flair_id").takeIf { it > 0 && draft.optInt("flair_community") == id }
                        require(current?.requiresFlair != true || flair != null) { "Choose a post flair for this community." }
                        require(flair == null || current == null || current.flairs.any { it.optInt("id") == flair }) {
                            "That flair is unavailable. Choose another flair or clear your selection."
                        }
                        val input =
                            JSONObject()
                                .put("community_id", id)
                                .put("title", draft.string("title").trim())
                                .put("content", draft.string("content").trim())
                                .put("image_urls", JSONArray(pictures.map { it.getString("url") }))
                                .put("image_descriptions", JSONArray(pictures))
                                .put("is_sensitive", draft.optBoolean("is_sensitive"))
                                .put("is_spoiler", draft.optBoolean("is_spoiler"))
                                .put("client_key", draft.getString("client_key"))
                        if (draft.optInt("website_version") > 0) input.put("saved_draft", JSONObject()
                            .put("id", draft.getString("website_id")).put("version", draft.getInt("website_version")))
                        if (flair != null) input.put("flair_id", flair)
                        if (kind == "Images")
                            require(pictures.isNotEmpty()) { "Add at least one image" }
                        if (kind == "Link") {
                            val link = android.net.Uri.parse(draft.string("link").trim())
                            require(
                                link.scheme in listOf("https", "http") && !link.host.isNullOrBlank()
                            ) {
                                "Enter an HTTP or HTTPS link"
                            }
                            input.put("link_url", link.toString())
                        }
                        if (kind == "Poll") {
                            val options =
                                pollOptions.map {
                                    it.replace(Regex("[\\p{javaWhitespace}\\p{Z}\\u0085]+"), " ").trim()
                                }
                            require(
                                options.size in 2..6 &&
                                    options.all { it.isNotEmpty() && it.codePointCount(0, it.length) <= 120 } &&
                                    options.map { it.lowercase() }.distinct().size == options.size
                            ) {
                                "Use 2 to 6 different poll options of up to 120 characters"
                            }
                            input.put(
                                "poll",
                                JSONObject().put("days", days).put("options", JSONArray(options)),
                            )
                        }
                        val result = api.call("posts", body = input)
                        if (result.has("id") && result.has("state")) {
                            acceptReceipt(result)
                        } else if (result.optInt("post_id") > 0) {
                            api.vault.put(key, null)
                            open(result.getInt("post_id"))
                        } else error("Unrecognized publication response")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        issue = e.localizedMessage ?: "Couldn’t publish post"
                    } finally {
                        busy = false
                    }
                }
            },
        ) {
            Text("Publish post")
        }
    }
}
