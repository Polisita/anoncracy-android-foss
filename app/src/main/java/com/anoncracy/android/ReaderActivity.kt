@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.anoncracy.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

class ReaderActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val selection = ThemeSelection(getSharedPreferences("appearance", MODE_PRIVATE))
        enableEdgeToEdge()
        setContent {
            val theme = selection.current
            LaunchedEffect(theme) {
                val transparent = android.graphics.Color.TRANSPARENT
                val bars = if (theme == Appearance.Light) SystemBarStyle.light(transparent, android.graphics.Color.BLACK)
                    else SystemBarStyle.dark(transparent)
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
            }
            CompositionLocalProvider(LocalThemeSelection provides selection) {
                MaterialTheme(colorScheme = remember(theme) { theme.colors() }) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        var launching by rememberSaveable { mutableStateOf(true) }
                        val startup by produceState<ReaderStartup?>(null) {
                            val api = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                (application as ReaderApp).reader
                            }
                            val saved = api.jar.hasSession()
                            val mode = if (saved) "Home" else "Popular"
                            val page = async(Dispatchers.IO) {
                                try {
                                    Result.success(api.feed(null, mode, null, emptyList()))
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Result.failure<PublicReader.FeedResponse>(e)
                                }
                            }
                            value = ReaderStartup(api, mode, page)
                        }
                        Box(Modifier.fillMaxSize()) {
                            startup?.let { MemberReader(it) { launching = false } }
                            if (launching || startup == null) LaunchGavel()
                        }
                    }
                }
            }
        }
    }
}

// One page per activity, never shared across readers or reused after a session change.
private class ReaderStartup(
    val api: PublicReader,
    private val mode: String,
    private var page: Deferred<Result<PublicReader.FeedResponse>>?,
) {
    fun discard() {
        page?.cancel()
        page = null
    }

    suspend fun take(requested: String): PublicReader.FeedResponse? {
        if (requested != mode) discard()
        val pending = page ?: return null
        page = null
        return pending.await().getOrThrow()
    }
}

private class FeedTimeline(val position: LazyListState) {
    var entries by mutableStateOf(emptyList<FeedEntry<Post>>())
    val posts get() = entries.mapNotNull { it.local }
    var itemIds = emptyList<Int>()
    var sort: String? = null
    var next by mutableStateOf<String?>(null)
    var cursor by mutableStateOf<String?>(null)
    var loaded = false
    var lastCursor: String? = null
}

@Composable
private fun rememberFeedTimeline(revision: Int): FeedTimeline = key(revision) {
    val position = rememberLazyListState()
    remember { FeedTimeline(position) }
}

// Keep only route identifiers here. A screen's rememberSaveable UI state is scoped
// to this visit. API responses, one-off reveals and composer bodies stay out of it.
private data class ReaderScreen(
    val key: Int = 0,
    val overlay: String = "",
    val post: Int? = null,
    val comment: Int? = null,
    val fromFeed: Boolean = false,
)

private val screenSaver = listSaver<List<ReaderScreen>, Any>(
    save = { stack -> stack.flatMap { listOf(it.key, it.overlay, it.post ?: 0, it.comment ?: 0, it.fromFeed) } },
    restore = { fields ->
        fields.chunked(5).map {
            ReaderScreen(it[0] as Int, it[1] as String, (it[2] as Int).takeIf { id -> id > 0 },
                (it[3] as Int).takeIf { id -> id > 0 }, it[4] as Boolean)
        }
    },
)

@Composable
private fun Reader(
    startup: ReaderStartup,
    api: PublicReader,
    member: Member?,
    onReady: () -> Unit,
    refreshAccount: suspend () -> Boolean,
    controls: @Composable () -> Unit,
    signIn: () -> Unit,
) {
    val screens = rememberSaveableStateHolder()
    var stack by rememberSaveable(stateSaver = screenSaver) {
        val resumed = member?.let { api.vault.get("open-post-" + it.id)?.toIntOrNull() }
        mutableStateOf(listOfNotNull(resumed?.let { ReaderScreen(post = it) }))
    }
    val screen = stack.lastOrNull()
    val selected = screen?.post
    val focusedComment = screen?.comment
    // Remote identifiers must never be sent to native history, views, or moderation.
    val remote = screen?.overlay?.takeIf { it.startsWith("federated/") }
        ?.substringAfter('/')?.toIntOrNull()?.takeIf { it > 0 }
    val overlay = if (remote == null) screen?.overlay.orEmpty() else ""
    val readingPost = selected != null || remote != null
    var initialContext by remember { mutableStateOf<CommentContext?>(null) }
    var pendingVisit by rememberSaveable { mutableStateOf<Int?>(null) }
    var mode by rememberSaveable { mutableStateOf(if (member?.hasMemberships == true) "Home" else "Popular") }
    val menu = rememberDrawerState(DrawerValue.Closed)
    val navigation = rememberCoroutineScope()
    val preferences =
        androidx.compose.ui.platform.LocalContext.current.getSharedPreferences(
            "appearance",
            android.content.Context.MODE_PRIVATE,
        )
    var sideBySide by remember { mutableStateOf(preferences.getBoolean("side-by-side", true)) }
    var choosingAppearance by rememberSaveable { mutableStateOf(false) }
    AppearancePicker(api, member, choosingAppearance) { choosingAppearance = false }
    var choosingLayout by rememberSaveable { mutableStateOf(false) }
    if (choosingLayout) {
        AlertDialog(
            onDismissRequest = { choosingLayout = false },
            title = { Text("Reader layout") },
            text = {
                Column {
                    Text(
                        "Side by side keeps your feed beside the discussion when the screen is wide enough."
                    )
                    listOf(true to "Side by side", false to "Single pane").forEach { (value, label)
                        ->
                        Row(
                            Modifier.fillMaxWidth()
                                .selectable(
                                    selected = sideBySide == value,
                                    role = Role.RadioButton,
                                    onClick = {
                                        sideBySide = value
                                        preferences.edit().putBoolean("side-by-side", value).apply()
                                        choosingLayout = false
                                    },
                                )
                                .padding(vertical = 12.dp),
                            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = sideBySide == value, onClick = null)
                            Spacer(Modifier.width(12.dp))
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosingLayout = false }) { Text("Close") } },
        )
    }
    val links = androidx.compose.ui.platform.LocalUriHandler.current
    val filters = LocalFilters.current
    val votes = remember(member) { VoteStore(api, member) }
    var membershipRevision by remember { mutableIntStateOf(0) }
    val home = rememberFeedTimeline(membershipRevision)
    val following = rememberFeedTimeline(membershipRevision)
    val popular = rememberFeedTimeline(membershipRevision)
    val timeline = when (mode) {
        "Home" -> home
        "Following" -> following
        else -> popular
    }
    var attempt by remember { mutableIntStateOf(0) }
    val federation = LocalFederation.current
    val recheckFederation = federation.recheck
    var refreshStrike by remember(timeline) { mutableStateOf<Any?>(null) }
    var refreshing by remember(timeline) { mutableStateOf(false) }
    var loading by remember(timeline) { mutableStateOf(false) }
    var failed by remember(timeline) { mutableStateOf(false) }
    LaunchedEffect(timeline, timeline.cursor, attempt) {
        val cursor = timeline.cursor
        if (!refreshing && !failed && timeline.loaded && timeline.lastCursor == cursor) return@LaunchedEffect
        loading = true
        failed = false
        try {
            if (refreshing && member != null && !refreshAccount()) return@LaunchedEffect
            val previous = if (cursor == null) emptyList() else timeline.itemIds
            val initial = if (cursor == null && timeline.sort == null) startup.take(mode) else null
            val page = (initial ?: api.feed(cursor, mode, timeline.sort, previous)).forViewer(member)
            federation.acceptFeedStatus(page.enabled)
            val prior = if (cursor == null) emptyList() else timeline.entries
            timeline.entries = prior.appending(page.entries) { it.id }
            timeline.itemIds = (previous + page.itemIds).takeLast(200)
            timeline.sort = page.sort
            timeline.next = page.next?.takeUnless { it == cursor }
            timeline.lastCursor = cursor
            timeline.loaded = true
            onReady()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed = true
            onReady()
        } finally {
            refreshing = false
            loading = false
        }
    }
    // Back returns to the list (including nested lists) that opened this post.
    // Back to feed and a new feed selection deliberately drop the entire trail.
    fun navigate(destination: ReaderScreen?, keep: Int = stack.size) {
        if (screen != stack.lastOrNull()) return // discard a callback from a dismissed screen
        val retained = stack.take(keep).takeLast(if (destination == null) 16 else 15)
        stack.filterNot { it in retained }.forEach { screens.removeState(it.key) }
        val pushed = destination?.copy(key = (stack.lastOrNull()?.key ?: 0) + 1)
        val next = if (pushed == null) retained else retained + pushed
        val resume = next.lastOrNull { it.post != null }?.post
        if (member != null && resume != stack.lastOrNull { it.post != null }?.post)
            api.vault.put("open-post-" + member.id, resume?.toString())
        initialContext = null
        pendingVisit = pushed?.post
        stack = next
    }
    fun show(label: String) = navigate(ReaderScreen(overlay = label))
    fun replace(destination: ReaderScreen) = navigate(destination, stack.lastIndex)
    val back = {
        if (screen != null) navigate(null, stack.lastIndex)
    }
    val close = { navigate(null, 0) }
    fun openFeedPost(target: FeedTarget) {
        val destination = if (target.remote) ReaderScreen(overlay = "federated/${target.id}", fromFeed = true)
            else ReaderScreen(post = target.id, fromFeed = true)
        navigate(destination, 0)
    }
    val openPost: (Int) -> Unit = { navigate(ReaderScreen(post = it)) }
    val openComment: (Int, Int) -> Unit = { post, comment ->
        navigate(ReaderScreen(post = post, comment = comment))
    }
    var marking by remember(member) { mutableStateOf<Post?>(null) }
    var markingBusy by remember { mutableStateOf(false) }
    var markingMessage by remember { mutableStateOf<String?>(null) }
    marking?.let { post ->
        MarkConfirmation(post, markingBusy, { marking = null }) {
            if (member != null && member.canMarkNSFW(post) && !markingBusy) {
                markingBusy = true
                navigation.launch {
                    try {
                        markingMessage = api.markNSFW(member, post)
                    } catch (e: CancellationException) { throw e }
                    catch (e: HttpFailure) {
                        if (e.status != 409) {
                            markingMessage = "Couldn’t confirm the NSFW mark (HTTP ${e.status}). Refresh before retrying."
                            return@launch
                        }
                        markingMessage = "Moderation conflict. Check the current status before retrying."
                    } catch (_: Exception) {
                        markingMessage = "Couldn’t confirm the NSFW mark. Refresh before retrying."
                        return@launch
                    } finally {
                        marking = null
                        markingBusy = false
                    }
                    startup.discard()
                    membershipRevision++
                    if (selected == post.id) close()
                }
            }
        }
    }
    markingMessage?.let { message ->
        AlertDialog(onDismissRequest = { markingMessage = null }, text = { Text(message) },
            confirmButton = { TextButton({ markingMessage = null }) { Text("OK") } })
    }
    BackHandler(enabled = screen != null, onBack = back)
    val voteTarget = LocalVoteReturn.current
    LaunchedEffect(voteTarget) {
        if (voteTarget?.local == true) navigate(ReaderScreen(post = voteTarget.post), 0)
        else if (voteTarget != null && member != null) navigate(
            ReaderScreen(overlay = "federated/${voteTarget.post}", comment = voteTarget.comment), 0)
    }
    if (screen != null && overlay.isNotEmpty()) {
        val dispatcher = androidx.activity.compose.LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        val navigable = overlay.startsWith("profile/") || overlay.startsWith("community/") ||
            overlay.startsWith("community-search/") || overlay in listOf("inbox", "History", "Saved", "Search", "Communities", "elections")
        val navigation = if (navigable && dispatcher != null)
            Modifier.readerSwipe(overlay, forward = true) { dispatcher.onBackPressed() }
        else Modifier
        screens.SaveableStateProvider(screen.key) {
            Column(navigation.fillMaxSize().safeDrawingPadding()) {
                TextButton(onClick = back) { Text("Back") }
                if (overlay == "inbox" && member != null) MemberInbox(api, member, openPost) { context ->
                    openComment(context.post.id, context.comment.id)
                    initialContext = context
                }
                else if (overlay == "edit-profile" && member != null) EditProfile(api, member, back)
                else if (overlay == "elections") Elections(api)
                else if (overlay == "Moderation" && member != null) Moderation(api)
                else if (overlay == "Create community" && member != null)
                    FoundCommunity(api, member) { replace(ReaderScreen(overlay = "community/$it")) }
                else if (overlay == "Verify email" && member != null) VerifyEmail(api, member)
                else if (overlay == "Support") Support(api, member)
                else if (overlay == "Submissions" && member != null) Submissions(api, openPost)
                else if (overlay == "History") RecentlyViewed(api, member, openPost)
                else if (overlay == "Saved") SavedPosts(api, votes, member, signIn, openPost)
                else if (overlay == "Search" || overlay == "Communities" || overlay.startsWith("community-search/"))
                    Discovery(
                        api,
                        if (overlay.startsWith("community-search/")) "Search" else overlay,
                        member,
                        openPost,
                        { show("community/$it") },
                        { show("profile/$it") },
                        openComment = openComment,
                        scopeId = overlay.substringAfter("/").substringBefore("/").toIntOrNull(),
                        scopeName = overlay.substringAfterLast("/"),
                    )
                else if (overlay.startsWith("community/"))
                    CommunityPage(
                        api,
                        overlay.substringAfter("/"),
                        member,
                        openPost,
                        { show("Create post/" + it) },
                        { membershipRevision++ },
                        { id -> show("community-search/$id/" + overlay.substringAfter("/")) },
                    )
                else if (overlay.startsWith("Create post") && member != null)
                    CreatePost(api, member, overlay.substringAfter("/", ""), { replace(ReaderScreen(post = it)) }, back)
                else if (overlay.startsWith("message-profile/") && member != null) {
                    val recipient = overlay.substringAfter("/")
                    ComposeMessage(api, member, { replace(ReaderScreen(overlay = "profile-chat/$recipient/$it")) }, back, recipient)
                } else if (overlay.startsWith("profile-chat/") && member != null) {
                    Conversation(api, member, overlay.substringAfterLast("/").toInt(), back)
                } else {
                    val name = overlay.removePrefix("profile/")
                    Profile(api, name, member, openPost, openComment, { show("edit-profile") }) {
                        if (member == null) signIn() else show("message-profile/$name")
                    }
                }
            }
        }
        return
    }
    // The feed pane is removed on fold when a discussion is selected.
    // Resolve the photo against this account's visible timeline outside that pane.
    var galleryPost by rememberSaveable(mode) { mutableStateOf<Int?>(null) }
    // Public galleries can survive folding. Never restore a blurred image without a fresh reveal.
    var galleryReveal by remember(timeline, timeline.posts) { mutableStateOf<Int?>(null) }
    var galleryPage by rememberSaveable(mode) { mutableIntStateOf(-1) }
    galleryPost?.let { postId ->
        timeline.posts.firstOrNull {
            it.id == postId && !filters.hides(it) &&
                (!it.sensitive || member.nsfw == SensitiveChoice.Show || galleryReveal == it.id)
        }?.let { post ->
            PostGallery(api, post, galleryPage) { page ->
                galleryPage = page
                if (page < 0) galleryPost = null
            }
        }
    }
    val feed = timeline.entries.filter { entry ->
        entry.local?.let { !filters.hides(it) } ?: federation.enabled
    }
    val current = when {
        screen?.fromFeed != true -> null
        selected != null -> FeedTarget(selected, remote = false)
        remote != null -> FeedTarget(remote, remote = true)
        else -> null
    }
    val titlePager = if (current == null) Modifier else {
        val (previous, next) = feed.neighbors(current) { it.id }
        Modifier.feedPager(current, previous, next, ::openFeedPost)
    }
    BoxWithConstraints(Modifier.safeDrawingPadding().fillMaxSize()) {
        val fitsTwoPanes = maxWidth >= 720.dp
        val wide = fitsTwoPanes && sideBySide
        BackHandler(menu.isOpen) { navigation.launch { menu.close() } }
        ModalNavigationDrawer(
            drawerState = menu,
            gesturesEnabled = menu.isOpen || (!readingPost && (member == null || mode == "Home")),
            drawerContent = {
                ModalDrawerSheet(Modifier.width(minOf(maxWidth * .83f, 340.dp))) {
                    LazyColumn {
                        item { Text("Anoncracy", Modifier.padding(20.dp), style = MaterialTheme.typography.titleLarge) }
                        val destinations = listOf(
                            "Search", "Communities", "History", "Appearance", "Reader layout", "Support", "Privacy Policy",
                        ) + if (member != null) listOf(
                            "Saved", "Create post", "Submissions", "Verify email", "Moderation", "Create community",
                        ) else emptyList()
                        items(destinations) { label ->
                            NavigationDrawerItem(
                                label = { Text(label) },
                                selected = false,
                                onClick = {
                                    navigation.launch {
                                        menu.close()
                                        if (label == "Appearance") choosingAppearance = true
                                        else if (label == "Reader layout") choosingLayout = true
                                        else if (label == "Privacy Policy") links.openUri("https://anoncracy.com/privacy")
                                        else show(label)
                                    }
                                },
                            )
                        }
                    }
                }
            },
        ) {
            Row {
                if (wide || !readingPost) {
                    Column(Modifier.weight(1f)) {
                        var reading by remember(mode, selected) { mutableStateOf(false) }
                        val headerScroll = remember(timeline, selected) {
                            object : NestedScrollConnection {
                                var travel = 0f
                                override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                                    if (source != NestedScrollSource.UserInput) return Offset.Zero
                                    val dy = consumed.y
                                    if (dy * travel < 0) travel = 0f
                                    travel += dy
                                    if (travel > 38 || !timeline.position.canScrollBackward) reading = false
                                    else if (travel < -84 && timeline.position.canScrollForward) reading = true
                                    return Offset.Zero
                                }
                            }
                        }
                        AnimatedVisibility(visible = !reading) {
                        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                            TextButton(onClick = { navigation.launch { menu.open() } }) { Text("Menu") }
                            Text(
                                "Anoncracy",
                                Modifier.weight(1f).padding(16.dp),
                                style = MaterialTheme.typography.titleLarge,
                            )
                            controls()
                        }
                        }
                        if (member != null) {
                            TabStrip(listOf("Home", "Following", "Popular"), mode) {
                                if (mode == it && selected == null) {
                                    reading = false
                                    navigation.launch { timeline.position.animateScrollToItem(0) }
                                } else {
                                    mode = it
                                    close()
                                }
                            }
                        }
                        val feeds = listOf("Home", "Following", "Popular")
                        val index = feeds.indexOf(mode)
                        val swipe = if (member == null) Modifier else Modifier.readerSwipe(
                            mode, forward = index < feeds.lastIndex, backward = index > 0,
                        ) { previous ->
                            mode = feeds[index + if (previous) -1 else 1]
                            close()
                        }
                        PullToRefreshBox(isRefreshing = refreshing, modifier = Modifier.weight(1f), onRefresh = {
                            if (!loading && !refreshing) {
                                recheckFederation()
                                refreshStrike = Any()
                                refreshing = true
                                timeline.cursor = null
                                attempt++
                            }
                        }) {
                        LazyColumn(Modifier.fillMaxSize().nestedScroll(headerScroll).then(swipe), state = timeline.position) {
                            items(feed, key = { it.local?.id ?: "fed-" + it.remote!!.getInt("id") }) { entry ->
                                val post = entry.local
                                if (post == null) {
                                    RemoteCard(entry.remote!!) { thread ->
                                        openFeedPost(FeedTarget(thread, remote = true))
                                    }
                                    return@items
                                }
                                Column(
                                    Modifier.fillMaxWidth()
                                        .clickable { openFeedPost(FeedTarget(post.id, remote = false)) }
                                        .padding(16.dp)
                                ) {
                                    Text(
                                        "a/" + post.community,
                                        modifier =
                                            Modifier.clickable {
                                                show("community/" + post.community)
                                            },
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                    AuthorLink(post.author, post.authorIsModerator) { show("profile/" + it) }
                                    Text(post.title, style = MaterialTheme.typography.titleMedium)
                                    if (post.sensitive) NsfwBadge()
                                    SensitiveBody(api, post, post.sensitive, post.body, post.images.firstOrNull()?.preview) {
                                        post.article?.let { Text(it.publisher, style = MaterialTheme.typography.labelMedium) }
                                        ImagePreviews(api, post, previewOnly = true) { index ->
                                            galleryReveal = post.id.takeIf { post.sensitive }
                                            galleryPost = post.id
                                            galleryPage = index
                                        }
                                        if (post.body.isNotBlank())
                                            Text(post.body, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Row(
                                    modifier = Modifier.readerActionScroll(),
                                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                                ) {
                                    Voting("posts", post.id, post.vote, votes, member, signIn)
                                    ReportAction(api, member, post, signIn, requestMark = { marking = it })
                                    DiscussionShare(post)
                                    Bookmark(api, votes, post.id, post.bookmarked, member, signIn)
                                }
                                HorizontalDivider()
                            }
                            item {
                                when {
                                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                                    failed ->
                                        TextButton(onClick = { recheckFederation(); attempt++ }) {
                                            Text("Retry loading feed")
                                        }
                                    timeline.next != null ->
                                        TextButton(onClick = { timeline.cursor = timeline.next }) { Text("More posts") }
                                    feed.isEmpty() -> Text("No public posts", Modifier.padding(16.dp))
                                }
                            }
                        }
                        refreshStrike?.let { strike ->
                            key(strike) {
                                RefreshGavel(Modifier.align(androidx.compose.ui.Alignment.Center)) {
                                    if (refreshStrike === strike) refreshStrike = null
                                }
                            }
                        }
                        }
                        if (member != null) {
                            Row {
                                TextButton(onClick = { show("inbox") }) { Text("Inbox") }
                                TextButton(onClick = { show("profile/" + member.name) }) {
                                    Text("My profile")
                                }
                                TextButton(onClick = { show("elections") }) { Text("Elections") }
                            }
                        }
                    }
                }
                if (remote != null && screen != null) {
                    if (wide) VerticalDivider()
                    screens.SaveableStateProvider(screen.key) {
                        if (federation.enabled) RemotePane(api, remote,
                            Modifier.weight(if (wide) 1.25f else 1f)
                                .readerSwipe(screen.key, forward = true, dismiss = true) { back() },
                            close, if (fitsTwoPanes) ({ choosingLayout = true }) else null, screen.comment, titlePager)
                        else DiscussionHeader(close)
                    }
                }
                selected?.let { id ->
                    if (wide) VerticalDivider()
                    screens.SaveableStateProvider(screen.key) {
                        CompositionLocalProvider(LocalMarkRequest provides { marking = it }) {
                        Thread(
                            api,
                            member,
                            id,
                            Modifier.weight(if (wide) 1.25f else 1f).readerSwipe(id, forward = true, dismiss = true) { back() },
                            close,
                            if (fitsTwoPanes) ({ choosingLayout = true }) else null,
                            signIn,
                            votes,
                            { show("profile/" + it) },
                            openPost,
                            titlePager,
                            focusedComment,
                            initialContext,
                            { replace(screen.copy(comment = null)) },
                            { comment -> replace(screen.copy(comment = comment)) },
                            { visited ->
                                initialContext = null
                                if (pendingVisit == visited) {
                                    api.storeHistory(member, listOf(visited) + api.history(member))
                                    pendingVisit = null
                                }
                            },
                        )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MemberReader(startup: ReaderStartup, onReady: () -> Unit) {
    val api = startup.api
    var member by remember { mutableStateOf<Member?>(null) }
    var ready by remember { mutableStateOf(false) }
    var login by remember { mutableStateOf(false) }
    var pendingVoteTarget by remember { mutableStateOf<VoteDestination?>(null) }
    var voteReturn by remember { mutableStateOf<VoteDestination?>(null) }
    var issue by remember { mutableStateOf("") }
    var retry by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(retry) {
        issue = ""
        try {
            if (api.jar.hasSession()) {
                member = api.restore()
                if (member?.verifiedSession != true) startup.discard()
            }
            ready = true
        } catch (e: HttpFailure) {
            startup.discard()
            if (e.status == 401 || e.status == 403) {
                api.jar.clear()
                ready = true
            } else issue = "Couldn’t restore session"
        } catch (e: java.io.IOException) {
            startup.discard()
            issue = "Couldn’t restore session"
        }
    }
    LaunchedEffect(issue) { if (issue.isNotEmpty()) onReady() }
    if (!ready) {
        Column(Modifier.safeDrawingPadding().padding(16.dp)) {
            if (issue.isEmpty()) LinearProgressIndicator()
            else TextButton(onClick = { retry++ }) { Text("Retry restoring session") }
        }
        return
    }
    val verified = member?.takeIf { it.verifiedSession }
    val filters = remember(verified?.id) { MemberFilters(api) }
    var filtersReady by remember(filters) { mutableStateOf(verified == null) }
    var filterError by remember(filters) { mutableStateOf(false) }
    var filterAttempt by remember(filters) { mutableIntStateOf(0) }
    LaunchedEffect(filters, filterAttempt) {
        if (verified != null) {
            try {
                filters.refresh()
                filtersReady = true
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                startup.discard()
                filterError = true
                onReady()
            }
        }
    }
    if (!filtersReady) {
        Column(Modifier.safeDrawingPadding().padding(16.dp)) {
            if (filterError) {
                Text("Couldn’t load hidden posts and blocked accounts.")
                TextButton(onClick = { filterError = false; filterAttempt++ }) { Text("Retry") }
            } else LinearProgressIndicator()
        }
        return
    }
    CompositionLocalProvider(LocalFilters provides filters, LocalVoteReturn provides voteReturn,
        LocalSensitiveChoice provides verified.nsfw,
        LocalVoteLogin provides { target ->
            pendingVoteTarget = target
            login = true
        }) {
        key(verified?.id, verified.nsfw) {
            FederationSession(api, verified) {
            Reader(
                startup,
                api,
                verified,
                onReady = onReady,
                refreshAccount = {
                    // Invalidate timelines and one-off reveals when the website setting changes.
                    val current = try {
                        api.restore()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (e is HttpFailure && e.status in listOf(401, 403)) null
                        else if (verified.nsfw != SensitiveChoice.Hide)
                            verified?.copy(sensitiveChoice = SensitiveChoice.Hide)
                        else throw e
                    }
                    when {
                        member != verified -> false // a superseded request must not touch a new session
                        current == null || current.id != verified?.id -> {
                            startup.discard()
                            api.jar.clear()
                            voteReturn = null
                            member = null
                            false
                        }
                        else -> {
                            member = current
                            current.nsfw == verified.nsfw && current.verifiedSession
                        }
                    }
                },
                controls = {
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            if (verified == null) login = true
                            else
                                scope.launch {
                                    busy = true
                                    try {
                                        startup.discard()
                                        api.logout()
                                        voteReturn = null
                                        member = null
                                    } catch (e: java.io.IOException) {
                                        issue = "Couldn’t sign out. Try again."
                                    } finally {
                                        busy = false
                                    }
                                }
                        },
                    ) {
                        Text(if (verified == null) "Sign in" else "Sign out")
                    }
                },
                signIn = { login = true },
            )
            }
        }
    }
    if (issue.isNotBlank())
        AlertDialog(
            onDismissRequest = { issue = "" },
            text = { Text(issue) },
            confirmButton = { TextButton(onClick = { issue = "" }) { Text("OK") } },
        )
    if (login || member?.verifiedSession == false) {
        LoginForm(
            api,
            member?.verifiedSession == false,
            onMember = {
                startup.discard()
                member = it
                if (it.verifiedSession) {
                    voteReturn = pendingVoteTarget
                    pendingVoteTarget = null
                }
                login = !it.verifiedSession
            },
            cancel = {
                pendingVoteTarget = null
                if (member?.verifiedSession == false) {
                    api.jar.clear()
                    member = null
                }
                login = false
            },
        )
    }
}

@Composable
private fun LoginForm(
    api: PublicReader,
    second: Boolean,
    onMember: (Member) -> Unit,
    cancel: () -> Unit,
) {
    var user by remember { mutableStateOf("") }
    var secret by remember(second) { mutableStateOf("") }
    var rememberMe by remember { mutableStateOf(true) }
    var recovery by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var resetting by remember { mutableStateOf(false) }
    var registering by remember { mutableStateOf(false) }
    if (registering) {
        Registration(api, onMember) { registering = false }
        return
    }
    if (resetting) {
        AccountRecovery(api) { resetting = false }
        return
    }
    AlertDialog(
        onDismissRequest = { if (!busy) cancel() },
        title = { Text(if (second) "Verify sign-in" else "Sign in") },
        text = {
            Column {
                if (!second)
                    OutlinedTextField(
                        user,
                        { user = it },
                        singleLine = true,
                        label = { Text("Username") },
                    )
                OutlinedTextField(
                    secret,
                    { secret = it },
                    singleLine = true,
                    label = { Text(if (second) "Verification code" else "Password") },
                    visualTransformation = PasswordVisualTransformation(),
                )
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    if (second) Checkbox(recovery, { recovery = it })
                    else Checkbox(rememberMe, { rememberMe = it })
                    Text(if (second) "Recovery code" else "Remember me")
                }
                if (!second)
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            secret = ""
                            error = ""
                            resetting = true
                        },
                    ) {
                        Text("Forgot password?")
                    }
                if (!second)
                    TextButton(
                        enabled = !busy,
                        onClick = {
                            secret = ""
                            error = ""
                            registering = true
                        },
                    ) {
                        Text("Create account")
                    }
                if (error.isNotEmpty()) Text(error)
            }
        },
        confirmButton = {
            TextButton(
                enabled = !busy && secret.isNotBlank() && (second || user.isNotBlank()),
                onClick = {
                    scope.launch {
                        busy = true
                        try {
                            onMember(
                                if (second) api.verify(secret, recovery)
                                else api.login(user, secret, rememberMe)
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            error =
                                if (e is HttpFailure && e.status in listOf(401, 403))
                                    "Check your sign-in details."
                                else "Sign-in failed. Try again."
                        } finally {
                            busy = false
                        }
                    }
                },
            ) {
                Text(if (second) "Verify" else "Continue")
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = cancel) { Text("Cancel") } },
    )
}
