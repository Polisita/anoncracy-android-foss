package com.anoncracy.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

private data class RowEntry(
    val comment: Comment?,
    val parent: Int?,
    val depth: Int,
    val cursor: String?,
)

private fun rows(pages: Map<Int, Comments>, collapsed: Set<Int>): List<RowEntry> = buildList {
    val seen = mutableSetOf<Int>()
    fun append(parent: Int?, depth: Int) {
        val page = pages[parent ?: 0]
        if (page == null) {
            add(RowEntry(null, parent, depth, null))
            return
        }
        for (c in page.comments) {
            if (!seen.add(c.id)) continue
            add(RowEntry(c, parent, depth, null))
            if (c.id !in collapsed && (c.hasReplies || pages[c.id] != null)) append(c.id, depth + 1)
        }
        if (page.next != null) add(RowEntry(null, parent, depth, page.next))
    }
    append(null, 0)
}

@Composable
internal fun Thread(
    api: PublicReader,
    member: Member?,
    id: Int,
    modifier: Modifier,
    close: () -> Unit,
    chooseLayout: (() -> Unit)?,
    signIn: () -> Unit,
    votes: VoteStore,
    profile: (String) -> Unit,
    openPost: (Int) -> Unit,
    focusedId: Int?,
    initialContext: CommentContext?,
    showDiscussion: () -> Unit,
    focusComment: (Int) -> Unit,
    onViewed: (Int) -> Unit,
) {
    var post by remember { mutableStateOf<Post?>(null) }
    var ancestors by remember { mutableStateOf(emptyList<Comment>()) }
    var nextParent by remember { mutableStateOf<Int?>(null) }
    var showAncestors by rememberSaveable { mutableStateOf(false) }
    var loadingParents by remember { mutableStateOf(false) }
    var pages by remember { mutableStateOf(mapOf<Int, Comments>()) }
    var sort by rememberSaveable { mutableStateOf("best") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var collapsed by remember { mutableStateOf(setOf<Int>()) }
    var editing by remember { mutableStateOf<Comment?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    val targetKey = "composer-${member?.id}-$id"
    var target by remember {
        mutableStateOf(member?.let { api.vault.get(targetKey)?.toIntOrNull() })
    }
    fun open(parent: Int) {
        if (member == null) signIn()
        else {
            api.vault.put(targetKey, parent.toString())
            target = parent
        }
    }
    val scope = rememberCoroutineScope()
    LaunchedEffect(id, attempt, sort) {
        error = ""
        loading = true
        try {
            if (focusedId == null) {
                val thread = api.discussion(id, sort)
                post = thread.post
                pages = thread.branches + (0 to thread.roots)
            } else {
                val context = initialContext?.takeIf { attempt == 0 && it.comment.id == focusedId && it.post.id == id }
                    ?: api.commentContext(id, focusedId)
                post = context.post
                ancestors = context.ancestors
                nextParent = context.nextParent?.takeUnless { parent -> parent == focusedId || ancestors.any { it.id == parent } }
                pages = mapOf(0 to Comments(listOf(context.comment), null))
            }
            onViewed(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = "Couldn’t load discussion."
        } finally {
            loading = false
        }
    }
    Column(modifier) {
        Row {
            TextButton(onClick = close) { Text("Back to feed") }
            if (focusedId != null) TextButton(onClick = showDiscussion) { Text("View full discussion") }
            if (chooseLayout != null && focusedId == null) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = chooseLayout) { Text("Reader layout") }
            }
        }
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotEmpty())
            TextButton(onClick = { attempt++ }) { Text("Retry loading discussion") }
        if (notice.isNotEmpty()) Text(notice, Modifier.padding(horizontal = 16.dp))
        val filters = LocalFilters.current
        post?.let { current ->
            if (filters.hides(current)) {
                Text("Discussion hidden")
                return@let
            }
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(horizontal = 16.dp)) {
                if (focusedId != null) {
                    item { Text(current.title, style = MaterialTheme.typography.titleMedium) }
                    if (ancestors.isNotEmpty() || nextParent != null) item {
                        TextButton(enabled = !loadingParents, onClick = {
                            val parent = nextParent
                            if ((!showAncestors && ancestors.isNotEmpty()) || parent == null) showAncestors = !showAncestors
                            else scope.launch {
                                loadingParents = true
                                try {
                                    val earlier = api.commentContext(id, parent)
                                    showAncestors = true
                                    ancestors = (earlier.ancestors + earlier.comment + ancestors).distinctBy { it.id }
                                    nextParent = earlier.nextParent?.takeUnless { n -> n == focusedId || ancestors.any { it.id == n } }
                                    notice = ""
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    notice = "Earlier comments couldn’t load."
                                } finally {
                                    loadingParents = false
                                }
                            }
                        }) { Text(if (showAncestors && nextParent == null) "Hide earlier comments" else "Show earlier comments") }
                    }
                    if (showAncestors) items(ancestors, key = { "ancestor-${it.id}" }) { parent ->
                        if (filters.blocks(parent.authorId)) {
                            Text("Comment from a blocked account")
                            return@items
                        }
                        if (parent.author.isNotBlank()) AuthorLink(parent.author, profile)
                        Text(parent.body)
                        HorizontalDivider()
                    }
                } else item {
                    AuthorLink(current.author, profile)
                    Text(current.title, style = MaterialTheme.typography.headlineSmall)
                    PostImages(api, current)
                    current.article?.let { article ->
                        ArticleDetails(article)
                        article.relatedHash?.let { RelatedDiscussions(api, it, current.id, openPost) }
                    }
                    PostPoll(api, current, member, signIn)
                    Text(current.body, Modifier.padding(vertical = 8.dp))
                    Row(Modifier.horizontalScroll(rememberScrollState())) {
                        Voting("posts", current.id, current.vote, votes, member, signIn)
                        Reactions(api, "posts", current.id, current.reactions, member, signIn)
                        DiscussionShare(current)
                        ReportAction(api, member, current, signIn)
                        Bookmark(api, votes, current.id, current.bookmarked, member, signIn)
                    }
                    Row {
                        Box {
                            TextButton(onClick = { sortMenu = true }) {
                                Text("Comments · " + sort.replaceFirstChar { it.uppercase() })
                            }
                            DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                                listOf("best", "top", "new", "old", "controversial", "qa").forEach {
                                    value ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                if (value == "qa") "Q&A"
                                                else value.replaceFirstChar { it.uppercase() }
                                            )
                                        },
                                        onClick = {
                                            sortMenu = false
                                            sort = value
                                            pages = emptyMap()
                                        },
                                    )
                                }
                            }
                        }
                        TextButton(onClick = { searching = true }) { Text("Search comments") }
                    }
                    HorizontalDivider()
                }
                items(
                    rows(pages, collapsed),
                    key = { it.comment?.id?.toString() ?: "more-${it.parent}" },
                ) { row ->
                    Column(
                        Modifier.fillMaxWidth().padding(start = (row.depth.coerceAtMost(5) * 10).dp)
                    ) {
                        val c = row.comment
                        if (c != null && filters.blocks(c.authorId)) {
                            Text("Comment from a blocked account")
                            return@items
                        }
                        if (c != null) {
                            Row(
                                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                            ) {
                                if (c.author.isBlank()) Text("Comment")
                                else AuthorLink(c.author, profile)
                                if (c.hasReplies || pages[c.id] != null)
                                    TextButton(
                                        onClick = {
                                            collapsed =
                                                if (c.id in collapsed) collapsed - c.id
                                                else collapsed + c.id
                                        }
                                    ) {
                                        Text(if (c.id in collapsed) "Expand" else "Collapse")
                                    }
                            }
                            if (c.id !in collapsed) {
                                Text(c.body)
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    verticalAlignment =
                                        androidx.compose.ui.Alignment.CenterVertically,
                                ) {
                                    TextButton(onClick = { open(c.id) }) { Text("Reply") }
                                    Reactions(api, "comments", c.id, c.reactions, member, signIn)
                                    if (c.visible)
                                        Voting("comments", c.id, c.vote, votes, member, signIn)
                                    if (c.visible) {
                                        DiscussionShare(current, c.id)
                                        if (member != null && member.id == c.authorId)
                                            TextButton(onClick = { editing = c }) { Text("Edit") }
                                        else ReportAction(api, member, current, signIn, c)
                                    }
                                }
                            }
                            HorizontalDivider()
                        } else
                            TextButton(
                                enabled = !loading,
                                onClick = {
                                    scope.launch {
                                        loading = true
                                        try {
                                            val k = row.parent ?: 0
                                            val extra = api.more(id, row.parent, row.cursor, sort)
                                            pages =
                                                pages +
                                                    (k to
                                                        Comments(
                                                            (pages[k]?.comments.orEmpty() +
                                                                    extra.comments)
                                                                .distinctBy { it.id },
                                                            extra.next,
                                                        ))
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            notice = "Replies couldn’t load. Try again."
                                        } finally {
                                            loading = false
                                        }
                                    }
                                },
                            ) {
                                Text("More replies")
                            }
                    }
                }
            }
            TextButton(onClick = { open(0) }, modifier = Modifier.fillMaxWidth()) {
                Text("Join the discussion")
            }
        }
    }
    if (searching) DiscussionSearch(api, id, { searching = false }) { comment ->
        searching = false
        focusComment(comment)
    }
    editing?.let { original ->
        EditComment(
            api,
            original,
            close = { editing = null },
            reload = {
                editing = null
                attempt++
            },
        ) { result ->
            if (result.optInt("comment_id") == original.id) {
                val updated =
                    original.copy(
                        body = result.getString("content"),
                        editedAt = result.string("edited_at").ifBlank { null },
                    )
                pages =
                    pages.mapValues { (_, page) ->
                        page.copy(
                            comments =
                                page.comments.map { if (it.id == original.id) updated else it }
                        )
                    }
                notice = "Comment updated"
            } else notice = result.string("message").ifBlank { "Edit submitted" }
            editing = null
        }
    }
    if (member != null)
        target?.let { parent ->
            key(member.id, id, parent) {
                Composer(
                    api,
                    member.id,
                    id,
                    parent,
                    close = {
                        api.vault.put(targetKey, null)
                        target = null
                    },
                    sent = {
                        notice = it
                        collapsed = emptySet()
                        attempt++
                    },
                )
            }
        }
}

@Composable
private fun DiscussionSearch(api: PublicReader, id: Int, close: () -> Unit, open: (Int) -> Unit) {
    var input by rememberSaveable(id) { mutableStateOf("") }
    var query by rememberSaveable(id) { mutableStateOf("") }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    fun submit() {
        query = input.trim()
        keyboard?.hide()
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = close) {
        Surface(shape = MaterialTheme.shapes.large) {
            Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).padding(12.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("Search comments", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    TextButton(onClick = close) { Text("Close") }
                }
                OutlinedTextField(
                    input, { input = it.take(200) }, singleLine = true,
                    label = { Text("Search this discussion") },
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { submit() }),
                    trailingIcon = { TextButton(onClick = { submit() }) { Text("Go") } },
                )
                if (query.isNotEmpty()) Pages(
                    api, "posts/$id/comments/search", mapOf("q" to query, "limit" to "20"), "No matching comments",
                    filter = { it.optInt("post_id") == id && it.optInt("comment_id") > 0 && with(api) { it.visible() } },
                ) { result ->
                    Column(Modifier.fillMaxWidth().clickable { open(result.getInt("comment_id")) }.padding(12.dp)) {
                        val author = result.string("author_name")
                        if (author.isNotBlank()) Text("u/$author", style = MaterialTheme.typography.labelMedium)
                        Text(result.string("excerpt"), maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun Composer(
    api: PublicReader,
    member: Int,
    post: Int,
    parent: Int,
    close: () -> Unit,
    sent: (String) -> Unit,
) {
    val name = "draft-$member-$post-$parent"
    val draft = remember { JSONObject(api.vault.get(name) ?: "{}") }
    var field by remember { mutableStateOf(TextFieldValue(draft.optString("text"))) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun edit(value: TextFieldValue) {
        if (value.text != field.text) {
            draft.put("text", value.text).put("key", UUID.randomUUID().toString())
            api.vault.put(name, draft.toString())
        }
        field = value
    }
    AlertDialog(
        onDismissRequest = { if (!busy) close() },
        title = { Text(if (parent == 0) "Comment on post" else "Reply to comment") },
        text = {
            Column {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Compact editor" else "Expand editor")
                }
                OutlinedTextField(
                    field,
                    { edit(it) },
                    enabled = !busy,
                    label = { Text("Your reply") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = if (expanded) 6 else 2,
                    maxLines = if (expanded) 10 else 4,
                )
                ReplyFormatting(field, !busy, ::edit)
                if (field.text.isNotEmpty())
                    TextButton(enabled = !busy, onClick = { discard = true }) {
                        Text("Discard draft")
                    }
                if (error.isNotEmpty()) Text(error)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && field.text.isNotBlank(),
                onClick = {
                    scope.launch {
                        busy = true
                        try {
                            val msg =
                                api.reply(
                                    post,
                                    parent.takeIf { it != 0 },
                                    field.text.trim(),
                                    draft.getString("key"),
                                )
                            api.vault.put(name, null)
                            close()
                            sent(msg)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error = "Reply couldn’t be confirmed. Your draft is saved."
                        } finally {
                            busy = false
                        }
                    }
                },
            ) {
                Text("Send")
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("Close") } },
    )
    if (discard)
        AlertDialog(
            onDismissRequest = { discard = false },
            text = { Text("Discard this reply draft?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        api.vault.put(name, null)
                        close()
                    }
                ) {
                    Text("Discard")
                }
            },
            dismissButton = { TextButton(onClick = { discard = false }) { Text("Keep writing") } },
        )
}
