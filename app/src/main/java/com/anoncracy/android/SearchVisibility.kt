package com.anoncracy.android

// Search results and suggestions use different identifiers for people and authors.
// Apply the member's current filters again even when a returned page is stale.
internal fun allowedSearchRow(
    kind: String,
    userId: Int,
    authorId: Int,
    postId: Int,
    blocked: (Int) -> Boolean,
    hidden: (Int) -> Boolean,
): Boolean = when (kind) {
    "People" -> !blocked(userId)
    "Posts", "Comments" -> !blocked(authorId) && !hidden(postId)
    else -> true
}
