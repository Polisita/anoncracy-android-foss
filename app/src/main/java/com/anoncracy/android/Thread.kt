@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.anoncracy.android

import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.roundToInt
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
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
    val branchRoot: Int? = null,
)

private fun rows(
    pages: Map<Int, Comments>,
    collapsed: Set<Int>,
    blocks: (Int) -> Boolean,
): List<RowEntry> = buildList {
    val seen = mutableSetOf<Int>()
    fun append(parent: Int?, depth: Int, ancestor: Int?) {
        val page = pages[parent ?: 0]
        if (page == null) {
            add(RowEntry(null, parent, depth, null))
            return
        }
        for (c in page.comments) {
            if (!seen.add(c.id)) continue
            val blocked = blocks(c.authorId)
            val root = visibleThreadRoot(ancestor, c.id, c.visible && !blocked)
            add(RowEntry(c, parent, depth, null, root))
            // A blocked header is only a placeholder. Its previous collapsed state
            // must never make replies unreachable after a filter change.
            if ((blocked || c.id !in collapsed) && (c.hasReplies || pages[c.id] != null))
                append(c.id, depth + 1, root)
        }
        if (page.next != null) add(RowEntry(null, parent, depth, page.next))
    }
    append(null, 0, null)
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
    titlePager: Modifier,
    focusedId: Int?,
    initialContext: CommentContext?,
    showDiscussion: () -> Unit,
    focusComment: (Int) -> Unit,
    onViewed: (Int) -> Unit,
) {
    // A fold can dispose the header row while the discussion reloads.
    // Keep the viewer and its current page with the discussion.
    var galleryPage by rememberSaveable(id) { mutableIntStateOf(-1) }
    var post by remember { mutableStateOf<Post?>(null) }
    var ancestors by remember { mutableStateOf(emptyList<Comment>()) }
    var nextParent by remember { mutableStateOf<Int?>(null) }
    var showAncestors by rememberSaveable { mutableStateOf(false) }
    var loadingParents by remember { mutableStateOf(false) }
    var pages by remember { mutableStateOf(mapOf<Int, Comments>()) }
    var sort by rememberSaveable { mutableStateOf("best") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var sortMenu by remember { mutableStateOf(false) }
    var collapsed by rememberSaveable(
        stateSaver = listSaver<Set<Int>, Int>(save = { it.toList() }, restore = { it.toSet() }),
    ) { mutableStateOf(emptySet()) }
    var editing by remember { mutableStateOf<Comment?>(null) }
    var attempt by remember { mutableIntStateOf(0) }
    var loading by remember(id, attempt, sort) { mutableStateOf(false) }
    var lastJump by remember(id, attempt, sort) { mutableStateOf<Int?>(null) }
    var jumpTarget by remember(id, attempt, sort) { mutableStateOf<Int?>(null) }
    var jumpAfterPage by remember(id, attempt, sort) { mutableStateOf(false) }
    val usedCursors = remember(id, attempt, sort) { mutableSetOf<String>() }
    val pageScope = key(id, attempt, sort) { rememberCoroutineScope() }
    var error by remember { mutableStateOf("") }
    var notice by remember { mutableStateOf("") }
    val targetKey = "composer-${member?.id}-$id"
    var target by remember {
        mutableStateOf(member?.let { api.vault.get(targetKey)?.toIntOrNull() })
    }
    val position = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val filters = LocalFilters.current
    fun navigable(c: Comment) = c.visible && !filters.blocks(c.authorId)
    LaunchedEffect(position, id, attempt, sort) {
        position.interactionSource.interactions.collect { event ->
            if (event is DragInteraction.Start) {
                lastJump = null
                jumpTarget = null
                jumpAfterPage = false
            }
        }
    }
    // The button and the ordinary pagination row share one request gate. A sort
    // change or refresh cancels the old scope before its response can be appended.
    fun more(parent: Int?, cursor: String?, jump: Boolean = false) {
        if (loading || jumpTarget != null) return
        val k = parent ?: 0
        if (pages[k]?.next != cursor) return
        loading = true
        jumpAfterPage = jump
        pageScope.launch {
            try {
                val extra = api.more(id, parent, cursor, sort)
                val existing = pages[k]?.comments.orEmpty()
                val merged = (existing + extra.comments).distinctBy { it.id }
                if (parent == null && cursor != null) usedCursors.add(cursor)
                val next = extra.next?.takeIf { it.isNotBlank() && it != cursor && (parent != null || it !in usedCursors) }
                pages = pages + (k to Comments(merged, next))
                if (jumpAfterPage) {
                    jumpTarget = merged.drop(existing.size).firstOrNull(::navigable)?.id
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                notice = "Replies couldn’t load. Try again."
            } finally {
                jumpAfterPage = false
                loading = false
            }
        }
    }
    fun open(parent: Int) {
        if (member == null) signIn()
        else {
            api.vault.put(targetKey, parent.toString())
            target = parent
            if (parent != 0) {
                // Anchor by the visible lazy key, including on a focused reply with ancestors.
                position.layoutInfo.visibleItemsInfo.firstOrNull { it.key == parent.toString() }
                    ?.let { row -> scope.launch { position.animateScrollToItem(row.index) } }
            }
        }
    }
    LaunchedEffect(id, attempt, sort) {
        error = ""
        loading = true
        try {
            if (focusedId == null) {
                val thread = api.discussion(id, sort, member)
                post = thread.post
                pages = thread.branches + (0 to thread.roots)
            } else {
                val context = initialContext?.takeIf { attempt == 0 && it.comment.id == focusedId && it.post.id == id }
                    ?: api.commentContext(id, focusedId, member)
                post = context.post
                ancestors = context.ancestors
                nextParent = context.nextParent?.takeUnless { parent -> parent == focusedId || ancestors.any { it.id == parent } }
                pages = mapOf(0 to Comments(listOf(context.comment), null))
            }
            onViewed(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            post = null
            error = "Couldn’t load discussion."
        } finally {
            loading = false
        }
    }
    var viewed by remember(post, member) { mutableStateOf(false) }
    val covered = post?.sensitive == true && member.nsfw != SensitiveChoice.Show && !viewed
    Column(modifier) {
        DiscussionHeader(close, focusedId != null, showDiscussion, chooseLayout)
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (error.isNotEmpty())
            TextButton(onClick = { attempt++ }) { Text("Retry loading discussion") }
        if (notice.isNotEmpty()) {
            // A partially scrolled post can extend its semantics above the clipped list.
            Text(notice, Modifier.zIndex(1f).padding(horizontal = 16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite })
        }
        post?.let { current ->
            if (filters.hides(current)) {
                Text("Discussion hidden")
                return@let
            }
            if (current.sensitive) NsfwBadge()
            if (covered) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(current.title, style = MaterialTheme.typography.titleLarge)
                    if (member.nsfw == SensitiveChoice.Blur)
                        SensitiveCover(api, current.body, current.images.firstOrNull()?.preview) { viewed = true }
                }
                return@let
            }
            if (focusedId == null) PostGallery(api, current, galleryPage) { galleryPage = it }
            val entries by remember(pages, collapsed, filters) {
                derivedStateOf { rows(pages, collapsed, filters::blocks) }
            }
            val federatedSlot = current.federationPublishable && !filters.hides(current)
            val eligible by remember(entries, ancestors, filters, collapsed, showAncestors) {
                derivedStateOf {
                    (entries.mapNotNull { it.comment } + if (showAncestors) ancestors else emptyList())
                        .filter { it.id !in collapsed && navigable(it) }
                        .mapTo(mutableSetOf()) { it.id }
                }
            }
            val remoteViewer = LocalFederation.current.takeIf { it.enabled && current.federationPublishable }
                ?.viewer?.takeIf { it.verifiedSession && it.id == member?.id }
            val embedded = remember(id, remoteViewer?.id) {
                remoteViewer?.let { EmbeddedReply(api.vault, it.id, id) }
            }?.takeIf { target == null && editing == null && !searching && galleryPage < 0 }
            val counts = discussionViews(api, id, member?.id, position, eligible,
                galleryPage < 0 && !searching && editing == null && target == null && !sortMenu &&
                    embedded?.presenting != true)
            Box(Modifier.weight(1f)) {
            PullToRefreshBox(isRefreshing = loading && pages.isNotEmpty(), onRefresh = {
                if (!loading && embedded?.presenting != true) attempt++
            }, modifier = Modifier.fillMaxSize()) {
            val voteReturn = LocalVoteReturn.current
            LaunchedEffect(voteReturn, current.id, embedded) {
                // A tall post can keep the lazy remote row off screen after process restart.
                val returning = voteReturn?.local == true && voteReturn.post == id
                if (current.federationPublishable && ((returning && focusedId == null) || embedded?.parent != null)) {
                    val contextButton = if (focusedId != null && (ancestors.isNotEmpty() || nextParent != null)) 1 else 0
                    val contextRows = if (focusedId != null && showAncestors) ancestors.size else 0
                    position.scrollToItem(1 + contextButton + contextRows)
                }
            }
            LazyColumn(Modifier.fillMaxSize(), state = position, contentPadding = PaddingValues(horizontal = 16.dp)) {
                if (focusedId != null) {
                    item { Text(current.title, style = MaterialTheme.typography.titleMedium) }
                    if (ancestors.isNotEmpty() || nextParent != null) item {
                        TextButton(enabled = !loadingParents, onClick = {
                            val parent = nextParent
                            if ((!showAncestors && ancestors.isNotEmpty()) || parent == null) showAncestors = !showAncestors
                            else scope.launch {
                                loadingParents = true
                                try {
                                    val earlier = api.commentContext(id, parent, member)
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
                        if (parent.author.isNotBlank()) AuthorLink(parent.author, parent.authorIsModerator, profile)
                        Text(parent.body)
                        ViewCount(counts[parent.id])
                        HorizontalDivider()
                    }
                } else item(key = "post-$id") {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AuthorLink(current.author, current.authorIsModerator, profile)
                        ViewCount(counts[0])
                    }
                    Text(current.title, Modifier.fillMaxWidth().heightIn(min = 48.dp).then(titlePager),
                        style = MaterialTheme.typography.headlineSmall)
                    ImagePreviews(api, current, previewOnly = false) { galleryPage = it }
                    current.article?.let { article ->
                        ArticleDetails(article)
                        article.relatedHash?.let { RelatedDiscussions(api, it, current.id, openPost) }
                    }
                    PostPoll(api, current, member, signIn)
                    Text(current.body, Modifier.padding(vertical = 8.dp))
                    Row(Modifier.readerActionScroll()) {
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
                if (federatedSlot) {
                    item(key = "federated-$id") { RemoteReplies(api, id, reload = attempt, embedded = embedded) }
                }
                items(
                    entries,
                    key = { it.comment?.id?.toString() ?: "more-${it.parent}" },
                ) { row ->
                    Column(
                        Modifier.fillMaxWidth().discussionIndent(row.depth)
                            .then(if (target != null && row.comment?.id == target)
                                Modifier.background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = .45f),
                                    MaterialTheme.shapes.small) else Modifier)
                    ) {
                        val c = row.comment
                        if (c != null && filters.blocks(c.authorId)) {
                            Text("Comment from a blocked account")
                            return@items
                        }
                        if (c != null) {
                            val folded = c.id in collapsed
                            val toggle = {
                                collapsed = if (c.id in collapsed) collapsed - c.id else collapsed + c.id
                            }
                            val gestures = commentGestures(
                                collapsed = folded,
                                readable = c.visible,
                                viewer = member,
                                signIn = signIn,
                                toggle = toggle,
                                collapseThread = { collapsed = collapsed + (row.branchRoot ?: c.id) },
                                upvote = {
                                    val path = "comments/${c.id}/vote"
                                    if ((votes.results[path] ?: c.vote).direction == 1 || votes.busy[path] == true) false
                                    else {
                                        scope.launch { votes.cast(path, c.vote, 1, toggle = false) }
                                        true
                                    }
                                },
                            )
                            Row(gestures.heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (c.author.isBlank()) Text("Comment")
                                else AuthorLink(c.author, c.authorIsModerator, profile)
                                if (folded || c.hasReplies || pages[c.id] != null)
                                    TextButton(onClick = toggle) { Text(if (folded) "Expand" else "Collapse") }
                            }
                            if (!folded) {
                                Text(c.body, gestures.padding(vertical = 6.dp))
                                ViewCount(counts[c.id])
                                DiscussionActions {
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
                                enabled = !loading && jumpTarget == null,
                                onClick = { more(row.parent, row.cursor) },
                            ) {
                                Text("More replies")
                            }
                    }
                }
            }
            }
            if (focusedId == null) {
                val roots = remember(entries, federatedSlot) {
                    ThreadRoots(entries.map { row ->
                        row.branchRoot?.takeIf { it == row.comment?.id }
                    }, federatedSlot)
                }
                // Page additions must enter the lazy column before we address their new indices.
                LaunchedEffect(jumpTarget) {
                    val wanted = jumpTarget ?: return@LaunchedEffect
                    try {
                        roots.position(wanted)?.let { index ->
                            position.animateScrollToItem(index)
                            lastJump = wanted
                        }
                    } finally {
                        if (jumpTarget == wanted) jumpTarget = null
                    }
                }
                val next = roots.next(position.firstVisibleItemIndex, lastJump)
                val cursor = pages[0]?.next?.takeIf { it.isNotBlank() }
                if (next != null || cursor != null || jumpTarget != null) {
                    JumpControl(enabled = !loading && jumpTarget == null) {
                        if (loading || jumpTarget != null || position.isScrollInProgress) return@JumpControl
                        if (next != null) jumpTarget = next
                        else if (cursor != null) more(null, cursor, jump = true)
                    }
                }
            }
            }
            TextButton(onClick = { open(0) }, modifier = Modifier.fillMaxWidth()) {
                Text("Join the discussion")
            }
        }
    }
    if (covered || post == null) return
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
                // Resolve context against current visibility. Never store parent text in drafts.
                val source = post?.takeUnless { filters.hides(it) }
                val reply = if (parent == 0 || source == null) null else pages.values.asSequence()
                    .flatMap { it.comments.asSequence() }
                    .firstOrNull { it.id == parent && it.visible && !filters.blocks(it.authorId) }
                Composer(
                    api,
                    member.id,
                    id,
                    parent,
                    federated = source?.federationPublishable == true,
                    contextTitle = if (parent == 0) source?.title else reply?.author,
                    contextBody = if (parent == 0) source?.body else reply?.body,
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
    val mode = LocalSensitiveChoice.current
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
                    filter = { it.optInt("post_id") == id && it.optInt("comment_id") > 0 && with(api) { it.visible(mode) } },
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
internal fun Composer(
    api: PublicReader,
    member: Int,
    post: Int,
    parent: Int,
    federated: Boolean,
    contextTitle: String?,
    contextBody: String?,
    close: () -> Unit,
    sent: (String) -> Unit,
    remoteBase: String? = null,
) {
    val name = if (remoteBase == null) "draft-$member-$post-$parent"
        else remoteDraftKey(member, remoteBase, parent.takeIf { it != 0 })
    val draft = remember(name) {
        if (remoteBase == null) JSONObject(api.vault.get(name) ?: "{}")
        else JSONObject().put("text", api.vault.get(name).orEmpty())
    }
    var field by remember { mutableStateOf(TextFieldValue(draft.optString("text"))) }
    var expanded by rememberSaveable { mutableStateOf(false) }
    var discard by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    fun edit(value: TextFieldValue) {
        if (value.text != field.text) {
            draft.put("text", value.text).put("key", UUID.randomUUID().toString())
            api.vault.put(name, if (remoteBase == null) draft.toString() else value.text.ifEmpty { null })
        }
        field = value
    }
    // Keep the toolbar's selection, scroll and link dialog when the keyboard moves it.
    val toolbar = remember {
        movableContentOf<TextFieldValue, Boolean, (TextFieldValue) -> Unit> { value, enabled, update ->
            ReplyFormatting(value, enabled, update)
        }
    }
    Dialog(
        onDismissRequest = { if (!busy) close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            // Only a short single-finger tap outside dismisses the editor. A long
            // hold or drag across this full-screen backdrop must leave it open.
            Box(Modifier.matchParentSize().clearAndSetSemantics {}.pointerInput(busy, close) {
                if (!busy) awaitEachGesture {
                    val start = awaitFirstDown()
                    start.consume()
                    while (true) {
                        val change = awaitPointerEvent().changes.singleOrNull() ?: break
                        if (change.id != start.id || change.isConsumed ||
                            change.uptimeMillis - start.uptimeMillis >= viewConfiguration.longPressTimeoutMillis ||
                            (change.position - start.position).getDistance() > viewConfiguration.touchSlop) break
                        if (!change.pressed) {
                            change.consume()
                            close()
                            break
                        }
                    }
                }
            })
            Surface(
                Modifier.safeDrawingPadding().padding(8.dp).widthIn(max = 560.dp).fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                tonalElevation = 6.dp,
            ) {
                BoxWithConstraints {
                    // Use the space left by the IME, including split-screen and folded windows.
                    val short = maxHeight < 292.dp
                    val title = when {
                        contextTitle.isNullOrBlank() -> if (parent == 0) "Comment on post" else "Reply to comment"
                        parent == 0 -> "Commenting on $contextTitle"
                        else -> "Replying to $contextTitle"
                    }
                    Column(Modifier.padding(horizontal = 16.dp).padding(bottom = if (short) 0.dp else 6.dp)) {
                        if (federated) RetentionNotice()
                        if (!short) ComposerGrip(expanded, !busy, { expanded = it }, close)
                        Row(Modifier.padding(top = if (short) 4.dp else 0.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            if (!short) {
                                TextButton(onClick = { expanded = !expanded }) {
                                    Text(if (expanded) "Compact editor" else "Expand editor")
                                }
                            } else if (!contextBody.isNullOrBlank() && parent != 0) {
                                Text(contextBody, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Column(Modifier.weight(1f, fill = false).animateContentSize().verticalScroll(rememberScrollState())) {
                            if (!short && !contextBody.isNullOrBlank() && (expanded || parent != 0)) {
                                Text(contextBody, Modifier.fillMaxWidth().padding(bottom = 6.dp),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = if (expanded) 5 else 1, overflow = TextOverflow.Ellipsis)
                            }
                            OutlinedTextField(
                                field, { edit(it) }, enabled = !busy, label = { Text("Your reply") },
                                modifier = Modifier.fillMaxWidth(),
                                minLines = if (short) 1 else if (expanded) 6 else 2,
                                maxLines = if (short) 2 else if (expanded) 10 else 4,
                            )
                            if (error.isNotEmpty()) Text(error)
                        }
                        if (!short) toolbar(field, !busy, ::edit)
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            if (short) {
                                Box(Modifier.weight(1f)) { toolbar(field, !busy, ::edit) }
                            } else {
                                if (field.text.isNotEmpty()) {
                                    TextButton(enabled = !busy, onClick = { discard = true }) { Text("Discard draft") }
                                }
                                Spacer(Modifier.weight(1f))
                            }
                            TextButton(enabled = !busy, onClick = close) { Text("Close") }
                            TextButton(
                                enabled = !busy && field.text.isNotBlank(),
                                onClick = {
                                    scope.launch {
                                        busy = true
                                        try {
                                            val msg = if (remoteBase != null) {
                                                val payload = JSONObject().put("content", field.text.trim())
                                                if (parent != 0) payload.put("parent_id", parent)
                                                api.call("$remoteBase/replies", body = payload)
                                                "Reply sent"
                                            } else api.reply(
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
                        }
                    }
                }
            }
        }
    }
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

@Composable
internal fun JumpControl(enabled: Boolean, jump: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    val prefs = androidx.compose.ui.platform.LocalContext.current
        .getSharedPreferences("appearance", android.content.Context.MODE_PRIVATE)
    var x by remember { mutableFloatStateOf(prefs.getFloat("jumpX", 1f)) }
    var y by remember { mutableFloatStateOf(prefs.getFloat("jumpY", 1f)) }
    BoxWithConstraints(Modifier.fillMaxSize().padding(10.dp)) {
        val px = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.toPx() }
        val w = (constraints.maxWidth - px).coerceAtLeast(1f)
        val h = (constraints.maxHeight - px).coerceAtLeast(1f)
        FilledTonalIconButton(
            enabled = enabled,
            onClick = { haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove); jump() },
            modifier = Modifier.absoluteOffset { IntOffset((w*x).roundToInt(), (h*y).roundToInt()) }
                .size(48.dp).semantics { contentDescription = "Next comment thread" }
                .pointerInput(w, h) {
                    detectDragGesturesAfterLongPress(
                        onDragStart = { haptic.performHapticFeedback(HapticFeedbackType.LongPress) },
                        onDragEnd = { prefs.edit().putFloat("jumpX", x).putFloat("jumpY", y).apply() },
                    ) { change, delta ->
                        change.consume()
                        x = (x + delta.x / w).coerceIn(0f, 1f)
                        y = (y + delta.y / h).coerceIn(0f, 1f)
                    }
                },
        ) { Text("⌄", style = MaterialTheme.typography.titleLarge) }
    }
}

@Composable
private fun ComposerGrip(expanded: Boolean, enabled: Boolean, resize: (Boolean) -> Unit, close: () -> Unit) {
    val haptic = LocalHapticFeedback.current
    var distance by remember { mutableFloatStateOf(0f) }
    Box(Modifier.fillMaxWidth().height(30.dp).semantics { contentDescription = "Resize composer" }
        .pointerInput(expanded, enabled) {
            if (!enabled) return@pointerInput
            detectVerticalDragGestures(
                onDragStart = { distance = 0f },
                onDragCancel = { distance = 0f },
                onDragEnd = {
                    if (kotlin.math.abs(distance) > 28.dp.toPx()) {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        if (distance > 0 && !expanded) close() else resize(distance < 0)
                    }
                    distance = 0f
                },
            ) { change, delta -> change.consume(); distance += delta }
        }, contentAlignment = Alignment.Center) {
        Surface(Modifier.size(40.dp, 4.dp).graphicsLayer {
            translationY = (distance * .14f).coerceIn(-10.dp.toPx(), 10.dp.toPx())
        }, shape = CircleShape, color = MaterialTheme.colorScheme.outline) {}
    }
}

@Composable
internal fun DiscussionHeader(close: () -> Unit, focused: Boolean = false,
                              showDiscussion: () -> Unit = {}, chooseLayout: (() -> Unit)? = null) {
        Row {
            TextButton(onClick = close) { Text("Back to feed") }
            if (focused) TextButton(onClick = showDiscussion) { Text("View full discussion") }
            if (chooseLayout != null && !focused) {
                Spacer(Modifier.weight(1f))
                TextButton(onClick = chooseLayout) { Text("Reader layout") }
            }
        }
}

@Composable
internal fun DiscussionActions(content: @Composable RowScope.() -> Unit) {
    Row(Modifier.readerActionScroll(), verticalAlignment = Alignment.CenterVertically, content = content)
}


@Composable
internal fun Modifier.discussionIndent(depth: Int): Modifier {
    val level = depth.coerceIn(0, 4)
    val guide = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
    val quiet = MaterialTheme.colorScheme.outlineVariant
    return drawBehind {
        for (d in 0 until level) {
            val left = (7 + 14 * d).dp.toPx()
            val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) left else size.width - left
            drawLine(if (d + 1 == level) guide else quiet, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
        }
    }.padding(start = (level * 14).dp)
}
