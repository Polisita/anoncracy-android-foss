package com.anoncracy.android

import android.content.Intent
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource

internal data class DiscussionDestination(val post: Int?, val comment: Int?) {
    companion object {
        fun fromPath(path: String): DiscussionDestination? {
            if (!path.startsWith("/") || path.startsWith("//") || '\\' in path) return null
            val uri = android.net.Uri.parse(path)
            val parts = uri.pathSegments
            if (uri.fragment == "no_universal_links") return null
            fun id(value: String?, radix: Int = 10): Int? =
                value?.toIntOrNull(radix)?.takeIf { it > 0 && it.toString(radix) == value }
            val anchored = id(uri.fragment?.takeIf { it.startsWith("reply-comment-") }?.removePrefix("reply-comment-")) ?:
                uri.queryParameterNames.firstNotNullOfOrNull { name ->
                    if (name == "reply" || name == "comment") id(uri.getQueryParameter(name)) else null
                } ?: id(uri.fragment?.takeIf { it.startsWith("comment-") }?.removePrefix("comment-"))
            if (parts.size == 2) {
                val target = id(parts[1]) ?: return null
                return when (parts[0]) {
                    "posts" -> DiscussionDestination(target, anchored)
                    "comments" -> DiscussionDestination(null, target)
                    else -> null
                }
            }
            if (parts.size !in 4..6 || parts[0] !in listOf("a", "s") ||
                !parts[1].matches(Regex("[A-Za-z0-9_-]+")) || parts[2] != "comments") return null
            val post = id(parts[3], 36) ?: return null
            if (parts.size < 6) return DiscussionDestination(post, anchored)
            val comment = if (parts[4] == "comment" && parts[5].startsWith("c"))
                id(parts[5].drop(1), 36) else id(parts[5])
            return comment?.let { DiscussionDestination(post, it) }
        }
    }
}

@Composable
internal fun DiscussionShare(post: Post, comment: Int? = null) {
    if (post.id <= 0 || (comment != null && comment <= 0)) return
    val context = LocalContext.current
    val label = if (comment == null) "Share post" else "Share comment"
    IconButton(
        onClick = {
            val host = "https://anoncracy.com"
            val name = post.community.lowercase()
            val link =
                when {
                    comment == null -> "$host/posts/" + post.id
                    name.matches(Regex("[a-z0-9_-]+")) ->
                        "$host/a/$name/comments/" +
                            post.id.toString(36) +
                            "/comment/c" +
                            comment.toString(36) +
                            "?context=3"
                    else -> "$host/comments/$comment?context=3"
                }
            val send =
                Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
            context.startActivity(Intent.createChooser(send, null))
        }
    ) {
        Icon(painterResource(R.drawable.ic_share), contentDescription = label)
    }
}
