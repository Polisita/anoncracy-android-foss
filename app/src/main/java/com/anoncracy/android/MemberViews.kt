package com.anoncracy.android

import androidx.compose.ui.semantics.stateDescription

import androidx.compose.ui.graphics.Color

import androidx.compose.ui.graphics.luminance

import android.animation.ValueAnimator
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

internal data class Vote(val score: Int, val direction: Int)

internal fun JSONObject.vote() = Vote(optInt("score"), optInt("user_vote"))

internal class VoteStore(val api: PublicReader, private val viewer: Member?) {
    val bookmarks = mutableStateMapOf<Int, Boolean>()

    val results = mutableStateMapOf<String, Vote>()
    val busy = mutableStateMapOf<String, Boolean>()
    val failures = mutableStateMapOf<String, Boolean>()

    suspend fun cast(path: String, initial: Vote, direction: Int, toggle: Boolean = true) {
        if (!viewer.canVoteHere()) { failures[path] = true; return }
        val current = (results[path] ?: initial).direction
        if (busy[path] == true || (!toggle && current == direction)) return
        busy[path] = true
        failures.remove(path)
        try {
            val value = if (current == direction) 0 else direction
            val result = api.call(path, body = JSONObject().put("value", value))
            // Some peers acknowledge a vote without a score. Read it back from
            // the Anoncracy thread rather than fabricating a new total.
            val state = if (path.startsWith("federation/threads/") &&
                (result.isNull("score") || result.isNull("user_vote"))) {
                api.call(path.removeSuffix("/vote")).getJSONObject("post")
            } else result
            results[path] = Vote(state.getInt("score"), state.getInt("user_vote"))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failures[path] = true
        } finally {
            busy.remove(path)
        }
    }
}

@Composable
internal fun Voting(
    kind: String,
    id: Int,
    initial: Vote,
    store: VoteStore,
    member: Member?,
    signIn: () -> Unit,
) {
    val path = "$kind/$id/vote"
    val value = store.results[path] ?: initial
    val scope = rememberCoroutineScope()
    val failed = store.failures[path] == true
    DiscussionVotes(path, value, store.busy[path] != true && (member == null || member.canVoteHere()), failed) { direction ->
        if (member == null) signIn()
        else scope.launch { store.cast(path, initial, direction) }
    }
}

@Composable
internal fun DiscussionVotes(path: String, value: Vote, enabled: Boolean, failed: Boolean, cast: (Int) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        for (direction in listOf(1, -1)) {
            if (direction < 0)
                Text(value.score.toString(), style = MaterialTheme.typography.labelLarge)
            val label = if (direction == 1) "Upvote" else "Downvote"
            val interaction = remember(path, direction) { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val pressFraction by animateFloatAsState(
                targetValue = if (pressed && ValueAnimator.areAnimatorsEnabled()) 1f else 0f,
                animationSpec = spring(dampingRatio = 0.66f, stiffness = 700f),
                label = "Vote press",
            )
            IconButton(
                interactionSource = interaction,
                enabled = enabled,
                modifier =
                    Modifier.semantics {
                        contentDescription = label
                        selected = value.direction == direction
                    },
                onClick = {
                    cast(direction)
                },
            ) {
                Text(
                    if (direction == 1) "↑" else "↓",
                    modifier = Modifier.graphicsLayer {
                        scaleX = 1f + 0.16f * pressFraction
                        scaleY = scaleX
                        translationY = -direction * 3.dp.toPx() * pressFraction
                        alpha = if (pressed) 0.72f else 1f
                    },
                    color =
                        if (value.direction == direction) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (failed) Text("Vote failed", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun AuthorLink(name: String, moderator: Boolean, open: (String) -> Unit, compact: Boolean = false) {
    if (Regex("[A-Za-z0-9][A-Za-z0-9_-]{1,18}[A-Za-z0-9]").matches(name))
        Text(
            "u/$name",
            Modifier.clickable { open(name) }.padding(vertical = 6.dp)
                .semantics { if (moderator) stateDescription = "Community moderator" },
            style = if (compact) MaterialTheme.typography.labelMedium else LocalTextStyle.current,
            maxLines = if (compact) 1 else Int.MAX_VALUE,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            fontWeight = if (moderator) androidx.compose.ui.text.font.FontWeight.SemiBold else null,
            color = when {
                !moderator -> MaterialTheme.colorScheme.primary
                MaterialTheme.colorScheme.surface.luminance() < 0.4f -> Color(0xFF5EEAD4)
                else -> Color(0xFF00665B)
            },
        )
}

@Composable
internal fun TabStrip(labels: List<String>, active: String, choose: (String) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        labels.forEach { label ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                TextButton(
                    onClick = { choose(label) },
                    modifier = Modifier.semantics { selected = active == label },
                ) {
                    Text(
                        label,
                        color =
                            if (active == label) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (active == label)
                    HorizontalDivider(
                        Modifier.width(28.dp),
                        color = MaterialTheme.colorScheme.primary,
                    )
            }
        }
    }
}

@Composable
internal fun DataPage(
    api: PublicReader,
    path: String,
    query: Map<String, String> = emptyMap(),
    content: @Composable (JSONObject) -> Unit,
) {
    var attempt by remember { mutableIntStateOf(0) }
    var data by remember(path, query) { mutableStateOf<JSONObject?>(null) }
    var error by remember(path, query) { mutableStateOf(false) }
    LaunchedEffect(path, query, attempt) {
        error = false
        try {
            data = api.call(path, query)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = true
        }
    }
    when {
        error -> TextButton(onClick = { attempt++ }) { Text("Retry loading") }
        data == null -> LinearProgressIndicator()
        else -> content(data!!)
    }
}

@Composable
internal fun Pages(
    api: PublicReader,
    path: String,
    query: Map<String, String>,
    empty: String,
    filter: (JSONObject) -> Boolean = { true },
    favoriteCommunityIds: Set<Int>? = null,
    rankedItemId: String? = null,
    resolvedFeedSort: String? = null,
    onPage: (JSONObject) -> Unit = {},
    header: (@Composable () -> Unit)? = null,
    row: @Composable (JSONObject) -> Unit,
) {
    val federation = LocalFederation.current
    key(path, query, favoriteCommunityIds != null, federation.viewer?.id) {
        var cursor by remember { mutableStateOf<Pair<String, String>?>(null) }
        var next by remember { mutableStateOf<Pair<String, String>?>(null) }
        var itemIds by remember { mutableStateOf(emptyList<Int>()) }
        var ordered by remember { mutableStateOf(emptyList<FeedEntry<JSONObject>>()) }
        var records by remember { mutableStateOf(emptyList<JSONObject>()) }
        // Restore the visible rows from the current authenticated API. Saving just
        // the page depth avoids retaining private records, reveals or stale cursors.
        val position = rememberLazyListState()
        var depth by rememberSaveable { mutableIntStateOf(1) }
        var loaded by remember { mutableIntStateOf(0) }
        var attempt by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        var failed by remember { mutableStateOf(false) }
        LaunchedEffect(cursor, attempt) {
            failed = false
            loading = true
            try {
                val seenIds = if (cursor != null && rankedItemId != null) {
                    if (path == "feed") itemIds.joinToString(",") else records.filter(filter).map { it.optInt(rankedItemId) }
                        .filter { it in 1..999999999 }.takeLast(200).joinToString(",")
                } else ""
                val pageQuery = if (cursor != null && resolvedFeedSort != null && "default_sort" in query)
                    query - "default_sort" + mapOf("sort" to resolvedFeedSort, "period" to "all")
                else query
                val page =
                    api.call(
                        path,
                        pageQuery + (if (seenIds.isEmpty()) emptyMap() else mapOf("after_ids" to seenIds)) +
                            listOfNotNull(cursor).toMap(),
                    )
                if (path == "feed") {
                    val batch = page.items()
                    federation.acceptFeedStatus(page.feedFlag())
                    val entries = page.orderedFeed(batch) { it.getInt("post_id") }
                    ordered = ordered.appending(entries) { it.getInt("post_id") }
                    itemIds = (itemIds + batch.map { it.getInt("post_id") }).takeLast(200)
                }
                onPage(page)
                val searchId = if (path == "search") when (query["type"]) {
                    "posts" -> "post_id"
                    "comments" -> "comment_id"
                    "communities" -> "community_id"
                    "people" -> "user_id"
                    else -> null
                } else null
                if (path != "feed") records =
                    (records +
                            page.items("pinned") +
                            page.items("summaries").ifEmpty {
                                page.items(
                                    if (path == "search") query["type"] ?: "posts" else "items"
                                )
                            })
                        .distinctBy {
                            when {
                                searchId != null && it.has(searchId) -> it.getString(searchId)
                                it.has("comment_id") -> "c" + it.getInt("comment_id")
                                (path == "feed" || path.endsWith("/history")) && it.has("post_id") -> "p" + it.getInt("post_id")
                                it.has("id") -> it.getString("id")
                                else -> it.toString()
                            }
                        }
                next = page.string("next_cursor").takeIf { it.isNotEmpty() }?.let { "cursor" to it }?.takeUnless { it == cursor }
                if (path in listOf("elections", "communities") && next == null) {
                    val offset = page.optInt("offset") + page.optInt("limit")
                    if (offset > 0 && offset < page.optInt("total") && cursor != ("offset" to offset.toString()))
                        next = "offset" to offset.toString()
                    if (favoriteCommunityIds != null && next != null) cursor = next
                }
                loaded++
                if (loaded < depth && next != null) cursor = next else depth = loaded
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed = true
            } finally {
                loading = false
            }
        }
        val filtered = records.filter(filter)
        val visible =
                if (favoriteCommunityIds == null) filtered
                else
                    filtered.sortedByDescending {
                        it.optInt("community_id") in favoriteCommunityIds
                    }
        val recheckFederation = LocalFederation.current.recheck
        val saved = path == "feed" && query["saved"] == "true"
        val remoteBookmarks = if (saved) LocalWrites.current.posts.bookmarks else null
        val feed = if (path == "feed") ordered.filter { entry ->
            entry.local?.let(filter) ?: (federation.enabled &&
                remoteBookmarks?.get(entry.remote!!.getInt("id")) != false)
        } else visible.map { FeedEntry(it, null) }
        // A temporary loading row would clamp a restored list position to zero.
        if (loaded < depth) {
            if (failed) TextButton(onClick = { attempt++ }) { Text("Retry loading") }
            else LinearProgressIndicator()
        } else LazyColumn(state = position) {
            if (header != null) item { header() }
            items(feed, key = if (path == "feed") { entry -> entry.key { it.getInt("post_id") } } else null) {
                if (it.local != null) row(it.local)
                else RemoteCard(it.remote!!, compact = true, saved = saved)
                HorizontalDivider()
            }
            item {
                when {
                    failed -> TextButton(onClick = {
                        if (path == "feed") recheckFederation()
                        attempt++
                    }) { Text("Retry loading") }
                    loading -> LinearProgressIndicator()
                    next != null -> TextButton(onClick = { cursor = next }) { Text("Load more") }
                    feed.isEmpty() -> Text(empty, Modifier.padding(16.dp))
                }
            }
        }
    }
}

@Composable
internal fun BrowseOrderMenu(
    sorts: List<String>,
    sort: String,
    period: String,
    selectSort: (String) -> Unit,
    selectPeriod: (String) -> Unit,
) {
    var choosing by remember { mutableStateOf("") }
    val periods = mapOf(
        "all" to "All time", "hour" to "Past hour", "day" to "Past 24 hours",
        "week" to "Past 7 days", "month" to "Past 30 days", "year" to "Past year",
    )
    Row {
        Box {
            TextButton(onClick = { choosing = "sort" }) { Text(sort) }
            DropdownMenu(choosing == "sort", { choosing = "" }) {
                sorts.forEach { order ->
                    DropdownMenuItem(text = { Text(order) }, onClick = {
                        selectSort(order)
                        if (order !in listOf("Top", "Controversial")) selectPeriod("all")
                        choosing = ""
                    })
                }
            }
        }
        if (sort in listOf("Top", "Controversial")) Box {
            TextButton(onClick = { choosing = "period" }) { Text(periods.getValue(period)) }
            DropdownMenu(choosing == "period", { choosing = "" }) {
                periods.forEach { (value, label) ->
                    DropdownMenuItem(text = { Text(label) }, onClick = {
                        selectPeriod(value)
                        choosing = ""
                    })
                }
            }
        }
    }
}

@Composable
internal fun Profile(api: PublicReader, name: String, member: Member?, openPost: (Int) -> Unit, openComment: (Int, Int) -> Unit, edit: () -> Unit, message: () -> Unit) {
    var tab by rememberSaveable(name) { mutableStateOf("Overview") }
    var sort by rememberSaveable(name) { mutableStateOf("New") }
    var period by rememberSaveable(name) { mutableStateOf("all") }
    DataPage(api, "users/by-name/$name", mapOf("include_inactive" to "true")) { p ->
        val id = p.getInt("user_id")
        val blocked = LocalFilters.current.blocks(id)
        if (member != null && member.id != id && (blocked || (p.isMature() && member.nsfw == SensitiveChoice.Hide))) {
            ProfileSafety(api, id, name)
        }
        if (blocked) {
            Text("Blocked account · u/$name")
            return@DataPage
        }
        if (p.isMature() && member?.id != id && member.nsfw == SensitiveChoice.Hide) {
            Text("Hidden by your content settings")
            return@DataPage
        }
        Column(Modifier.padding(horizontal = 16.dp)) {
            val closed = p.optBoolean("is_closed")
            val sensitive = p.isMature()
            if (sensitive) NsfwBadge()
            var revealed by remember(id, member, sensitive) { mutableStateOf(member.nsfw == SensitiveChoice.Show) }
            val showIdentity = !closed && (!sensitive || revealed)
            val avatar = if (showIdentity) api.imagePreview(p.string("avatar_url")) else null
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(52.dp).clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.secondaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(name.take(2).uppercase(), Modifier.clearAndSetSemantics {},
                        style = MaterialTheme.typography.titleMedium)
                    if (avatar != null) AsyncImage(
                        model = avatar, imageLoader = api.images, contentDescription = null,
                        contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(),
                    )
                }
                Column(Modifier.weight(1f).padding(start = 12.dp)) {
                    Text(
                        p.string("display_name").takeIf { showIdentity && it.isNotBlank() } ?: "u/$name",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    if (showIdentity) Text("u/$name · " + p.optInt("karma") + " karma")
                    if (closed) Text("Closed account")
                    if (p.optBoolean("is_permanently_banned")) Text("Permanently banned")
                }
                if (sensitive && !revealed) {
                    TextButton(onClick = { revealed = true }) { Text("View profile") }
                } else if (member?.id == id) TextButton(onClick = edit) { Text("Edit profile") }
                else if (p.optBoolean("is_available", true) &&
                    !p.optBoolean("is_closed") && !p.optBoolean("is_permanently_banned") &&
                    !p.optBoolean("is_blocked")) {
                    TextButton(onClick = message) { Text("Message") }
                }
            }
            if (member != null && member.id != id && !closed) ProfileSafety(api, id, name)
            if (sensitive && !revealed) {
                if (!closed && member.nsfw == SensitiveChoice.Blur)
                    SensitiveCover(api, p.string("bio"), api.imagePreview(p.string("avatar_url"))) { revealed = true }
                return@Column
            }
            TabStrip(listOf("Overview", "Posts", "Comments", "About", "Service"), tab) {
                tab = it
                if (tab == "Overview" && sort == "Controversial") {
                    sort = "New"
                    period = "all"
                }
            }
            if (tab == "About")
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (!closed) Text(
                        p.string("bio").ifBlank { "No bio yet" },
                        Modifier.padding(vertical = 8.dp),
                    )
                    p.items("badges").forEach { Text(it.string("label")) }
                    p.items("moderator_of").forEach {
                        Text("Moderator of a/" + it.string("community_name"))
                    }
                    p.items("active_in").forEach {
                        Text("Active in a/" + it.string("community_name"))
                    }
                }
            else if (tab == "Service")
                Pages(api, "users/$id/candidacies", emptyMap(), "No election history") {
                    Text(
                        "a/" + it.string("community_name") + " · " + it.string("outcome"),
                        Modifier.padding(12.dp),
                    )
                }
            else {
                val sorts = listOf("New", "Top", "Hot") +
                    if (tab == "Overview") emptyList() else listOf("Controversial")
                BrowseOrderMenu(sorts, sort, period, { sort = it }, { period = it })
                Pages(
                    api,
                    "users/$id/history",
                    mapOf(
                        "kind" to tab.lowercase(),
                        "sort" to sort.lowercase(),
                        "period" to period,
                        "limit" to "20",
                    ),
                    "No contributions",
                    rankedItemId = when {
                        sort == "New" || tab == "Overview" -> null
                        tab == "Posts" -> "post_id"
                        else -> "comment_id"
                    },
                    filter = { with(api) { it.visible(member.nsfw) } },
                ) {
                    Column(
                        Modifier.fillMaxWidth()
                            .clickable {
                                val post = it.getInt("post_id")
                                val comment = it.optInt("comment_id")
                                if (comment > 0) openComment(post, comment) else openPost(post)
                            }
                            .padding(vertical = 12.dp)
                    ) {
                        Text(
                            it.string("title").ifBlank { it.string("post_title") },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (it.isMature()) NsfwBadge()
                        if (it.has("comment_id")) SensitiveBody(api, it, it.isMature(), it.string("content")) {
                            Text(it.string("content"), maxLines = 3)
                        }
                    }
                }
            }
        }
    }
}
