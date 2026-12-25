package com.anoncracy.android

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun RemoteCard(
    post: JSONObject,
    compact: Boolean = false,
    saved: Boolean = false,
    openCommunity: ((String) -> Unit)? = null,
    open: (Int) -> Unit = LocalOpenRemote.current,
) {
    if (!post.safeRemote()) return
    val id = post.getInt("id")
    val openDiscussion = { open(id) }
    val disclosure = remember(post) { RemoteDisclosure(post) }
    val title = post.string("title").takeUnless { disclosure.coversTitle && disclosure.hidden }
    val community = post.string("local_community_name").takeIf { it.matches(Regex("[a-zA-Z0-9_-]+")) }.orEmpty()
    val source = post.optJSONObject("group")?.string("domain").orEmpty().ifBlank { "Fediverse" }
    val author = post.optJSONObject("author")?.string("handle").orEmpty().removeSuffix("@$source")
    val body: @Composable () -> Unit = {
        if (disclosure.hidden) {
            TextButton({ disclosure.hidden = false }) { Text("Reveal spoiler") }
        } else {
            // Keep the publisher visible even when the server has no image.
            val article = remember(post) { post.peerArticle() }
            val video = remember(article) { article?.youtubeEmbed() }
            FeedBody(if (video == null) article?.publisher else null, post.string("content")) {
                if (article != null && video != null)
                    RemoteYouTube(post, article, video, compact, detail = false)
                else FederationPreview(post, detail = false, article = article)
            }
        }
    }
    if (compact) {
        CompactFeedCard(title, openDiscussion, {
            if (saved && !disclosure.hidden) RemoteBookmark(post)
        }) {
            Text(source, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            body()
        }
        return
    }
    FeedCard(
        title = title,
        open = openDiscussion,
        header = {
            FeedHeader(
                community = if (community.isBlank()) "Fediverse" else "a/$community",
                author = author,
                posted = post.string("published_at"),
                openCommunity = openCommunity?.takeIf { community.isNotBlank() }?.let { openLocal ->
                    { openLocal(community) }
                },
                source = source,
            )
            if (post.optBoolean("is_own") && post.string("delivery_state").isNotBlank())
                Text("Delivery: " + post.string("delivery_state"), style = MaterialTheme.typography.bodySmall)
        },
        body = body,
        replies = post.optInt("comment_count"),
        votes = { if (!disclosure.hidden) RemoteFeedVotes(post) },
        share = { if (!disclosure.hidden) RemoteShare(post) },
        bookmark = { if (!disclosure.hidden) RemoteBookmark(post) },
        more = { if (!disclosure.hidden) RemoteMore(post) },
    )
}

private fun JSONObject.discussionUrl(): String {
    val group = optJSONObject("group")
    val name = string("local_community_name").ifBlank {
        group?.string("handle").orEmpty().substringBefore('@')
    }
    return remoteShareUrl(getInt("id"), name, group?.string("domain").orEmpty(),
        string("title").takeUnless { RemoteDisclosure(this).hidden })
}

@Composable
internal fun RemoteShare(post: JSONObject) {
    ShareAction(remember(post) { post.discussionUrl() })
}

@Composable
private fun RemoteFeedVotes(post: JSONObject) {
    val id = post.getInt("id")
    val writes = LocalWrites.current
    val member = LocalFederation.current.viewer
    val login = LocalVoteLogin.current
    val path = "federation/threads/$id/vote"
    val value = writes.posts.results[path] ?: post.vote()
    var pending by remember(post) { mutableIntStateOf(0) }
    fun cast(direction: Int) {
        writes.scope.launch { writes.posts.cast(path, value, direction) }
    }
    DiscussionVotes(path, value, writes.posts.busy[path] != true && (member == null || member.canVoteHere()),
        writes.posts.failures[path] == true) { direction ->
        when {
            member == null -> login(VoteDestination(id, null, false))
            writes.votingDisclosed -> cast(direction)
            else -> pending = direction
        }
    }
    if (pending != 0) AlertDialog(
        onDismissRequest = { pending = 0 },
        title = { Text("Vote on a Fediverse post?") },
        text = { Text("Voting shares your Fediverse address with the other server.") },
        confirmButton = {
            TextButton({
                writes.votingDisclosed = true
                cast(pending)
                pending = 0
            }) { Text("Vote") }
        },
        dismissButton = { TextButton({ pending = 0 }) { Text("Cancel") } },
    )
}

@Composable
internal fun RemoteBookmark(post: JSONObject) {
    val writes = LocalWrites.current
    val viewer = LocalFederation.current.viewer
    val login = LocalVoteLogin.current
    val id = post.getInt("id")
    val path = "federation/threads/$id/bookmark"
    val saved = writes.posts.bookmarks[id] ?: post.optBoolean("is_bookmarked")
    BookmarkButton(saved, writes.pending[path] != true, writes.posts.failures[path] == true) {
        if (viewer == null) login(VoteDestination(id, null, false))
        else if (writes.pending[path] != true) {
            writes.pending[path] = true
            writes.scope.launch {
                try {
                    val response = writes.api.call(path, body = JSONObject().put("saved", !saved), method = "PUT")
                    writes.posts.bookmarks[id] = response.getBoolean("saved")
                    writes.posts.failures.remove(path)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    writes.posts.failures[path] = true
                } finally {
                    writes.pending.remove(path)
                }
            }
        }
    }
}

@Composable
internal fun RemoteMore(post: JSONObject, threadId: Int? = null) {
    var expanded by remember(post) { mutableStateOf(false) }
    var unavailable by remember(post) { mutableStateOf(false) }
    Box {
        IconButton({ expanded = true }) {
            Icon(painterResource(R.drawable.ic_more), contentDescription = "Post actions")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            Column(Modifier.widthIn(max = 260.dp).padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text("Fediverse", style = MaterialTheme.typography.labelLarge)
                post.optJSONObject("group")?.let { Text(it.string("handle"), style = MaterialTheme.typography.bodySmall) }
                post.optJSONObject("author")?.let { Text(it.string("handle"), style = MaterialTheme.typography.bodySmall) }
                (post.opt("source_score") as? Number)?.let {
                    Text("Source score ${it.toInt()}", style = MaterialTheme.typography.bodySmall)
                }
            }
            val context = LocalContext.current
            post.originalDiscussion(threadId)?.let { original ->
                DropdownMenuItem(text = { Text("View original on ${original.host}") }, onClick = {
                    expanded = false
                    unavailable = !context.showInAppTab(original.url)
                })
            }
            DropdownMenuItem(text = { Text("Copy discussion link") }, onClick = {
                expanded = false
                context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(
                    android.content.ClipData.newPlainText("Anoncracy discussion", post.discussionUrl())
                )
            })
        }
    }
    if (unavailable) AlertDialog(
        onDismissRequest = { unavailable = false },
        text = { Text("No browser with in-app tabs is available.") },
        confirmButton = { TextButton({ unavailable = false }) { Text("OK") } },
    )
}

// The attachment is always distinct from the discussion menu action. A still
// without an article never links out to the peer's thread or media file.
@Composable
internal fun RemoteAttachment(post: JSONObject) {
    if (!post.safeRemote()) return
    val article = remember(post) { post.peerArticle() }
    if (article == null) {
        FederationPreview(post, detail = true)
        return
    }
    val video = remember(article) { article.youtubeEmbed() }
    if (video != null) {
        RemoteYouTube(post, article, video, compact = false, detail = true)
        return
    }
    ArticleAttachment(article.url, article.publisher) { read ->
        FederationPreview(post, detail = true, article = article, open = read)
    }
}
