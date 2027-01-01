package id.web.shanev.space.ui.components

import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.web.shanev.space.R
import id.web.shanev.space.browser.DownloadEntry
import id.web.shanev.space.browser.DownloadStateLogic
import id.web.shanev.space.browser.DownloadStatus
import id.web.shanev.space.browser.DownloadStore
import id.web.shanev.space.ui.theme.LocalShanevPalette
import id.web.shanev.space.util.Format
import kotlinx.coroutines.delay

/**
 * Non-blocking download banner, overlaid at app level so it is
 * visible in the viewer, Browser tab and link preview alike.
 * Appears the moment a download click is detected; DONE only after
 * the file is saved. Success cards auto-hide after 3 s (history
 * keeps them), errors stay until dismissed or retried.
 */
@Composable
fun DownloadIndicatorOverlay(modifier: Modifier = Modifier) {
    val entries by DownloadStore.entries.collectAsState()
    val now = System.currentTimeMillis()
    val visible = entries.filter { entry ->
        entry.status.active ||
            entry.status == DownloadStatus.ERROR ||
            (entry.finishedAt != null && now - entry.finishedAt < 3_600)
    }.take(3)
    if (visible.isEmpty()) return
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        visible.forEach { entry ->
            androidx.compose.runtime.key(entry.id) {
                DownloadCard(entry)
            }
        }
    }
}

@Composable
private fun DownloadCard(entry: DownloadEntry) {
    val palette = LocalShanevPalette.current
    val context = LocalContext.current
    var shown by remember(entry.id) { mutableStateOf(false) }
    LaunchedEffect(entry.id) { shown = true }
    if (entry.status == DownloadStatus.DONE) {
        LaunchedEffect(entry.id) {
            // Auto-close success after ~3 s, with exit animation.
            delay(2_650)
            shown = false
            delay(350)
            DownloadStore.dismiss(entry.id)
        }
    }
    val shape = RoundedCornerShape(24.dp)
    val statusColor = when (entry.status) {
        DownloadStatus.DONE -> palette.success
        DownloadStatus.ERROR, DownloadStatus.STALLED -> palette.danger
        DownloadStatus.WAITING -> palette.textSecondary
        else -> palette.accent
    }
    AnimatedVisibility(
        visible = shown,
        enter = slideInVertically(
            animationSpec = spring(
                dampingRatio = Spring.DampingRatioMediumBouncy,
                stiffness = Spring.StiffnessMediumLow
            ),
            initialOffsetY = { it / 2 }
        ) + fadeIn() + scaleIn(initialScale = 0.94f),
        exit = slideOutVertically(
            animationSpec = spring(stiffness = Spring.StiffnessMedium),
            targetOffsetY = { it / 2 }
        ) + fadeOut() + scaleOut(targetScale = 0.94f)
    ) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(
                elevation = 18.dp, shape = shape,
                ambientColor = Color.Black.copy(alpha = 0.35f),
                spotColor = Color.Black.copy(alpha = 0.35f)
            )
            .clip(shape)
            .background(
                Brush.verticalGradient(
                    listOf(
                        palette.surfaceRaised.copy(alpha = 0.92f),
                        palette.surface.copy(alpha = 0.88f)
                    )
                )
            )
            .border(
                1.dp,
                Brush.verticalGradient(
                    listOf(
                        Color.White.copy(alpha = 0.22f),
                        statusColor.copy(alpha = 0.35f)
                    )
                ),
                shape
            )
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier.size(46.dp),
                contentAlignment = Alignment.Center
            ) {
                val ringPct = entry.percent
                if (entry.status.active && ringPct != null) {
                    val animatedRing by animateFloatAsState(
                        targetValue = ringPct / 100f,
                        animationSpec = spring(
                            stiffness = Spring.StiffnessMediumLow
                        ),
                        label = "download-ring"
                    )
                    Canvas(modifier = Modifier.size(46.dp)) {
                        val stroke = 3.dp.toPx()
                        drawArc(
                            color = statusColor.copy(alpha = 0.18f),
                            startAngle = 0f, sweepAngle = 360f,
                            useCenter = false,
                            topLeft = Offset(stroke / 2, stroke / 2),
                            size = Size(
                                size.width - stroke,
                                size.height - stroke
                            ),
                            style = Stroke(width = stroke)
                        )
                        drawArc(
                            color = statusColor,
                            startAngle = -90f,
                            sweepAngle = 360f * animatedRing,
                            useCenter = false,
                            topLeft = Offset(stroke / 2, stroke / 2),
                            size = Size(
                                size.width - stroke,
                                size.height - stroke
                            ),
                            style = Stroke(
                                width = stroke, cap = StrokeCap.Round
                            )
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(11.dp))
                        .background(statusColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        painterResource(
                            when (entry.status) {
                                DownloadStatus.DONE -> R.drawable.ic_check
                                DownloadStatus.ERROR,
                                DownloadStatus.CANCELLED -> R.drawable.ic_x
                                DownloadStatus.STALLED -> R.drawable.ic_timer
                                else -> R.drawable.ic_file_down
                            }
                        ),
                        contentDescription = null,
                        tint = statusColor,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    entry.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    detailLine(entry),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (entry.status == DownloadStatus.ERROR ||
                        entry.status == DownloadStatus.STALLED
                    ) palette.danger else palette.textPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            entry.percent?.let { pct ->
                Text(
                    "$pct%",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = statusColor
                )
                Spacer(Modifier.width(8.dp))
            }
            if (!entry.status.active) {
                Icon(
                    painterResource(R.drawable.ic_x),
                    contentDescription = "Dismiss",
                    tint = palette.textSecondary,
                    modifier = Modifier
                        .size(20.dp)
                        .clickable { DownloadStore.dismiss(entry.id) }
                )
            }
        }
        if (entry.status.active) {
            Spacer(Modifier.height(10.dp))
            val pct = entry.percent
            val animatedBar by animateFloatAsState(
                targetValue = (pct ?: 0) / 100f,
                animationSpec = spring(
                    stiffness = Spring.StiffnessMediumLow
                ),
                label = "download-bar"
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(palette.border.copy(alpha = 0.55f))
            ) {
                if (pct != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(animatedBar.coerceIn(0f, 1f))
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        statusColor.copy(alpha = 0.75f),
                                        statusColor
                                    )
                                )
                            )
                    )
                }
            }
        }
        Row(
            modifier = Modifier.padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when {
                entry.status == DownloadStatus.DONE -> {
                    ActionChip("Open file") {
                        if (!DownloadStore.openFile(context, entry)) {
                            Toast.makeText(
                                context, "No app can open this file",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    ActionChip("Open folder") {
                        if (!DownloadStore.openFolder(context)) {
                            Toast.makeText(
                                context,
                                "Saved in ${entry.location}",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
                entry.status.active -> {
                    ActionChip("Cancel") { DownloadStore.cancel(entry.id) }
                    if (entry.status == DownloadStatus.STALLED &&
                        DownloadStore.canRetry(entry.id)
                    ) {
                        ActionChip("Retry") {
                            DownloadStore.cancel(entry.id)
                            DownloadStore.retry(entry.id)
                        }
                    }
                }
                entry.status == DownloadStatus.ERROR &&
                    DownloadStore.canRetry(entry.id) -> {
                    ActionChip("Retry") { DownloadStore.retry(entry.id) }
                }
            }
        }
    }
    }
}

@Composable
private fun ActionChip(label: String, onClick: () -> Unit) {
    val palette = LocalShanevPalette.current
    val shape = RoundedCornerShape(999.dp)
    Box(
        modifier = Modifier
            .clip(shape)
            .background(palette.accent.copy(alpha = 0.16f))
            .border(1.dp, palette.accent.copy(alpha = 0.25f), shape)
            .clickable(onClick = onClick)
            .heightIn(min = 44.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = palette.accent,
            fontWeight = FontWeight.SemiBold
        )
    }
}

private fun detailLine(entry: DownloadEntry): String {
    val size = buildString {
        append(DownloadStateLogic.formatBytes(entry.downloadedBytes))
        if (entry.totalBytes > 0) {
            append(" / ")
            append(DownloadStateLogic.formatBytes(entry.totalBytes))
            entry.percent?.let { append(" · $it%") }
        }
        if (entry.speedBps > 0 && entry.status.active) {
            append(" · ")
            append(DownloadStateLogic.formatBytes(entry.speedBps))
            append("/s")
        }
    }
    return when (entry.status) {
        DownloadStatus.DONE ->
            "Saved · $size · ${entry.location}"
        DownloadStatus.ERROR ->
            "Failed at ${entry.stage}: ${entry.error ?: "unknown error"}"
        DownloadStatus.CANCELLED -> "Cancelled · ${entry.location}"
        DownloadStatus.STALLED ->
            "Stalled at ${entry.stage} · $size · ${entry.location}"
        DownloadStatus.WAITING ->
            // Say exactly what we wait for and how long; the
            // 20 s watchdog errors/retries instead of hanging.
            DownloadStateLogic.waitingLabel(entry) +
                if (entry.downloadedBytes > 0) {
                    " · $size · ${entry.location}"
                } else {
                    " · ${entry.location}"
                }
        DownloadStatus.SAVING ->
            "Saving · " +
                "${DownloadStateLogic.formatBytes(entry.savedBytes)}" +
                (if (entry.totalBytes > 0) {
                    " / " +
                        DownloadStateLogic.formatBytes(entry.totalBytes)
                } else "") +
                " · ${entry.location}"
        DownloadStatus.DOWNLOADING ->
            "Downloading · $size · ${entry.location}"
    }
}

/** Recent downloads: name, size, location, time, status, reopen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadHistorySheet(onDismiss: () -> Unit) {
    val palette = LocalShanevPalette.current
    val context = LocalContext.current
    val entries by DownloadStore.entries.collectAsState()
    var expandedId by remember { mutableStateOf<Long?>(null) }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
        containerColor = palette.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 18.dp, vertical = 6.dp)
                .heightIn(max = 560.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Text(
                "Downloads",
                style = MaterialTheme.typography.titleMedium,
                color = palette.textPrimary,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(10.dp))
            if (entries.isEmpty()) {
                Text(
                    "No downloads yet. Files you download from websites " +
                        "will show up here with their size and location.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
            }
            entries.forEach { entry ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(
                            enabled = entry.status == DownloadStatus.DONE
                        ) {
                            if (!DownloadStore.openFile(context, entry)) {
                                Toast.makeText(
                                    context, "No app can open this file",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        .padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        painterResource(R.drawable.ic_file_down),
                        contentDescription = null,
                        tint = palette.accent,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            entry.name,
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            buildString {
                                append(
                                    DownloadStateLogic.statusLabel(entry)
                                )
                                append(" · ")
                                append(
                                    DownloadStateLogic.formatBytes(
                                        entry.downloadedBytes
                                    )
                                )
                                append(" · ")
                                append(entry.location)
                                append(" · ")
                                append(
                                    Format.relativeTime(
                                        entry.finishedAt ?: entry.startedAt
                                    )
                                )
                                if (entry.status == DownloadStatus.ERROR) {
                                    append(" · ")
                                    append(entry.error ?: entry.stage)
                                }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (entry.status.active) {
                        ActionChip("Cancel") {
                            DownloadStore.cancel(entry.id)
                        }
                    } else if (entry.status == DownloadStatus.ERROR &&
                        DownloadStore.canRetry(entry.id)
                    ) {
                        ActionChip("Retry") { DownloadStore.retry(entry.id) }
                    }
                }
                // REMOVE-AFTER-PROOF: per-download diagnostics.
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(start = 34.dp)
                ) {
                    ActionChip(
                        if (expandedId == entry.id) "Hide log"
                        else "Diagnostics"
                    ) {
                        expandedId =
                            if (expandedId == entry.id) null
                            else entry.id
                    }
                    ActionChip("Copy log") {
                        val text = buildString {
                            appendLine("file: ${entry.name}")
                            appendLine(
                                "status: ${entry.status} " +
                                    "stage: ${entry.stage}"
                            )
                            appendLine(
                                "strategy winner: " +
                                    (entry.strategyWinner ?: "-")
                            )
                            appendLine(
                                "error: ${entry.error ?: "-"}"
                            )
                            appendLine(
                                "bytes: ${entry.downloadedBytes}/" +
                                    "${entry.totalBytes} " +
                                    "chunks: ${entry.chunkCount}"
                            )
                            appendLine("location: ${entry.location}")
                            entry.diagLog.forEach { appendLine(it) }
                        }
                        val clipboard = context.getSystemService(
                            ClipboardManager::class.java
                        )
                        clipboard?.setPrimaryClip(
                            ClipData.newPlainText(
                                "download log", text
                            )
                        )
                        Toast.makeText(
                            context, "Download log copied",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                if (expandedId == entry.id) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 34.dp, top = 6.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(palette.surfaceRaised)
                            .padding(10.dp)
                    ) {
                        Text(
                            "Strategy: " +
                                (entry.strategyWinner ?: "-") +
                                " · Stage: ${entry.stage}" +
                                (entry.error?.let { " · $it" } ?: ""),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = palette.textPrimary
                        )
                        if (entry.diagLog.isEmpty()) {
                            Text(
                                "No diagnostic events recorded.",
                                style =
                                    MaterialTheme.typography.bodySmall,
                                color = palette.textSecondary
                            )
                        }
                        entry.diagLog.forEach { line ->
                            Text(
                                line,
                                style =
                                    MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = palette.textSecondary
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}
