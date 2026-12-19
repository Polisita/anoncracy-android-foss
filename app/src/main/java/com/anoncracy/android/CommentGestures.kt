package com.anoncracy.android

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback

// Attach separately to the header and body, never the entire comment. Nested
// links and buttons consume their own input, and the action row is independent.
@Composable
internal fun commentGestures(
    collapsed: Boolean,
    readable: Boolean,
    viewer: Member?,
    signIn: () -> Unit,
    toggle: () -> Unit,
    collapseThread: () -> Unit,
    upvote: () -> Boolean,
): Modifier {
    val haptic = LocalHapticFeedback.current
    return Modifier.fillMaxWidth().combinedClickable(
        onClickLabel = if (collapsed) "Expand comment" else "Collapse comment",
        onClick = toggle,
        onLongClickLabel = "Collapse thread",
        onLongClick = {
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            collapseThread()
        },
        onDoubleClick = if (collapsed || !readable || (viewer != null && !viewer.canVoteHere())) null else ({
            if (viewer == null) signIn()
            else if (upvote()) haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        }),
    )
}
