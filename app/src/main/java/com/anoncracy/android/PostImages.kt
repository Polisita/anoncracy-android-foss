package com.anoncracy.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.*
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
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
    ImagePreviews(api, post, previewOnly) { selected = it }
    PostGallery(api, post, selected) { selected = it }
}

private fun Post.description(index: Int) =
    images[index].alt.ifBlank { "Image " + (index + 1) + " for " + title }

@Composable
internal fun ImagePreviews(api: PublicReader, post: Post, previewOnly: Boolean, open: (Int) -> Unit) {
    val inlineImages = if (previewOnly) post.images.take(1) else post.images
    inlineImages.forEachIndexed { index, photo ->
        AsyncImage(
            model = photo.preview,
            imageLoader = api.images,
            contentDescription = post.description(index),
            contentScale = ContentScale.Fit,
            modifier =
                Modifier.fillMaxWidth().heightIn(min = 90.dp, max = 260.dp).clickable(
                    onClickLabel = "Open image"
                ) {
                    open(index)
                },
        )
        if (photo.caption.isNotBlank())
            Text(photo.caption, style = MaterialTheme.typography.bodySmall)
    }
    if (previewOnly && post.images.size > 1)
        TextButton(onClick = { open(0) }) { Text("View all ${post.images.size} images") }
}

@Composable
internal fun PostGallery(api: PublicReader, post: Post, selected: Int, select: (Int) -> Unit) {
    if (selected !in post.images.indices) return
    Dialog(
        onDismissRequest = { select(-1) },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val pager = rememberPagerState(initialPage = selected, pageCount = { post.images.size })
        LaunchedEffect(pager.settledPage) { select(pager.settledPage) }
        val scope = rememberCoroutineScope()
        val reveal = remember { androidx.compose.animation.core.Animatable(0f) }
        LaunchedEffect(reveal) { reveal.animateTo(1f, spring(dampingRatio = 1f, stiffness = 480f)) }
        var tools by remember { mutableStateOf(true) }
        var pull by remember { mutableFloatStateOf(0f) }
        var tracking by remember { mutableStateOf(false) }
        val settle by animateFloatAsState(pull, spring(stiffness = 520f), label = "Photo return")
        Surface(Modifier.fillMaxSize().graphicsLayer {
            val distance = if (tracking) pull else settle
            val progress = (distance / (size.height * .48f).coerceAtLeast(1f)).coerceIn(0f, 1f)
            alpha = reveal.value * (1f - .72f * progress)
        }) {
            Column(Modifier.safeDrawingPadding().padding(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Image " + (pager.currentPage + 1) + " of " + post.images.size,
                        Modifier.weight(1f),
                    )
                    TextButton(onClick = { select(-1) }) { Text("Close gallery") }
                }
                HorizontalPager(pager, Modifier.fillMaxWidth().weight(1f)) { index ->
                    val photo = post.images[index]
                    var bounds by remember { mutableStateOf(IntSize.Zero) }
                    var scale by remember(photo.full, pager.settledPage) { mutableFloatStateOf(1f) }
                    var pan by remember(photo.full, pager.settledPage) { mutableStateOf(Offset.Zero) }
                    fun transform(focus: Offset, drag: Offset, factor: Float) {
                        val next = (scale * factor).coerceIn(1f, 5f)
                        val center = Offset(bounds.width / 2f, bounds.height / 2f)
                        val shift = (pan + center - focus) * (next / scale) + focus - center + drag
                        val limit = center * (next - 1f)
                        pan = Offset(shift.x.coerceIn(-limit.x, limit.x), shift.y.coerceIn(-limit.y, limit.y))
                        scale = next
                    }
                    val zoomScope = rememberCoroutineScope()
                    val transformState = rememberTransformableState { zoom, delta, _ ->
                        transform(Offset(bounds.width / 2f, bounds.height / 2f), delta, zoom)
                    }
                    AsyncImage(
                        model = post.images[index].full,
                        imageLoader = api.images,
                        contentDescription = post.description(index),
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().onSizeChanged { bounds = it }
                            .pointerInput(photo.full, bounds, pager.settledPage) {
                                detectTapGestures(
                                    onTap = { tools = !tools },
                                    onDoubleTap = { focus ->
                                        val target = if (scale > 1f) 1f else 2.5f
                                        zoomScope.launch {
                                            // A pinch or pan can interrupt the zoom immediately.
                                            transformState.transform {
                                                animate(scale, target, animationSpec = spring(
                                                    dampingRatio = 1f, stiffness = 450f,
                                                )) { value, _ ->
                                                    transform(focus, Offset.Zero, value / scale)
                                                }
                                                transform(focus, Offset.Zero, if (target == 1f) 0f else target / scale)
                                            }
                                        }
                                    },
                                )
                            }
                            .transformable(transformState, canPan = { scale > 1f })
                            .pointerInput(photo.full, bounds, scale == 1f, pager.settledPage) {
                                if (scale != 1f) return@pointerInput
                                try {
                                    awaitEachGesture {
                                        val start = awaitFirstDown(requireUnconsumed = false)
                                        // Match the iPhone touch gesture. Mouse and stylus retain distance-only dismissal.
                                        val velocity = if (start.type == PointerType.Touch) VelocityTracker() else null
                                        velocity?.addPosition(start.uptimeMillis, start.position)
                                        var lastMove = start.uptimeMillis
                                        var peakPull = 0f
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.singleOrNull() ?: break
                                            if (change.id != start.id || change.isConsumed) break
                                            val delta = change.position - start.position
                                            // Use the lift coordinate too. The last few pixels may reverse a pull.
                                            if (change.uptimeMillis > lastMove) {
                                                velocity?.addPosition(change.uptimeMillis, change.position)
                                            }
                                            if (!change.pressed) {
                                                val dismiss = dismissGalleryOnLift(
                                                    tracking = tracking, zoomed = scale != 1f,
                                                    horizontal = delta.x / density, down = delta.y / density,
                                                    priorDown = pull / density, peakDown = peakPull / density,
                                                    height = size.height / density,
                                                    slop = viewConfiguration.touchSlop / density,
                                                    velocity = velocity?.calculateVelocity()?.y?.div(density),
                                                    elapsedMillis = change.uptimeMillis - start.uptimeMillis,
                                                    sinceMoveMillis = change.uptimeMillis - lastMove,
                                                )
                                                if (dismiss) {
                                                    change.consume()
                                                    select(-1)
                                                }
                                                break
                                            }
                                            lastMove = change.uptimeMillis
                                            if (!tracking) {
                                                if (delta.getDistance() < viewConfiguration.touchSlop) continue
                                                if (delta.y < kotlin.math.abs(delta.x) * 1.4f) break
                                                tracking = true
                                            }
                                            change.consume()
                                            pull = delta.y.coerceAtLeast(0f)
                                            peakPull = maxOf(peakPull, pull)
                                        }
                                        tracking = false
                                        pull = 0f
                                    }
                                } finally { tracking = false; pull = 0f }
                            }
                            .graphicsLayer {
                                val distance = if (tracking) pull else settle
                                val progress = (distance / (size.height * .48f).coerceAtLeast(1f)).coerceIn(0f, 1f)
                                val fit = (.95f + .05f * reveal.value) * (1f - .12f * progress)
                                scaleX = scale * fit
                                scaleY = scale * fit
                                translationX = pan.x
                                // Move the artwork inside the touch surface. Moving the detector
                                // itself would subtract the previous frame from the drag distance.
                                translationY = pan.y + if (tracking) pull else settle
                            },
                    )
                }
                val caption = post.images[pager.currentPage].caption
                AnimatedVisibility(visible = tools) {
                    Column {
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
    }
}
