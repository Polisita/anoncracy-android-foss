package com.anoncracy.android

import org.json.JSONObject

internal data class FeedEntry<T>(val local: T?, val remote: JSONObject?) {
    fun key(id: (T) -> Int) = local?.let { "local-" + id(it) } ?: "remote-" + remote!!.getInt("id")
}

// Native and remote IDs can coincide. Page only within the same visible rows as the list.
internal data class FeedTarget(val id: Int, val remote: Boolean)

internal fun <T> List<FeedEntry<T>>.neighbors(current: FeedTarget, id: (T) -> Int): Pair<FeedTarget?, FeedTarget?> {
    fun FeedEntry<T>.target() = if (local != null) FeedTarget(id(local), remote = false)
        else FeedTarget(remote!!.getInt("id"), remote = true)
    val index = indexOfFirst { it.target() == current }
    if (index < 0) return null to null
    return getOrNull(index - 1)?.target() to getOrNull(index + 1)?.target()
}

// Resolve references against this page only. Keep empty rows authoritative.
internal fun <T> JSONObject.orderedFeed(local: List<T>, id: (T) -> Int): List<FeedEntry<T>> {
    if (isNull("rows")) return local.map { FeedEntry(it, null) }
    val lookup = local.associateBy(id)
    return items("rows").mapNotNull { row ->
        val remote = row.optJSONObject("remote")
        if (remote != null) {
            if (optBoolean("federation_enabled", true) && remote.safeRemote()) FeedEntry<T>(null, remote)
            else null
        } else lookup[row.optInt("post_id")]?.let { FeedEntry(it, null) }
    }
}

internal fun frontQuery(mode: String, order: String, cursor: String?, previous: List<Int>) = buildMap {
    put("unified", "true")
    put("limit", "20")
    put("period", "all")
    put("sort", order)
    if (mode != "Popular") put("following", "true")
    if (mode == "Home") put("home_fill", "true")
    if (cursor != null) {
        put("cursor", cursor)
        if (previous.isNotEmpty() && (order != "new" || mode == "Home"))
            put("after_ids", previous.takeLast(200).joinToString(","))
    }
}

internal fun JSONObject.readableRemote() = optInt("id") > 0 && !optBoolean("sensitive", true) &&
    !optBoolean("is_deleted") && !optBoolean("deleted") && !optBoolean("held") &&
    !optBoolean("is_filtered") && !optBoolean("removed_by_site")

internal fun JSONObject.safeRemote() = readableRemote() &&
    optJSONObject("group")?.optBoolean("sensitive", true) == false && string("canonical_url").isNotBlank()

internal fun JSONObject.string(key: String) = if (isNull(key)) "" else optString(key)

internal fun JSONObject.items(key: String = "items"): List<JSONObject> {
    val array = optJSONArray(key) ?: return emptyList()
    return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
}

internal fun JSONObject.feedFlag() = if (isNull("federation_enabled")) null else getBoolean("federation_enabled")

internal fun <T> List<FeedEntry<T>>.appending(batch: List<FeedEntry<T>>, id: (T) -> Int) =
    (this + batch).distinctBy { it.key(id) }
