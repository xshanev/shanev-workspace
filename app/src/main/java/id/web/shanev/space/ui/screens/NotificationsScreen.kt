package id.web.shanev.space.ui.screens

import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import id.web.shanev.space.R
import id.web.shanev.space.notification.NotificationPoster
import id.web.shanev.space.ui.SpaceViewModel
import id.web.shanev.space.ui.components.CardDivider
import id.web.shanev.space.ui.components.ConfirmationDialog
import id.web.shanev.space.ui.components.CustomTopBar
import id.web.shanev.space.ui.components.EmptyState
import id.web.shanev.space.ui.components.GroupCard
import id.web.shanev.space.ui.components.IconCircleButton
import id.web.shanev.space.ui.components.NotificationCard
import id.web.shanev.space.ui.components.SectionHeader
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.ui.theme.LocalShanevPalette

private enum class NotificationFilter { ALL, UNREAD }

@Composable
fun NotificationsScreen(
    viewModel: SpaceViewModel,
    onOpenNotification: (accountId: Long, sourceUrl: String?) -> Unit
) {
    val context = LocalContext.current
    val palette = LocalShanevPalette.current
    val notifications by viewModel.notifications.collectAsState()
    val websites by viewModel.websites.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val settings by viewModel.settings.collectAsState()

    var filter by remember { mutableStateOf(NotificationFilter.ALL) }
    var websiteFilter by remember { mutableStateOf<Long?>(null) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var permissionGranted by remember {
        mutableStateOf(NotificationPoster.canPost(context))
    }

    // Permission requests go through MainActivity fixed request codes;
    // a Compose launcher here overflowed 16-bit request codes and
    // force-closed the app.
    fun requestNotificationPermission() {
        val activity = context as? id.web.shanev.space.MainActivity
        if (activity == null) return
        if (activity.notificationPermissionPermanentlyDenied()) {
            activity.openNotificationSettings()
            return
        }
        activity.requestNotificationPermission { granted ->
            permissionGranted = granted
            if (!granted) {
                Toast.makeText(
                    context,
                    "Notifications will only appear inside Shanev Space.",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    val websitesById = remember(websites) { websites.associateBy { it.id } }
    val accountsById = remember(accounts) { accounts.associateBy { it.id } }
    val unread = notifications.count { !it.isRead }

    val filtered = notifications.filter { notification ->
        (filter == NotificationFilter.ALL || !notification.isRead) &&
            (websiteFilter == null || notification.websiteId == websiteFilter)
    }
    val grouped = remember(filtered) {
        filtered.groupBy { it.websiteId to it.accountId }
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        CustomTopBar(
            title = "Notifications",
            subtitle = when {
                !settings.notificationsEnabled -> "Turned off in Settings"
                unread == 0 -> "All caught up"
                unread == 1 -> "1 unread"
                else -> "$unread unread"
            },
            actions = {
                IconCircleButton(
                    resId = R.drawable.ic_refresh_ccw,
                    contentDescription = "Check badge polling now",
                    onClick = {
                        viewModel.checkNotificationsNow()
                        Toast.makeText(
                            context,
                            "Checking accounts with badge polling…",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                )
                Spacer(Modifier.width(8.dp))
                IconCircleButton(
                    resId = R.drawable.ic_check,
                    contentDescription = "Mark all as read",
                    onClick = { viewModel.markAllNotificationsRead() }
                )
                Spacer(Modifier.width(8.dp))
                IconCircleButton(
                    resId = R.drawable.ic_trash_2,
                    contentDescription = "Clear history",
                    onClick = { showClearConfirm = true }
                )
            }
        )

        if (Build.VERSION.SDK_INT >= 33 && !permissionGranted) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(palette.accent.copy(alpha = 0.14f))
                    .border(1.dp, palette.accent.copy(alpha = 0.4f), RoundedCornerShape(16.dp))
                    .clickable {
                        requestNotificationPermission()
                    }
                    .padding(16.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ShanevIcon(R.drawable.ic_bell_ring, null, tint = palette.accent, size = 22.dp)
                    Spacer(Modifier.width(12.dp))
                    Column {
                        Text(
                            "Allow system notifications",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.textPrimary
                        )
                        Text(
                            "So account activity can reach you outside the app.",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                FilterChip(
                    label = "All",
                    selected = filter == NotificationFilter.ALL && websiteFilter == null,
                    onClick = {
                        filter = NotificationFilter.ALL
                        websiteFilter = null
                    }
                )
            }
            item {
                FilterChip(
                    label = if (unread > 0) "Unread ($unread)" else "Unread",
                    selected = filter == NotificationFilter.UNREAD,
                    onClick = { filter = NotificationFilter.UNREAD }
                )
            }
            items(websites, key = { it.id }) { website ->
                FilterChip(
                    label = website.name,
                    selected = websiteFilter == website.id,
                    onClick = {
                        websiteFilter =
                            if (websiteFilter == website.id) null else website.id
                    }
                )
            }
        }

        if (filtered.isEmpty()) {
            EmptyState(
                iconRes = R.drawable.ic_bell,
                title = if (notifications.isEmpty()) "No notifications yet" else "Nothing here",
                message = if (notifications.isEmpty()) {
                    "Activity from your website accounts will appear here. " +
                        "Enable notifications per account, or turn on badge " +
                        "polling for periodic checks."
                } else {
                    "No notifications match this filter."
                },
                modifier = Modifier.weight(1f)
            )
        } else {
            LazyColumn(
                contentPadding = PaddingValues(
                    start = 20.dp, end = 20.dp, top = 6.dp, bottom = 120.dp
                )
            ) {
                grouped.forEach { (key, group) ->
                    val (websiteId, accountId) = key
                    val website = websitesById[websiteId]
                    val accountName = accountsById[accountId]?.accountName ?: "Account"
                    item(key = "header_${websiteId}_$accountId") {
                        SectionHeader("${website?.name ?: "Website"} · $accountName")
                    }
                    item(key = "group_${websiteId}_$accountId") {
                        GroupCard {
                            group.forEachIndexed { index, notification ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(modifier = Modifier.weight(1f)) {
                                        NotificationCard(
                                            notification = notification,
                                            website = website,
                                            accountName = accountName,
                                            onClick = {
                                                viewModel.markNotificationRead(notification.id)
                                                onOpenNotification(
                                                    notification.accountId,
                                                    notification.sourceUrl
                                                )
                                            }
                                        )
                                    }
                                    IconCircleButton(
                                        resId = R.drawable.ic_x,
                                        contentDescription = "Delete notification",
                                        onClick = {
                                            viewModel.deleteNotification(notification)
                                        },
                                        background = Color.Transparent
                                    )
                                    Spacer(Modifier.width(6.dp))
                                }
                                if (index < group.lastIndex) CardDivider()
                            }
                        }
                    }
                }
            }
        }
    }

    if (showClearConfirm) {
        ConfirmationDialog(
            title = "Clear notification history?",
            message = "All ${notifications.size} notifications stored in " +
                "Shanev Space will be deleted. This does not affect the websites.",
            confirmLabel = "Clear history",
            destructive = true,
            onConfirm = {
                showClearConfirm = false
                viewModel.clearNotifications()
            },
            onDismiss = { showClearConfirm = false }
        )
    }
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val palette = LocalShanevPalette.current
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) palette.accent else palette.surfaceRaised)
            .border(
                1.dp,
                if (selected) palette.accent else palette.border,
                RoundedCornerShape(999.dp)
            )
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 9.dp)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) Color.White else palette.textSecondary
        )
    }
}
