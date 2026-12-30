package id.web.shanev.space.ui.screens

import android.os.Build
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.web.shanev.space.MainActivity
import id.web.shanev.space.R
import id.web.shanev.space.notification.NotificationPoster
import id.web.shanev.space.data.database.AccountEntity
import id.web.shanev.space.ui.SpaceViewModel
import id.web.shanev.space.ui.SpotlightKeys
import id.web.shanev.space.ui.SpotlightTargets
import id.web.shanev.space.ui.spotlightTarget
import id.web.shanev.space.ui.components.AccountCard
import id.web.shanev.space.ui.components.CardDivider
import id.web.shanev.space.ui.components.EmptyState
import id.web.shanev.space.ui.components.GroupCard
import id.web.shanev.space.ui.components.IconCircleButton
import id.web.shanev.space.ui.components.NotificationCard
import id.web.shanev.space.ui.components.PrimaryButton
import id.web.shanev.space.ui.components.SearchField
import id.web.shanev.space.ui.components.SectionHeader
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.ui.components.WebsiteAvatar
import id.web.shanev.space.ui.components.WebsiteCard
import id.web.shanev.space.ui.theme.LocalShanevPalette
import java.util.Calendar

@Composable
fun HomeScreen(
    viewModel: SpaceViewModel,
    onOpenWebsite: (Long) -> Unit,
    onOpenAccount: (AccountEntity) -> Unit,
    onAddWebsite: () -> Unit,
    onSeeNotifications: () -> Unit,
    onOpenNotification: (accountId: Long, sourceUrl: String?) -> Unit
) {
    val context = LocalContext.current
    val palette = LocalShanevPalette.current
    val settings by viewModel.settings.collectAsState()
    val websites by viewModel.websites.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val notifications by viewModel.notifications.collectAsState()
    var query by remember { mutableStateOf("") }

    val websitesById = remember(websites) { websites.associateBy { it.id } }
    val accountsByWebsite = remember(accounts) { accounts.groupBy { it.websiteId } }
    val recentAccounts = remember(accounts) {
        accounts.filter { it.lastAccessedAt != null }
            .sortedByDescending { it.lastAccessedAt }
            .take(5)
    }
    val greeting = remember {
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..21 -> "Good evening"
            else -> "Good night"
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 120.dp)
    ) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(
                            Brush.linearGradient(
                                listOf(palette.accent, palette.accent.copy(alpha = 0.55f))
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    ShanevIcon(R.drawable.ic_layers, null, tint = Color.White, size = 24.dp)
                }
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        greeting,
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    Text(
                        "Shanev Space",
                        style = MaterialTheme.typography.headlineMedium,
                        color = palette.textPrimary,
                        fontWeight = FontWeight.ExtraBold
                    )
                }
                IconCircleButton(
                    resId = R.drawable.ic_plus,
                    contentDescription = "Add website",
                    onClick = onAddWebsite,
                    modifier = Modifier.spotlightTarget(SpotlightKeys.HOME_ADD),
                    background = palette.accent,
                    tint = Color.White
                )
            }
            Spacer(Modifier.height(20.dp))
            SearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = "Search websites and accounts"
            )
        }

        item {
            NotificationReminderBanner(
                visible = settings.notificationsEnabled
            )
        }

        if (query.isNotBlank()) {
            val matchingWebsites = websites.filter {
                it.name.contains(query, ignoreCase = true) ||
                    it.url.contains(query, ignoreCase = true)
            }
            val matchingAccounts = accounts.filter {
                it.accountName.contains(query, ignoreCase = true) ||
                    websitesById[it.websiteId]?.name?.contains(query, ignoreCase = true) == true
            }
            item { SectionHeader("Results") }
            if (matchingWebsites.isEmpty() && matchingAccounts.isEmpty()) {
                item {
                    EmptyState(
                        iconRes = R.drawable.ic_search,
                        title = "Nothing found",
                        message = "No website or account matches \"$query\"."
                    )
                }
            }
            if (matchingWebsites.isNotEmpty()) {
                item {
                    GroupCard {
                        matchingWebsites.forEachIndexed { index, website ->
                            WebsiteCard(
                                website = website,
                                accountCount = accountsByWebsite[website.id]?.size ?: 0,
                                onClick = { onOpenWebsite(website.id) }
                            )
                            if (index < matchingWebsites.lastIndex) CardDivider()
                        }
                    }
                }
            }
            if (matchingAccounts.isNotEmpty()) {
                item { Spacer(Modifier.height(12.dp)) }
                item {
                    GroupCard {
                        matchingAccounts.forEachIndexed { index, account ->
                            AccountCard(
                                account = account,
                                website = websitesById[account.websiteId],
                                onClick = { onOpenAccount(account) }
                            )
                            if (index < matchingAccounts.lastIndex) CardDivider()
                        }
                    }
                }
            }
            return@LazyColumn
        }

        if (websites.isEmpty()) {
            item {
                Spacer(Modifier.height(28.dp))
                EmptyState(
                    iconRes = R.drawable.ic_globe,
                    title = "Your space is empty",
                    message = "Add a website, then create a separate account " +
                        "session for every login you use. Each account stays " +
                        "signed in independently.",
                    actionLabel = "Add your first website",
                    onAction = onAddWebsite
                )
            }
            return@LazyColumn
        }

        item {
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatCard(
                    iconRes = R.drawable.ic_globe,
                    value = websites.size.toString(),
                    label = if (websites.size == 1) "Website" else "Websites",
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    iconRes = R.drawable.ic_users,
                    value = accounts.size.toString(),
                    label = if (accounts.size == 1) "Account" else "Accounts",
                    modifier = Modifier.weight(1f)
                )
                StatCard(
                    iconRes = R.drawable.ic_bell,
                    value = notifications.count { !it.isRead }.toString(),
                    label = "Unread",
                    modifier = Modifier.weight(1f)
                )
            }
        }

        item { SectionHeader("Workspaces") }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                items(websites, key = { it.id }) { website ->
                    Column(
                        modifier = Modifier
                            .width(104.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(palette.surface)
                            .border(1.dp, palette.border, RoundedCornerShape(20.dp))
                            .clickable { onOpenWebsite(website.id) }
                            .padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        WebsiteAvatar(website, size = 52.dp, cornerRadius = 16.dp)
                        Spacer(Modifier.height(10.dp))
                        Text(
                            website.name,
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = when (val count = accountsByWebsite[website.id]?.size ?: 0) {
                                0 -> "No accounts"
                                1 -> "1 account"
                                else -> "$count accounts"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 1
                        )
                    }
                }
                item {
                    Column(
                        modifier = Modifier
                            .width(104.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(palette.accent.copy(alpha = 0.12f))
                            .border(
                                1.dp,
                                palette.accent.copy(alpha = 0.4f),
                                RoundedCornerShape(20.dp)
                            )
                            .clickable { onAddWebsite() }
                            .padding(14.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(palette.accent.copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            ShanevIcon(
                                R.drawable.ic_plus, null,
                                tint = palette.accent, size = 26.dp
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "Add website",
                            style = MaterialTheme.typography.titleSmall,
                            color = palette.accent,
                            maxLines = 1
                        )
                        Text(
                            "New workspace",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        if (recentAccounts.isNotEmpty()) {
            item { SectionHeader("Recently accessed") }
            item {
                GroupCard {
                    recentAccounts.forEachIndexed { index, account ->
                        AccountCard(
                            account = account,
                            website = websitesById[account.websiteId],
                            onClick = { onOpenAccount(account) }
                        )
                        if (index < recentAccounts.lastIndex) CardDivider()
                    }
                }
            }
        }

        if (notifications.isNotEmpty()) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 20.dp, bottom = 8.dp)
                ) {
                    Text(
                        "RECENT NOTIFICATIONS",
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.textSecondary,
                        modifier = Modifier
                            .weight(1f)
                            .padding(start = 4.dp)
                    )
                    Text(
                        "See all",
                        style = MaterialTheme.typography.labelMedium,
                        color = palette.accent,
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { onSeeNotifications() }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }
            item {
                GroupCard {
                    val recent = notifications.take(3)
                    recent.forEachIndexed { index, notification ->
                        NotificationCard(
                            notification = notification,
                            website = websitesById[notification.websiteId],
                            accountName = accounts
                                .firstOrNull { it.id == notification.accountId }
                                ?.accountName ?: "Account",
                            onClick = {
                                viewModel.markNotificationRead(notification.id)
                                onOpenNotification(
                                    notification.accountId,
                                    notification.sourceUrl
                                )
                            }
                        )
                        if (index < recent.lastIndex) CardDivider()
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(24.dp))
            PrimaryButton(
                text = "Add website",
                iconRes = R.drawable.ic_plus,
                modifier = Modifier.fillMaxWidth(),
                onClick = onAddWebsite
            )
        }
    }
}

@Composable
private fun StatCard(
    iconRes: Int,
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    val palette = LocalShanevPalette.current
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(20.dp))
            .background(palette.surface)
            .border(1.dp, palette.border, RoundedCornerShape(20.dp))
            .padding(16.dp)
    ) {
        ShanevIcon(iconRes, null, tint = palette.accent, size = 20.dp)
        Spacer(Modifier.height(10.dp))
        Text(
            value,
            style = MaterialTheme.typography.headlineMedium,
            color = palette.textPrimary,
            fontWeight = FontWeight.Bold
        )
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = palette.textSecondary
        )
    }
}

/**
 * Reminder to allow system notifications. Shows only while the
 * POST_NOTIFICATIONS permission is missing (API 33+) and notifications
 * are enabled; the X hides it for this session only, so it returns on
 * the next app start until permission is granted.
 */
@Composable
private fun NotificationReminderBanner(visible: Boolean) {
    val context = LocalContext.current
    val palette = LocalShanevPalette.current
    var dismissed by remember { mutableStateOf(false) }
    var granted by remember {
        mutableStateOf(NotificationPoster.canPost(context))
    }
    DisposableEffect(Unit) {
        onDispose { SpotlightTargets.bounds.remove(SpotlightKeys.HOME_BANNER) }
    }
    if (!visible || dismissed || granted ||
        Build.VERSION.SDK_INT < 33
    ) {
        return
    }
    Spacer(Modifier.height(16.dp))
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .spotlightTarget(SpotlightKeys.HOME_BANNER)
            .clip(RoundedCornerShape(16.dp))
            .background(palette.accent.copy(alpha = 0.14f))
            .border(
                1.dp, palette.accent.copy(alpha = 0.4f),
                RoundedCornerShape(16.dp)
            )
            .padding(start = 16.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ShanevIcon(
            R.drawable.ic_bell_ring, null,
            tint = palette.accent, size = 22.dp
        )
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                "Turn on notifications",
                style = MaterialTheme.typography.titleSmall,
                color = palette.textPrimary
            )
            Text(
                "Allow system notifications so account activity " +
                    "can reach you outside the app.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.textSecondary
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Turn on",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                color = palette.accent,
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .clickable {
                        val activity = context as? MainActivity
                        if (activity != null) {
                            if (activity
                                    .notificationPermissionPermanentlyDenied()
                            ) {
                                activity.openNotificationSettings()
                            } else {
                                activity.requestNotificationPermission {
                                    result -> granted = result
                                }
                            }
                        }
                    }
                    .padding(horizontal = 4.dp, vertical = 4.dp)
            )
        }
        IconCircleButton(
            resId = R.drawable.ic_x,
            contentDescription = "Dismiss notification reminder",
            onClick = { dismissed = true }
        )
    }
}
