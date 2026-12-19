package com.anoncracy.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

private fun JSONObject.title() =
    string("subject")
        .ifBlank { optJSONObject("other")?.string("display_name").orEmpty() }
        .ifBlank { optJSONObject("other")?.string("user_name").orEmpty() }
        .ifBlank { optJSONObject("community")?.string("name").orEmpty() }
        .ifBlank { "Conversation" }

private val noticeCategories = mapOf(
    "All notifications" to null, "Unread" to null, "Replies" to "reply", "Upvotes" to "upvote",
    "Mentions" to "mention", "Moderation" to "moderation", "Elections" to "elections", "Support" to "support",
)

@Composable
internal fun MemberInbox(api: PublicReader, member: Member, openPost: (Int) -> Unit, openComment: (CommentContext) -> Unit) {
    var tab by rememberSaveable { mutableStateOf("Messages") }
    var privacy by rememberSaveable { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    if (privacy) MessagePrivacy(api) { privacy = false }
    var folder by rememberSaveable { mutableStateOf("Inbox") }
    var selected by rememberSaveable { mutableIntStateOf(0) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    val back = {
        selected = 0
        creating = false
        revision++
        Unit
    }
    if (selected != 0 || creating) {
        BackHandler(onBack = back)
        if (creating)
            ComposeMessage(
                api,
                member,
                {
                    creating = false
                    selected = it
                },
                back,
            )
        else key(selected) { Conversation(api, member, selected, back) }
        return
    }
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf("") }
    var opening by remember { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf("All notifications") }
    var choosingFilter by remember { mutableStateOf(false) }
    val category = noticeCategories[filter]
    val noticeQuery = buildMap {
        put("unread", (filter == "Unread").toString())
        if (category != null) put("category", category)
    }
    var latest by remember(filter, revision) { mutableIntStateOf(0) }
    Row {
        Text(
            "Inbox",
            Modifier.weight(1f).padding(start = 16.dp),
            style = MaterialTheme.typography.headlineSmall,
        )
        if (tab == "Notifications") Box {
            TextButton(onClick = { choosingFilter = true }) { Text(filter) }
            DropdownMenu(expanded = choosingFilter, onDismissRequest = { choosingFilter = false }) {
                for (label in noticeCategories.keys) DropdownMenuItem(text = { Text(label) }, onClick = {
                    filter = label
                    error = ""
                    choosingFilter = false
                })
            }
        }
        if (tab == "Messages") TextButton(onClick = { creating = true }) { Text("New message") }
        Box {
            TextButton(onClick = { options = true }) { Text("Options") }
            DropdownMenu(expanded = options, onDismissRequest = { options = false }) {
                if (tab == "Notifications") DropdownMenuItem(
                    text = { Text("Mark all as read") },
                    enabled = latest > 0 && !opening,
                    onClick = {
                        options = false
                        opening = true
                        scope.launch {
                            try {
                                val head = api.call("inbox", noticeQuery + ("limit" to "1")).items().firstOrNull()
                                val data = JSONObject().put("up_to_id", maxOf(latest, head?.optInt("id") ?: 0))
                                if (category != null) data.put("categories", org.json.JSONArray().put(category))
                                api.call("inbox/read-all", body = data)
                                error = ""
                                revision++
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                error = "Couldn’t mark notifications read."
                            } finally {
                                opening = false
                            }
                        }
                    },
                )
                DropdownMenuItem(
                    text = { Text("Refresh") },
                    onClick = {
                        options = false
                        revision++
                    },
                )
                DropdownMenuItem(
                    text = { Text("Message privacy") },
                    onClick = {
                        options = false
                        privacy = true
                    },
                )
            }
        }
    }
    TabStrip(listOf("Messages", "Notifications"), tab) { tab = it }
    if (error.isNotEmpty()) Text(error)
    if (tab == "Messages")
        TabStrip(listOf("Inbox", "Requests", "Archived", "Ignored"), folder) { folder = it }
    key(revision) {
        if (tab == "Messages")
            Pages(
                api,
                "conversations",
                mapOf("folder" to folder.lowercase(), "limit" to "30"),
                "No messages",
            ) {
                Column(
                    Modifier.fillMaxWidth().clickable { selected = it.getInt("id") }.padding(16.dp)
                ) {
                    Text(it.title(), style = MaterialTheme.typography.titleMedium)
                    Text(it.optJSONObject("last")?.string("preview").orEmpty(), maxLines = 2)
                    if (it.optBoolean("unread"))
                        Text("Unread", style = MaterialTheme.typography.labelSmall)
                }
            }
        else
            Pages(api, "inbox", noticeQuery + ("limit" to "30"),
                if (filter == "Unread") "No unread notifications" else "No notifications",
                onPage = { page ->
                    latest = maxOf(latest, page.items().maxOfOrNull { it.optInt("id") } ?: 0)
                },
            ) { notice ->
                var read by remember(notice) { mutableStateOf(!notice.isNull("read_at")) }
                val context = notice.optJSONObject("context")
                Column(
                    Modifier.fillMaxWidth()
                        .clickable(enabled = !opening) {
                            opening = true
                            scope.launch {
                                try {
                                    val link = DiscussionDestination.fromPath(notice.string("path"))
                                    val post = link?.post ?: context?.optJSONObject("subject")?.optInt("post_id")?.takeIf { it > 0 }
                                    val target = link?.comment?.let { api.commentContext(post, it, member) }
                                    if (!read) {
                                        api.call(
                                            "inbox/" + notice.getInt("id") + "/read",
                                            body = JSONObject(),
                                        )
                                        read = true
                                    }
                                    error = ""
                                    if (target != null) openComment(target)
                                    else if (link?.post != null) openPost(link.post)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    error = "Couldn’t open this notification. Tap it to retry."
                                } finally {
                                    opening = false
                                }
                            }
                        }
                        .padding(16.dp)
                ) {
                    Text(notice.string("title"), style = MaterialTheme.typography.titleMedium)
                    context
                        ?.string("excerpt")
                        ?.takeIf { it.isNotBlank() }
                        ?.let { Text(it, maxLines = 3) }
                    if (!read) Text("Unread", style = MaterialTheme.typography.labelSmall)
                }
            }
    }
}

@Composable
internal fun ComposeMessage(
    api: PublicReader,
    member: Member,
    open: (Int) -> Unit,
    back: () -> Unit,
    recipient: String? = null,
) {
    val key = "new-dm-" + member.id + (recipient?.let { "-" + it.lowercase() } ?: "")
    var draft by remember(key) { mutableStateOf(JSONObject(api.vault.get(key) ?: "{}")) }
    val name = recipient ?: draft.string("to_user_name")
    val body = draft.string("body")
    fun edit(field: String, value: String) {
        draft =
            JSONObject(draft.toString())
                .put(field, value)
                .put("client_key", UUID.randomUUID().toString())
        api.vault.put(key, draft.toString())
    }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(Modifier.padding(16.dp)) {
        Text("New message", style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            name,
            { edit("to_user_name", it) },
            enabled = !busy,
            readOnly = recipient != null,
            label = { Text("Recipient username") },
            singleLine = true,
        )
        OutlinedTextField(body, { edit("body", it) }, enabled = !busy, label = { Text("Message") })
        if (failed) Text("Couldn’t start conversation")
        Row {
            TextButton(onClick = back, enabled = !busy) { Text("Cancel") }
            TextButton(
                enabled = !busy && name.isNotBlank() && body.isNotBlank(),
                onClick = {
                    scope.launch {
                        busy = true
                        try {
                            val result =
                                api.call(
                                    "conversations",
                                    body =
                                        JSONObject()
                                            .put("to_user_name", name.trim())
                                            .put("body", body)
                                            .put("client_key", draft.getString("client_key")),
                                )
                            api.vault.put(key, null)
                            open(result.getJSONObject("conversation").getInt("id"))
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failed = true
                        } finally {
                            busy = false
                        }
                    }
                },
            ) {
                Text("Send")
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun Conversation(api: PublicReader, member: Member, id: Int, back: () -> Unit) {
    val path = "conversations/$id"
    val draftKey = "dm-" + member.id + "-" + id
    var draft by remember { mutableStateOf(JSONObject(api.vault.get(draftKey) ?: "{}")) }
    fun editDraft(body: String, parent: Int?, authorName: String) {
        draft =
            JSONObject().put("body", body).put("client_key", UUID.randomUUID().toString()).apply {
                if (parent != null) {
                    put("reply_to_message_id", parent)
                    put("parent_name", authorName)
                }
            }
        api.vault.put(draftKey, if (body.isEmpty() && parent == null) null else draft.toString())
    }
    var messages by remember { mutableStateOf(emptyList<JSONObject>()) }
    var title by remember { mutableStateOf("Conversation") }
    var canSend by remember { mutableStateOf(false) }
    var reason by remember { mutableStateOf("") }
    var info by remember { mutableStateOf<JSONObject?>(null) }
    var showOptions by remember { mutableStateOf(false) }
    var request by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf("") }
    var lastRead by remember { mutableIntStateOf(0) }
    var attempt by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var jumpTarget by remember { mutableStateOf<Int?>(null) }
    var missingQuote by remember { mutableStateOf(false) }
    LaunchedEffect(jumpTarget) {
        val target = jumpTarget ?: return@LaunchedEffect
        val index = messages.indexOfLast { it.optInt("id") == target }
        if (index >= 0) listState.scrollToItem(messages.lastIndex - index)
        jumpTarget = null
    }
    val loadLock = remember { Mutex() }
    var lastChange by remember { mutableStateOf("") }
    var fetchedThrough by remember { mutableIntStateOf(0) }
    var catchUp by remember { mutableStateOf(false) }
    var pollInterval by remember { mutableLongStateOf(10000L) }
    suspend fun load(older: Boolean = false, target: Int? = null) = loadLock.withLock {
        val polling = !older && info != null
        val previousLast = fetchedThrough
        val params = buildMap {
            if (older && messages.isNotEmpty()) {
                put("before_id", messages.first().getInt("id").toString())
                if (target != null) put("from_id", target.toString())
            } else if (polling) {
                put("after_id", previousLast.toString())
                if (lastChange.isNotEmpty()) put("changed_after", lastChange)
            }
        }
        val page = api.call("$path/messages", params)
        val details = page.getJSONObject("conversation")
        info = details
        title = details.title()
        canSend = page.optBoolean("can_send")
        reason = page.string("cannot_send_reason")
        request = details.optBoolean("request_to_me") && details.string("folder") == "requests"
        val received = page.items("messages")
        if (!polling) more = page.optBoolean("has_more")
        if (!older) {
            fetchedThrough = maxOf(previousLast, received.maxOfOrNull { it.getInt("id") } ?: 0)
            catchUp = polling && page.optBoolean("has_more") && received.any { it.optInt("id") > previousLast }
            if (!catchUp) lastChange = page.string("changed_at").ifBlank { lastChange }
            pollInterval = page.optLong("poll_after_ms", 10000L).coerceIn(1000L, 60000L)
        }
        val held = (messages + received).associateBy { it.getInt("id") }
        messages =
            (held.values + page.items("updated").filter { it.getInt("id") in held })
                .associateBy { it.getInt("id") }
                .toSortedMap()
                .values
                .toList()
        val latest = messages.lastOrNull()?.getInt("id") ?: 0
        if (!request && latest > lastRead) {
            api.call("$path/read", body = JSONObject().put("message_id", latest))
            lastRead = latest
        }
    }
    LaunchedEffect(attempt) {
        while (true) {
            if (!busy) {
                try {
                    load()
                    issue = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    issue = "Couldn’t refresh messages"
                    if (e is HttpFailure && e.status in listOf(401, 403, 404, 410)) {
                        messages = emptyList()
                        info = null
                        title = "Conversation"
                        lastChange = ""
                        fetchedThrough = 0
                        catchUp = false
                        more = false
                        lastRead = 0
                        canSend = false
                    }
                    break
                }
            }
            delay(if (catchUp && !busy) 100L else pollInterval)
        }
    }
    fun action(block: suspend () -> Unit) {
        if (!busy)
            scope.launch {
                busy = true
                try {
                    block()
                    issue = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    issue = "Action failed. Try again."
                } finally {
                    busy = false
                }
            }
    }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        Row {
            TextButton(onClick = back) { Text("Messages") }
            Text(
                title,
                Modifier.weight(1f).padding(12.dp),
                style = MaterialTheme.typography.titleMedium,
            )
            info
                ?.takeUnless { request }
                ?.let { details ->
                    val pinned = details.optBoolean("pinned")
                    val muted =
                        runCatching {
                                java.time.Instant.parse(details.string("notifications_muted_until"))
                                    .isAfter(java.time.Instant.now())
                            }
                            .getOrDefault(false)
                    Box {
                        TextButton(enabled = !busy, onClick = { showOptions = true }) {
                            Text("Options")
                        }
                        DropdownMenu(
                            expanded = showOptions,
                            onDismissRequest = { showOptions = false },
                        ) {
                            fun update(endpoint: String, field: String, value: Boolean) {
                                showOptions = false
                                action {
                                    api.call(
                                        "$path/$endpoint",
                                        body = JSONObject().put(field, value),
                                        method = "PUT",
                                    )
                                    load()
                                }
                            }
                            fun perform(endpoint: String) {
                                showOptions = false
                                action {
                                    api.call("$path/$endpoint", body = JSONObject())
                                    back()
                                }
                            }
                            val archived = details.string("folder") == "archived"
                            DropdownMenuItem(
                                text = { Text(if (archived) "Move to inbox" else "Archive") },
                                onClick = { perform(if (archived) "unarchive" else "archive") },
                            )
                            DropdownMenuItem(
                                text = { Text("Mark unread") },
                                onClick = { perform("unread") },
                            )
                            if (details.string("folder") == "inbox")
                                DropdownMenuItem(
                                    text = { Text(if (pinned) "Unpin" else "Pin") },
                                    onClick = { update("pin", "pinned", !pinned) },
                                )
                            DropdownMenuItem(
                                text = { Text(if (muted) "Unmute" else "Mute") },
                                onClick = { update("mute", "always", !muted) },
                            )
                        }
                    }
                }
        }
        if (issue.isNotBlank()) TextButton(onClick = { attempt++ }) { Text(issue) }
        if (request)
            Row {
                listOf("Accept", "Ignore").forEach { label ->
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            action {
                                api.call("$path/" + label.lowercase(), body = JSONObject())
                                if (label == "Accept") load() else back()
                            }
                        },
                    ) {
                        Text(label)
                    }
                }
            }
        if (missingQuote) Text("Earlier message unavailable")
        LazyColumn(Modifier.weight(1f), state = listState, reverseLayout = true) {
            items(messages.asReversed(), key = { it.getInt("id") }) { msg ->
                val author = msg.optJSONObject("author")
                val outgoing = author?.string("kind") == "you"
                val name =
                    if (outgoing) "You"
                    else author?.string("user_name").orEmpty().ifBlank { "Anoncracy" }
                val removed = msg.optBoolean("removed")
                val canReport = !removed && !outgoing && author?.string("kind") == "member"
                val direct = info?.string("kind") == "direct"
                var safety by remember { mutableStateOf("") }
                val filters = LocalFilters.current
                if (canReport && safety == "report") SafetyDialog(
                    "Report message", "Send this message and your explanation to the safety team.",
                    reporting = true, close = { safety = "" },
                ) { reason, _ ->
                    val payload = JSONObject().put("reason_code", "other").put("details", reason)
                    api.call("messages/" + msg.getInt("id") + "/reports", body = payload)
                }
                if (canReport && direct && safety == "block") SafetyDialog(
                    "Block sender", "Block u/$name and ignore this conversation?",
                    close = { safety = "" },
                ) { _, _ ->
                    api.call("$path/block", body = JSONObject())
                    try {
                        filters.refresh()
                    } catch (_: java.io.IOException) {
                        // The block succeeded. Reconcile filters at the next session refresh.
                    }
                    back()
                }
                val canReply = !removed && canSend && info?.string("kind") == "direct"
                val editDeadline =
                    remember(msg) {
                        runCatching { java.time.Instant.parse(msg.string("editable_until")) }
                            .getOrNull()
                    }
                val canEdit =
                    outgoing && !removed && editDeadline?.isAfter(java.time.Instant.now()) == true
                var editing by remember { mutableStateOf(false) }
                var options by remember { mutableStateOf(false) }
                if (editing && !removed)
                    EditDirectMessage(api, msg, { editing = false }) { updated ->
                        messages =
                            messages.map {
                                if (it.optInt("id") == updated.getInt("id")) updated else it
                            }
                        editing = false
                    }
                BoxWithConstraints(
                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                    contentAlignment =
                        if (outgoing) androidx.compose.ui.Alignment.CenterEnd
                        else androidx.compose.ui.Alignment.CenterStart,
                ) {
                    Box {
                        Surface(
                            shape = RoundedCornerShape(16.dp),
                            color =
                                if (outgoing) MaterialTheme.colorScheme.secondaryContainer
                                else MaterialTheme.colorScheme.surfaceVariant,
                            modifier =
                                Modifier.widthIn(
                                        max =
                                            minOf(this@BoxWithConstraints.maxWidth * 0.88f, 480.dp)
                                    )
                                    .then(
                                        if (canReply || canEdit || canReport)
                                            Modifier.combinedClickable(
                                                onClick = {},
                                                onLongClickLabel = "Message actions",
                                                onLongClick = { options = true },
                                            )
                                        else Modifier
                                    ),
                        ) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                                Text(name, style = MaterialTheme.typography.labelMedium)
                                if (!removed)
                                    msg.optJSONObject("reply_to")?.let { reference ->
                                        val target = reference.optInt("id")
                                        val available = !reference.optBoolean("removed") && target > 0
                                        Text(
                                            if (reference.optBoolean("removed"))
                                                "Earlier message removed"
                                            else
                                                reference.string("excerpt").ifBlank {
                                                    "Earlier message"
                                                },
                                            modifier = Modifier.clickable(
                                                enabled = available && !busy,
                                                onClickLabel = "Go to original message",
                                            ) {
                                                action {
                                                    missingQuote = false
                                                    var pages = 0
                                                    while (more && pages < 10 && messages.isNotEmpty() &&
                                                        target < messages.first().getInt("id")) {
                                                        val oldest = messages.first().getInt("id")
                                                        load(older = true, target = target)
                                                        pages++
                                                        if (messages.first().getInt("id") >= oldest) break
                                                    }
                                                    if (messages.any { it.optInt("id") == target })
                                                        jumpTarget = target
                                                    else missingQuote = true
                                                }
                                            },
                                            maxLines = 2,
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                Text(if (removed) "Message removed" else msg.string("body"))
                            }
                        }
                        DropdownMenu(
                            expanded = options && (canReply || canEdit || canReport),
                            onDismissRequest = { options = false },
                        ) {
                            if (canReport) DropdownMenuItem(
                                text = { Text("Report message") },
                                onClick = { options = false; safety = "report" },
                            )
                            if (canReport && direct) DropdownMenuItem(
                                text = { Text("Block sender") },
                                onClick = { options = false; safety = "block" },
                            )
                            if (canEdit)
                                DropdownMenuItem(
                                    text = { Text("Edit") },
                                    enabled = !busy,
                                    onClick = {
                                        options = false
                                        editing = true
                                    },
                                )
                            if (canReply)
                                DropdownMenuItem(
                                    text = { Text("Reply") },
                                    enabled = !busy,
                                    onClick = {
                                        options = false
                                        editDraft(draft.string("body"), msg.getInt("id"), name)
                                    },
                                )
                        }
                    }
                }
            }
            if (more)
                item {
                    TextButton(enabled = !busy, onClick = { action { load(true) } }) {
                        Text("Earlier messages")
                    }
                }
        }
        if (canSend) {
            val parent = draft.optInt("reply_to_message_id").takeIf { it > 0 }
            if (parent != null)
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(
                        "Replying to " + draft.string("parent_name"),
                        Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                    )
                    TextButton(
                        enabled = !busy,
                        onClick = { editDraft(draft.string("body"), null, "") },
                    ) {
                        Text("Cancel reply")
                    }
                }
            OutlinedTextField(
                draft.string("body"),
                { editDraft(it, parent, draft.string("parent_name")) },
                enabled = !busy,
                label = { Text("Message") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 4,
            )
            TextButton(
                enabled = !busy && draft.string("body").isNotBlank(),
                onClick = {
                    action {
                        val sent = api.call(
                            "$path/messages",
                            body = JSONObject(draft.toString()).apply { remove("parent_name") },
                        )
                        val sentId = sent.getInt("id")
                        messages = (messages.filterNot { it.optInt("id") == sentId } + sent)
                            .sortedBy { it.getInt("id") }
                        draft = JSONObject()
                        api.vault.put(draftKey, null)
                        load()
                    }
                },
            ) {
                Text("Send")
            }
        } else if (reason.isNotBlank()) Text(reason)
    }
}

@Composable
private fun EditDirectMessage(
    api: PublicReader,
    message: JSONObject,
    close: () -> Unit,
    saved: (JSONObject) -> Unit,
) {
    val original = remember { message.string("body") }
    var text by remember { mutableStateOf(original) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("Edit message") },
        text = {
            Column {
                OutlinedTextField(
                    text,
                    { text = it },
                    enabled = !busy,
                    label = { Text("Message text") },
                    maxLines = 6,
                )
                if (error.isNotBlank()) Text(error)
            }
        },
        confirmButton = {
            TextButton(
                enabled =
                    !busy &&
                        text.isNotBlank() &&
                        text != original &&
                        text.codePointCount(0, text.length) <= 4000,
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            saved(
                                api.call(
                                    "messages/" + message.getInt("id"),
                                    body = JSONObject().put("body", text),
                                    method = "PATCH",
                                )
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error =
                                if (e is HttpFailure && e.status in listOf(403, 409, 410))
                                    "This message can no longer be edited."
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
