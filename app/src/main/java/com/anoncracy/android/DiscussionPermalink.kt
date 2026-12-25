package com.anoncracy.android

import java.text.Normalizer

private val communityPattern = Regex("[a-z0-9_-]+")
private val accents = Regex("[\u0300-\u036f]")
private val separators = Regex("[^a-z0-9]+")

// Match frontend/lib/paths.ts. Only a public title belongs in the shared URL.
internal fun postSlug(title: String): String =
    Normalizer.normalize(title, Normalizer.Form.NFKD)
        .replace(accents, "")
        .lowercase()
        .replace(separators, "_")
        .trim('_')
        .take(100)
        .trimEnd('_')
        .ifEmpty { "discussion" }

internal fun discussionShareUrl(community: String, post: Int, title: String?, comment: Int? = null): String {
    require(post > 0 && (comment == null || comment > 0))
    val host = "https://anoncracy.com"
    val name = community.lowercase()
    val valid = communityPattern.matches(name)
    val base = "$host/a/$name/comments/${post.toString(36)}"
    return when {
        comment != null && valid -> "$base/comment/c${comment.toString(36)}?context=3"
        comment != null -> "$host/comments/$comment?context=3"
        title == null || !valid -> "$host/posts/$post"
        else -> "$base/${postSlug(title)}"
    }
}

internal fun remoteShareUrl(id: Int, name: String, source: String, title: String?): String {
    require(id > 0)
    val community = name.lowercase()
    val domain = source.lowercase()
    val base = "https://anoncracy.com/fediverse"
    if (title == null || !communityPattern.matches(community) || !Regex("[a-z0-9-]+(?:\\.[a-z0-9-]+)+").matches(domain))
        return "$base/threads/$id"
    return "$base/$community/$domain/comments/${id.toString(36)}/${postSlug(title)}"
}
