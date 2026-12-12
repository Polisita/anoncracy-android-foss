package com.anoncracy.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import kotlinx.coroutines.launch

@Composable
internal fun PostImages(api: PublicReader, post: Post, previewOnly: Boolean = false) {
    var selected by rememberSaveable(post.id) { mutableIntStateOf(-1) }
    fun description(index: Int) =
        post.images[index].alt.ifBlank { "Image " + (index + 1) + " for " + post.title }
    val inlineImages = if (previewOnly) post.images.take(1) else post.images
    inlineImages.forEachIndexed { index, photo ->
        AsyncImage(
            model = photo.preview,
            imageLoader = api.images,
            contentDescription = description(index),
            contentScale = ContentScale.Fit,
            modifier =
                Modifier.fillMaxWidth().heightIn(min = 90.dp, max = 260.dp).clickable(
                    onClickLabel = "Open image"
                ) {
                    selected = index
                },
        )
        if (photo.caption.isNotBlank())
            Text(photo.caption, style = MaterialTheme.typography.bodySmall)
    }
    if (previewOnly && post.images.size > 1)
        TextButton(onClick = { selected = 0 }) { Text("View all ${post.images.size} images") }
    if (selected !in post.images.indices) return
    Dialog(
        onDismissRequest = { selected = -1 },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val pager = rememberPagerState(initialPage = selected, pageCount = { post.images.size })
        val scope = rememberCoroutineScope()
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Image " + (pager.currentPage + 1) + " of " + post.images.size,
                        Modifier.weight(1f),
                    )
                    TextButton(onClick = { selected = -1 }) { Text("Close gallery") }
                }
                HorizontalPager(pager, Modifier.fillMaxWidth().weight(1f)) { index ->
                    AsyncImage(
                        model = post.images[index].full,
                        imageLoader = api.images,
                        contentDescription = description(index),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                val caption = post.images[pager.currentPage].caption
                if (caption.isNotBlank()) Text(caption)
                if (post.images.size > 1)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(
                            enabled = pager.currentPage > 0,
                            onClick = {
                                scope.launch { pager.animateScrollToPage(pager.currentPage - 1) }
                            },
                        ) {
                            Text("Previous")
                        }
                        TextButton(
                            enabled = pager.currentPage < post.images.lastIndex,
                            onClick = {
                                scope.launch { pager.animateScrollToPage(pager.currentPage + 1) }
                            },
                        ) {
                            Text("Next")
                        }
                    }
            }
        }
    }
}
