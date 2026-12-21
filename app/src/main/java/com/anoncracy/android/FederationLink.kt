package com.anoncracy.android

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder

private val mediaPath = Regex("""\.(avif|jpe?g|png|gifv?|webp|svgz?|bmp|tiff?|heic|heif|ico|apng|jxl|mp4|m4v|webm|mov|mkv|ogv|avi|mpeg|mpg|m3u8|3gp|flv|wmv)(?:[;/]|$)""")

internal data class PeerDestination(val url: String, val label: String, val video: Boolean)

internal fun peerDestination(raw: String, original: Boolean = false): PeerDestination? {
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
    if ('%' in path || '\\' in path || "/pictrs/image/" in path || mediaPath.containsMatchIn(path)) return null
    val site = host.removePrefix("www.")
    val player = when (site) {
        "youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be", "youtube-nocookie.com" -> "YouTube"
        "vimeo.com", "player.vimeo.com" -> "Vimeo"
        else -> null
    }
    val label = if (original) "Original discussion" else if (player != null) "Watch on $player" else "Open $site"
    return PeerDestination("https:" + uri.toASCIIString().substringAfter(':'), label, !original && player != null)
}

internal fun originalDiscussion(raw: String): String? = peerDestination(raw, true)?.url
