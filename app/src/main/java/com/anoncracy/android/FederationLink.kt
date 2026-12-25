package com.anoncracy.android

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import org.json.JSONObject

private val mediaPath = Regex("""\.(avif|jpe?g|png|gifv?|webp|svgz?|bmp|tiff?|heic|heif|ico|apng|jxl|mp4|m4v|webm|mov|mkv|ogv|avi|mpeg|mpg|m3u8|3gp|flv|wmv|mp3|m4a|aac|flac|wav|ogg|opus|pdf|zip|gz|rar|7z|apk|exe)(?:[;/]|$)""")

internal data class PeerDestination(val url: String, val publisher: String, val video: Boolean)

internal data class OriginalDiscussion(val url: String, val host: String)

// Feed menus have no open thread. Never turn a peer's canonical URL into a
// feed link, a comment action, or a fallback destination for missing media.
internal fun JSONObject.originalDiscussion(threadId: Int?): OriginalDiscussion? {
    if (threadId == null || threadId != optInt("id") || !safeRemote() ||
        optInt("parent_id") > 0 || optInt("local_parent_id") > 0) return null
    val page = safePage(string("canonical_url")) ?: return null
    val host = page.host.lowercase()
    if (host == "anoncracy.com" || host.endsWith(".anoncracy.com") || host.last().isDigit() ||
        host.endsWith(".local") || host.endsWith(".localhost") ||
        page.normalize().path.trim('/').isBlank()) return null
    val suffix = page.toASCIIString().substringAfter("://").removePrefix(page.rawAuthority)
    return OriginalDiscussion("https://" + page.rawAuthority.lowercase() + suffix, host)
}

private fun safePage(raw: String): URI? {
    if (raw.length > 8192 || !raw.startsWith("https://", true)) return null
    val uri = try { URI(raw) } catch (_: URISyntaxException) { return null }
    val host = uri.host?.lowercase() ?: return null
    if ('.' !in host || host.endsWith('.') || uri.rawAuthority.endsWith(':') ||
        uri.rawUserInfo != null || uri.port !in -1..65535 || uri.port == 0) return null
    var path = uri.rawPath.lowercase()
    repeat(3) {
        if ('%' in path) path = try { URLDecoder.decode(path, "UTF-8").lowercase() }
            catch (_: IllegalArgumentException) { return null }
    }
    if ('%' in path || '\\' in path || "/pictrs/image/" in path || path.endsWith("/pictrs/image") ||
        path.any { it.isISOControl() } || mediaPath.containsMatchIn(path)) return null
    return uri
}

internal fun JSONObject.peerArticle(): PeerDestination? =
    if (safeRemote()) peerArticle(string("url"), string("canonical_url")) else null

// A canonical URL identifies a peer thread, never an article fallback. Suppress
// copies of the same page with a tracking query, fragment or trailing slash.
internal fun peerArticle(raw: String, canonical: String): PeerDestination? {
    val uri = safePage(raw) ?: return null
    val original = safePage(canonical) ?: return null
    val site = uri.host.lowercase().removePrefix("www.")
    if (site == original.host.lowercase().removePrefix("www.") &&
        uri.normalize().path.trimEnd('/') == original.normalize().path.trimEnd('/')) return null
    val player = when (site) {
        "youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be", "youtube-nocookie.com" -> "YouTube"
        "vimeo.com", "player.vimeo.com" -> "Vimeo"
        else -> null
    }
    return PeerDestination("https:" + uri.toASCIIString().substringAfter(':'), player ?: site, player != null)
}

// Derive a new player address from an already approved article. Do not put
// peer HTML, tracking parameters, credentials or entire playlists in a WebView.
private val youtubeId = Regex("[A-Za-z0-9_-]{11}")
private val youtubeTime = Regex("(?:(\\d{1,3})h)?(?:(\\d{1,5})m)?(?:(\\d{1,7})s)?")
private val youtubeHosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com",
    "music.youtube.com", "youtube-nocookie.com", "www.youtube-nocookie.com")

internal fun PeerDestination.youtubeEmbed(): String? {
    if (publisher != "YouTube" || url.length > 2048) return null
    val page = safePage(url) ?: return null
    if (page.port != -1 && page.port != 443) return null
    val query = page.rawQuery.orEmpty().split('&')
    fun parameter(name: String) = query.filter { it.startsWith("$name=") }
        .singleOrNull()?.substringAfter('=')
    val path = page.rawPath.removePrefix("/").removeSuffix("/")
    val host = page.host.lowercase()
    val id = when {
        host == "youtu.be" -> path
        host !in youtubeHosts -> return null
        path == "watch" -> parameter("v") ?: return null
        path.substringBefore('/') in setOf("shorts", "live", "embed", "v") -> path.substringAfter('/', "")
        else -> return null
    }
    if (!youtubeId.matches(id)) return null
    val stamp = parameter("t") ?: parameter("start")
        ?: page.rawFragment.orEmpty().takeIf { it.startsWith("t=") }?.removePrefix("t=")
    val start = stamp?.let { time ->
        time.toIntOrNull() ?: youtubeTime.matchEntire(time)?.let { match ->
            val (hours, minutes, seconds) = match.destructured
            (hours.toIntOrNull() ?: 0) * 3600 + (minutes.toIntOrNull() ?: 0) * 60 + (seconds.toIntOrNull() ?: 0)
        }
    }?.takeIf { it > 0 }
    return "https://www.youtube-nocookie.com/embed/$id?autoplay=1&playsinline=1&rel=0" +
        (start?.let { "&start=$it" } ?: "")
}
