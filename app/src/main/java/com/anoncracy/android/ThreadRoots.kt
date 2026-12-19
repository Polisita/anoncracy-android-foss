package com.anoncracy.android

// Carry only the first readable row along the actual parent path. Under a
// blocked or unavailable root, visible siblings each start their own branch.
internal fun visibleThreadRoot(ancestor: Int?, id: Int, readable: Boolean): Int? =
    ancestor ?: id.takeIf { readable }

// Keep a slot for every native list item, even a child, hidden row or "More replies".
// A federated post reserves a lazy item even if the server returns no remote replies.
internal class ThreadRoots(private val rows: List<Int?>, federatedSlot: Boolean) {
    private val first = if (federatedSlot) 2 else 1

    fun position(id: Int): Int? = rows.indexOf(id).takeIf { it >= 0 }?.plus(first)

    fun next(firstVisible: Int, lastJump: Int?): Int? {
        // Android can clamp the last few scrolls to the same physical offset.
        // Advance by identity until the reader starts a manual scroll.
        val previous = lastJump?.let { position(it) } ?: -1
        val start = (maxOf(firstVisible, previous) - first + 1).coerceAtLeast(0)
        for (index in start until rows.size) rows[index]?.let { return it }
        return null
    }
}
