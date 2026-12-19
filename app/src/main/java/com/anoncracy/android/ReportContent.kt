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

internal fun Member?.canMarkNSFW(post: Post) =
    this != null && verifiedSession && siteAdmin && post.id > 0 && post.communityId > 0 &&
        post.authorId != id && !post.viewerIsAuthor && !post.deleted && !post.sensitive && !post.markedByModerator

internal val LocalMarkRequest = compositionLocalOf<(Post) -> Unit> { {} }

@Composable
internal fun MarkConfirmation(post: Post, busy: Boolean, close: () -> Unit, submit: () -> Unit) {
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("Mark NSFW?") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("“${post.title}”", style = MaterialTheme.typography.titleMedium)
            Text("This restricts the post to adults and may hide or blur it based on their settings. The author will be notified and the action will appear in the public moderation log.")
        } },
        confirmButton = { TextButton(enabled = !busy, onClick = submit) { Text(if (busy) "Checking…" else "Mark NSFW") } },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Cancel") } }
    )
}

private val categories =
    mapOf(
        "" to "Other",
        "spam" to "Spam",
        "harassment" to "Harassment",
        "hate" to "Hate",
        "threat" to "A threat of violence",
        "self_harm" to "Self-harm",
        "sexual_minors" to "Sexual content involving a minor",
        "illegal" to "Other illegal or dangerous content",
        "undeclared_bot" to "Undeclared bot",
    )

@Composable
internal fun ReportAction(
    api: PublicReader,
    member: Member?,
    post: Post,
    signIn: () -> Unit,
    comment: Comment? = null,
    requestMark: (Post) -> Unit = LocalMarkRequest.current,
) {
    val kind = if (comment == null) "post" else "comment"
    val owns =
        member != null &&
            (if (comment == null) post.viewerIsAuthor || post.authorId == member.id
            else comment.authorId == member.id)
    if (owns) return
    val filters = LocalFilters.current
    var hide by remember(post.id) { mutableStateOf(false) }
    if (hide) SafetyDialog("Hide post", "Hide this discussion from your feed?", close = { hide = false }) { _, _ ->
        filters.update("hide", post.id, true)
    }
    var open by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { menu = true }) {
            Icon(
                painter = androidx.compose.ui.res.painterResource(R.drawable.ic_more),
                contentDescription = if (comment == null) "Post actions" else "Comment actions",
            )
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (comment == null && member.canMarkNSFW(post)) DropdownMenuItem(
                text = { Text("Mark NSFW") },
                onClick = { menu = false; requestMark(post) },
            )
            if (member != null && comment == null) DropdownMenuItem(
                text = { Text("Hide post") },
                onClick = { menu = false; hide = true },
            )
            DropdownMenuItem(
                text = { Text("Report $kind") },
                onClick = {
                    menu = false
                    if (member == null) signIn() else open = true
                },
            )
        }
    }
    if (open && member != null)
        ReportDialog(api, member, post, kind, comment?.id ?: post.id) { open = false }
}

@Composable
private fun ReportDialog(
    api: PublicReader,
    member: Member,
    post: Post,
    kind: String,
    id: Int,
    close: () -> Unit,
) {
    var reason by remember { mutableStateOf("") }
    var category by remember { mutableStateOf("") }
    var rules by remember { mutableStateOf<JSONObject?>(null) }
    var verified by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(true) }
    var verifying by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var receipt by remember { mutableIntStateOf(0) }
    var issue by remember { mutableStateOf("") }
    var choose by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(refresh) {
        checking = true
        try {
            val current = api.restore()
            check(member.id == current.id && current.verifiedSession)
            verified = current.emailVerified
            issue = ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            issue = "Couldn’t check account status."
        } finally {
            checking = false
        }
    }
    LaunchedEffect(post.communityId) {
        if (post.communityId > 0)
            try {
                rules = api.call("communities/" + post.communityId + "/rules")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
    }
    val options =
        categories +
            rules
                ?.items("rules")
                .orEmpty()
                .filter { it.string("key").isNotBlank() }
                .associate { "rule:" + it.string("key") to it.string("title") } +
            if (
                kind == "post" &&
                    !post.sensitive &&
                    rules?.optBoolean("has_moderators", true) != false
            )
                mapOf("nsfw_unmarked" to "Should be marked mature")
            else emptyMap()
    val optional = category.startsWith("rule:") || category == "nsfw_unmarked"
    val details = reason.trim()
    val length = details.codePointCount(0, details.length)
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text("Report $kind") },
        text = {
            Column(if (verifying) Modifier else Modifier.verticalScroll(rememberScrollState())) {
                when {
                    receipt > 0 -> Text("Report received (#" + receipt + ")")
                    checking -> LinearProgressIndicator()
                    verifying -> {
                        VerifyEmail(api, member)
                        TextButton(
                            onClick = {
                                verifying = false
                                refresh++
                            }
                        ) {
                            Text("Return to report")
                        }
                    }
                    !verified -> {
                        Text("Verify your email before reporting content.")
                        TextButton(onClick = { verifying = true }) { Text("Verify email") }
                        TextButton(onClick = { refresh++ }) { Text("Check status") }
                    }
                    else -> {
                        Box {
                            TextButton(enabled = !busy, onClick = { choose = true }) {
                                Text("Reason · " + options[category])
                            }
                            DropdownMenu(expanded = choose, onDismissRequest = { choose = false }) {
                                options.forEach { (key, label) ->
                                    DropdownMenuItem(
                                        text = { Text(label) },
                                        onClick = {
                                            category = key
                                            choose = false
                                        },
                                    )
                                }
                            }
                        }
                        OutlinedTextField(
                            reason,
                            { reason = it },
                            enabled = !busy,
                            label = { Text(if (optional) "Details (optional)" else "Details") },
                        )
                    }
                }
                if (issue.isNotBlank()) Text(issue)
            }
        },
        confirmButton = {
            if (receipt > 0) TextButton(onClick = close) { Text("Done") }
            else if (!checking && verified && !verifying)
                TextButton(
                    enabled = !busy && length <= 2000 && (length >= 5 || optional),
                    onClick = {
                        busy = true
                        scope.launch {
                            try {
                                val body =
                                    JSONObject()
                                        .put("target_type", kind)
                                        .put("target_id", id)
                                        .put("reason", details)
                                if (category.isNotEmpty()) body.put("category", category)
                                receipt = api.call("reports", body = body).getInt("id")
                                issue = ""
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                issue = "Couldn’t submit the report. Try again."
                            } finally {
                                busy = false
                            }
                        }
                    },
                ) {
                    Text("Submit report")
                }
        },
        dismissButton = {
            if (receipt == 0) TextButton(enabled = !busy, onClick = close) { Text("Cancel") }
        },
    )
}
