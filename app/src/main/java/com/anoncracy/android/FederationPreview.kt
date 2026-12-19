package com.anoncracy.android

import java.util.Base64

/** Inline server stills only. Never send user-supplied data to a URL loader. */
internal fun previewBytes(raw: String): ByteArray? {
    val prefix = "data:image/webp;base64,"
    if (!raw.startsWith(prefix) || raw.length - prefix.length > 65536) return null
    val bytes = try { Base64.getDecoder().decode(raw.substring(prefix.length)) }
        catch (_: IllegalArgumentException) { return null }
    if (bytes.size !in 22..49152 || String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
        String(bytes, 8, 4, Charsets.US_ASCII) != "WEBP") return null
    val size = (7 downTo 4).fold(0) { acc, i -> (acc shl 8) or (bytes[i].toInt() and 255) }
    if (size != bytes.size - 8) return null
    return when (String(bytes, 12, 4, Charsets.US_ASCII)) {
        "VP8 ", "VP8L" -> bytes
        "VP8X" -> if ((bytes[20].toInt() and 2) == 0) bytes else null
        else -> null
    }
}
