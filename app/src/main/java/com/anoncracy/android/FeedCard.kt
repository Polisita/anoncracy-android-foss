package com.anoncracy.android

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.Instant

// Both origins use the same reading surface and controls. IDs and mutations
// stay in their respective namespaces at the call sites.
@Composable
internal fun FeedCard(
    title: String?,
    open: () -> Unit,
    header: @Composable () -> Unit,
    body: @Composable () -> Unit,
    replies: Int,
    votes: @Composable () -> Unit,
    share: @Composable () -> Unit,
    bookmark: @Composable () -> Unit,
    more: @Composable () -> Unit,
) {
    Column(Modifier.fillMaxWidth().clickable(onClick = open).padding(horizontal = 16.dp).padding(top = 8.dp)) {
        header()
        if (title != null) Text(title, style = MaterialTheme.typography.titleMedium)
        body()
    }
    Row(
        Modifier.padding(horizontal = 4.dp).readerActionScroll(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        votes()
        Row(
            Modifier.clickable(onClick = open).sizeIn(minHeight = 48.dp, minWidth = 48.dp)
                .semantics { contentDescription = if (replies == 1) "1 reply" else "$replies replies" },
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_replies), null, Modifier.size(18.dp))
            Text(replies.toString(), style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(start = 4.dp))
        }
        share()
        bookmark()
        more()
    }
    HorizontalDivider()
}

@Composable
internal fun FeedHeader(
    community: String,
    author: String,
    posted: String,
    moderator: Boolean = false,
    openCommunity: (() -> Unit)? = null,
    openAuthor: ((String) -> Unit)? = null,
    source: String? = null,
) {
    val time = remember(posted) {
        runCatching { Duration.between(Instant.parse(posted), Instant.now()).toMinutes() }.getOrNull()?.let {
            when {
                it < 1 -> "now"
                it < 60 -> "${it}m"
                it < 1440 -> "${it / 60}h"
                else -> "${it / 1440}d"
            }
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(community,
            Modifier.widthIn(max = 148.dp)
                .then(if (openCommunity == null) Modifier else Modifier.clickable(onClick = openCommunity))
                .padding(vertical = 6.dp),
            style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (author.isNotBlank()) {
            Box(Modifier.weight(1f, fill = false)) {
                if (openAuthor != null) AuthorLink(author, moderator, openAuthor, compact = true)
                else Text(author, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (source != null) Text(source, Modifier.widthIn(max = 92.dp).semantics {
            contentDescription = "Fediverse source $source"
        }, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (time != null) Text(time, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
    }
}

@Composable
internal fun FeedBody(publisher: String?, excerpt: String, preview: @Composable () -> Unit) {
    // This is attribution, not a link. Only the discussion can open the article.
    if (!publisher.isNullOrBlank()) {
        Row(Modifier.padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            val tint = MaterialTheme.colorScheme.onSurfaceVariant
            Icon(painterResource(R.drawable.ic_article), null, Modifier.size(15.dp), tint = tint)
            Text(publisher, maxLines = 1, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelMedium, color = tint)
        }
    }
    preview()
    if (excerpt.isNotBlank()) Text(excerpt, maxLines = 3, overflow = TextOverflow.Ellipsis)
}

@Composable
internal fun CompactFeedCard(title: String?, open: () -> Unit, action: @Composable () -> Unit,
                             body: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(onClick = open).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (title != null) Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            action()
        }
        body()
    }
}
