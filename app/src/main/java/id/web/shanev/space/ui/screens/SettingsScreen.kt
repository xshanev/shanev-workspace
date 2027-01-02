package id.web.shanev.space.ui.screens

import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.webkit.WebView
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.webkit.WebViewCompat
import id.web.shanev.space.BuildConfig
import kotlinx.coroutines.launch
import id.web.shanev.space.R
import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.browser.proxy.ProxyCoreController
import id.web.shanev.space.browser.proxy.ProxyLocation
import id.web.shanev.space.browser.session.WebViewPool
import id.web.shanev.space.data.preferences.DownloadDestinationMode
import id.web.shanev.space.data.preferences.FontChoice
import id.web.shanev.space.data.preferences.ThemeMode
import id.web.shanev.space.domain.AiSiteConfig
import id.web.shanev.space.domain.SearchEngine
import id.web.shanev.space.domain.UserAgentPreset
import id.web.shanev.space.ui.components.UserAgentSheet
import id.web.shanev.space.domain.UrlResult
import id.web.shanev.space.domain.UrlValidator
import id.web.shanev.space.notification.NotificationPoster
import id.web.shanev.space.security.PinCrypto
import id.web.shanev.space.ui.SpaceViewModel
import id.web.shanev.space.ui.components.CardDivider
import id.web.shanev.space.ui.components.ConfirmationDialog
import id.web.shanev.space.ui.components.ErrorReportDialog
import id.web.shanev.space.util.AppLog
import id.web.shanev.space.util.StorageManager
import id.web.shanev.space.ui.components.CustomTopBar
import id.web.shanev.space.ui.components.GroupCard
import id.web.shanev.space.ui.components.PrimaryButton
import id.web.shanev.space.ui.components.SectionHeader
import id.web.shanev.space.ui.components.SettingsNavRow
import id.web.shanev.space.ui.components.SettingsSwitchRow
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.ui.theme.LocalShanevPalette
import id.web.shanev.space.ui.theme.ShanevColors
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(viewModel: SpaceViewModel, onOpenVpnStatus: () -> Unit = {}) {
    val context = LocalContext.current
    val palette = LocalShanevPalette.current
    val settings by viewModel.settings.collectAsState()
    val websites by viewModel.websites.collectAsState()
    val accounts by viewModel.accounts.collectAsState()

    var showThemePicker by remember { mutableStateOf(false) }
    var showDownloads by remember { mutableStateOf(false) }
    var showDestinationPicker by remember { mutableStateOf(false) }
    var showAccentPicker by remember { mutableStateOf(false) }
    var showFontPicker by remember { mutableStateOf(false) }
    var showHomepageEditor by remember { mutableStateOf(false) }
    var showSearchEnginePicker by remember { mutableStateOf(false) }
    var showUserAgentPicker by remember { mutableStateOf(false) }
    var showBrowserHomepageEditor by remember { mutableStateOf(false) }
    var showPollingPicker by remember { mutableStateOf(false) }
    var showPinSetup by remember { mutableStateOf(false) }
    var showManageData by remember { mutableStateOf(false) }
    var showClearCache by remember { mutableStateOf(false) }
    var storageRefresh by remember { mutableStateOf(0) }
    var storageBreakdown by remember {
        mutableStateOf<StorageManager.Breakdown?>(null)
    }
    var accountStorage by remember {
        mutableStateOf<Map<Long, StorageManager.AccountStorage>>(emptyMap())
    }
    var showCacheLimitPicker by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(storageRefresh, accounts) {
        val (breakdown, perAccount) = kotlinx.coroutines.withContext(
            kotlinx.coroutines.Dispatchers.IO
        ) {
            StorageManager.breakdown(context) to accounts.associate { account ->
                account.id to StorageManager.accountStorage(
                    context, account.id, account.profileId
                )
            }
        }
        storageBreakdown = breakdown
        accountStorage = perAccount
    }
    var showAbout by remember { mutableStateOf(false) }
    var checkingUpdate by remember { mutableStateOf(false) }
    var availableUpdate by remember {
        mutableStateOf<id.web.shanev.space.util.AppUpdate?>(null)
    }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val proxyState by ProxyCoreController.state.collectAsState()
    val proxyExit by ProxyCoreController.exitInfo.collectAsState()
    val proxyError by ProxyCoreController.error.collectAsState()
    val proxyStatus by ProxyCoreController.statusText.collectAsState()
    var showLocationPicker by remember { mutableStateOf(false) }
    var showCustomImport by remember { mutableStateOf(false) }
    var showLicenses by remember { mutableStateOf(false) }
    var showPrivacy by remember { mutableStateOf(false) }
    var reportDialog by remember {
        mutableStateOf<Triple<String, String, String>?>(null)
    }

    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        CustomTopBar(title = "Settings", subtitle = "Shanev Space ${BuildConfig.VERSION_NAME}")
        LazyColumn(
            contentPadding = PaddingValues(
                start = 20.dp, end = 20.dp, top = 4.dp, bottom = 120.dp
            )
        ) {
            item { SectionHeader("Appearance") }
            item {
                GroupCard {
                    SettingsNavRow(
                        iconRes = R.drawable.ic_moon,
                        title = "Theme",
                        value = when (settings.themeMode) {
                            ThemeMode.DARK -> "Dark"
                            ThemeMode.LIGHT -> "Light"
                            ThemeMode.SYSTEM -> "System"
                        },
                        onClick = { showThemePicker = true }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_palette,
                        title = "Accent colour",
                        value = ShanevColors.AccentChoices
                            .firstOrNull { it.second == settings.accentArgb }?.first
                            ?: "Custom",
                        onClick = { showAccentPicker = true }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_type,
                        title = "Font",
                        value = when (settings.fontChoice) {
                            FontChoice.INTER -> "Inter"
                            FontChoice.PLUS_JAKARTA_SANS -> "Plus Jakarta Sans"
                        },
                        onClick = { showFontPicker = true }
                    )
                }
            }

            item { SectionHeader("VPN / Proxy") }
            item {
                GroupCard {
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_shield,
                        title = "Proxy",
                        subtitle = when (proxyState) {
                            ProxyCoreController.State.ON ->
                                proxyExit?.let { "On · $it" }
                                    ?: "On · verifying exit IP…"
                            ProxyCoreController.State.STARTING ->
                                proxyStatus ?: "Starting…"
                            ProxyCoreController.State.ERROR ->
                                proxyError ?: "Could not start"
                            ProxyCoreController.State.OFF ->
                                "Route web traffic through a free " +
                                    "server in 21 countries. No system " +
                                    "VPN needed."
                        },
                        checked = settings.proxyEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings {
                                it.copy(proxyEnabled = enabled)
                            }
                            if (enabled) {
                                if (!ProxyCoreController.isSupported()) {
                                    Toast.makeText(
                                        context,
                                        "This WebView version does not " +
                                            "support proxy override",
                                        Toast.LENGTH_LONG
                                    ).show()
                                }
                                ProxyCoreController.enable(
                                    context,
                                    runCatching {
                                        ProxyLocation.valueOf(
                                            settings.proxyLocation
                                        )
                                    }.getOrDefault(
                                        ProxyLocation.SINGAPORE
                                    ),
                                    settings.proxyCustomConfig
                                ) { ok ->
                                    if (!ok) {
                                        viewModel.updateSettings {
                                            it.copy(proxyEnabled = false)
                                        }
                                        Toast.makeText(
                                            context,
                                            ProxyCoreController.error.value
                                                ?: "Could not start proxy",
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            } else {
                                ProxyCoreController.disable()
                            }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_globe,
                        title = "Server location",
                        value = runCatching {
                            ProxyLocation.valueOf(settings.proxyLocation)
                        }.getOrDefault(ProxyLocation.SINGAPORE).displayName,
                        onClick = { showLocationPicker = true }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_upload,
                        title = "Import own proxy",
                        value = if (settings.proxyCustomConfig.isBlank()) {
                            "None"
                        } else "Saved",
                        onClick = { showCustomImport = true }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_activity,
                        title = "VPN status",
                        value = when (proxyState) {
                            ProxyCoreController.State.ON -> "Connected"
                            ProxyCoreController.State.STARTING -> "Connecting"
                            else -> "Off"
                        },
                        onClick = onOpenVpnStatus
                    )
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Free public servers are run by unknown people " +
                        "(often Telegram communities) — not by Shanev. " +
                        "The operator can see your IP and which sites " +
                        "you connect to; HTTPS protects page content, " +
                        "not that metadata. Never sign in to banking or " +
                        "other sensitive accounts through a free node. " +
                        "For safety, import a config you trust.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            item { SectionHeader("Browser") }
            item {
                GroupCard {
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_globe,
                        title = "JavaScript",
                        subtitle = "Captcha and sign-in flows turn this on automatically",
                        checked = settings.javaScriptEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings { it.copy(javaScriptEnabled = enabled) }
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_monitor,
                        title = "Desktop site by default",
                        subtitle = "Request desktop pages in new sessions",
                        checked = settings.desktopSiteByDefault,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings {
                                it.copy(desktopSiteByDefault = enabled)
                            }
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_link,
                        title = "Third-party cookies",
                        subtitle = "Captcha and sign-in flows turn this on automatically",
                        checked = settings.thirdPartyCookies,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings { it.copy(thirdPartyCookies = enabled) }
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_picture_in_picture_2,
                        title = "Picture in picture",
                        subtitle = "Shrink the open space to a floating " +
                            "window when you leave the app",
                        checked = settings.pipEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings {
                                it.copy(pipEnabled = enabled)
                            }
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_panel_bottom_open,
                        title = "Link preview panel",
                        subtitle = "Cross-site links open as a preview window " +
                            "with a full-page button",
                        checked = settings.linkPreviewEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings {
                                it.copy(linkPreviewEnabled = enabled)
                            }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_smartphone,
                        title = "User agent",
                        value = UserAgentPreset
                            .fromName(settings.userAgentPreset).label,
                        onClick = { showUserAgentPicker = true }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_search,
                        title = "Search engine",
                        value = SearchEngine.fromName(settings.searchEngine).label,
                        onClick = { showSearchEnginePicker = true }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_compass,
                        title = "Browser homepage",
                        value = settings.browserHomepage
                            .removePrefix("https://")
                            .ifBlank {
                                SearchEngine.fromName(settings.searchEngine)
                                    .label + " home"
                            },
                        onClick = { showBrowserHomepageEditor = true }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_house,
                        title = "Default homepage",
                        value = settings.defaultHomepage
                            .removePrefix("https://")
                            .ifBlank { "Not set" },
                        onClick = { showHomepageEditor = true }
                    )
                }
            }

            item { SectionHeader("Downloads") }
            item {
                GroupCard {
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_file_down,
                        title = "Ask before downloading",
                        subtitle = "Confirm every file download",
                        checked = settings.askBeforeDownload,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings { it.copy(askBeforeDownload = enabled) }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_folder_down,
                        title = "Save downloads to",
                        value = when (
                            settings.downloadDestinationMode
                        ) {
                            DownloadDestinationMode.AUTO ->
                                "Downloads (automatic)"
                            DownloadDestinationMode.ASK ->
                                "Ask every time"
                            DownloadDestinationMode.FOLDER ->
                                settings.downloadFolderLabel
                                    .ifBlank { "Chosen folder" }
                        },
                        onClick = { showDestinationPicker = true }
                    )
                    if (settings.downloadDestinationMode ==
                        DownloadDestinationMode.FOLDER
                    ) {
                        CardDivider()
                        SettingsNavRow(
                            iconRes = R.drawable.ic_folder_down,
                            title = "Choose download folder",
                            value = settings.downloadFolderLabel
                                .ifBlank { "Not chosen yet" },
                            onClick = {
                                val activity = context as?
                                    id.web.shanev.space.MainActivity
                                activity?.launchOpenDocumentTree { uri ->
                                    if (uri != null) {
                                        val label = uri
                                            .lastPathSegment
                                            ?.substringAfterLast(':')
                                            ?.substringAfterLast('/')
                                            ?.ifBlank { null }
                                            ?: "Chosen folder"
                                        viewModel.updateSettings {
                                            it.copy(
                                                downloadFolderUri =
                                                    uri.toString(),
                                                downloadFolderLabel =
                                                    label
                                            )
                                        }
                                    }
                                }
                            }
                        )
                    }
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_folder_down,
                        title = "Open Downloads folder",
                        value = null,
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
                                )
                            }.onFailure {
                                Toast.makeText(
                                    context,
                                    "Downloads are saved to the system Downloads folder.",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    )
                }
            }

                        item { SectionHeader("Auto-allow default") }
            item {
                // Global default for every account; per-account
                // overrides live in the viewer's More menu and win
                // over this. Legacy per-website settings sit between.
                val globalAutoAllow = AiSiteConfig.decodeGlobal(
                    settings.autoAllowDefault
                )
                fun setGlobal(
                    value: id.web.shanev.space.domain.SiteAutoAllow
                ) {
                    viewModel.updateSettings {
                        it.copy(
                            autoAllowDefault =
                                AiSiteConfig.encodeGlobal(value)
                        )
                    }
                }
                GroupCard {
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_mic,
                        title = "Auto-allow microphone",
                        subtitle = "Default for all accounts",
                        checked = globalAutoAllow.microphone,
                        onCheckedChange = {
                            setGlobal(
                                globalAutoAllow.copy(microphone = it)
                            )
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_video,
                        title = "Auto-allow camera",
                        subtitle = "Default for all accounts",
                        checked = globalAutoAllow.camera,
                        onCheckedChange = {
                            setGlobal(globalAutoAllow.copy(camera = it))
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_map_pin,
                        title = "Auto-allow location",
                        subtitle = "Default for all accounts",
                        checked = globalAutoAllow.location,
                        onCheckedChange = {
                            setGlobal(
                                globalAutoAllow.copy(location = it)
                            )
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_bell,
                        title = "In-page notifications",
                        subtitle = "Default for all accounts",
                        checked = globalAutoAllow.notifications,
                        onCheckedChange = {
                            setGlobal(
                                globalAutoAllow.copy(notifications = it)
                            )
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_check,
                        title = "Auto-approve AI prompts",
                        subtitle = "Known AI sites only; per-account " +
                            "override in the More menu wins",
                        checked = globalAutoAllow.autoApprovePrompts,
                        onCheckedChange = {
                            setGlobal(
                                globalAutoAllow.copy(
                                    autoApprovePrompts = it
                                )
                            )
                        }
                    )
                }
            }

            item { SectionHeader("Notifications") }
            item {
                GroupCard {
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_bell,
                        title = "Notifications",
                        subtitle = "Master switch for all accounts",
                        checked = settings.notificationsEnabled,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings {
                                it.copy(notificationsEnabled = enabled)
                            }
                            if (enabled && Build.VERSION.SDK_INT >= 33 &&
                                !NotificationPoster.canPost(context)
                            ) {
                                val activity = context as?
                                    id.web.shanev.space.MainActivity
                                if (activity != null) {
                                    if (activity
                                            .notificationPermissionPermanentlyDenied()
                                    ) {
                                        activity.openNotificationSettings()
                                    } else {
                                        activity.requestNotificationPermission { }
                                    }
                                }
                            }
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_volume_2,
                        title = "Sound",
                        subtitle = null,
                        checked = settings.notificationSound,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings {
                                it.copy(notificationSound = enabled)
                            }
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_vibrate,
                        title = "Vibration",
                        subtitle = null,
                        checked = settings.notificationVibration,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings {
                                it.copy(notificationVibration = enabled)
                            }
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_layers,
                        title = "Group by account",
                        subtitle = "Bundle notifications from the same account",
                        checked = settings.notificationGrouping,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings {
                                it.copy(notificationGrouping = enabled)
                            }
                        }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_bell,
                        title = "Clear notification after opening",
                        subtitle = "Remove it from the status bar " +
                            "once you open it",
                        checked = settings.clearNotificationAfterOpening,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings {
                                it.copy(
                                    clearNotificationAfterOpening = enabled
                                )
                            }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_timer,
                        title = "Badge polling interval",
                        value = "${settings.pollingIntervalMinutes} min",
                        onClick = { showPollingPicker = true }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_bell_ring,
                        title = "Send test notification",
                        value = null,
                        onClick = {
                            val result = NotificationPoster.post(
                                context = context,
                                notification = id.web.shanev.space.data.database
                                    .NotificationEntity(
                                        id = 999_001,
                                        websiteId = 0,
                                        accountId = 0,
                                        title = "Test notification",
                                        body = "Notifications are working.",
                                        source = "system"
                                    ),
                                websiteName = "Shanev Space",
                                accountName = "Test",
                                settings = settings.copy(notificationsEnabled = true)
                            )
                            val activity = context as?
                                id.web.shanev.space.MainActivity
                            when (result) {
                                NotificationPoster.PostResult.POSTED ->
                                    Toast.makeText(
                                        context,
                                        "Test notification sent — check the status bar",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                NotificationPoster.PostResult.PERMISSION_MISSING -> {
                                    Toast.makeText(
                                        context,
                                        "Allow notifications for Shanev Space first.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    if (activity != null) {
                                        if (activity
                                                .notificationPermissionPermanentlyDenied()
                                        ) {
                                            activity.openNotificationSettings()
                                        } else {
                                            activity.requestNotificationPermission { }
                                        }
                                    }
                                }
                                NotificationPoster.PostResult.DISABLED -> {
                                    Toast.makeText(
                                        context,
                                        "Notifications are turned off for Shanev Space in Android settings.",
                                        Toast.LENGTH_LONG
                                    ).show()
                                    activity?.openNotificationSettings()
                                }
                                NotificationPoster.PostResult.FAILED ->
                                    Toast.makeText(
                                        context,
                                        "Could not post the test notification.",
                                        Toast.LENGTH_LONG
                                    ).show()
                            }
                        }
                    )
                }
            }

            item { SectionHeader("Privacy & security") }
            item {
                GroupCard {
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_lock,
                        title = "App lock",
                        subtitle = if (settings.appLockEnabled) {
                            "PIN or biometrics required on open"
                        } else {
                            "Require a PIN or biometrics on open"
                        },
                        checked = settings.appLockEnabled,
                        onCheckedChange = { enabled ->
                            if (enabled) {
                                showPinSetup = true
                            } else {
                                viewModel.updateSettings {
                                    it.copy(
                                        appLockEnabled = false,
                                        encryptedPinVerifier = null
                                    )
                                }
                            }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_database,
                        title = "Manage website data",
                        value = "${accounts.size} accounts",
                        onClick = { showManageData = true }
                    )

                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_shield_check,
                        title = "Session isolation",
                        value = if (ProfileManager.isSupported) "Active" else "Unavailable",
                        onClick = { showPrivacy = true }
                    )
                }
            }


            item { SectionHeader("Storage") }
            item {
                GroupCard {
                    SettingsNavRow(
                        iconRes = R.drawable.ic_download,
                        title = "Downloads",
                        value = null,
                        onClick = { showDownloads = true }
                    )
                    CardDivider()
                    val breakdown = storageBreakdown
                    SettingsNavRow(
                        iconRes = R.drawable.ic_database,
                        title = "Total used",
                        value = breakdown?.let {
                            StorageManager.formatBytes(it.totalBytes)
                        } ?: "…",
                        onClick = { storageRefresh++ }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_database,
                        title = "App",
                        value = breakdown?.let {
                            StorageManager.formatBytes(it.appBytes)
                        } ?: "…",
                        onClick = { storageRefresh++ }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_database,
                        title = "User data",
                        value = breakdown?.let {
                            StorageManager.formatBytes(it.dataBytes)
                        } ?: "…",
                        onClick = { storageRefresh++ }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_trash_2,
                        title = "Cache",
                        value = breakdown?.let {
                            StorageManager.formatBytes(it.cacheBytes)
                        } ?: "…",
                        onClick = { showClearCache = true }
                    )
                    CardDivider()
                    SettingsSwitchRow(
                        iconRes = R.drawable.ic_refresh_ccw,
                        title = "Auto-clear cache",
                        subtitle = "Clear cache automatically over " +
                            "${settings.cacheLimitMb} MB; you stay signed in",
                        checked = settings.autoCacheTrim,
                        onCheckedChange = { enabled ->
                            viewModel.updateSettings {
                                it.copy(autoCacheTrim = enabled)
                            }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_database,
                        title = "Cache limit",
                        value = "${settings.cacheLimitMb} MB",
                        onClick = { showCacheLimitPicker = true }
                    )
                }
            }
            if (accounts.isNotEmpty()) {
                item { SectionHeader("Storage by account (estimate)") }
                item {
                    GroupCard {
                        accounts.forEachIndexed { index, account ->
                            val website = websites.firstOrNull {
                                it.id == account.websiteId
                            }
                            val size = accountStorage[account.id]
                            SettingsNavRow(
                                iconRes = R.drawable.ic_trash_2,
                                title = "${website?.name ?: "Website"} · " +
                                    account.accountName,
                                value = size?.let {
                                    StorageManager.formatBytes(it.totalBytes) +
                                        " · cache " +
                                        StorageManager.formatBytes(it.cacheBytes)
                                } ?: "…",
                                onClick = {
                                    StorageManager.clearAccountCache(
                                        context, account.id, account.profileId
                                    )
                                    Toast.makeText(
                                        context,
                                        "Cache cleared for " +
                                            account.accountName +
                                            "; still signed in",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                    storageRefresh++
                                }
                            )
                            if (index < accounts.lastIndex) CardDivider()
                        }
                    }
                }
            }

            item { SectionHeader("Application") }
            item {
                GroupCard {
                    SettingsNavRow(
                        iconRes = R.drawable.ic_download,
                        title = "Export backup file",
                        value = null,
                        onClick = {
                            val launched = (context as?
                                id.web.shanev.space.MainActivity)
                                ?.launchCreateDocument(
                                    "shanev-space-backup.json"
                                ) { uri ->
                                    if (uri != null) {
                                        scope.launch(
                                            kotlinx.coroutines.Dispatchers.IO
                                        ) {
                                            val result = runCatching {
                                                val stream = context
                                                    .contentResolver
                                                    .openOutputStream(uri)
                                                    ?: error(
                                                        "Could not open " +
                                                            "destination"
                                                    )
                                                stream.use { out ->
                                                    out.write(
                                                        viewModel
                                                            .exportBackup()
                                                            .toByteArray(
                                                                Charsets.UTF_8
                                                            )
                                                    )
                                                    out.flush()
                                                }
                                            }
                                            kotlinx.coroutines.withContext(
                                                kotlinx.coroutines
                                                    .Dispatchers.Main
                                            ) {
                                                android.widget.Toast
                                                    .makeText(
                                                        context,
                                                        if (result.isSuccess)
                                                            "Backup exported"
                                                        else "Export failed: " +
                                                            (result
                                                                .exceptionOrNull()
                                                                ?.message
                                                                ?: "unknown"),
                                                        android.widget.Toast
                                                            .LENGTH_LONG
                                                    ).show()
                                            }
                                        }
                                    }
                                } ?: false
                            if (!launched) {
                                android.widget.Toast.makeText(
                                    context, "Could not open file picker",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_upload,
                        title = "Import backup file",
                        value = null,
                        onClick = {
                            val launched = (context as?
                                id.web.shanev.space.MainActivity)
                                ?.launchOpenDocument(
                                    arrayOf(
                                        "application/json", "text/plain"
                                    )
                                ) { uri ->
                                    if (uri != null) {
                                        scope.launch(
                                            kotlinx.coroutines.Dispatchers.IO
                                        ) {
                                            val json = runCatching {
                                                context.contentResolver
                                                    .openInputStream(uri)
                                                    ?.bufferedReader()
                                                    ?.readText()
                                            }.getOrNull()
                                            kotlinx.coroutines.withContext(
                                                kotlinx.coroutines
                                                    .Dispatchers.Main
                                            ) {
                                                if (json == null) {
                                                    android.widget.Toast
                                                        .makeText(
                                                            context,
                                                            "Could not read file",
                                                            android.widget
                                                                .Toast
                                                                .LENGTH_SHORT
                                                        ).show()
                                                } else {
                                                    viewModel.importBackup(
                                                        json
                                                    ) { message ->
                                                        android.widget.Toast
                                                            .makeText(
                                                                context,
                                                                message,
                                                                android.widget
                                                                    .Toast
                                                                    .LENGTH_LONG
                                                            ).show()
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } ?: false
                            if (!launched) {
                                android.widget.Toast.makeText(
                                    context, "Could not open file picker",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_bug,
                        title = "Last crash log",
                        value = null,
                        onClick = {
                            val log = runCatching {
                                java.io.File(context.filesDir, "last-crash.txt")
                                    .takeIf { it.exists() }?.readText()
                            }.getOrNull()
                            if (log.isNullOrBlank()) {
                                android.widget.Toast.makeText(
                                    context, "No crash recorded",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                reportDialog = Triple(
                                    "Shanev Space crash report",
                                    log,
                                    "shanev-crash.txt"
                                )
                            }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_history,
                        title = "Latest log",
                        value = null,
                        onClick = {
                            val log = AppLog.readForExport(context)
                            if (log.isBlank()) {
                                android.widget.Toast.makeText(
                                    context, "Log is empty",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                            } else {
                                reportDialog = Triple(
                                    "Shanev Space latest log",
                                    log,
                                    "shanev-latest.log"
                                )
                            }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_refresh_ccw,
                        title = "Check for updates",
                        value = if (checkingUpdate) {
                            "Checking..."
                        } else {
                            null
                        },
                        onClick = {
                            if (!checkingUpdate) {
                                checkingUpdate = true
                                scope.launch {
                                    val update = runCatching {
                                        id.web.shanev.space.util.UpdateChecker
                                            .check(BuildConfig.VERSION_NAME)
                                    }.getOrNull()
                                    checkingUpdate = false
                                    if (update != null) {
                                        availableUpdate = update
                                    } else {
                                        android.widget.Toast.makeText(
                                            context,
                                            "You are on the latest version, " +
                                                "or updates are unavailable",
                                            android.widget.Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                            }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_sparkles,
                        title = "Replay tour",
                        value = null,
                        onClick = {
                            viewModel.updateSettings {
                                it.copy(
                                    onboardingDone = false,
                                    spotlightTourDone = false
                                )
                            }
                        }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_info,
                        title = "About Shanev Space",
                        value = BuildConfig.VERSION_NAME,
                        onClick = { showAbout = true }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_history,
                        title = "Open-source licenses",
                        value = null,
                        onClick = { showLicenses = true }
                    )
                    CardDivider()
                    SettingsNavRow(
                        iconRes = R.drawable.ic_eye,
                        title = "Privacy information",
                        value = null,
                        onClick = { showPrivacy = true }
                    )
                }
            }
        }
    }

    reportDialog?.let { (title, detail, fileName) ->
        ErrorReportDialog(
            title = title,
            detail = detail,
            fileName = fileName,
            onDismiss = { reportDialog = null }
        )
    }

    availableUpdate?.let { update ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { availableUpdate = null },
            title = {
                androidx.compose.material3.Text(
                    "Update available: ${update.versionName}"
                )
            },
            text = {
                androidx.compose.material3.Text(
                    update.releaseNotes.ifBlank {
                        "A new version of Shanev Space is ready."
                    }.take(600)
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        id.web.shanev.space.util.UpdateChecker
                            .downloadAndInstall(context, update)
                        availableUpdate = null
                    }
                ) {
                    androidx.compose.material3.Text("Download & install")
                }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { availableUpdate = null }
                ) {
                    androidx.compose.material3.Text("Later")
                }
            }
        )
    }

    if (showLocationPicker) {
        val current = runCatching {
            ProxyLocation.valueOf(settings.proxyLocation)
        }.getOrDefault(ProxyLocation.SINGAPORE)
        CountryPickerSheet(
            current = current,
            onDismiss = { showLocationPicker = false },
            onSelect = { location ->
                showLocationPicker = false
                viewModel.updateSettings {
                    it.copy(proxyLocation = location.name)
                }
                if (location == ProxyLocation.CUSTOM &&
                    settings.proxyCustomConfig.isBlank()
                ) {
                    showCustomImport = true
                } else if (settings.proxyEnabled) {
                    ProxyCoreController.disable {
                        ProxyCoreController.enable(
                            context, location, settings.proxyCustomConfig
                        ) { ok ->
                            if (!ok) {
                                viewModel.updateSettings {
                                    it.copy(proxyEnabled = false)
                                }
                                Toast.makeText(
                                    context,
                                    ProxyCoreController.error.value
                                        ?: "Could not start proxy",
                                    Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                }
            }
        )
    }
    if (showCustomImport) {
        var draft by remember(settings.proxyCustomConfig) {
            mutableStateOf(settings.proxyCustomConfig)
        }
        AlertDialog(
            onDismissRequest = { showCustomImport = false },
            containerColor = palette.surfaceRaised,
            title = {
                Text(
                    "Import own proxy",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Column {
                    Text(
                        "Paste vless://, trojan://, ss:// or vmess:// " +
                            "links, one per line.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(12.dp))
                    androidx.compose.material3.OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp),
                        placeholder = { Text("vless://…") }
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showCustomImport = false
                    viewModel.updateSettings {
                        it.copy(
                            proxyCustomConfig = draft,
                            proxyLocation = ProxyLocation.CUSTOM.name
                        )
                    }
                    Toast.makeText(
                        context, "Proxy import saved", Toast.LENGTH_SHORT
                    ).show()
                }) { Text("Save", color = palette.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showCustomImport = false }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        )
    }
    if (showDownloads) {
        id.web.shanev.space.ui.components.DownloadHistorySheet(
            onDismiss = { showDownloads = false }
        )
    }
    if (showThemePicker) {
        OptionSheet(
            title = "Theme",
            options = listOf(
                "Dark" to (settings.themeMode == ThemeMode.DARK),
                "Light" to (settings.themeMode == ThemeMode.LIGHT),
                "System" to (settings.themeMode == ThemeMode.SYSTEM)
            ),
            onDismiss = { showThemePicker = false },
            onSelect = { index ->
                showThemePicker = false
                viewModel.updateSettings {
                    it.copy(
                        themeMode = listOf(
                            ThemeMode.DARK, ThemeMode.LIGHT, ThemeMode.SYSTEM
                        )[index]
                    )
                }
            }
        )
    }

    if (showFontPicker) {
        OptionSheet(
            title = "Font",
            options = listOf(
                "Inter" to (settings.fontChoice == FontChoice.INTER),
                "Plus Jakarta Sans" to
                    (settings.fontChoice == FontChoice.PLUS_JAKARTA_SANS)
            ),
            onDismiss = { showFontPicker = false },
            onSelect = { index ->
                showFontPicker = false
                viewModel.updateSettings {
                    it.copy(
                        fontChoice = if (index == 0) {
                            FontChoice.INTER
                        } else {
                            FontChoice.PLUS_JAKARTA_SANS
                        }
                    )
                }
            }
        )
    }

    if (showDestinationPicker) {
        val modes = DownloadDestinationMode.entries
        OptionSheet(
            title = "Save downloads to",
            options = modes.map { mode ->
                when (mode) {
                    DownloadDestinationMode.AUTO ->
                        "Downloads folder (automatic)"
                    DownloadDestinationMode.ASK ->
                        "Ask every time after downloading"
                    DownloadDestinationMode.FOLDER ->
                        "A folder I choose"
                } to (settings.downloadDestinationMode == mode)
            },
            onDismiss = { showDestinationPicker = false },
            onSelect = { index ->
                showDestinationPicker = false
                val mode = modes[index]
                viewModel.updateSettings {
                    it.copy(downloadDestinationMode = mode)
                }
                if (mode == DownloadDestinationMode.FOLDER &&
                    settings.downloadFolderUri.isBlank()
                ) {
                    val activity = context as?
                        id.web.shanev.space.MainActivity
                    activity?.launchOpenDocumentTree { uri ->
                        if (uri != null) {
                            val label = uri.lastPathSegment
                                ?.substringAfterLast(':')
                                ?.substringAfterLast('/')
                                ?.ifBlank { null } ?: "Chosen folder"
                            viewModel.updateSettings {
                                it.copy(
                                    downloadFolderUri = uri.toString(),
                                    downloadFolderLabel = label
                                )
                            }
                        }
                    }
                }
            }
        )
    }

    if (showPollingPicker) {
        val intervals = listOf(15, 30, 60, 180)
        OptionSheet(
            title = "Badge polling interval",
            options = intervals.map { minutes ->
                "Every $minutes minutes" to
                    (settings.pollingIntervalMinutes == minutes)
            },
            onDismiss = { showPollingPicker = false },
            onSelect = { index ->
                showPollingPicker = false
                viewModel.updateSettings {
                    it.copy(pollingIntervalMinutes = intervals[index])
                }
            }
        )
    }

    if (showAccentPicker) {
        ModalBottomSheet(
            onDismissRequest = { showAccentPicker = false },
            sheetState = rememberModalBottomSheetState(),
            containerColor = palette.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 22.dp, vertical = 8.dp)
            ) {
                Text(
                    "Accent colour",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                Spacer(Modifier.height(18.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    ShanevColors.AccentChoices.forEach { (name, argb) ->
                        val selected = settings.accentArgb == argb
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier
                                .weight(1f)
                                .clickable {
                                    viewModel.updateSettings { it.copy(accentArgb = argb) }
                                    showAccentPicker = false
                                }
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(CircleShape)
                                    .background(Color(argb))
                                    .border(
                                        width = if (selected) 3.dp else 1.dp,
                                        color = if (selected) {
                                            palette.textPrimary
                                        } else {
                                            palette.border
                                        },
                                        shape = CircleShape
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) {
                                    ShanevIcon(
                                        R.drawable.ic_check, null,
                                        tint = Color.White, size = 20.dp
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                name,
                                style = MaterialTheme.typography.labelSmall,
                                color = palette.textSecondary
                            )
                        }
                    }
                }
                Spacer(Modifier.height(22.dp))
            }
        }
    }

    if (showUserAgentPicker) {
        UserAgentSheet(
            title = "User agent",
            selectedPreset = UserAgentPreset
                .fromName(settings.userAgentPreset),
            customValue = settings.userAgentCustom,
            includeUseGlobal = false,
            globalLabel = "",
            onUseGlobal = {},
            onSelectPreset = { preset ->
                viewModel.updateSettings {
                    it.copy(userAgentPreset = preset.name)
                }
                showUserAgentPicker = false
            },
            onSelectCustom = { custom ->
                viewModel.updateSettings {
                    it.copy(
                        userAgentPreset = UserAgentPreset.CUSTOM.name,
                        userAgentCustom = custom
                    )
                }
                showUserAgentPicker = false
            },
            onDismiss = { showUserAgentPicker = false }
        )
    }

    if (showSearchEnginePicker) {
        ModalBottomSheet(
            onDismissRequest = { showSearchEnginePicker = false },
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
                    "Search engine",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    "Used for searches and the Browser home page.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
                Spacer(Modifier.height(14.dp))
                SearchEngine.entries.forEach { engine ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .clickable {
                                viewModel.updateSettings {
                                    it.copy(searchEngine = engine.name)
                                }
                                showSearchEnginePicker = false
                            }
                            .padding(horizontal = 12.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            engine.label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        if (engine.name == settings.searchEngine) {
                            ShanevIcon(
                                R.drawable.ic_check, "Selected",
                                tint = palette.accent, size = 20.dp
                            )
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    if (showBrowserHomepageEditor) {
        var homepage by remember { mutableStateOf(settings.browserHomepage) }
        var homepageError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showBrowserHomepageEditor = false },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Browser homepage",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Column {
                    Text(
                        "Opened by the Browser Home button. Leave empty " +
                            "to use the search engine home page.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(14.dp))
                    FormField(
                        value = homepage,
                        onValueChange = { homepage = it; homepageError = null },
                        label = "Homepage URL",
                        placeholder = "google.com"
                    )
                    if (homepageError != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            homepageError ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.danger
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (homepage.isBlank()) {
                            viewModel.updateSettings {
                                it.copy(browserHomepage = "")
                            }
                            showBrowserHomepageEditor = false
                        } else {
                            when (val result = UrlValidator.normalize(homepage)) {
                                is UrlResult.Valid -> {
                                    viewModel.updateSettings {
                                        it.copy(browserHomepage = result.url)
                                    }
                                    showBrowserHomepageEditor = false
                                }
                                is UrlResult.Invalid ->
                                    homepageError = result.reason
                            }
                        }
                    }
                ) { Text("Save", color = palette.accent) }
            },
            dismissButton = {
                TextButton(
                    onClick = { showBrowserHomepageEditor = false }
                ) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        )
    }

    if (showHomepageEditor) {
        var homepage by remember { mutableStateOf(settings.defaultHomepage) }
        var homepageError by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showHomepageEditor = false },
            containerColor = palette.surfaceRaised,
            shape = RoundedCornerShape(24.dp),
            title = {
                Text(
                    "Default homepage",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
            },
            text = {
                Column {
                    Text(
                        "Available from the viewer's More menu. Leave empty to hide it.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                    Spacer(Modifier.height(14.dp))
                    FormField(
                        value = homepage,
                        onValueChange = { homepage = it; homepageError = null },
                        label = "Homepage URL",
                        placeholder = "example.com"
                    )
                    if (homepageError != null) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            homepageError ?: "",
                            style = MaterialTheme.typography.bodySmall,
                            color = palette.danger
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (homepage.isBlank()) {
                            viewModel.updateSettings { it.copy(defaultHomepage = "") }
                            showHomepageEditor = false
                        } else {
                            when (val result = UrlValidator.normalize(homepage)) {
                                is UrlResult.Valid -> {
                                    viewModel.updateSettings {
                                        it.copy(defaultHomepage = result.url)
                                    }
                                    showHomepageEditor = false
                                }
                                is UrlResult.Invalid -> homepageError = result.reason
                            }
                        }
                    }
                ) { Text("Save", color = palette.accent) }
            },
            dismissButton = {
                TextButton(onClick = { showHomepageEditor = false }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            }
        )
    }

    if (showPinSetup) {
        PinSetupDialog(
            onDismiss = { showPinSetup = false },
            onPinChosen = { pin ->
                showPinSetup = false
                val verifier = PinCrypto.createVerifier(pin)
                viewModel.updateSettings {
                    it.copy(appLockEnabled = true, encryptedPinVerifier = verifier)
                }
                Toast.makeText(context, "App lock enabled", Toast.LENGTH_SHORT).show()
            }
        )
    }

    if (showManageData) {
        ModalBottomSheet(
            onDismissRequest = { showManageData = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            containerColor = palette.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                Text(
                    "Website data",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary
                )
                Text(
                    "Clearing an account deletes only that account's cookies, " +
                        "storage and cache.",
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary
                )
                Spacer(Modifier.height(16.dp))
                if (accounts.isEmpty()) {
                    Text(
                        "No accounts yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                } else {
                    GroupCard {
                        accounts.forEachIndexed { index, account ->
                            val websiteName = websites
                                .firstOrNull { it.id == account.websiteId }?.name
                                ?: "Website"
                            SettingsNavRow(
                                iconRes = R.drawable.ic_database,
                                title = "$websiteName · ${account.accountName}",
                                value = "Clear",
                                onClick = {
                                    viewModel.clearAccountData(account)
                                    Toast.makeText(
                                        context,
                                        "Cleared ${account.accountName}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            )
                            if (index < accounts.lastIndex) CardDivider()
                        }
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    if (showClearCache) {
        ConfirmationDialog(
            title = "Clear cache?",
            message = "Cached pages and images for all accounts will be " +
                "deleted. You stay signed in; cookies and storage are kept.",
            confirmLabel = "Clear cache",
            onConfirm = {
                showClearCache = false
                StorageManager.clearAllCache(context)
                Toast.makeText(
                    context,
                    "Cache cleared; still signed in",
                    Toast.LENGTH_SHORT
                ).show()
                storageRefresh++
            },
            onDismiss = { showClearCache = false }
        )
    }


    if (showCacheLimitPicker) {
        AlertDialog(
            onDismissRequest = { showCacheLimitPicker = false },
            title = { Text("Cache limit") },
            text = {
                Column {
                    listOf(50, 100, 200, 500, 1024).forEach { limit ->
                        TextButton(onClick = {
                            viewModel.updateSettings {
                                it.copy(cacheLimitMb = limit)
                            }
                            showCacheLimitPicker = false
                        }) {
                            Text(
                                if (limit >= 1024) "1 GB" else "$limit MB"
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showCacheLimitPicker = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    if (showAbout) {
        InfoSheet(
            title = "About Shanev Space",
            body = """
                Shanev Space ${BuildConfig.VERSION_NAME}

                One application. Multiple websites. Multiple accounts.
                Independent sessions. Centralized notifications.

                Each account runs in its own AndroidX WebKit profile with
                separate cookies, local storage, IndexedDB and cache, so
                switching accounts never mixes logins.

                Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})
                WebView: ${webViewVersion(context)}
                Session isolation: ${if (ProfileManager.isSupported) "active" else "unavailable on this WebView"}

                Known limitations (Android WebView platform limits):
                • "Login with Google" does not work inside Space accounts
                  because Google blocks sign-in from embedded WebViews.
                  Use email/password sign-in, or open Google-only
                  websites in your browser.
                • No Web Push while the app is closed; optional badge
                  polling is periodic, not real-time.
                • No Chrome extensions.
                • No Web Bluetooth, USB, HID, Serial, XR or NFC.
                • No FedCM sign-in prompts.
                • No screen sharing (getDisplayMedia).
                • Passkeys only work on websites that accept this app;
                  arbitrary websites may reject them.
                • DRM video is Widevine L3 only, so HD streams may play
                  at lower resolution.
                • The proxy/VPN applies to all spaces at once; different
                  accounts cannot use different proxies simultaneously.
                • Free public VPN nodes are not safe or private: their
                  operators can see which sites you visit and your real
                  IP. Use your own trusted config for sensitive logins.
                • 32-bit devices are not supported (arm64 only).
                • Backup files do not include localStorage/IndexedDB,
                  so some websites may ask you to sign in once after
                  restoring.

                Created by xshanev
                github.com/xshanev/shanev-workspace
            """.trimIndent(),
            onDismiss = { showAbout = false }
        )
    }

    if (showLicenses) {
        LicensesSheet(onDismiss = { showLicenses = false })
    }

    if (showPrivacy) {
        InfoSheet(
            title = "Privacy information",
            body = """
                Everything stays on this device. Shanev Space has no server,
                no account system and no analytics.

                • Website passwords are never requested or stored. You sign
                  in on the website itself.
                • Each account's cookies and storage live in its own
                  app-private WebView profile.
                • Session data is excluded from Android backup and device
                  transfer.
                • Favicons are fetched from the website itself, never from
                  a third-party service.
                • Notifications come from pages you open (in-page
                  Notification API) or optional badge polling you enable
                  per account. Android WebView cannot receive Web Push
                  while the app is closed, so Shanev Space does not claim
                  real-time push.
                • Certificate errors are never bypassed.
            """.trimIndent(),
            onDismiss = { showPrivacy = false }
        )
    }
}

private fun webViewVersion(context: android.content.Context): String =
    runCatching {
        WebViewCompat.getCurrentWebViewPackage(context)?.versionName ?: "unknown"
    }.getOrDefault("unknown")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OptionSheet(
    title: String,
    options: List<Pair<String, Boolean>>,
    onDismiss: () -> Unit,
    onSelect: (Int) -> Unit
) {
    val palette = LocalShanevPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(),
        containerColor = palette.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary
            )
            Spacer(Modifier.height(14.dp))
            GroupCard {
                options.forEachIndexed { index, (label, selected) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onSelect(index) }
                            .padding(horizontal = 16.dp, vertical = 15.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            label,
                            style = MaterialTheme.typography.bodyLarge,
                            color = palette.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        if (selected) {
                            ShanevIcon(
                                R.drawable.ic_check, "Selected",
                                tint = palette.accent, size = 20.dp
                            )
                        }
                    }
                    if (index < options.lastIndex) CardDivider()
                }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InfoSheet(title: String, body: String, onDismiss: () -> Unit) {
    val palette = LocalShanevPalette.current
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 8.dp)
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary
            )
            Spacer(Modifier.height(14.dp))
            Text(
                body,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary
            )
            Spacer(Modifier.height(22.dp))
            PrimaryButton(
                text = "Done",
                modifier = Modifier.fillMaxWidth(),
                onClick = onDismiss
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LicensesSheet(onDismiss: () -> Unit) {
    val palette = LocalShanevPalette.current
    val context = LocalContext.current
    fun openUrl(url: String) {
        runCatching {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
            )
        }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = palette.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 22.dp, vertical = 8.dp)
        ) {
            Text(
                "Open-source licenses",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary
            )
            Spacer(Modifier.height(16.dp))
            // Developer profile card
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(palette.surfaceRaised)
                    .border(1.dp, palette.border, RoundedCornerShape(20.dp))
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(16.dp))
                        .background(palette.accent),
                    contentAlignment = Alignment.Center
                ) {
                    id.web.shanev.space.ui.components.AppLogoImage(
                        modifier = Modifier.fillMaxSize()
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(
                        "xshanev",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = palette.textPrimary
                    )
                    Text(
                        "Creator of Shanev Space",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.textSecondary
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                "GitHub — github.com/xshanev",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.accent,
                modifier = Modifier.clickable { openUrl("https://github.com/xshanev") }
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "Source code — github.com/xshanev/shanev-workspace",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.accent,
                modifier = Modifier.clickable {
                    openUrl("https://github.com/xshanev/shanev-workspace")
                }
            )
            Spacer(Modifier.height(8.dp))
            Text(
                "WhatsApp channel — updates and announcements",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = palette.accent,
                modifier = Modifier.clickable {
                    openUrl("https://whatsapp.com/channel/0029VbB4Kw8EFeXfeExaXc3Q")
                }
            )
            Spacer(Modifier.height(18.dp))
            Text(
                """
                Shanev Space is free and open-source software, released
                under the MIT License.

                Copyright (c) 2026 xshanev

                Permission is hereby granted, free of charge, to any person
                obtaining a copy of this software and associated
                documentation files, to deal in the software without
                restriction, including without limitation the rights to
                use, copy, modify, merge, publish, distribute, sublicense
                and/or sell copies of the software, subject to including
                the copyright notice and this permission notice in all
                copies or substantial portions of the software.

                THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY
                KIND, EXPRESS OR IMPLIED. IN NO EVENT SHALL THE AUTHORS
                OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR
                OTHER LIABILITY ARISING FROM THE SOFTWARE OR ITS USE.

                Built with open-source software:

                • Kotlin and Jetpack Compose (Apache License 2.0)
                • AndroidX Room, DataStore, WorkManager, WebKit, Biometric
                  (Apache License 2.0)
                • Lucide icons (ISC License)
                • Inter typeface (SIL Open Font License 1.1)
                • Plus Jakarta Sans (SIL Open Font License 1.1)
                • Eruda (MIT License)

                Full license texts are available from each project's
                repository. No website passwords are collected or stored.
                """.trimIndent(),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.textSecondary
            )
            Spacer(Modifier.height(22.dp))
            PrimaryButton(
                text = "Done",
                modifier = Modifier.fillMaxWidth(),
                onClick = onDismiss
            )
            Spacer(Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PinSetupDialog(
    onDismiss: () -> Unit,
    onPinChosen: (String) -> Unit
) {
    val palette = LocalShanevPalette.current
    var stage by remember { mutableStateOf(0) } // 0 = choose, 1 = confirm
    var pin by remember { mutableStateOf("") }
    var confirmPin by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val current = if (stage == 0) pin else confirmPin

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = palette.surfaceRaised,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                "Set app-lock PIN",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary
            )
        },
        text = {
            Column {
                Text(
                    if (stage == 0) {
                        "Choose a 4-6 digit PIN. Biometrics or your device " +
                            "credential can also unlock the app."
                    } else {
                        "Repeat the PIN to confirm."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textSecondary
                )
                Spacer(Modifier.height(14.dp))
                PinDots(pin = current)
                Spacer(Modifier.height(14.dp))
                PinPad(
                    onDigit = { digit ->
                        error = null
                        if (stage == 0) {
                            if (pin.length < 6) pin += digit
                        } else {
                            if (confirmPin.length < 6) confirmPin += digit
                        }
                    },
                    onBackspace = {
                        if (stage == 0) {
                            pin = pin.dropLast(1)
                        } else {
                            confirmPin = confirmPin.dropLast(1)
                        }
                    }
                )
                if (error != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(
                        error ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.danger
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = current.length in 4..6,
                onClick = {
                    if (stage == 0) {
                        stage = 1
                    } else if (confirmPin == pin) {
                        onPinChosen(pin)
                    } else {
                        error = "PINs do not match. Start again."
                        stage = 0
                        pin = ""
                        confirmPin = ""
                    }
                }
            ) {
                Text(
                    if (stage == 0) "Continue" else "Enable lock",
                    color = palette.accent
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = palette.textSecondary)
            }
        }
    )
}

@Composable
fun PinDots(pin: String, maxDots: Int = 6) {
    val palette = LocalShanevPalette.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(Modifier.weight(1f))
        repeat(maxDots) { index ->
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(
                        if (index < pin.length) palette.accent else palette.surface
                    )
                    .border(1.dp, palette.border, CircleShape)
            )
        }
        Spacer(Modifier.weight(1f))
    }
}

@Composable
fun PinPad(onDigit: (Char) -> Unit, onBackspace: () -> Unit) {
    val palette = LocalShanevPalette.current
    val rows = listOf(
        listOf('1', '2', '3'),
        listOf('4', '5', '6'),
        listOf('7', '8', '9'),
        listOf(' ', '0', '<')
    )
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        rows.forEach { row ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                row.forEach { key ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(
                                if (key == ' ') Color.Transparent else palette.surface
                            )
                            .clickable(enabled = key != ' ') {
                                if (key == '<') onBackspace() else onDigit(key)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (key == '<') {
                            ShanevIcon(
                                R.drawable.ic_arrow_left, "Backspace",
                                tint = palette.textPrimary, size = 20.dp
                            )
                        } else if (key != ' ') {
                            Text(
                                key.toString(),
                                style = MaterialTheme.typography.titleLarge,
                                color = palette.textPrimary
                            )
                        }
                    }
                }
            }
        }
    }
}
