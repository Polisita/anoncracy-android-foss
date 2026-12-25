package com.anoncracy.android

import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.json.JSONObject

// One slot per reader. A token identifies a particular visible presentation,
// never a post ID (the same post may also be in the adjacent pane).
internal class YouTubePlayback {
    var owner by mutableStateOf<Any?>(null)
        private set
    private var player: WebView? = null
    fun play(token: Any) { stop(); owner = token }
    fun attach(token: Any, view: WebView) { if (token === owner) player = view }
    fun detach(view: WebView) { if (view === player) player = null }
    fun stop(token: Any? = owner) {
        if (token !== owner) return
        // Pause synchronously, even if a backgrounded window stops recomposing.
        player?.onPause()
        player?.stopLoading()
        player = null
        owner = null
    }
}

internal val LocalYouTubePlayback = staticCompositionLocalOf<YouTubePlayback> { error("Missing video session") }

@Composable
internal fun RemoteYouTube(post: JSONObject, article: PeerDestination, video: String, compact: Boolean, detail: Boolean) {
    if (!post.safeRemote() || !LocalFederation.current.enabled) return
    val session = LocalYouTubePlayback.current
    val token = remember(post, video, session) { Any() }
    val playing = session.owner === token
    val still = rememberScreenedStill(post)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        val height = (maxWidth * 9 / 16).coerceAtLeast(200.dp)
        val tooNarrow = maxWidth < 200.dp
        if (!playing) {
            Column {
                Poster(still, compact, height) { session.play(token) }
                if (detail) ArticleAttachment(article.url, "Watch on YouTube")
            }
        } else key(token) {
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            val bring = remember { BringIntoViewRequester() }
            var visible by remember { mutableStateOf(false) }
            var failed by remember { mutableStateOf(false) }
            DisposableEffect(lifecycle) {
                val observer = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_PAUSE) session.stop(token)
                }
                lifecycle.addObserver(observer)
                onDispose { lifecycle.removeObserver(observer); session.stop(token) }
            }
            Column {
                if (tooNarrow || failed) {
                    Text("Video unavailable here.", style = MaterialTheme.typography.bodySmall)
                } else {
                    // Opening a compact row expands it first. Do not start the
                    // WebView until more than half of that player is visible.
                    Box(Modifier.fillMaxWidth().height(height).background(Color.Black)
                        .bringIntoViewRequester(bring).onGloballyPositioned { coords ->
                            val rect = coords.boundsInWindow()
                            if (rect.width * rect.height > coords.size.width * coords.size.height / 2f)
                                visible = true
                            else if (visible) session.stop(token)
                        }) {
                        if (visible) InlinePlayer(video, session, token) { failed = true }
                    }
                    LaunchedEffect(bring) { bring.bringIntoView() }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { ArticleAttachment(article.url, "Watch on YouTube") }
                    TextButton({ session.stop(token) }) { Text("Close video") }
                }
            }
        }
    }
}

@Composable
private fun Poster(still: Bitmap?, compact: Boolean, height: androidx.compose.ui.unit.Dp, play: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val size = when {
        compact && still != null -> 96.dp
        compact -> 48.dp
        still == null -> 76.dp
        else -> height
    }
    Box(Modifier.fillMaxWidth().height(size).clip(RoundedCornerShape(12.dp))
        .background(if (still != null) Color.Black else colors.surfaceContainerHigh)
        .clickable(role = Role.Button, onClick = play)
        .semantics { contentDescription = "Play video on YouTube" },
        contentAlignment = Alignment.Center) {
        if (still != null) Image(still.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        Row(Modifier.background(if (still != null) Color.Black.copy(alpha = .78f) else Color.Transparent, CircleShape)
            .padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("▶", color = if (still != null) Color.White else colors.primary)
            Spacer(Modifier.width(8.dp))
            Text("YouTube", color = if (still != null) Color.White else colors.onSurface,
                style = MaterialTheme.typography.labelLarge)
        }
    }
}

// This subtree is created only for an explicit play request. No JS bridge,
// publisher HTML, app cookies or raw URLs are ever passed to the player.
@Composable
private fun InlinePlayer(embed: String, session: YouTubePlayback, token: Any, fail: () -> Unit) {
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            val holder = FrameLayout(context)
            try {
                val player = WebView(context)
                holder.addView(player)
                player.setBackgroundColor(AndroidColor.BLACK)
                player.settings.apply {
                    allowFileAccess = false
                    allowContentAccess = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                    javaScriptEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                }
                CookieManager.getInstance().setAcceptThirdPartyCookies(player, false)
                player.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean =
                        request.url.toString() != embed

                    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                        if (request.isForMainFrame) fail()
                    }
                    override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                        if (request.isForMainFrame) fail()
                    }
                    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                        session.detach(view)
                        fail()
                        return true
                    }
                }
                if (session.owner === token) {
                    session.attach(token, player)
                    player.loadUrl(embed, mapOf("Referer" to "https://${context.packageName}"))
                }
            } catch (_: RuntimeException) {
                // Android may not have a usable WebView provider.
                fail()
            }
            holder
        },
        onRelease = { holder ->
            val player = holder.getChildAt(0) as? WebView
            if (player != null) session.detach(player)
            holder.removeAllViews()
            player?.destroy()
        }
    )
}
