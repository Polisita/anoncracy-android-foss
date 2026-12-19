package com.anoncracy.android

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalUriHandler
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject

internal data class ArticleLink(
    val url: HttpUrl,
    val publisher: String,
    val ready: Boolean,
    val title: String,
    val description: String,
    val byline: String,
    val relatedHash: String?,
)

private val articleHashPattern = Regex("[a-f0-9]{64}")

internal fun JSONObject.articleLink(): ArticleLink? {
    val preview = optJSONObject("link")
    val url = sequenceOf(preview?.string("url"), string("link_url"))
        .filterNotNull().mapNotNull { it.toHttpUrlOrNull() }
        .firstOrNull { it.username.isEmpty() && it.password.isEmpty() } ?: return null
    val ready = preview?.string("status") == "ready"
    val metadata = preview.takeIf { ready }
    val byline = buildList {
        metadata?.string("author")?.takeIf { it.isNotBlank() }?.let { add(it) }
        metadata?.optInt("reading_minutes")?.takeIf { it > 0 }?.let { add("$it min read") }
        if (metadata?.optBoolean("is_paywalled") == true) add("Paywalled")
    }.joinToString(" · ")
    return ArticleLink(
        url, metadata?.string("site_name").orEmpty().ifBlank { url.host.removePrefix("www.") },
        ready, metadata?.string("title").orEmpty(),
        if (optBoolean("is_spoiler")) "" else metadata?.string("description").orEmpty(),
        byline,
        preview?.takeIf { it.optInt("discussions") > 0 }?.string("url_hash")
            ?.takeIf { it.matches(articleHashPattern) },
    )
}

@Composable
internal fun ArticleDetails(article: ArticleLink) {
    val links = LocalUriHandler.current
    var failed by remember(article.url) { mutableStateOf(false) }
    Column {
        if (article.ready) {
            Text(article.publisher, style = MaterialTheme.typography.labelMedium)
            if (article.title.isNotBlank()) Text(article.title, style = MaterialTheme.typography.titleMedium)
            if (article.description.isNotBlank()) Text(article.description, maxLines = 4)
            if (article.byline.isNotBlank()) Text(article.byline, style = MaterialTheme.typography.bodySmall)
        }
        TextButton(onClick = {
            try {
                links.openUri(article.url.toString())
                failed = false
            } catch (_: IllegalArgumentException) {
                failed = true
            }
        }) { Text("Open on " + article.url.host.removePrefix("www.")) }
        if (failed) Text("No app could open this link.")
    }
}

@Composable
internal fun RelatedDiscussions(api: PublicReader, hash: String, postId: Int, openPost: (Int) -> Unit) {
    var expanded by rememberSaveable(postId, hash) { mutableStateOf(false) }
    var limit by rememberSaveable(postId, hash) { mutableIntStateOf(8) }
    TextButton(onClick = { expanded = !expanded }) { Text("Also discussed in") }
    if (!expanded) return
    DataPage(api, "links/$hash/posts", mapOf("exclude" to postId.toString(), "limit" to limit.toString())) { page ->
        val mode = LocalSensitiveChoice.current
        val rows = page.items().filter { row ->
            row.optInt("post_id") > 0 && row.optInt("post_id") != postId && with(api) { row.visible(mode) }
        }
        if (rows.isEmpty()) Text("No other discussions to show")
        for (row in rows) {
            TextButton(onClick = { openPost(row.getInt("post_id")) }) {
                Column {
                    if (row.isMature()) NsfwBadge()
                    Text(row.string("title"))
                    Text("a/" + row.string("community"), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        if (limit < 50 && page.optInt("total") > limit)
            TextButton(onClick = { limit = 50 }) { Text("Show more discussions") }
    }
}
