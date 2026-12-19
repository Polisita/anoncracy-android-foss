package com.anoncracy.android

import java.net.URI
import java.net.URISyntaxException

/** Only open an explicit web destination after a tap. Never resolve relative URLs. */
internal fun originalDiscussion(raw: String): String? {
    val uri = try { URI(raw) } catch (_: URISyntaxException) { return null }
    if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank() ||
        uri.rawUserInfo != null || uri.port !in -1..65535 || uri.port == 0) return null
    return "https:" + uri.toASCIIString().substringAfter(':')
}
