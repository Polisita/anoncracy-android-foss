package com.anoncracy.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

// Intentionally no vote direction or pending mutation.
internal data class VoteDestination(val post: Int, val comment: Int?, val local: Boolean)
internal val LocalVoteLogin = compositionLocalOf<(VoteDestination) -> Unit> { {} }
internal val LocalVoteReturn = compositionLocalOf<VoteDestination?> { null }

private fun JSONObject.sourceLabel(): String? =
    (opt("source_score") as? Number)?.let { "Source ${it.toInt()}" }

@Composable
private fun GuestVotes(score: Int?, target: VoteDestination) {
    val login = LocalVoteLogin.current
    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        TextButton({ login(target) }, Modifier.semantics { contentDescription = "Sign in to upvote" }) { Text("↑") }
        if (score != null) Text("Score $score", style = MaterialTheme.typography.labelMedium)
        TextButton({ login(target) }, Modifier.semantics { contentDescription = "Sign in to downvote" }) { Text("↓") }
    }
}

internal data class FederationAccess(
    val enabled: Boolean, val viewer: Member?, val recheck: () -> Unit = {},
    val ready: suspend () -> Boolean = { false }
)
private val LocalOpenRemote = compositionLocalOf<(Int) -> Unit> { {} }

// Posting follows the account, not a recyclable LazyColumn cell. Navigating away
// never drops the result or makes another copy of a pending reply sendable.
private class FederationWrites(val scope: kotlinx.coroutines.CoroutineScope) {
    val pending = mutableStateMapOf<String, Boolean>()
}
private val LocalWrites = staticCompositionLocalOf<FederationWrites> { error("Missing federation session") }
internal val LocalFederation = compositionLocalOf { FederationAccess(false, null) }
internal fun Member?.canVoteHere() = this != null && verifiedSession && emailVerified

@Composable
internal fun RetentionNotice() {
    Text("Other servers may keep public posts and replies even after you edit or delete them.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
internal fun FederationSession(api: PublicReader, member: Member?, content: @Composable () -> Unit) {
    // A failed startup check must not disable federation for the whole session.
    // Only explicit refresh or retry rechecks it, never scrolling or pagination.
    var check by remember(api, member?.id) { mutableStateOf(CompletableDeferred<Boolean>()) }
    var enabled by remember(api, member?.id) { mutableStateOf(false) }
    val recheck: () -> Unit = remember(api, member?.id) {
        {
            check.complete(false)
            check = CompletableDeferred()
        }
    }
    val pending = check
    LaunchedEffect(pending) {
        try {
            val result = try {
                withTimeoutOrNull(5000) { api.call("federation/status").optBoolean("enabled") } == true
            } catch (e: CancellationException) { throw e } catch (_: Exception) { false }
            if (check === pending) enabled = result
            pending.complete(result)
        } finally { pending.complete(false) }
    }
    val scope = rememberCoroutineScope()
    val writes = remember(scope) { FederationWrites(scope) }
    var opened by rememberSaveable(member?.id) { mutableStateOf<Int?>(null) }
    CompositionLocalProvider(LocalFederation provides FederationAccess(enabled, member, recheck) { check.await() },
        LocalWrites provides writes, LocalOpenRemote provides { opened = it }) {
        content()
        if (enabled) opened?.let { RemoteDialog(api, it) { opened = null } }
    }
}

private fun JSONObject.readableRemote() = optInt("id") > 0 && !optBoolean("sensitive", true) &&
    !optBoolean("is_deleted") && !optBoolean("deleted") && !optBoolean("held") &&
    !optBoolean("is_filtered") && !optBoolean("removed_by_site")

private fun JSONObject.safeRemote() = readableRemote() &&
    optJSONObject("group")?.optBoolean("sensitive", true) == false && string("canonical_url").isNotBlank()

internal data class FeedEntry<T>(val local: T?, val remote: JSONObject?)

internal fun JSONObject.signal(remote: Boolean) = FeedSignal(optInt("score"), optInt("comment_count"),
    string(if (remote) "published_at" else "created_at"))

internal fun <T> interleave(local: List<T>, remote: List<JSONObject>, sort: String?, period: String = "all",
                            signal: (T) -> FeedSignal): List<FeedEntry<T>> {
    val rows = local.map { FeedEntry(it, null) }
    if (remote.isEmpty()) return rows
    val extra = remote.distinctBy { it.getInt("id") }.distinctBy { it.string("canonical_url") }
    val nativeSignals = local.map(signal)
    val remoteSignals = extra.map { it.signal(true) }
    val others = extra.map { FeedEntry<T>(null, it) }
    if (sort == "new") return ((rows + others).zip(nativeSignals + remoteSignals))
        .sortedByDescending { it.second.date }.map { it.first }
    return rankedOrder(nativeSignals, remoteSignals, sort ?: "hot", period, Instant.now())
        .map { if (it < 0) others[-1 - it] else rows[it] }
}

internal data class FeedWindow(val visible: Int, val raw: Int, val last: String, val more: Boolean)

// Fetch a single window without triggering a second, composition-driven loading
// pass. New appends one time range. Ranked feeds reuse their first candidates.
internal suspend fun remotePage(api: PublicReader, access: FederationAccess, surface: String, sort: String?,
                                window: FeedWindow, before: String?, prior: List<JSONObject>,
                                community: Int? = null): List<JSONObject> {
    if (sort !in listOf("best", "hot", "top", "new") ||
        surface !in listOf("home", "following", "popular", "community") ||
        (surface == "community" && community == null) || !access.ready()) return emptyList()
    val latest = sort == "new"
    if (before != null && !latest) return prior
    if (window.visible == 0 && (before != null || window.raw != 0 || window.more)) return prior
    val limit = if (latest) featuredLimit(window.visible) else 12
    val query = buildMap {
        put("surface", surface)
        put("limit", limit.toString())
        community?.let { put("community_id", it.toString()) }
        if (latest && window.more && window.last.isNotBlank()) put("since", window.last)
        if (latest && !before.isNullOrBlank()) put("before", before)
    }
    val route = if (latest) "chronological" else "featured"
    return try {
        val page = withTimeoutOrNull(5000) { api.call("federation/$route", query) }
        prior + page?.items().orEmpty().filter { it.safeRemote() }
            .distinctBy { it.string("canonical_url") }.take(limit)
    } catch (e: CancellationException) { throw e } catch (_: Exception) { prior }
}

private fun decodePreview(raw: String): android.graphics.Bitmap? {
    val bytes = previewBytes(raw) ?: return null
    val info = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
    if (info.outMimeType != "image/webp" || info.outWidth !in 1..4096 || info.outHeight !in 1..4096 ||
        info.outWidth * info.outHeight > 4194304) return null
    info.inJustDecodeBounds = false
    while (maxOf(info.outWidth, info.outHeight) / info.inSampleSize.coerceAtLeast(1) > 1600)
        info.inSampleSize = info.inSampleSize.coerceAtLeast(1) * 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, info)
}

@Composable
private fun PeerLinks(post: JSONObject, detail: Boolean) {
    if (!post.safeRemote()) return
    val original = peerDestination(post.string("canonical_url"), true)
    val article = peerDestination(post.string("url"))?.takeUnless { it.url == original?.url }
    val target = article ?: original
    val browser = androidx.compose.ui.platform.LocalUriHandler.current
    var unavailable by remember(target) { mutableStateOf(false) }
    fun launchLink(link: PeerDestination) {
        try {
            browser.openUri(link.url)
            unavailable = false
        } catch (_: IllegalArgumentException) {
            unavailable = true
        } catch (_: SecurityException) {
            unavailable = true
        }
    }
    FederationPreview(post, detail, target) { launchLink(it) }
    for (link in listOfNotNull(article, original)) {
        TextButton(onClick = { launchLink(link) }, contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text(link.label)
        }
    }
    if (unavailable) Text("No browser available to open this link.")
}

@Composable
private fun FederationPreview(post: JSONObject, detail: Boolean, target: PeerDestination?, open: (PeerDestination) -> Unit) {
    val raw = post.opt("preview_image") as? String ?: return
    if (!post.safeRemote()) return
    key(raw) {
        val preview by produceState<android.graphics.Bitmap?>(null) {
            value = withContext(Dispatchers.Default) { decodePreview(raw) }
        }
        preview?.let {
            val tap = if (target == null) Modifier else Modifier.clickable { open(target) }
            Box(Modifier.fillMaxWidth().wrapContentWidth().heightIn(max = if (detail) 420.dp else 220.dp)
                .aspectRatio(it.width.toFloat() / it.height).then(tap),
                contentAlignment = androidx.compose.ui.Alignment.Center) {
                Image(it.asImageBitmap(), target?.label?.plus(" preview") ?: "Fediverse image preview",
                    Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                if (target?.video == true) {
                    Surface(shape = androidx.compose.foundation.shape.CircleShape,
                        color = androidx.compose.ui.graphics.Color.Black.copy(alpha = .72f)) {
                        Text("▶", color = androidx.compose.ui.graphics.Color.White, modifier = Modifier.padding(14.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun FederationCounts(obj: JSONObject) {
    val count = obj.optInt("comment_count", -1)
    val score = obj.optInt("score")
    val label = when {
        count == 1 -> "Score $score  ·  1 reply"
        count >= 0 -> "Score $score  ·  $count replies"
        else -> "Score $score"
    }
    Text(listOfNotNull(label, obj.sourceLabel()).joinToString("  ·  "), style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 4.dp))
}

// Never mount spoiler text, alt text, media or link actions before reveal.
// Keep separate reveal states for feed, discussion and each remote reply.
private class RemoteDisclosure(obj: JSONObject) {
    val coversTitle = needsRemoteReveal(obj.string("title")) || obj.optBoolean("is_spoiler") ||
        obj.optBoolean("spoiler") || obj.optBoolean("spoiler_by_mod") || obj.string("content_warning").isNotBlank()
    var hidden by mutableStateOf(coversTitle || needsRemoteReveal(obj.string("content")))
}

@Composable
private fun RemoteContent(obj: JSONObject, disclosure: RemoteDisclosure, comment: Boolean = false,
                          card: Boolean = false, gestures: Modifier = Modifier) {
    val body = obj.string("content")
    if (!comment && (!disclosure.coversTitle || !disclosure.hidden)) Text(obj.string("title"), if (card || disclosure.hidden) Modifier else gestures,
        style = if (card) MaterialTheme.typography.titleMedium else MaterialTheme.typography.headlineSmall)
    if (disclosure.hidden) {
        TextButton({ disclosure.hidden = false }) { Text("Reveal spoiler") }
        return
    }
    if (!comment && !card) PeerLinks(obj, detail = true)
    if (body.isNotBlank()) Text(body, gestures, maxLines = if (card) 3 else Int.MAX_VALUE)
    if (!comment && card) PeerLinks(obj, detail = false)
}

@Composable
internal fun RemoteCard(post: JSONObject, open: (Int) -> Unit = LocalOpenRemote.current) {
    Column(Modifier.fillMaxWidth().clickable { open(post.getInt("id")) }.padding(16.dp)) {
        RemoteHeading(post)
        val disclosure = remember(post) { RemoteDisclosure(post) }
        RemoteContent(post, disclosure, card = true)
        FederationCounts(post)
        if (!disclosure.hidden && LocalFederation.current.viewer == null) GuestVotes(null, VoteDestination(post.getInt("id"), null, false))
    }
    HorizontalDivider()
}

@Composable
internal fun RemoteDialog(api: PublicReader, id: Int, close: () -> Unit) {
    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().readerSwipe("fed-$id", forward = true, dismiss = true) { close() }) {
            RemotePane(api, id, Modifier.safeDrawingPadding().imePadding(), close, null)
        }
    }
}

@Composable
internal fun RemotePane(api: PublicReader, id: Int, modifier: Modifier, close: () -> Unit, layout: (() -> Unit)?, focus: Int? = null) {
    Column(modifier) {
        DiscussionHeader(close, chooseLayout = layout)
        RemoteReplies(api, id, local = false, requestedFocus = focus)
    }
}

@Composable
private fun RemoteHeading(obj: JSONObject) {
    val group = obj.optJSONObject("group")?.string("handle")
    val author = obj.optJSONObject("author")?.string("handle")
    val local = obj.string("local_community_name").takeIf { it.isNotBlank() }?.let { "a/$it" }
    Text(listOfNotNull(local ?: "Fediverse", group, author).joinToString(" · "),
        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
    if (obj.optBoolean("is_own") && obj.string("delivery_state").isNotBlank())
        Text("Delivery: " + obj.string("delivery_state"), style = MaterialTheme.typography.bodySmall)
}

private data class RemoteCollapse(val collapsed: Boolean, val toggle: () -> Unit, val branch: () -> Unit)

// Persist only the editor destination. Text remains in the existing encrypted,
// account + origin + post + remote comment draft, separate from native replies.
internal class EmbeddedReply(private val vault: Vault, viewer: Int, post: Int) {
    private val key = "fed-active-local-$viewer-$post"
    var presenting by mutableStateOf(false)
    var parent by mutableStateOf(vault.get(key)?.toIntOrNull()?.takeIf { it > 0 })
        private set

    fun open(id: Int) {
        vault.put(key, id.toString())
        parent = id
    }

    fun close(id: Int) {
        if (parent != id) return
        if (vault.get(key) == id.toString()) vault.put(key, null)
        parent = null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RemoteReplies(api: PublicReader, id: Int, local: Boolean = true, reload: Int = 0,
                           embedded: EmbeddedReply? = null, requestedFocus: Int? = null) {
    if (!LocalFederation.current.enabled) return
    val base = if (local) "federation/local/posts/$id" else "federation/threads/$id"
    val focus = if (local) LocalVoteReturn.current?.takeIf { it.local && it.post == id }?.comment else requestedFocus
    var refresh by remember(base) { mutableIntStateOf(0) }
    var loading by remember(base) { mutableStateOf(true) }
    var doc by remember(base) { mutableStateOf<JSONObject?>(null) }
    var failed by remember(base) { mutableStateOf(false) }
    var collapsed by remember(base) { mutableStateOf(emptySet<Int>()) }
    LaunchedEffect(base, refresh, reload) {
        failed = false
        loading = true
        try {
            val result = api.call(if (local) "$base/comments" else base, focus?.let { mapOf("focus_id" to it.toString()) } ?: emptyMap())
            if (!local) require(result.getJSONObject("post").let { it.safeRemote() && it.getInt("id") == id })
            doc = result
        } catch (e: CancellationException) { throw e } catch (_: Exception) { doc = null; failed = true }
        finally { loading = false }
    }
    if (failed) TextButton(onClick = { refresh++ }) { Text("Retry Fediverse replies") }
    if (doc == null && loading && !local) LinearProgressIndicator(Modifier.fillMaxWidth())
    val data = doc ?: return
    val parents = remember(data) {
        data.items(if (local) "items" else "comments")
            .filter { it.readableRemote() }.distinctBy { it.getInt("id") }
            .associateBy { it.getInt("id") }
    }
    val branches = remember(parents) { RemoteBranches(parents.mapValues { it.value.optInt("parent_id") }) }
    val hidden = remember(branches, collapsed) { branches.descendants(collapsed) }
    val depths = remember(branches) { branches.ordered() }
    val comments = depths.keys.filterNot { it in hidden }.map { parents.getValue(it) }
    fun collapseFor(comment: Int) = RemoteCollapse(comment in collapsed,
        toggle = { collapsed = if (comment in collapsed) collapsed - comment else collapsed + comment },
        branch = { collapsed = collapsed + branches.root(comment) })
    if (local) {
        val active = embedded?.parent
        LaunchedEffect(data, active) {
            if (active != null && active !in parents) embedded?.close(active)
        }
        if (comments.isNotEmpty() && LocalFederation.current.viewer.canVoteHere())
            Text("Voting on these replies shares your fediverse address with the other server.",
                style = MaterialTheme.typography.bodySmall)
        comments.forEach { c ->
            key(c.getInt("id")) {
                LocalReply((active ?: focus) == c.getInt("id")) {
                    RemoteObject(api, c, base, collapseFor(c.getInt("id")), parents[c.optInt("parent_id")],
                        depth = depths[c.getInt("id")] ?: 0, embedded = embedded) { refresh++ }
                }
            }
        }
    } else {
        val state = rememberLazyListState()
        val scope = rememberCoroutineScope()
        val positions = comments.mapIndexed { i, c -> c.getInt("id") to i + 1 }.toMap()
        LaunchedEffect(focus) {
            focus?.let { positions[it] }?.let { state.scrollToItem(it) }
        }
        PullToRefreshBox(isRefreshing = loading, onRefresh = { if (!loading) refresh++ }, modifier = Modifier.fillMaxSize()) {
            LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(bottom = 72.dp)) {
                item { RemoteObject(api, data.getJSONObject("post"), base) { refresh++ } }
                items(comments, key = { it.getInt("id") }) { item ->
                    val parent = item.optInt("parent_id")
                    RemoteObject(api, item, base, collapseFor(item.getInt("id")), parents[parent], depth = depths[item.getInt("id")] ?: 0, jump = {
                        positions[parent]?.let { index -> scope.launch { state.animateScrollToItem(index) } }
                    }) { refresh++ }
                }
            }
            val roots = comments.mapIndexedNotNull { index, item ->
                (index + 1).takeIf { depths[item.getInt("id")] == 0 }
            }
            if (roots.isNotEmpty()) JumpControl(enabled = !loading) {
                if (!state.isScrollInProgress) {
                    val next = roots.firstOrNull { it > state.firstVisibleItemIndex } ?: 0
                    scope.launch { state.animateScrollToItem(next) }
                }
            }
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun RemoteObject(api: PublicReader, obj: JSONObject, base: String, collapse: RemoteCollapse? = null,
                         parent: JSONObject? = null, jump: (() -> Unit)? = null,
                         depth: Int = 0, embedded: EmbeddedReply? = null, refresh: () -> Unit) {
    val viewer = LocalFederation.current.viewer
    val id = obj.getInt("id")
    val comment = collapse != null
    val target = VoteDestination(base.substringAfterLast('/').toInt(), id.takeIf { comment }, base.startsWith("federation/local/"))
    val draftKey = remoteDraftKey(viewer?.id ?: 0, base, target.comment)
    val writes = LocalWrites.current
    val login = LocalVoteLogin.current
    val disclosure = remember(obj, collapse?.collapsed) { RemoteDisclosure(obj) }
    var inlineReply by remember(draftKey) { mutableStateOf(false) }
    val replying = if (embedded == null) inlineReply else embedded.parent == id && !disclosure.hidden
    fun closeReply() {
        if (embedded == null) inlineReply = false else embedded.close(id)
    }
    var failed by remember(draftKey) { mutableStateOf(false) }
    var userVote by remember(obj) { mutableIntStateOf(obj.optInt("user_vote")) }
    val busy = writes.pending[draftKey] == true
    fun send(vote: Int, toggle: Boolean = true) {
        if (writes.pending[draftKey] == true || viewer?.verifiedSession != true ||
            (disclosure.hidden || !viewer.canVoteHere() || (!toggle && userVote == vote))) return
        writes.pending[draftKey] = true
        failed = false
        writes.scope.launch {
            try {
                    val path = if (comment) "federation/comments/$id" else base
                    val value = if (userVote == vote && toggle) 0 else vote
                    api.call("$path/vote", body = JSONObject().put("value", value))
                    userVote = value
                refresh()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
            finally { writes.pending.remove(draftKey) }
        }
    }
    val nested = obj.optInt("parent_id") > 0 || obj.optInt("local_parent_id") > 0
    val level = depth.coerceIn(if (nested) 1 else 0, 4)
    val inset = if (base.startsWith("federation/local/")) 0.dp else 16.dp
    Column(Modifier.fillMaxWidth().padding(horizontal = inset).discussionIndent(level).padding(top = 6.dp)) {
        if (nested) {
            val name = parent?.optJSONObject("author")?.string("handle")
            val label = when {
                !name.isNullOrBlank() && parent !== obj -> "Replying to $name"
                obj.optInt("local_parent_id") > 0 -> "Reply to local comment #" + obj.optInt("local_parent_id")
                else -> "Reply to an unavailable comment"
            }
            val link = jump != null && !name.isNullOrBlank() && parent !== obj
            Text(label, style = MaterialTheme.typography.labelMedium,
                color = if (link) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = if (link) Modifier.clickable { jump?.invoke() }.padding(vertical = 6.dp) else Modifier)
        }
        val gestures = if (collapse == null) Modifier.fillMaxWidth().combinedClickable(
            onClick = {}, onDoubleClick = {
                if (!disclosure.hidden && !busy) {
                    if (viewer == null) login(target)
                    else if (viewer.canVoteHere() && userVote != 1) send(1, toggle = false)
                }
            }
        ) else commentGestures(
            collapsed = collapse.collapsed,
            readable = !disclosure.hidden,
            viewer = viewer,
            signIn = { login(target) },
            toggle = collapse.toggle,
            collapseThread = collapse.branch,
            upvote = {
                if (busy || userVote == 1) false
                else {
                    send(1, toggle = false)
                    true
                }
            },
        )
        if (collapse == null) RemoteHeading(obj)
        else Column(gestures.heightIn(min = 36.dp), verticalArrangement = Arrangement.Center) {
            Text(obj.optJSONObject("author")?.string("handle").orEmpty(),
                style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (obj.optBoolean("is_own") && obj.string("delivery_state").isNotBlank())
                Text("Delivery: " + obj.string("delivery_state"), style = MaterialTheme.typography.bodySmall)
        }
        if (collapse?.collapsed == true) {
            TextButton(collapse.toggle) { Text("Expand") }
            HorizontalDivider()
            return@Column
        }
        RemoteContent(obj, disclosure, comment = comment,
            gestures = gestures.padding(vertical = 5.dp))
        if (!comment) {
            FederationCounts(obj)
            if (viewer.canVoteHere()) Text("Voting shares your fediverse address with the other server.",
                style = MaterialTheme.typography.bodySmall)
        }
        else obj.sourceLabel()?.let { Text(it, style = MaterialTheme.typography.labelMedium) }
        DiscussionActions {
            if (viewer == null || viewer.verifiedSession && (embedded == null || !disclosure.hidden)) {
                TextButton({
                    if (viewer == null) login(target)
                    else if (embedded != null) embedded.open(id)
                    else inlineReply = true
                }, enabled = !busy) { Text("Reply") }
            }
            if (!disclosure.hidden && (viewer == null || viewer.canVoteHere())) {
                DiscussionVotes(draftKey, Vote(obj.optInt("score"), userVote), !busy, false) { direction ->
                    if (viewer == null) login(target) else send(direction)
                }
            }
        }
        if (replying && viewer?.verifiedSession == true) {
            if (embedded != null) DisposableEffect(embedded) {
                embedded.presenting = true
                onDispose { embedded.presenting = false }
            }
            key(draftKey) {
                Composer(api, viewer.id, target.post, target.comment ?: 0, federated = true,
                    contextTitle = if (disclosure.hidden) null else if (comment)
                        obj.optJSONObject("author")?.string("handle") else obj.string("title"),
                    contextBody = if (disclosure.hidden) null else obj.string("content"),
                    close = ::closeReply, sent = { refresh() }, remoteBase = base)
            }
        } else if (failed) Text("Couldn’t send. Please try again.")
        HorizontalDivider()
    }
}

@Composable
internal fun FederationSources(api: PublicReader, community: Int) {
    val path = "federation/communities/$community/sources"
    val scope = rememberCoroutineScope()
    var address by remember(path) { mutableStateOf("") }
    var sources by remember(path) { mutableStateOf(emptyList<JSONObject>()) }
    var busy by remember(path) { mutableStateOf(false) }
    var failed by remember(path) { mutableStateOf(false) }
    suspend fun load() { sources = api.call(path).items() }
    LaunchedEffect(path) {
        try { load() } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
    }
    fun update(existing: JSONObject?) {
        if (busy) return
        busy = true
        failed = false
        scope.launch {
            try {
                val group = existing ?: api.call("federation/groups/resolve", body = JSONObject().put("handle", address.trim()))
                require(existing != null || !group.optBoolean("sensitive", true))
                api.call(path, body = JSONObject().put("group_id", group.getInt("id")).put("enabled", existing == null))
                if (existing == null) address = ""
                load()
            } catch (e: CancellationException) { throw e } catch (_: Exception) { failed = true }
            finally { busy = false }
        }
    }
    sources.forEach { group ->
        TextButton({ update(group) }, enabled = !busy) { Text("Remove " + group.string("handle")) }
    }
    OutlinedTextField(address, { address = it }, label = { Text("Community address or HTTPS URL") })
    TextButton({ update(null) }, enabled = !busy && address.isNotBlank()) { Text("Add source") }
    if (failed) Text("Couldn’t load or update community sources.")
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun LocalReply(focus: Boolean, content: @Composable () -> Unit) {
    val requester = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    Box(Modifier.bringIntoViewRequester(requester)) { content() }
    LaunchedEffect(focus) {
        if (focus) {
            withFrameNanos { }
            requester.bringIntoView()
        }
    }
}
