package com.anoncracy.android

// Remote bodies arrive as plain strings. Scan the entire source before clipping the
// feed excerpt. A cut-off opener can still contain the text we need to cover.
private val escapedMarker = Regex("""&(?:gt|lt|excl|colon|#(?:[0-9]{1,10}|x[a-f0-9]{1,8}));""",
    RegexOption.IGNORE_CASE)
private val blockSpoiler = Regex(""":::\s*spoiler\b""", RegexOption.IGNORE_CASE)
private val spacedQuote = Regex(""">[ \t]+!""")

internal fun needsRemoteReveal(source: String): Boolean {
    if (source.isEmpty()) return false
    val text = escapedMarker.replace(source.replace("\\", "")) { match ->
        val code = match.value.substring(1, match.value.lastIndex).lowercase()
        when (code) {
            "gt" -> ">"
            "lt" -> "<"
            "excl" -> "!"
            "colon" -> ":"
            else -> {
                val value = if (code.startsWith("#x")) code.drop(2).toIntOrNull(16)
                    else code.drop(1).toIntOrNull()
                if (value != null && value in 32..126) value.toChar().toString() else match.value
            }
        }
    }
    return text.contains(">!") || blockSpoiler.containsMatchIn(text) ||
        (text.contains("!<") && spacedQuote.containsMatchIn(text))
}

// Only the remote parent_id belongs to this graph. A local_parent_id with the same
// number must never turn an unrelated remote comment into a descendant.
internal class RemoteBranches(private val parent: Map<Int, Int>) {
    private val children = parent.keys.groupBy { parent[it] }

    // Preorder follows the server's sibling order and keeps orphans readable.
    // Use a visited set and explicit stack for cycles and very deep branches.
    fun ordered(): Map<Int, Int> {
        val result = linkedMapOf<Int, Int>()
        val pending = ArrayDeque<Pair<Int, Int>>()
        for (start in parent.keys.filter { parent[it] !in parent } + parent.keys) {
            if (start in result) continue
            pending.addLast(start to 0)
            while (pending.isNotEmpty()) {
                val (id, depth) = pending.removeLast()
                if (id in result) continue
                result[id] = depth
                for (child in children[id].orEmpty().asReversed()) pending.addLast(child to depth + 1)
            }
        }
        return result
    }

    fun root(id: Int): Int {
        val visited = mutableSetOf<Int>()
        var current = id
        while (visited.add(current)) {
            val next = parent[current] ?: return current
            if (next !in parent) return current
            current = next
        }
        return id
    }

    fun descendants(collapsed: Set<Int>): Set<Int> {
        if (collapsed.isEmpty()) return emptySet()
        val hidden = mutableSetOf<Int>()
        for (id in collapsed) {
            if (id in hidden) continue
            val remaining = ArrayDeque<Int>()
            remaining.add(id)
            while (remaining.isNotEmpty()) {
                for (child in children[remaining.removeFirst()].orEmpty()) {
                    if (child != id && hidden.add(child)) remaining.addLast(child)
                }
            }
        }
        return hidden
    }
}

internal fun remoteDraftKey(viewer: Int, base: String, parent: Int?) =
    "fed-reply-$viewer-$base-" + (parent?.let { "comment-$it" } ?: "post")

// A remote discussion has one header followed by visible comments in preorder.
// Keep nested slots for scroll offsets, but only roots can be jump targets.
internal fun remoteThreadRoots(depths: Map<Int, Int>, hidden: Set<Int>): ThreadRoots =
    ThreadRoots(depths.keys.filterNot { it in hidden }.map { id ->
        id.takeIf { depths[it] == 0 }
    }, federatedSlot = false)
