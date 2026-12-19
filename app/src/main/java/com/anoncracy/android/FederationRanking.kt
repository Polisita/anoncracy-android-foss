package com.anoncracy.android

import java.time.Instant
import kotlin.math.log2
import kotlin.math.pow

internal fun featuredLimit(size: Int) = if (size < 4) 4 else minOf(12, (size + 1) / 2)

internal data class FeedSignal(val score: Int, val comments: Int, val published: String) {
    val date = runCatching { Instant.parse(published) }.getOrDefault(Instant.MIN)
}

// Preserve local ordering. Negative entries reference remote rows as -(i+1).
internal fun rankedOrder(local: List<FeedSignal>, remote: List<FeedSignal>, sort: String,
                         period: String, now: Instant): List<Int> {
    val hours = mapOf("hour" to 1, "day" to 24, "week" to 168, "month" to 720, "year" to 8760)
    fun age(signal: FeedSignal) = maxOf(0.0, ((now.epochSecond - signal.date.epochSecond) +
        (now.nano - signal.date.nano) / 1e9) / 3600.0)
    fun rank(signal: FeedSignal): Double {
        if (sort == "top") return signal.score.toDouble()
        val activity = maxOf(0, signal.score) + log2(1.0 + maxOf(0, signal.comments)) * (if (sort == "best") 2 else 1)
        return (1 + activity) / (2 + age(signal)).pow(if (sort == "hot") 1.35 else 0.85)
    }
    val ranks = remote.map(::rank)
    val candidates = remote.indices.filter { period == "all" || age(remote[it]) <= (hours[period] ?: -1) }
        .sortedWith(compareByDescending<Int> { ranks[it] }.thenByDescending { remote[it].date })
        .take(featuredLimit(local.size))
    var next = 0
    return buildList {
        local.forEachIndexed { i, row ->
            if (i > 0 && next < candidates.size && (local.size < 4 || i >= 2 * next + 1) &&
                (ranks[candidates[next]] > rank(row) || (sort != "top" && i >= 3 * next + 2))) {
                add(-1 - candidates[next++])
            }
            add(i)
        }
        for (i in next until candidates.size) add(-1 - candidates[i])
    }
}
