package com.anoncracy.android

import android.os.SystemClock
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalWindowInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

internal suspend fun PublicReader.supportsViews(): Boolean = try {
    val features = call("capabilities").optJSONArray("features")
    features != null && (0 until features.length()).any { features.optString(it) == "discussion_views" }
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    false
}

@Composable
internal fun ViewCount(value: Long?) {
    if (value != null) Text(
        if (value == 1L) "1 view" else "$value views",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

// Zero identifies the full post row. A focused-comment title is not a post view.
@Composable
internal fun discussionViews(
    api: PublicReader, post: Int, member: Int?, list: LazyListState,
    eligible: Set<Int>, active: Boolean,
): Map<Int, Long> {
    val counts = remember(api, post, member) { mutableStateMapOf<Int, Long>() }
    val sent = remember(api, post, member) { mutableSetOf<Int>() }
    val readable by rememberUpdatedState(eligible)
    val focused = LocalWindowInfo.current.isWindowFocused && active
    LaunchedEffect(api, post, member, list, focused) {
        if (!focused) return@LaunchedEffect
        val starts = mutableMapOf<Int, Long>()
        val observer = launch {
            snapshotFlow {
                val layout = list.layoutInfo
                layout.visibleItemsInfo.mapNotNull { item ->
                    if (item.size <= 0 || item.offset >= layout.viewportEndOffset ||
                        item.offset + item.size <= layout.viewportStartOffset) return@mapNotNull null
                    val key = item.key as? String ?: return@mapNotNull null
                    if (key == "post-$post") 0
                    else key.removePrefix("ancestor-").toIntOrNull()?.takeIf { it in readable }
                }.toSet()
            }.collect { visible ->
                starts.keys.retainAll(visible)
                val now = SystemClock.elapsedRealtime()
                visible.forEach { if (it !in sent) starts.putIfAbsent(it, now) }
            }
        }
        try {
            if (!api.supportsViews()) return@LaunchedEffect
            while (true) {
                delay(200)
                val now = SystemClock.elapsedRealtime()
                val ready = starts.filterValues { now - it >= 1000 }.keys
                if (ready.isEmpty()) continue
                val comments = ready.filter { it > 0 }.sorted().take(50)
                val body = JSONObject().put("post", 0 in ready).put("comments", JSONArray(comments))
                val result = api.call("posts/$post/views", body = body)
                currentCoroutineContext().ensureActive()
                for (id in comments + ready.filter { it == 0 }) {
                    val key = if (id == 0) "post-$post" else "comment-$id"
                    val value = result.opt(key)
                    if ((value is Int || value is Long) && (value as Number).toLong() >= 0)
                        counts[id] = value.toLong()
                    else counts.remove(id)
                    starts.remove(id)
                    sent.add(id)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Optional metadata must never block reading or retry a write in a tight loop.
        } finally {
            observer.cancel()
        }
    }
    return counts
}
