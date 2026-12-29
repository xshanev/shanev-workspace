package id.web.shanev.space.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import id.web.shanev.space.R
import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.data.database.AccountEntity
import id.web.shanev.space.data.database.WebsiteEntity
import id.web.shanev.space.ui.SpaceViewModel
import id.web.shanev.space.ui.components.AccountCard
import id.web.shanev.space.ui.components.CardDivider
import id.web.shanev.space.ui.components.ConfirmationDialog
import id.web.shanev.space.ui.components.CustomTopBar
import id.web.shanev.space.ui.components.EmptyState
import id.web.shanev.space.ui.components.GroupCard
import id.web.shanev.space.ui.components.IconCircleButton
import id.web.shanev.space.ui.components.PrimaryButton
import id.web.shanev.space.ui.components.SectionHeader
import id.web.shanev.space.ui.components.SettingsNavRow
import id.web.shanev.space.ui.components.SettingsSwitchRow
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.ui.components.WebsiteAvatar
import id.web.shanev.space.ui.theme.LocalShanevPalette
import id.web.shanev.space.util.Format

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebsiteDetailScreen(
    viewModel: SpaceViewModel,
    website: WebsiteEntity,
    onBack: () -> Unit,
    onOpenAccount: (AccountEntity) -> Unit,
    onAddAccount: (WebsiteEntity) -> Unit,
    onWebsiteDeleted: () -> Unit
) {
    val context = LocalContext.current
    val palette = LocalShanevPalette.current
    val accounts by viewModel.accountsFor(website.id)
        .collectAsState(initial = emptyList())

    var showWebsiteMenu by remember { mutableStateOf(false) }
    var showEditWebsite by remember { mutableStateOf(false) }
    var showDeleteWebsite by remember { mutableStateOf(false) }
    var selectedAccount by remember { mutableStateOf<AccountEntity?>(null) }
    var renameAccount by remember { mutableStateOf<AccountEntity?>(null) }
    var iconAccount by remember { mutableStateOf<AccountEntity?>(null) }
    var clearAccount by remember { mutableStateOf<AccountEntity?>(null) }
    var deleteAccount by remember { mutableStateOf<AccountEntity?>(null) }
    var sharedProfileWarning by remember { mutableStateOf(false) }

    fun requestAddAccount() {
        if (!ProfileManager.isSupported && accounts.isNotEmpty()) {
            sharedProfileWarning = true
        } else {
            onAddAccount(website)
        }
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        CustomTopBar(
            title = website.name,
            subtitle = website.url.removePrefix("https://").removePrefix("http://"),
            onBack = onBack,
            actions = {
                IconCircleButton(
                    resId = R.drawable.ic_ellipsis,
                    contentDescription = "Website options",
                    onClick = { showWebsiteMenu = true }
                )
            }
        )

        LazyColumn(
            contentPadding = PaddingValues(
                start = 20.dp, end = 20.dp, top = 8.dp, bottom = 40.dp
            )
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(palette.surface)
                        .padding(18.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    WebsiteAvatar(website, size = 62.dp, cornerRadius = 18.dp)
                    Spacer(Modifier.width(16.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            website.name,
                            style = MaterialTheme.typography.headlineSmall,
                            color = palette.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            website.description?.takeIf { it.isNotBlank() }
                                ?: website.url,
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ShanevIcon(
                                if (ProfileManager.isSupported) {
                                    R.drawable.ic_shield_check
                                } else {
                                    R.drawable.ic_shield
                                },
                                null,
                                tint = if (ProfileManager.isSupported) {
                                    palette.success
                                } else {
                                    palette.danger
                                },
                                size = 15.dp
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                if (ProfileManager.isSupported) {
                                    "Isolated account sessions"
                                } else {
                                    "Shared session (WebView too old)"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (ProfileManager.isSupported) {
                                    palette.success
                                } else {
                                    palette.danger
                                }
                            )
                        }
                    }
                }
            }

            item { SectionHeader("Accounts") }

            if (accounts.isEmpty()) {
                item {
                    GroupCard {
                        EmptyState(
                            iconRes = R.drawable.ic_users,
                            title = "No accounts yet",
                            message = "Add an account and log in. It gets its " +
                                "own isolated session, separate from every " +
                                "other account.",
                            actionLabel = "Add account",
                            onAction = { requestAddAccount() }
                        )
                    }
                }
            } else {
                item {
                    GroupCard {
                        accounts.forEachIndexed { index, account ->
                            AccountCard(
                                account = account,
                                website = website,
                                subtitle = buildString {
                                    append(Format.relativeTime(account.lastAccessedAt))
                                    if (account.pollingEnabled) append("  ·  Polling on")
                                },
                                onClick = { onOpenAccount(account) },
                                trailing = {
                                    IconCircleButton(
                                        resId = R.drawable.ic_ellipsis,
                                        contentDescription = "Account options",
                                        onClick = { selectedAccount = account },
                                        background = Color.Transparent
                                    )
                                }
                            )
                            if (index < accounts.lastIndex) CardDivider()
                        }
                    }
                }
                item {
                    Spacer(Modifier.height(18.dp))
                    PrimaryButton(
                        text = "Add account",
                        iconRes = R.drawable.ic_plus,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = { requestAddAccount() }
                    )
                }
            }

            item { SectionHeader("Workspace") }
            item {
                GroupCard {
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_bell,
                        title = "Website notifications",
                        subtitle = "Applies to all accounts of ${website.name}",
                        checked = website.notificationEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.updateWebsite(
                                website.copy(notificationEnabled = enabled),
                                urlChanged = false
                            )
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_pencil,
                        title = "Edit website",
                        value = null,
                        onClick = { showEditWebsite = true }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_refresh_ccw,
                        title = "Refresh favicon",
                        value = null,
                        onClick = {
                            viewModel.refreshFavicon(website)
                            Toast.makeText(
                                context, "Refreshing favicon…", Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
            }
        }
    }

    // -- Website menu ---------------------------------------------------------
    if (showWebsiteMenu) {
        ModalBottomSheet(
            onDismissRequest = { showWebsiteMenu = false },
            sheetState = rememberModalBottomSheetState(),
            containerColor = palette.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp, vertical = 6.dp)
            ) {
                Text(
                    website.name,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                Spacer(Modifier.height(12.dp))
                GroupCard {
                    SettingsNavRow(
                        iconRes = R.drawable.ic_plus,
                        title = "Add account",
                        value = null,
                        onClick = {
                            showWebsiteMenu = false
                            requestAddAccount()
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_pencil,
                        title = "Edit website",
                        value = null,
                        onClick = {
                            showWebsiteMenu = false
                            showEditWebsite = true
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_refresh_ccw,
                        title = "Change icon (refresh favicon)",
                        value = null,
                        onClick = {
                            showWebsiteMenu = false
                            viewModel.refreshFavicon(website)
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_trash_2,
                        title = "Delete website",
                        value = null,
                        destructive = true,
                        onClick = {
                            showWebsiteMenu = false
                            showDeleteWebsite = true
                        }
                    )
                }
                Spacer(Modifier.height(18.dp))
            }
        }
    }

    if (showEditWebsite) {
        WebsiteFormSheet(
            existing = website,
            onDismiss = { showEditWebsite = false },
            onSave = { name, url, description, customIcon ->
                showEditWebsite = false
                viewModel.updateWebsite(
                    website.copy(
                        name = name,
                        url = url,
                        description = description?.takeIf { it.isNotBlank() },
                        customIcon = customIcon?.takeIf { it.isNotBlank() }
                    ),
                    urlChanged = url != website.url
                )
                Toast.makeText(context, "Website updated", Toast.LENGTH_SHORT).show()
            }
        )
    }

    if (showDeleteWebsite) {
        ConfirmationDialog(
            title = "Delete ${website.name}?",
            message = "The workspace and its ${accounts.size} account " +
                "session(s) stored on this device will be permanently " +
                "deleted. You will be logged out of those accounts here. " +
                "The accounts themselves are not deleted on the website.",
            confirmLabel = "Delete website",
            destructive = true,
            onConfirm = {
                showDeleteWebsite = false
                viewModel.deleteWebsite(website)
                onWebsiteDeleted()
            },
            onDismiss = { showDeleteWebsite = false }
        )
    }

    if (sharedProfileWarning) {
        AlertDialog(
            onDismissRequest = { sharedProfileWarning = false },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Sessions cannot be isolated",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Text(
                    "This device's Android System WebView does not support " +
                        "multi-profile isolation, so a second account would " +
                        "share cookies with the first and logging into one " +
                        "would replace the other. Update Android System " +
                        "WebView from the Play Store for true isolation.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        sharedProfileWarning = false
                        onAddAccount(website)
                    }
                ) { Text("Add anyway", color = palette.danger) }
            },
            dismissButton = {
                TextButton(onClick = { sharedProfileWarning = false }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        )
    }

    // -- Account menu -----------------------------------------------------------
    selectedAccount?.let { account ->
        // Re-read the freshest copy so toggles reflect current state.
        val fresh = accounts.firstOrNull { it.id == account.id } ?: account
        ModalBottomSheet(
            onDismissRequest = { selectedAccount = null },
            sheetState = rememberModalBottomSheetState(),
            containerColor = palette.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp, vertical = 6.dp)
            ) {
                Text(
                    fresh.accountName,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                Text(
                    "${website.name}  ·  ${Format.relativeTime(fresh.lastAccessedAt)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
                Spacer(Modifier.height(14.dp))
                GroupCard {
                    SettingsNavRow(
                        iconRes = R.drawable.ic_external_link,
                        title = "Open account",
                        value = null,
                        onClick = {
                            selectedAccount = null
                            onOpenAccount(fresh)
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_pencil,
                        title = "Rename account",
                        value = null,
                        onClick = {
                            selectedAccount = null
                            renameAccount = fresh
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_sparkles,
                        title = "Change account icon",
                        value = fresh.customIcon,
                        onClick = {
                            selectedAccount = null
                            iconAccount = fresh
                        }
                    )
                }
                Spacer(Modifier.height(14.dp))
                GroupCard {
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_bell,
                        title = "Account notifications",
                        subtitle = "In-page notifications while this account is open",
                        checked = fresh.notificationEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.updateAccount(
                                fresh.copy(notificationEnabled = enabled)
                            )
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_timer,
                        title = "Badge polling",
                        subtitle = "Periodically check for a new-activity badge. " +
                            "Not real-time.",
                        checked = fresh.pollingEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.updateAccount(
                                fresh.copy(
                                    pollingEnabled = enabled,
                                    lastBadgeCount = if (enabled) -1 else fresh.lastBadgeCount
                                )
                            )
                            if (enabled) viewModel.checkNotificationsNow()
                        }
                    )
                }
                Spacer(Modifier.height(14.dp))
                GroupCard {
                    SettingsNavRow(
                        iconRes = R.drawable.ic_database,
                        title = "Clear account data",
                        value = null,
                        onClick = {
                            selectedAccount = null
                            clearAccount = fresh
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_trash_2,
                        title = "Remove account",
                        value = null,
                        destructive = true,
                        onClick = {
                            selectedAccount = null
                            deleteAccount = fresh
                        }
                    )
                }
                Spacer(Modifier.height(18.dp))
            }
        }
    }

    renameAccount?.let { account ->
        TextInputDialog(
            title = "Rename account",
            label = "Account name",
            initialValue = account.accountName,
            confirmLabel = "Rename",
            onConfirm = { newName ->
                renameAccount = null
                if (newName.isNotBlank()) {
                    viewModel.renameAccount(account, newName.trim())
                }
            },
            onDismiss = { renameAccount = null }
        )
    }

    iconAccount?.let { account ->
        TextInputDialog(
            title = "Account icon",
            label = "Symbol (1–2 characters, empty = favicon)",
            initialValue = account.customIcon ?: "",
            confirmLabel = "Save",
            maxLength = 2,
            onConfirm = { symbol ->
                iconAccount = null
                viewModel.updateAccount(
                    account.copy(customIcon = symbol.trim().takeIf { it.isNotEmpty() })
                )
            },
            onDismiss = { iconAccount = null }
        )
    }

    clearAccount?.let { account ->
        ConfirmationDialog(
            title = "Clear account data?",
            message = "Cookies, storage and cache for ${account.accountName} " +
                "will be deleted and you will be logged out. Other accounts " +
                "are not affected.",
            confirmLabel = "Clear data",
            destructive = true,
            onConfirm = {
                clearAccount = null
                viewModel.clearAccountData(account)
                Toast.makeText(context, "Account data cleared", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { clearAccount = null }
        )
    }

    deleteAccount?.let { account ->
        ConfirmationDialog(
            title = "Remove ${account.accountName}?",
            message = "This account's isolated session on this device will " +
                "be permanently deleted. The account itself still exists " +
                "on ${website.name}.",
            confirmLabel = "Remove account",
            destructive = true,
            onConfirm = {
                deleteAccount = null
                viewModel.deleteAccount(account)
                Toast.makeText(context, "Account removed", Toast.LENGTH_SHORT).show()
            },
            onDismiss = { deleteAccount = null }
        )
    }
}

@Composable
fun TextInputDialog(
    title: String,
    label: String,
    initialValue: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    maxLength: Int = 64
) {
    val palette = LocalShanevPalette.current
    var value by remember { mutableStateOf(initialValue) }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(title, style = MaterialTheme.typography.titleLarge, color = palette.textPrimary)
        },
        text = {
            FormField(
                value = value,
                onValueChange = { value = it.take(maxLength) },
                label = label,
                placeholder = ""
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(value) }) {
                Text(confirmLabel, color = palette.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textSecondary)
            }
        }
    )
}
