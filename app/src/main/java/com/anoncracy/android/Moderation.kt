package com.anoncracy.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val queues =
    mapOf(
        "Reports" to "queue",
        "New posts" to "new",
        "Edited" to "edited",
        "Removed" to "removals",
        "Restrictions" to "restrictions",
        "Team log" to "team-log",
    )

private fun JSONObject.hasMaturePreview() = isMature() || optJSONObject("preview")?.isMature() == true

@Composable
private fun JSONObject.heading(tab: String): String {
    if (hasMaturePreview() && LocalSensitiveChoice.current == SensitiveChoice.Hide) return "NSFW preview hidden"
    val preview = optJSONObject("preview")
    return preview
        ?.string("title")
        .orEmpty()
        .ifBlank { preview?.string("post_title").orEmpty() }
        .ifBlank {
            when (tab) {
                "Reports" -> "Reported " + string("target_type")
                "Removed" -> "Removed content"
                "Restrictions" ->
                    string("kind") + " · " + optJSONObject("user")?.string("user_name").orEmpty()
                "Team log" -> string("action").replace('_', ' ')
                else -> "Content"
            }
        }
}

@Composable
internal fun Moderation(api: PublicReader) {
    var revision by remember { mutableIntStateOf(0) }
    var allowed by remember { mutableStateOf<List<JSONObject>?>(null) }
    var issue by remember { mutableStateOf("") }
    var community by rememberSaveable { mutableIntStateOf(0) }
    var tab by rememberSaveable { mutableStateOf("Reports") }
    val view = LocalView.current
    DisposableEffect(view) {
        val listener =
            android.view.ViewTreeObserver.OnWindowFocusChangeListener { focused ->
                if (focused) revision++
            }
        view.viewTreeObserver.addOnWindowFocusChangeListener(listener)
        onDispose {
            if (view.viewTreeObserver.isAlive)
                view.viewTreeObserver.removeOnWindowFocusChangeListener(listener)
        }
    }
    LaunchedEffect(revision) {
        try {
            val choices = api.call("me/moderating", arrayResponse = true).items()
            allowed = choices
            if (choices.none { it.optInt("community_id") == community })
                community = choices.firstOrNull()?.optInt("community_id") ?: 0
            issue = ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            allowed = emptyList()
            issue = "Couldn’t verify moderator access"
        }
    }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Text("Moderation", style = MaterialTheme.typography.headlineSmall)
        val choices = allowed
        if (choices == null) {
            LinearProgressIndicator()
            return@Column
        }
        if (issue.isNotBlank()) {
            TextButton(onClick = { revision++ }) { Text(issue + " · Retry") }
            return@Column
        }
        if (choices.isEmpty()) {
            Text("You don’t moderate any communities.")
            return@Column
        }
        val current =
            choices.firstOrNull { it.optInt("community_id") == community } ?: return@Column
        TabStrip(choices.map { "a/" + it.string("name") }, "a/" + current.string("name")) { label ->
            community = choices.first { label == "a/" + it.string("name") }.getInt("community_id")
        }
        key(community) {
            var detail by remember { mutableStateOf<JSONObject?>(null) }
            var reload by remember { mutableIntStateOf(0) }
            var message by remember { mutableStateOf("") }
            val denied = {
                allowed = null
                revision++
                Unit
            }
            val selected = detail
            if (selected != null) {
                val back = { detail = null }
                BackHandler(onBack = back)
                TextButton(onClick = back) { Text("Back to " + tab.lowercase()) }
                key(selected) {
                    Review(api, community, tab, selected, denied) {
                        message = it
                        detail = null
                        reload++
                    }
                }
            } else {
                TabStrip(queues.keys.toList() + listOf("Settings", "Rules", "Flairs"), tab) {
                    tab = it
                    message = ""
                }
                if (message.isNotBlank()) Text(message)
                key(tab, reload) {
                    when (tab) {
                        "Flairs" -> ManageFlairs(api, community, denied)
                        "Settings" -> CommunityFlags(api, community, denied)
                        "Rules" -> RuleEditor(api, community, denied)
                        else -> Queue(api, community, tab, denied) { detail = it }
                    }
                }
            }
        }
    }
}

@Composable
private fun Queue(
    api: PublicReader,
    id: Int,
    tab: String,
    denied: () -> Unit,
    select: (JSONObject) -> Unit,
) {
    var cursor by remember { mutableStateOf<String?>(null) }
    var next by remember { mutableStateOf<String?>(null) }
    var rows by remember { mutableStateOf(emptyList<JSONObject>()) }
    var attempt by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(cursor, attempt) {
        loading = true
        error = false
        try {
            val query = mutableMapOf("limit" to "30")
            cursor?.let { query["cursor"] = it }
            val page = api.call("communities/$id/mod/" + queues.getValue(tab), query)
            rows =
                (rows + page.items()).distinctBy { row ->
                    val p = row.optJSONObject("preview") ?: row
                    row.string("id")
                        .ifBlank { row.string("removal_id") }
                        .ifBlank { p.string("target_type") + p.string("target_id") }
                }
            next = page.string("next_cursor").takeIf { it.isNotBlank() && it != cursor }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (e is HttpFailure && e.status in listOf(401, 403, 404)) denied() else error = true
        } finally {
            loading = false
        }
    }
    LazyColumn {
        items(rows) { r ->
            Column(Modifier.fillMaxWidth().clickable { select(r) }.padding(vertical = 12.dp)) {
                if (r.hasMaturePreview()) NsfwBadge()
                Text(r.heading(tab), style = MaterialTheme.typography.titleMedium)
                if (tab == "Reports") Text("${r.optInt("report_count")} reports")
                else Text(r.string("reason").ifBlank { r.string("created_at") })
            }
            HorizontalDivider()
        }
        item {
            when {
                loading -> LinearProgressIndicator()
                error -> TextButton(onClick = { attempt++ }) { Text("Retry queue") }
                next != null -> TextButton(onClick = { cursor = next }) { Text("Load more") }
                rows.isEmpty() -> Text("Queue is empty")
            }
        }
    }
}

@Composable
private fun Review(
    api: PublicReader,
    community: Int,
    tab: String,
    row: JSONObject,
    denied: () -> Unit,
    done: (String) -> Unit,
) {
    val preview = row.optJSONObject("preview")
    val target = if (tab == "Reports") row else preview
    var action by remember { mutableStateOf("") }
    var rule by remember { mutableStateOf("") }
    var reason by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf("mute") }
    var days by remember { mutableStateOf("1") }
    val author = preview?.optJSONObject("author")
    var previousInput by rememberSaveable { mutableStateOf("") }
    var incident by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column(Modifier.verticalScroll(rememberScrollState())) {
        Text(row.heading(tab), style = MaterialTheme.typography.titleLarge)
        if (row.hasMaturePreview()) NsfwBadge()
        if (preview?.optBoolean("is_spoiler") == true || preview?.optBoolean("spoiler_by_mod") == true)
            Text("Preview hidden")
        else if (preview != null) SensitiveBody(api, row, row.hasMaturePreview(), preview.string("excerpt")) {
            Text(preview.string("excerpt"))
        }
        val reasons = row.optJSONArray("reasons")
        if (reasons != null) for (i in 0 until reasons.length()) Text(reasons.getString(i))
        listOf("rule", "reason", "kind", "expires_at", "created_at").forEach { field ->
            row.string(field).takeIf { it.isNotBlank() }?.let { Text(it) }
        }
        val choices = buildList {
            if (tab == "Reports") add("Resolve reports")
            if (tab in listOf("New posts", "Edited") && preview != null) add("Approve")
            if (
                preview?.string("state") == "live" &&
                    tab in listOf("Reports", "New posts", "Edited")
            )
                add("Remove content")
            if ((author?.optInt("user_id") ?: 0) > 0) add("Restrict member")
            if (tab == "Removed" && row.optBoolean("can_restore")) add("Restore")
            if (tab == "Restrictions" && row.optBoolean("active")) add("Lift restriction")
        }
        choices.forEach {
            TextButton(
                enabled = !busy,
                onClick = {
                    action = it
                    issue = ""
                },
            ) {
                Text(it)
            }
        }
        if (issue.isNotBlank()) Text(issue)
    }
    if (action.isNotEmpty())
        AlertDialog(
            onDismissRequest = { if (!busy) action = "" },
            title = { Text(action + "?") },
            text = {
                Column {
                    Text(row.heading(tab))
                    if (action == "Restrict member") {
                        Text("u/" + author?.string("user_name").orEmpty())
                        TabStrip(listOf("Mute", "Ban"), kind.replaceFirstChar { it.uppercase() }) {
                            kind = it.lowercase()
                        }
                        OutlinedTextField(
                            days,
                            { days = it.take(2) },
                            label = { Text("Days (1–30)") },
                            enabled = !busy,
                            singleLine = true,
                        )
                    }
                    if (action in listOf("Remove content", "Restrict member"))
                        OutlinedTextField(
                            rule,
                            { rule = it },
                            label = { Text("Rule") },
                            enabled = !busy,
                        )
                    if (
                        action in
                            listOf(
                                "Remove content",
                                "Restrict member",
                                "Restore",
                                "Lift restriction",
                            )
                    )
                        OutlinedTextField(
                            reason,
                            { reason = it },
                            label = { Text("Reason") },
                            enabled = !busy,
                        )
                }
            },
            dismissButton = {
                TextButton(enabled = !busy, onClick = { action = "" }) { Text("Cancel") }
            },
            confirmButton = {
                TextButton(
                    enabled =
                        !busy &&
                            (action != "Restrict member" || days.toIntOrNull() in 1..30) &&
                            (action !in listOf("Remove content", "Restrict member") ||
                                rule.isNotBlank() && reason.isNotBlank()),
                    onClick = {
                        scope.launch {
                            busy = true
                            try {
                                val base = "communities/$community"
                                val body = JSONObject()
                                val signature =
                                    JSONArray(listOf(action, kind, days, rule, reason)).toString()
                                if (signature != previousInput) {
                                    previousInput = signature
                                    incident = UUID.randomUUID().toString()
                                }
                                val route =
                                    when (action) {
                                        "Resolve reports",
                                        "Approve",
                                        "Remove content" -> {
                                            requireNotNull(target)
                                            body
                                                .put("target_id", target.getInt("target_id"))
                                                .put("target_type", target.getString("target_type"))
                                            if (action != "Remove content")
                                                body.put(
                                                    "through_report_id",
                                                    row.getInt("max_report_id"),
                                                )
                                            when (action) {
                                                "Resolve reports" -> {
                                                    body.put(
                                                        "outcome",
                                                        if (
                                                            preview?.string("state") ==
                                                                "removed_by_mods"
                                                        )
                                                            "action_taken"
                                                        else "dismissed",
                                                    )
                                                    "mod/queue/resolve"
                                                }
                                                "Approve" -> "mod/approve"
                                                else -> {
                                                    body
                                                        .put("rule", rule.trim())
                                                        .put("reason", reason.trim())
                                                        .put("incident_id", incident)
                                                        .put("resolve_reports", false)
                                                    "moderation"
                                                }
                                            }
                                        }
                                        "Restrict member" -> {
                                            body
                                                .put(
                                                    "user_id",
                                                    requireNotNull(author).getInt("user_id"),
                                                )
                                                .put("kind", kind)
                                                .put("days", days.toInt())
                                                .put("incident_id", incident)
                                                .put("rule", rule.trim())
                                                .put("reason", reason.trim())
                                            "restrictions"
                                        }
                                        "Restore" -> {
                                            body.put("reason", reason.trim().ifBlank { null })
                                            "mod/removals/" + row.getInt("removal_id") + "/restore"
                                        }
                                        else -> {
                                            body.put("reason", reason.trim().ifBlank { null })
                                            "mod/restrictions/" + row.getInt("id") + "/lift"
                                        }
                                    }
                                val input =
                                    if (action == "Approve")
                                        JSONObject()
                                            .put("targets", JSONArray().put(body))
                                            .put("ignore_reports", false)
                                    else body
                                val result = api.call("$base/$route", body = input)
                                val status =
                                    when (action) {
                                        "Resolve reports" ->
                                            if (result.getInt("resolved") == 0)
                                                "Reports were already reviewed"
                                            else "Reports reviewed"
                                        "Approve" ->
                                            result.items("refused").firstOrNull()?.string("reason")
                                                ?: if (result.optInt("approved") > 0)
                                                    "Content approved"
                                                else "No content changed"
                                        "Restrict member" ->
                                            result.string("message").ifBlank {
                                                "Restriction request recorded"
                                            }
                                        "Restore" -> "Content restored"
                                        "Lift restriction" -> "Restriction lifted"
                                        else ->
                                            result.string("message").ifBlank {
                                                "Removal request recorded"
                                            }
                                    }
                                done(status)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                action = ""
                                if (e is HttpFailure && e.status in listOf(401, 403, 404)) denied()
                                else issue = "Couldn’t complete action"
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text("Confirm")
                }
            },
        )
}

private val flags =
    mapOf(
        "allow_text" to "Text posts",
        "allow_link" to "Links",
        "allow_images" to "Images",
        "allow_gif" to "Animated images",
        "allow_video_links" to "Video links",
        "allow_polls" to "Polls",
        "allow_crossposts_in" to "Incoming crossposts",
        "allow_crossposts_out" to "Outgoing crossposts",
        "require_post_flair" to "Require flair",
        "is_sensitive" to "Mature community",
        "federation_enabled" to "Enable two-way federation",
        "public_post_views" to "Show post views publicly",
    )

@Composable
private fun CommunityFlags(api: PublicReader, id: Int, denied: () -> Unit) {
    ManagedDocument(api, "communities/$id/mod/settings", denied) { doc, save ->
        val current = doc.getJSONObject("settings")
        val changes = remember(doc) { mutableStateMapOf<String, Boolean>() }
        val editable = doc.optBoolean("can_edit")
        Column(Modifier.verticalScroll(rememberScrollState())) {
            val supportsViews by produceState(false, api, id) { value = api.supportsViews() }
            val capable = LocalFederation.current.enabled && doc.optBoolean("federation_available")
            flags.forEach { (key, title) ->
                if (key == "federation_enabled" && !capable) return@forEach
                if (key == "public_post_views" && !supportsViews) return@forEach
                val camel =
                    key.split("_").let {
                        it.first() +
                            it.drop(1).joinToString("") { part ->
                                part.replaceFirstChar { c -> c.uppercase() }
                            }
                    }
                val initial =
                    current.optBoolean(
                        key,
                        current.optBoolean(
                            camel,
                            key !in listOf("is_sensitive", "require_post_flair", "public_post_views", "federation_enabled"),
                        ),
                    )
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(
                        changes[key] ?: initial,
                        { if (it == initial) changes.remove(key) else changes[key] = it },
                        enabled = editable,
                    )
                    Text(title)
                }
                if (key == "federation_enabled") {
                    Text("Other servers can join new public discussions. Only verified Anoncracy accounts can vote. Elections stay local.")
                    RetentionNotice()
                    if (editable && initial && changes[key] != false) FederationSources(api, id)
                }
            }
            TextButton(
                enabled = editable && changes.isNotEmpty() && (capable || "federation_enabled" !in changes),
                onClick = {
                    save(
                        JSONObject(changes.toMap())
                            .put("expected_updated_at", doc.opt("updated_at") ?: JSONObject.NULL)
                    )
                },
            ) {
                Text("Save settings")
            }
        }
    }
}

@Composable
private fun RuleEditor(api: PublicReader, id: Int, denied: () -> Unit) {
    ManagedDocument(api, "communities/$id/rules", denied) { doc, save ->
        var rules by remember(doc) { mutableStateOf(doc.items("rules")) }
        val editable = doc.optBoolean("can_manage")
        Column(Modifier.verticalScroll(rememberScrollState())) {
            rules.forEachIndexed { i, r ->
                key(r.getString("key")) {
                    listOf("title" to "Rule title", "description" to "Description").forEach {
                        (field, label) ->
                        OutlinedTextField(
                            r.string(field),
                            { text ->
                                rules =
                                    rules.mapIndexed { index, old ->
                                        if (index == i) JSONObject(old.toString()).put(field, text)
                                        else old
                                    }
                            },
                            label = { Text(label) },
                            enabled = editable,
                        )
                    }
                    Row {
                        if (i > 0)
                            TextButton(
                                enabled = editable,
                                onClick = {
                                    rules = rules.toMutableList().apply { add(i - 1, removeAt(i)) }
                                },
                            ) {
                                Text("Move up")
                            }
                        TextButton(
                            enabled = editable,
                            onClick = { rules = rules.filterIndexed { index, _ -> index != i } },
                        ) {
                            Text("Remove rule")
                        }
                    }
                }
            }
            TextButton(
                enabled = editable,
                onClick = {
                    rules =
                        rules +
                            JSONObject()
                                .put(
                                    "key",
                                    "rule-" + UUID.randomUUID().toString().replace("-", "").take(25),
                                )
                                .put("title", "")
                                .put("description", "")
                },
            ) {
                Text("Add rule")
            }
            TextButton(
                enabled =
                    editable &&
                        rules != doc.items("rules") &&
                        rules.all { it.string("title").isNotBlank() },
                onClick = {
                    save(
                        JSONObject()
                            .put("expected_revision", doc.getInt("revision"))
                            .put("rules", JSONArray(rules))
                    )
                },
            ) {
                Text("Save rules")
            }
        }
    }
}

@Composable
private fun ManagedDocument(
    api: PublicReader,
    path: String,
    denied: () -> Unit,
    editor: @Composable (JSONObject, (JSONObject) -> Unit) -> Unit,
) {
    var data by remember { mutableStateOf<JSONObject?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    fun failure(e: Exception) {
        if (e is HttpFailure && e.status in listOf(401, 403, 404)) denied()
        else
            error =
                if (e is HttpFailure && e.status == 409)
                    "Changed by another moderator. Reload before editing."
                else "Request failed"
    }
    LaunchedEffect(attempt) {
        try {
            data = api.call(path)
            error = ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failure(e)
        }
    }
    if (error.isNotEmpty()) {
        Text(error)
        TextButton(
            onClick = {
                data = null
                error = ""
                attempt++
            }
        ) {
            Text("Reload")
        }
    }
    if (busy || data == null && error.isEmpty()) LinearProgressIndicator()
    if (!busy && error.isEmpty())
        data?.let { current ->
            editor(current) { patch ->
                if (!busy) {
                    busy = true
                    scope.launch {
                        try {
                            data = api.call(path, body = patch, method = "PUT")
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failure(e)
                        } finally {
                            busy = false
                        }
                    }
                }
            }
        }
}
