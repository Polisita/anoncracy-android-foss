package com.anoncracy.android

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
internal fun Bookmark(
    api: PublicReader,
    store: VoteStore,
    id: Int,
    initial: Boolean,
    member: Member?,
    signIn: () -> Unit,
) {
    val saved = store.bookmarks[id] ?: initial
    val path = "posts/$id/bookmark"
    val scope = rememberCoroutineScope()
    var error by remember(id) { mutableStateOf(false) }
    BookmarkButton(saved, store.busy[path] != true, error) {
        if (member == null) signIn()
        else scope.launch {
            store.busy[path] = true
            try {
                api.call(path, body = JSONObject(), method = if (saved) "DELETE" else "POST")
                store.bookmarks[id] = !saved
                error = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                error = true
            } finally {
                store.busy.remove(path)
            }
        }
    }
}

@Composable
internal fun BookmarkButton(saved: Boolean, enabled: Boolean, failed: Boolean, toggle: () -> Unit) {
    IconButton(onClick = toggle, enabled = enabled) {
        Icon(
            androidx.compose.ui.res.painterResource(if (saved) R.drawable.ic_bookmarked else R.drawable.ic_bookmark),
            contentDescription = if (failed) "Retry bookmark" else if (saved) "Unsave" else "Save",
            modifier = Modifier.size(20.dp),
            tint = when {
                failed -> MaterialTheme.colorScheme.error
                saved -> MaterialTheme.colorScheme.primary
                else -> LocalContentColor.current
            },
        )
    }
}

@Composable
internal fun SavedPosts(
    api: PublicReader,
    store: VoteStore,
    member: Member?,
    signIn: () -> Unit,
    open: (Int) -> Unit,
) {
    if (member == null) {
        TextButton(onClick = signIn) { Text("Sign in to see saved posts") }
        return
    }
    var resolvedSort by remember(member.id) { mutableStateOf("saved") }
    Text("Saved", Modifier.padding(16.dp), style = MaterialTheme.typography.headlineSmall)
    Pages(
        api,
        "feed",
        mapOf("saved" to "true", "sort" to "saved", "unified" to "true", "limit" to "20"),
        "No saved posts",
        resolvedFeedSort = resolvedSort,
        rankedItemId = if (resolvedSort in listOf("new", "saved", "relevance")) null else "post_id",
        onPage = { resolvedSort = it.string("sort").ifBlank { resolvedSort } },
        filter = { with(api) { it.visible(member.nsfw) } && store.bookmarks[it.optInt("post_id")] != false },
    ) {
        val post = remember(it) { with(api) { it.post() } }
        FeedPreview(api, post, open) {
            Bookmark(api, store, post.id, true, member, signIn)
        }
    }
}

@Composable
private fun FeedPreview(
    api: PublicReader,
    post: Post,
    open: (Int) -> Unit,
    action: @Composable () -> Unit = {},
) {
    if (LocalFilters.current.hides(post)) return
    CompactFeedCard(post.title, { open(post.id) }, action) {
        if (post.sensitive) NsfwBadge()
        SensitiveBody(api, post, post.sensitive, post.body, post.images.firstOrNull()?.preview) {
            FeedBody(post.article?.publisher, post.body) {
                PostImages(api, post, previewOnly = true)
            }
        }
    }
}

@Composable
internal fun RecentlyViewed(api: PublicReader, member: Member?, open: (Int) -> Unit) {
    var ids by remember(member?.id) { mutableStateOf(api.history(member)) }
    var confirm by rememberSaveable(member?.id) { mutableStateOf(false) }
    var limit by rememberSaveable(member?.id) { mutableIntStateOf(10) }
    var attempt by remember(member?.id) { mutableIntStateOf(0) }
    val resolved = remember(member?.id) { mutableStateMapOf<Int, Post?>() }
    var failed by remember(member?.id) { mutableStateOf(false) }
    var loading by remember(member?.id) { mutableStateOf(true) }
    val page = ids.take(limit)
    LaunchedEffect(page, member?.id, attempt) {
        loading = true
        failed = false
        for (batch in page.filterNot { resolved.containsKey(it) }.chunked(3)) {
            batch.map { id ->
                async {
                    try {
                        val record = api.call("posts/$id")
                        val post = with(api) {
                            if (record.optInt("post_id") == id && record.optJSONObject("community") != null && record.visible(member.nsfw))
                                record.post()
                            else null
                        }
                        resolved[id] = post
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: HttpFailure) {
                        if (e.status in listOf(403, 404, 410, 451)) resolved[id] = null
                        else failed = true
                    } catch (e: Exception) {
                        failed = true
                    }
                }
            }.awaitAll()
        }
        loading = false
    }
    fun save(updated: List<Int>) {
        api.storeHistory(member, updated)
        ids = updated
    }
    Row {
        Text(
            "Recently viewed",
            Modifier.weight(1f).padding(12.dp),
            style = MaterialTheme.typography.titleLarge,
        )
        if (ids.isNotEmpty()) TextButton(onClick = { confirm = true }) { Text("Clear history") }
    }
    val posts = page.mapNotNull { resolved[it] }
    val position = rememberLazyListState()
    if (loading && posts.isEmpty()) {
        LinearProgressIndicator()
        return
    }
    LazyColumn(state = position) {
        items(posts, key = { it.id }) { post ->
            Row {
                Column(Modifier.weight(1f)) { FeedPreview(api, post, open) }
                TextButton(onClick = { save(ids - post.id) }) { Text("Remove") }
            }
        }
        item {
            when {
                loading -> LinearProgressIndicator()
                failed -> TextButton(onClick = { attempt++ }) { Text("Retry loading recently viewed") }
                ids.isEmpty() -> Text("No recently viewed posts", Modifier.padding(16.dp))
                posts.isEmpty() -> Text("No recently viewed posts are available", Modifier.padding(16.dp))
            }
            if (!loading && limit < ids.size) TextButton(onClick = { limit += 10 }) { Text("Load more") }
        }
    }
    if (confirm)
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Clear recently viewed?") },
            text = { Text("Remove this account’s discussion history from this device?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        save(emptyList())
                        confirm = false
                    }
                ) {
                    Text("Clear")
                }
            },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } },
        )
}

@Composable
internal fun Discovery(
    api: PublicReader,
    screen: String,
    member: Member?,
    open: (Int) -> Unit,
    community: (String) -> Unit,
    person: (String) -> Unit,
    openComment: (Int, Int) -> Unit,
    scopeId: Int? = null,
    scopeName: String = "",
) {
    val filters = LocalFilters.current
    var scoped by rememberSaveable(scopeId) { mutableStateOf(scopeId != null) }
    var input by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("Posts") }
    var sort by rememberSaveable { mutableStateOf("Relevance") }
    val directory = screen == "Communities"
    val favoriteKey = member?.let { "favorite-communities-" + it.id }
    var favorites by
        remember(favoriteKey) {
            mutableStateOf(
                favoriteKey
                    ?.let { key ->
                        val ids = org.json.JSONArray(api.vault.get(key) ?: "[]")
                        (0 until ids.length()).map { ids.getInt(it) }
                    }
                    .orEmpty()
            )
        }
    var period by rememberSaveable { mutableStateOf("All") }
    var order by rememberSaveable { mutableStateOf("Members") }
    var joined by rememberSaveable { mutableStateOf(false) }
    var suggestions by remember(input, query) { mutableStateOf(emptyList<Pair<String, String>>()) }
    LaunchedEffect(input, query) {
        if (!directory && input.isNotBlank() && input.trim() != query) {
            kotlinx.coroutines.delay(250)
            try {
                val found = api.call("search/suggest", mapOf("q" to input.trim().take(60)))
                suggestions =
                    found
                        .items("communities")
                        .filter { with(api) { it.visible(member.nsfw) } }
                        .map { "a/" to it.string("community_name") } +
                        found
                            .items("people")
                            .filter { filters.allowsSearch("People", it) && with(api) { it.visible(member.nsfw) } }
                            .map { "u/" to it.string("user_name") }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        Text(screen, style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            input,
            { input = it.take(200) },
            singleLine = true,
            label = { Text(if (directory) "Find communities" else "Search Anoncracy") },
            modifier = Modifier.fillMaxWidth(),
            trailingIcon = {
                TextButton(
                    onClick = {
                        query = input.trim()
                        val prefix = query.lowercase()
                        if (prefix.startsWith("u/") || prefix.startsWith("@")) category = "People"
                        if (listOf("a/", "r/", "s/").any { prefix.startsWith(it) })
                            category = "Communities"
                    }
                ) {
                    Text("Go")
                }
            },
        )
        if (suggestions.isNotEmpty())
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                suggestions.take(8).forEach { (prefix, name) ->
                    TextButton(
                        onClick = { if (prefix == "a/") community(name) else person(name) }
                    ) {
                        Text(prefix + name)
                    }
                }
            }
        if (directory) {
            TabStrip(
                (if (joined) listOf("Favorites first") else emptyList()) +
                    listOf("Members", "Active", "New", "Name"),
                order,
            ) {
                order = it
            }
            if (member != null)
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(
                        joined,
                        {
                            joined = it
                            order = if (it) "Favorites first" else "Members"
                        },
                    )
                    Text("Joined communities")
                }
        }
        if (!directory)
            TabStrip(listOf("Posts", "Comments", "Communities", "People"), category) {
                category = it
            }
        val scopeAvailable = scopeId != null && category in listOf("Posts", "Comments")
        if (scopeAvailable) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Checkbox(scoped, onCheckedChange = { scoped = it })
                Text("Only in a/$scopeName", Modifier.clickable { scoped = !scoped })
            }
        }
        if (!directory && category == "Posts" && query.isNotBlank())
            TabStrip(listOf("Relevance", "New", "Top", "Hot", "Comments"), sort) { sort = it }
        if (
            !directory &&
                category == "Posts" &&
                sort in listOf("Top", "Comments") &&
                query.isNotBlank()
        )
            TabStrip(listOf("All", "Hour", "Day", "Week", "Month", "Year"), period) { period = it }
        if (directory || query.isNotEmpty()) {
            val params = mutableMapOf("limit" to "20", "q" to query)
            if (directory) {
                params["sort"] = if (order == "Favorites first") "name" else order.lowercase()
                if (order == "Favorites first") params["limit"] = "100"
                if (joined) params["following"] = "true"
            }
            if (!directory) {
                params["type"] = category.lowercase()
                if (scopeAvailable && scoped) params["community_id"] = scopeId.toString()
                if (category == "Posts") {
                    params["sort"] = sort.lowercase()
                    params["period"] =
                        if (sort in listOf("Top", "Comments")) period.lowercase() else "all"
                }
            }
            Pages(
                api,
                if (directory) "communities" else "search",
                params,
                "No results",
                favoriteCommunityIds =
                    if (directory && joined && order == "Favorites first") favorites.toSet()
                    else null,
                filter = {
                    (directory || filters.allowsSearch(category, it)) && with(api) { it.visible(member.nsfw) }
                },
            ) { item ->
                val kind = if (directory) "Communities" else category
                val title =
                    when (kind) {
                        "Communities" -> "a/" + item.string("community_name")
                        "People" -> "u/" + item.string("user_name")
                        "Comments" -> item.string("post_title")
                        else -> item.string("title")
                    }
                Column(
                    Modifier.fillMaxWidth()
                        .clickable {
                            when (kind) {
                                "Communities" -> community(item.getString("community_name"))
                                "People" -> person(item.getString("user_name"))
                                "Comments" -> openComment(item.getInt("post_id"), item.getInt("comment_id"))
                                else -> open(item.getInt("post_id"))
                            }
                        }
                        .padding(12.dp)
                ) {
                    Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                        Text(
                            title,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        val id = item.optInt("community_id")
                        if (
                            directory &&
                                favoriteKey != null &&
                                item.optBoolean("is_following") &&
                                id > 0
                        ) {
                            val starred = id in favorites
                            IconButton(
                                onClick = {
                                    val updated =
                                        if (starred) favorites - id
                                        else (listOf(id) + favorites).take(100)
                                    api.vault.put(
                                        favoriteKey,
                                        if (updated.isEmpty()) null
                                        else org.json.JSONArray(updated).toString(),
                                    )
                                    favorites = updated
                                },
                                modifier =
                                    Modifier.semantics {
                                        contentDescription =
                                            (if (starred) "Remove " else "Favorite ") +
                                                title +
                                                if (starred) " from favorites" else ""
                                    },
                            ) {
                                Text(
                                    if (starred) "★" else "☆",
                                    style = MaterialTheme.typography.titleLarge,
                                )
                            }
                        }
                    }
                    val details = buildList {
                        when (kind) {
                            "Posts" -> {
                                item.optJSONObject("community")?.string("community_name")?.takeIf { it.isNotBlank() }?.let { add("Post in a/$it") }
                                add(item.string("excerpt_plain"))
                            }
                            "Comments" -> {
                                val author = item.string("author_name")
                                val communityName = item.string("community_name")
                                if (author.isNotBlank() && communityName.isNotBlank()) add("Comment by u/$author in a/$communityName")
                                if (item.optBoolean("author_closed")) add("Closed account")
                                add(item.string("excerpt"))
                            }
                            "People" -> {
                                add(item.string("display_name").takeUnless { it == item.string("user_name") }.orEmpty())
                                if (!item.isNull("karma")) add("${item.optInt("karma")} karma")
                                val roles = item.optJSONArray("moderator_of")
                                if (roles != null && roles.length() > 0)
                                    add("Moderator of " + (0 until roles.length()).joinToString(", ") { "a/" + roles.getString(it) })
                            }
                            "Communities" -> {
                                add(item.string("description"))
                                if (!directory && !item.isNull("member_count")) {
                                    val count = item.optInt("member_count")
                                    add(if (count == 1) "1 member" else "$count members")
                                }
                            }
                        }
                    }
                    if (item.isMature()) NsfwBadge()
                    SensitiveBody(api, item, item.isMature(), details.joinToString(" ")) {
                        for (detail in details.filter { it.isNotBlank() }) Text(
                            detail, maxLines = 2, style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

// JSONObject.getInt can throw, truncate decimals or wrap oversized values.
// A malformed identity must never be used for scoped feeds or follow requests.
private fun JSONObject.communityIdentity(): Int? = when (val value = opt("community_id")) {
    is Int -> value.takeIf { it > 0 }
    is Long -> value.takeIf { it in 1L..Int.MAX_VALUE.toLong() }?.toInt()
    else -> null
}

@Composable
internal fun CommunityPage(
    api: PublicReader,
    name: String,
    member: Member?,
    open: (Int) -> Unit,
    compose: (String) -> Unit,
    membershipChanged: () -> Unit,
    search: (Int) -> Unit,
) {
    if (!name.matches(Regex("[A-Za-z0-9_-]+"))) return
    DataPage(api, "communities/by-name/$name") { initial ->
        var data by remember(initial) { mutableStateOf(initial) }
        val id = data.communityIdentity()
        if (id == null || id != initial.communityIdentity()) {
            Text("Couldn’t load this community. Go back and try again.", Modifier.padding(16.dp))
            return@DataPage
        }
        if (data.isMature()) {
            if (member.nsfw == SensitiveChoice.Hide) {
                Text("Hidden by your content settings")
                return@DataPage
            }
            NsfwBadge()
            var viewed by remember(id, member) { mutableStateOf(false) }
            if (member.nsfw == SensitiveChoice.Blur && !viewed) {
                Text("a/$name", style = MaterialTheme.typography.headlineSmall)
                SensitiveCover(api, data.string("description")) { viewed = true }
                return@DataPage
            }
        }
        var pinned by remember(id, member?.id) { mutableStateOf(emptyList<Post>()) }
        var pinsUnavailable by remember(id, member?.id) { mutableStateOf(false) }
        var pinAttempt by remember(id, member?.id) { mutableIntStateOf(0) }
        LaunchedEffect(id, member?.id, pinAttempt) {
            try {
                pinned = api.call("communities/$id/pinned", arrayResponse = true).items("items")
                    .filter { it.optJSONObject("community")?.optInt("community_id") == id && with(api) { it.visible(member.nsfw) } }
                    .distinctBy { it.getInt("post_id") }
                    .take(3)
                    .map { with(api) { it.post() } }
                pinsUnavailable = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                pinsUnavailable = true
            }
        }
        var sort by rememberSaveable(id) { mutableStateOf("Default order") }
        var defaultSort by rememberSaveable(id) { mutableStateOf("Hot") }
        var period by rememberSaveable(id) { mutableStateOf("all") }
        val effectiveSort = if (sort == "Default order") defaultSort else sort
        var tab by rememberSaveable { mutableStateOf("Posts") }
        var busy by remember { mutableStateOf(false) }
        var issue by remember { mutableStateOf("") }
        var consequences by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        fun change(leave: Boolean, confirmed: Boolean = false) {
            scope.launch {
                busy = true
                try {
                    if (leave && !confirmed) {
                        val a =
                            api.call("communities/$id/leave-consequences")
                                .getJSONArray("consequences")
                        consequences = (0 until a.length()).joinToString("\n") { a.getString(it) }
                    } else {
                        data =
                            api.call(
                                "communities/$id/follow",
                                body = JSONObject(),
                                method = if (leave) "DELETE" else "POST",
                            )
                        membershipChanged()
                    }
                    issue = ""
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    issue = "Couldn’t update membership"
                } finally {
                    busy = false
                }
            }
        }
        Column(Modifier.padding(horizontal = 12.dp)) {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("a/$name", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                TextButton(onClick = { search(id) }) { Text("Search") }
            }
            if (!data.isNull("member_count")) {
                val count = data.getInt("member_count")
                Text(if (count == 1) "1 member" else "$count members")
            }
            if (member != null)
                Row {
                    TextButton(
                        enabled = !busy,
                        onClick = { change(data.optBoolean("is_following")) },
                    ) {
                        Text(if (data.optBoolean("is_following")) "Leave" else "Join")
                    }
                    TextButton(onClick = { compose(name) }) { Text("Create post") }
                }
            if (issue.isNotBlank()) Text(issue)
            TabStrip(listOf("Posts", "About", "Rules"), tab) { tab = it }
            when (tab) {
                "About" -> DataPage(api, "communities/$id") { details ->
                    if (details.isMature() && !data.isMature()) Text("Hidden by your content settings")
                    else if (details.optInt("community_id") == id) CommunityAbout(api, name, details)
                }
                "Rules" ->
                    DataPage(api, "communities/$id/rules") { doc ->
                        LazyColumn {
                            items(doc.items("rules")) {
                                Text(
                                    it.string("title"),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(it.string("description"))
                            }
                        }
                    }
                else -> {
                    BrowseOrderMenu(
                        listOf("Default order", "Hot", "New", "Top", "Rising", "Controversial"),
                        effectiveSort, period, { sort = it }, {
                            if (it != "all" && sort == "Default order") sort = effectiveSort
                            period = it
                        },
                    )
                    Pages(
                        api,
                        "feed",
                        buildMap {
                            put("community_id", id.toString())
                            put("unified", "true")
                            put("limit", "20")
                            if (sort == "Default order") put("default_sort", "hot")
                            else put("sort", sort.lowercase())
                            if (sort != "Default order") put("period", period)
                        },
                        "No posts",
                        filter = { with(api) { it.visible(member.nsfw) } },
                        rankedItemId = if (effectiveSort == "New") null else "post_id",
                        resolvedFeedSort = effectiveSort.lowercase(),
                        header = {
                            if (pinned.isNotEmpty() || pinsUnavailable) {
                                Column {
                                    Text("Pinned discussions", style = MaterialTheme.typography.titleSmall)
                                    for (post in pinned.filterNot(LocalFilters.current::hides)) Text(
                                        (if (post.sensitive) "NSFW · " else "") + post.title,
                                        Modifier.fillMaxWidth().clickable { open(post.id) }.padding(12.dp),
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 2,
                                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                    )
                                    if (pinsUnavailable) TextButton(onClick = { pinAttempt++ }) {
                                        Text("Retry loading pinned discussions")
                                    }
                                    HorizontalDivider()
                                }
                            }
                        },
                        onPage = { page ->
                            if (sort == "Default order") defaultSort =
                                page.string("sort").ifBlank { "hot" }.replaceFirstChar { it.uppercase() }
                        },
                    ) {
                        val post = remember(it) { with(api) { it.post() } }
                        FeedPreview(api, post, open)
                    }
                }
            }
        }
        consequences?.let {
            AlertDialog(
                onDismissRequest = { consequences = null },
                title = { Text("Leave a/$name?") },
                text = { Text(it) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            consequences = null
                            change(true, true)
                        }
                    ) {
                        Text("Leave community")
                    }
                },
                dismissButton = { TextButton(onClick = { consequences = null }) { Text("Cancel") } },
            )
        }
    }
}

@Composable
private fun CommunityAbout(api: PublicReader, name: String, details: JSONObject) {
    val website = androidx.compose.ui.platform.LocalUriHandler.current
    val banner = api.imagePreview(details.string("banner_url"))
    val icon = api.imagePreview(details.string("image_url"))
    val affiliation = details.string("political_affiliation").takeIf { it in setOf("left", "right", "independent") }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
        if (banner != null) item {
            val focus = details.optInt("banner_focus_y", 50).coerceIn(0, 100)
            coil.compose.AsyncImage(
                model = banner, imageLoader = api.images, contentDescription = "Community banner",
                modifier = Modifier.fillMaxWidth().aspectRatio(4f),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                alignment = androidx.compose.ui.BiasAlignment(0f, focus / 50f - 1f),
            )
        }
        if (icon != null || affiliation != null) item {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (icon != null) coil.compose.AsyncImage(
                    model = icon, imageLoader = api.images, contentDescription = "Community icon",
                    modifier = Modifier.size(44.dp),
                )
                if (affiliation != null) Text(affiliation.replaceFirstChar { it.uppercase() })
            }
        }
        item {
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(details.string("description").ifBlank { "No description" })
            }
        }
        val metrics = listOf(
            "posts_this_week" to "Posts this week",
            "log_actions_30_days" to "Moderation actions in the past 30 days",
            "last_election_voters" to "Voters in the last election",
        )
        for ((field, label) in metrics) if (!details.isNull(field)) item {
            Row { Text(label, Modifier.weight(1f)); Text(java.text.NumberFormat.getIntegerInstance().format(details.getLong(field))) }
        }
        val phase = details.string("open_election_phase")
        if (phase.isNotBlank()) item {
            Row { Text("Current election", Modifier.weight(1f)); Text(phase.replaceFirstChar { it.uppercase() }) }
        }
        item {
            TextButton(onClick = { website.openUri("https://anoncracy.com/a/$name") }) { Text("Open on Anoncracy website") }
        }
    }
}
