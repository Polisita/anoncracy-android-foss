package com.anoncracy.android

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal enum class SensitiveChoice { Hide, Blur, Show }

internal val Member?.nsfw: SensitiveChoice
    get() = if (this?.verifiedSession == true) sensitiveChoice else SensitiveChoice.Hide

internal val LocalSensitiveChoice = compositionLocalOf { SensitiveChoice.Hide }

internal fun JSONObject.sensitiveChoice(): SensitiveChoice {
    if (opt("is_adult") != true || (has("age_outstanding") && opt("age_outstanding") != false)) return SensitiveChoice.Hide
    return when (string("sensitive_content")) {
        "blur" -> SensitiveChoice.Blur
        "show" -> SensitiveChoice.Show
        else -> SensitiveChoice.Hide
    }
}

internal fun JSONObject.isMature() =
    optBoolean("is_sensitive") || optBoolean("sensitive_by_mod") || optBoolean("post_is_sensitive") ||
        optBoolean("community_is_sensitive") || optJSONObject("community")?.optBoolean("is_sensitive") == true ||
        optJSONObject("settings")?.optBoolean("is_sensitive") == true

@Composable
internal fun NsfwBadge() {
    val dark = MaterialTheme.colorScheme.surface.luminance() < .5f
    val ink = if (dark) Color(0xffffdf89) else Color(0xff854400)
    Text("NSFW", Modifier.background(ink.copy(alpha = .12f), RoundedCornerShape(50))
        .padding(horizontal = 8.dp, vertical = 2.dp), color = ink,
        style = MaterialTheme.typography.labelSmall)
}

// Never compose a hidden Text, accessible image description, link or gallery hit target.
// Android's Modifier.blur is a no-op below API 31. Instead draw a small offscreen
// preview, low-pass filter it, and hand only that blurred bitmap to Compose on every OS.
private fun coverBitmap(source: Bitmap?, text: String, background: Int, ink: Int): Bitmap {
    val w = 320
    val h = if (source == null) 88 else 154
    val preview = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(preview)
    canvas.drawColor(background)
    if (source != null) {
        val width = minOf(source.width, source.height * w / h)
        val height = minOf(source.height, source.width * h / w)
        val left = (source.width - width) / 2
        val top = (source.height - height) / 2
        canvas.drawBitmap(source, Rect(left, top, left + width, top + height), Rect(0, 0, w, h),
            Paint(Paint.FILTER_BITMAP_FLAG))
    } else {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = ink; textSize = 16f }
        val copy = text.take(300)
        canvas.translate(8f, 6f)
        StaticLayout.Builder.obtain(copy, 0, copy.length, paint, w - 16)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL).setMaxLines(4).build().draw(canvas)
    }
    // Repeated, filtered reductions approximate a box blur. Bilinear reconstruction
    // fades transitions without permitting zoom or exposing a full resolution frame.
    var low = preview
    val reductions = if (source == null) 4 else 5
    repeat(reductions) {
        low = Bitmap.createScaledBitmap(low, low.width / 2, low.height / 2, true)
    }
    return Bitmap.createScaledBitmap(low, w, h, true)
}

@Composable
internal fun SensitiveCover(api: PublicReader, excerpt: String, image: String? = null, reveal: () -> Unit) {
    val context = LocalContext.current
    val bg = MaterialTheme.colorScheme.surfaceContainerHigh
    val ink = MaterialTheme.colorScheme.onSurface
    key(image, excerpt, bg, ink) {
        val preview by produceState<Bitmap?>(null) {
            val source = image?.let {
                val request = ImageRequest.Builder(context).data(it).size(320, 154)
                    .allowHardware(false).build()
                (api.images.execute(request).drawable as? BitmapDrawable)?.bitmap
            }
            value = withContext(Dispatchers.Default) {
                coverBitmap(source, excerpt, bg.toArgb(), ink.toArgb())
            }
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(12.dp))
            .background(bg).heightIn(min = if (image == null) 84.dp else 154.dp),
            contentAlignment = Alignment.Center) {
            preview?.let {
                Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.matchParentSize(),
                    contentScale = ContentScale.FillBounds)
            }
            FilledTonalButton(onClick = reveal,
                modifier = Modifier.semantics { contentDescription = "View NSFW content" }) { Text("View") }
        }
    }
}

@Composable
internal fun SensitiveBody(
    api: PublicReader,
    identity: Any,
    sensitive: Boolean,
    excerpt: String,
    image: String? = null,
    content: @Composable () -> Unit,
) {
    val mode = LocalSensitiveChoice.current
    if (sensitive && mode == SensitiveChoice.Hide) return
    var viewed by remember(identity, sensitive, mode) { mutableStateOf(false) }
    if (sensitive && mode == SensitiveChoice.Blur && !viewed)
        SensitiveCover(api, excerpt, image) { viewed = true }
    else content()
}
