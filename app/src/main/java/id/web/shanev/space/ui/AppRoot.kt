package id.web.shanev.space.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import id.web.shanev.space.BuildConfig
import id.web.shanev.space.R
import id.web.shanev.space.browser.website.WebsiteViewerScreen
import id.web.shanev.space.data.database.AccountEntity
import id.web.shanev.space.data.database.WebsiteEntity
import id.web.shanev.space.data.repository.SpaceRepository
import id.web.shanev.space.ui.components.BottomNavItem
import id.web.shanev.space.ui.components.CustomBottomNavigation
import id.web.shanev.space.ui.components.EmptyState
import id.web.shanev.space.ui.components.ErrorReportDialog
import id.web.shanev.space.ui.components.DownloadIndicatorOverlay
import id.web.shanev.space.ui.screens.BrowserScreen
import id.web.shanev.space.ui.screens.HomeScreen
import id.web.shanev.space.ui.screens.LockScreen
import id.web.shanev.space.ui.screens.NotificationsScreen
import id.web.shanev.space.ui.screens.SettingsScreen
import id.web.shanev.space.ui.screens.VpnStatusScreen
import id.web.shanev.space.ui.screens.WebsiteDetailScreen
import id.web.shanev.space.ui.screens.WebsiteFormSheet
import id.web.shanev.space.ui.screens.WebsitesScreen
import id.web.shanev.space.ui.theme.LocalShanevPalette
import id.web.shanev.space.ui.theme.ShanevTheme
import id.web.shanev.space.notification.NotificationPoster
import id.web.shanev.space.util.AppUpdate
import id.web.shanev.space.util.UpdateChecker
import id.web.shanev.space.ui.components.ShanevIcon
import id.web.shanev.space.util.ChangelogKind
import id.web.shanev.space.util.UpdateInfoFormat
import id.web.shanev.space.util.UpdateLogic
import id.web.shanev.space.util.UpdateDownloadSize
import id.web.shanev.space.util.UpdateMeta
import id.web.shanev.space.util.parseChangelog

/** A notification tap that should open a specific account session. */
data class DeepLink(
    val accountId: Long,
    val sourceUrl: String?,
    val notificationId: Long,
    /** External http(s) link / share target: open in Browser tab. */
    val browserUrl: String? = null
)

private sealed interface Route {
    data object Main : Route
    data class WebsiteDetail(val websiteId: Long) : Route
    data class Viewer(
        val accountId: Long,
        val initialUrl: String?,
        val isNewAccount: Boolean
    ) : Route
}

private enum class MainTab { HOME, WEBSITES, BROWSER, NOTIFICATIONS, SETTINGS }

@Composable
fun AppRoot(
    viewModel: SpaceViewModel,
    deepLink: DeepLink?,
    onDeepLinkConsumed: () -> Unit
) {
    val settings by viewModel.settings.collectAsState()
    val settingsReady by viewModel.settingsReady.collectAsState()

    ShanevTheme(settings) {
        val palette = LocalShanevPalette.current
        val view = LocalView.current
        SideEffect {
            val window = (view.context as? android.app.Activity)?.window
            if (window != null) {
                // Status/navigation bar areas take the app theme colour,
                // not plain black or white, with matching icon contrast.
                @Suppress("DEPRECATION")
                window.statusBarColor = palette.background.toArgb()
                @Suppress("DEPRECATION")
                window.navigationBarColor = palette.background.toArgb()
                val controller = WindowCompat.getInsetsController(window, view)
                controller.isAppearanceLightStatusBars = !palette.isDark
                controller.isAppearanceLightNavigationBars = !palette.isDark
            }
        }
        var unlocked by rememberSaveable { mutableStateOf(false) }
        var splashVisible by rememberSaveable { mutableStateOf(true) }
        LaunchedEffect(Unit) {
            // Letters finish by ~850 ms; fade out right after. Content
            // loads underneath the whole time, so this never blocks use.
            delay(950)
            splashVisible = false
        }

        // Re-lock when the app leaves the foreground.
        val lifecycleOwner = LocalLifecycleOwner.current
        DisposableEffect(lifecycleOwner, settings.appLockEnabled) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_STOP && settings.appLockEnabled) {
                    unlocked = false
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(palette.background)
        ) {
            when {
                !settingsReady -> {
                    Box(modifier = Modifier.fillMaxSize())
                }
                settings.appLockEnabled && !unlocked -> {
                    LockScreen(
                        encryptedPinVerifier = settings.encryptedPinVerifier,
                        onUnlocked = { unlocked = true }
                    )
                }
                else -> {
                    MainContent(
                        viewModel = viewModel,
                        deepLink = deepLink,
                        onDeepLinkConsumed = onDeepLinkConsumed
                    )
                    CrashReportPrompt()
                    var whatsNewDone by remember { mutableStateOf(false) }
                    WhatsNewPrompt(viewModel = viewModel) {
                        whatsNewDone = true
                    }
                    if (whatsNewDone) {
                        UpdatePrompt(viewModel = viewModel)
                    }
                    UpdateDownloadDialog()
                    // Download banner: visible over viewer/Browser/
                    // preview, above their bottom toolbars.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = 92.dp),
                        contentAlignment = Alignment.BottomCenter
                    ) {
                        DownloadIndicatorOverlay()
                    }
                }
            }
            AnimatedVisibility(
                visible = splashVisible,
                exit = fadeOut(tween(260))
            ) {
                SplashOverlay()
            }
        }
    }
}

@Composable
private fun MainContent(
    viewModel: SpaceViewModel,
    deepLink: DeepLink?,
    onDeepLinkConsumed: () -> Unit
) {
    val context = LocalContext.current
    val websites by viewModel.websites.collectAsState()
    val accounts by viewModel.accounts.collectAsState()
    val unreadCount by viewModel.unreadCount.collectAsState()

    var route by remember { mutableStateOf<Route>(Route.Main) }
    var showVpnStatus by remember { mutableStateOf(false) }
    var tab by remember { mutableStateOf(MainTab.HOME) }
    // Let the splash finish before the spotlight tour appears; after
    // that it stays ready, so Replay tour from Settings is instant.
    var tourReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(1050)
        tourReady = true
    }
    var showAddWebsite by remember { mutableStateOf(false) }
    var addWebsiteKey by remember { mutableIntStateOf(0) }
    var browserInitialUrl by remember { mutableStateOf<String?>(null) }
    var prefillName by remember { mutableStateOf("") }
    var prefillUrl by remember { mutableStateOf("") }

    LaunchedEffect(deepLink) {
        val link = deepLink ?: return@LaunchedEffect
        if (link.browserUrl != null) {
            route = Route.Main
            tab = MainTab.BROWSER
            if (link.browserUrl.isNotEmpty()) {
                browserInitialUrl = link.browserUrl
            }
            onDeepLinkConsumed()
            return@LaunchedEffect
        }
        if (link.notificationId > 0) {
            viewModel.markNotificationRead(link.notificationId)
        }
        route = Route.Viewer(
            accountId = link.accountId,
            initialUrl = link.sourceUrl,
            isNewAccount = false
        )
        onDeepLinkConsumed()
    }

    fun openAccount(account: AccountEntity, initialUrl: String? = null) {
        route = Route.Viewer(account.id, initialUrl, isNewAccount = false)
    }

    fun addAccountFor(website: WebsiteEntity) {
        val existing = accounts.filter { it.websiteId == website.id }
        val name = SpaceRepository.newAccountName(existing)
        viewModel.addAccount(website.id, name) { accountId ->
            route = Route.Viewer(accountId, website.url, isNewAccount = true)
        }
    }

    fun openNotification(accountId: Long, sourceUrl: String?) {
        val account = accounts.firstOrNull { it.id == accountId }
        if (account != null) {
            openAccount(account, sourceUrl)
        } else {
            // Account may not be loaded yet; route by id and let the viewer
            // resolve it from the database flows.
            route = Route.Viewer(accountId, sourceUrl, isNewAccount = false)
        }
    }

    when (val current = route) {
        is Route.Main -> {
            val palette = LocalShanevPalette.current
            val backdrop = rememberLayerBackdrop {
                drawRect(palette.background)
                drawContent()
            }
            androidx.compose.runtime.CompositionLocalProvider(
                id.web.shanev.space.ui.components.LocalGlassBackdrop provides backdrop
            ) {
            Box(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .layerBackdrop(backdrop)
                ) {
                    // Ambient amethyst glow so the liquid glass bottom bar
                    // has colour to refract.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                androidx.compose.ui.graphics.Brush.radialGradient(
                                    colors = listOf(
                                        palette.accent.copy(alpha = 0.16f),
                                        androidx.compose.ui.graphics.Color.Transparent
                                    ),
                                    center = androidx.compose.ui.geometry.Offset(
                                        200f, 260f
                                    ),
                                    radius = 900f
                                )
                            )
                    )
                }
                // Content is NOT recorded into the backdrop: recording the
                // whole screen (including glass components themselves and
                // WebViews) is heavy and can crash the render thread.
                // Glass components refract only the ambient glow above.
                AnimatedContent(
                    targetState = tab,
                    transitionSpec = {
                        val direction =
                            if (targetState.ordinal > initialState.ordinal) 1 else -1
                        (slideInHorizontally(tween(280)) { it / 6 * direction } +
                            fadeIn(tween(220))) togetherWith
                            (slideOutHorizontally(tween(280)) { -it / 6 * direction } +
                                fadeOut(tween(180)))
                    },
                    label = "tabTransition"
                ) { currentTab ->
                when (currentTab) {
                    MainTab.HOME -> HomeScreen(
                        viewModel = viewModel,
                        onOpenWebsite = { route = Route.WebsiteDetail(it) },
                        onOpenAccount = { openAccount(it) },
                        onAddWebsite = {
                            addWebsiteKey++
                            showAddWebsite = true
                        },
                        onSeeNotifications = { tab = MainTab.NOTIFICATIONS },
                        onOpenNotification = { accountId, url ->
                            openNotification(accountId, url)
                        }
                    )
                    MainTab.WEBSITES -> WebsitesScreen(
                        viewModel = viewModel,
                        onOpenWebsite = { route = Route.WebsiteDetail(it) },
                        onAddWebsite = {
                            addWebsiteKey++
                            showAddWebsite = true
                        }
                    )
                    MainTab.BROWSER -> BrowserScreen(
                        viewModel = viewModel,
                        initialUrl = browserInitialUrl,
                        onInitialUrlConsumed = { browserInitialUrl = null },
                        onAddAsWebsite = { name, url ->
                            prefillName = name
                            prefillUrl = url
                            addWebsiteKey++
                            showAddWebsite = true
                        },
                        onExitBrowser = { tab = MainTab.HOME },
                        onOpenVpnStatus = { showVpnStatus = true }
                    )
                    MainTab.NOTIFICATIONS -> NotificationsScreen(
                        viewModel = viewModel,
                        onOpenNotification = { accountId, url ->
                            openNotification(accountId, url)
                        }
                    )
                    MainTab.SETTINGS -> SettingsScreen(
                        viewModel = viewModel,
                        onOpenVpnStatus = { showVpnStatus = true }
                    )
                }
                }
                AnimatedVisibility(
                    visible = tab != MainTab.BROWSER,
                    enter = slideInVertically(tween(260)) { it } + fadeIn(tween(200)),
                    exit = slideOutVertically(tween(260)) { it } + fadeOut(tween(180)),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 0.dp)
                ) {
                    CustomBottomNavigation(
                        items = listOf(
                            BottomNavItem("Home", R.drawable.ic_house),
                            BottomNavItem(
                                "Websites", R.drawable.ic_globe,
                                spotlightKey = SpotlightKeys.TAB_WEBSITES
                            ),
                            BottomNavItem(
                                "Browser", R.drawable.ic_compass,
                                spotlightKey = SpotlightKeys.TAB_BROWSER
                            ),
                            BottomNavItem(
                                "Notifications",
                                R.drawable.ic_bell,
                                badgeCount = unreadCount,
                                spotlightKey = SpotlightKeys.TAB_NOTIFICATIONS
                            ),
                            BottomNavItem(
                                "Settings", R.drawable.ic_settings,
                                spotlightKey = SpotlightKeys.TAB_SETTINGS
                            )
                        ),
                        selectedIndex = tab.ordinal,
                        onSelect = { tab = MainTab.entries[it] },
                        backdrop = backdrop
                    )
                }
                }
                if (tourReady) {
                    SpotlightTour(viewModel = viewModel) { index ->
                        tab = MainTab.entries[index]
                    }
                }
            }
            }
        }

        is Route.WebsiteDetail -> {
            val website = websites.firstOrNull { it.id == current.websiteId }
            BackHandler { route = Route.Main }
            if (website == null) {
                EmptyState(
                    iconRes = R.drawable.ic_globe,
                    title = "Website not found",
                    message = "It may have been deleted.",
                    actionLabel = "Back",
                    onAction = { route = Route.Main }
                )
            } else {
                WebsiteDetailScreen(
                    viewModel = viewModel,
                    website = website,
                    onBack = { route = Route.Main },
                    onOpenAccount = { openAccount(it) },
                    onAddAccount = { addAccountFor(it) },
                    onWebsiteDeleted = { route = Route.Main }
                )
            }
        }

        is Route.Viewer -> {
            val account = accounts.firstOrNull { it.id == current.accountId }
            val website = account?.let { acc ->
                websites.firstOrNull { it.id == acc.websiteId }
            }
            if (account == null || website == null) {
                // Either still loading from Room or the account was deleted.
                var waited by remember(current.accountId) { mutableStateOf(false) }
                LaunchedEffect(current.accountId) {
                    kotlinx.coroutines.delay(600)
                    waited = true
                }
                if (waited) {
                    EmptyState(
                        iconRes = R.drawable.ic_users,
                        title = "Account not found",
                        message = "It may have been removed.",
                        actionLabel = "Back",
                        onAction = { route = Route.Main }
                    )
                } else {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        id.web.shanev.space.ui.components.LoadingIndicator(
                            label = "Opening account…"
                        )
                    }
                }
            } else {
                key(account.id) {
                    WebsiteViewerScreen(
                        viewModel = viewModel,
                        website = website,
                        account = account,
                        initialUrl = current.initialUrl,
                        isNewAccount = current.isNewAccount,
                        onClose = { route = Route.WebsiteDetail(website.id) },
                        onSwitchAccount = { selected -> openAccount(selected) },
                        onAddAccount = { addAccountFor(website) },
                        onAccountSaved = {
                            route = Route.Viewer(
                                accountId = account.id,
                                initialUrl = null,
                                isNewAccount = false
                            )
                        },
                        onDiscardNewAccount = {
                            viewModel.deleteAccount(account)
                            route = Route.WebsiteDetail(website.id)
                        },
                        onOpenInBrowser = { url ->
                            browserInitialUrl = url
                            tab = MainTab.BROWSER
                            route = Route.Main
                        },
                        onOpenVpnStatus = { showVpnStatus = true }
                    )
                }
            }
        }
    }

    AnimatedVisibility(
        visible = showVpnStatus,
        enter = slideInVertically(tween(300)) { it / 4 } + fadeIn(tween(220)),
        exit = slideOutVertically(tween(260)) { it / 4 } + fadeOut(tween(180))
    ) {
        VpnStatusScreen(
            viewModel = viewModel,
            onBack = { showVpnStatus = false }
        )
    }

    if (showAddWebsite) {
        key(addWebsiteKey) {
            WebsiteFormSheet(
                existing = null,
                onDismiss = {
                    showAddWebsite = false
                    prefillName = ""
                    prefillUrl = ""
                },
                prefillName = prefillName,
                prefillUrl = prefillUrl,
                onSave = { name, url, description, customIcon ->
                    showAddWebsite = false
                    prefillName = ""
                    prefillUrl = ""
                    viewModel.addWebsite(name, url, description, customIcon) { websiteId ->
                        route = Route.WebsiteDetail(websiteId)
                    }
                }
            )
        }
    }
}


/** Version / date / download size / delta saving rows. */
@Composable
private fun UpdateInfoRows(meta: UpdateMeta) {
    val palette = LocalShanevPalette.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(palette.surface)
            .border(1.dp, palette.border, RoundedCornerShape(12.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        if (!UpdateDownloadSize.isKnown(meta.downloadSizeBytes)) {
            // Size metadata not certain yet: skeleton bars instead
            // of a number that would change a moment later.
            repeat(3) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .width(72.dp)
                            .height(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(palette.border)
                    )
                    Spacer(Modifier.weight(1f))
                    Box(
                        modifier = Modifier
                            .width(96.dp)
                            .height(10.dp)
                            .clip(RoundedCornerShape(5.dp))
                            .background(palette.border)
                    )
                }
            }
            return@Column
        }
        UpdateInfoFormat.summaryLines(meta).forEach { (label, value) ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 3.dp)
            ) {
                Text(
                    label,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.textSecondary,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    value,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (label == "You save") {
                        Color(0xFF34D399)
                    } else palette.textPrimary,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }
    }
}

/**
 * One-time "What's New" changelog after updating: shown once when
 * the installed versionCode is newer than the last one seen, never
 * on first install. Notes come from the cache saved when the
 * update was found, else the GitHub release tag, else local text.
 * The update-available prompt waits until this is dismissed so
 * two dialogs never stack.
 */
@Composable
private fun WhatsNewPrompt(
    viewModel: SpaceViewModel,
    onFinished: () -> Unit
) {
    val palette = LocalShanevPalette.current
    val settings by viewModel.settings.collectAsState()
    var notes by remember { mutableStateOf<String?>(null) }
    var meta by remember { mutableStateOf<UpdateMeta?>(null) }
    var handled by remember { mutableStateOf(false) }

    val context = LocalContext.current
    LaunchedEffect(settings.lastSeenVersionCode) {
        if (handled) return@LaunchedEffect
        // App opened after installing an update: the update
        // notification has done its job.
        NotificationPoster.cancelUpdate(context)
        when (UpdateLogic.whatsNewAction(
            settings.lastSeenVersionCode,
            BuildConfig.VERSION_CODE,
            settings.onboardingDone
        )) {
            UpdateLogic.WhatsNewAction.NONE -> {
                handled = true
                onFinished()
            }
            UpdateLogic.WhatsNewAction.RECORD_ONLY -> {
                handled = true
                viewModel.updateSettings {
                    it.copy(
                        lastSeenVersionCode = BuildConfig.VERSION_CODE
                    )
                }
                onFinished()
            }
            UpdateLogic.WhatsNewAction.SHOW -> {
                handled = true
                val cachedMeta = UpdateMeta.decode(
                    settings.pendingWhatsNewMeta
                )?.takeIf {
                    it.versionName == BuildConfig.VERSION_NAME
                }
                val cachedNotes = settings.pendingWhatsNewNotes
                    .takeIf {
                        it.isNotBlank() &&
                            settings.pendingWhatsNewVersion ==
                            BuildConfig.VERSION_NAME
                    }
                if (cachedNotes != null) {
                    meta = cachedMeta
                    notes = cachedNotes
                } else {
                    val info = UpdateChecker.fetchReleaseInfo(
                        BuildConfig.VERSION_NAME,
                        cachedMeta?.fromVersion ?: ""
                    )
                    meta = info?.meta ?: cachedMeta
                    notes = info?.notes?.takeIf { it.isNotBlank() }
                        ?: UpdateLogic.fallbackWhatsNew(
                            BuildConfig.VERSION_NAME
                        )
                }
            }
        }
    }

    val text = notes ?: return
    fun dismiss() {
        notes = null
        viewModel.updateSettings {
            it.copy(
                lastSeenVersionCode = BuildConfig.VERSION_CODE,
                pendingWhatsNewVersion = "",
                pendingWhatsNewNotes = "",
                pendingWhatsNewMeta = ""
            )
        }
        onFinished()
    }
    val changelog = remember(text) { parseChangelog(text.take(4000)) }
    AlertDialog(
        onDismissRequest = { dismiss() },
        containerColor = palette.surfaceRaised,
        title = {
            Column {
                Text(
                    "What's New",
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.textPrimary,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    buildString {
                        append("Shanev Space ")
                        append(BuildConfig.VERSION_NAME)
                        changelog.date?.let { append(" · $it") }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.accent
                )
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 440.dp),
                verticalArrangement =
                    androidx.compose.foundation.layout.Arrangement
                        .spacedBy(4.dp)
            ) {
                meta?.let { m ->
                    item(key = "update-meta") {
                        UpdateInfoRows(m)
                        Spacer(Modifier.height(6.dp))
                    }
                }
                changelog.sections.forEach { section ->
                    // High-contrast category colours, tuned per
                    // theme so text stays readable on both.
                    val kindColor = when (section.kind) {
                        ChangelogKind.NEW ->
                            if (palette.isDark) Color(0xFF34D399)
                            else Color(0xFF15803D)
                        ChangelogKind.FIXED ->
                            if (palette.isDark) Color(0xFF22D3EE)
                            else Color(0xFF0E7490)
                        ChangelogKind.IMPROVED ->
                            if (palette.isDark) Color(0xFFC084FC)
                            else Color(0xFF7E22CE)
                        ChangelogKind.PERFORMANCE ->
                            if (palette.isDark) Color(0xFF2DD4BF)
                            else Color(0xFF0F766E)
                        ChangelogKind.UI ->
                            if (palette.isDark) Color(0xFFF472B6)
                            else Color(0xFFBE185D)
                        ChangelogKind.SECURITY ->
                            if (palette.isDark) Color(0xFFFB923C)
                            else Color(0xFFC2410C)
                        ChangelogKind.BREAKING ->
                            if (palette.isDark) Color(0xFFFECACA)
                            else Color(0xFFFFFFFF)
                        ChangelogKind.REMOVED ->
                            if (palette.isDark) Color(0xFFF87171)
                            else Color(0xFFDC2626)
                        ChangelogKind.OTHER ->
                            if (palette.isDark) Color(0xFFA1A1AA)
                            else Color(0xFF52525B)
                    }
                    val chipBackground =
                        if (section.kind == ChangelogKind.BREAKING) {
                            if (palette.isDark) Color(0xFF7F1D1D)
                            else Color(0xFF991B1B)
                        } else {
                            kindColor.copy(alpha = 0.16f)
                        }
                    val chipBorder =
                        if (section.kind == ChangelogKind.BREAKING) {
                            Color(0xFFDC2626)
                        } else {
                            kindColor.copy(alpha = 0.55f)
                        }
                    item(key = "head-${section.kind}") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .padding(top = 12.dp, bottom = 4.dp)
                                .clip(RoundedCornerShape(999.dp))
                                .background(chipBackground)
                                .border(
                                    1.dp, chipBorder,
                                    RoundedCornerShape(999.dp)
                                )
                                .padding(
                                    horizontal = 10.dp, vertical = 5.dp
                                )
                        ) {
                            ShanevIcon(
                                when (section.kind) {
                                    ChangelogKind.NEW ->
                                        R.drawable.ic_sparkles
                                    ChangelogKind.IMPROVED ->
                                        R.drawable.ic_star
                                    ChangelogKind.FIXED ->
                                        R.drawable.ic_bug
                                    ChangelogKind.PERFORMANCE ->
                                        R.drawable.ic_gauge
                                    ChangelogKind.UI ->
                                        R.drawable.ic_palette
                                    ChangelogKind.SECURITY ->
                                        R.drawable.ic_shield_check
                                    ChangelogKind.BREAKING ->
                                        R.drawable.ic_triangle_alert
                                    ChangelogKind.REMOVED ->
                                        R.drawable.ic_trash_2
                                    ChangelogKind.OTHER ->
                                        R.drawable.ic_info
                                },
                                null,
                                tint = kindColor,
                                size = 16.dp
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                when (section.kind) {
                                    ChangelogKind.NEW -> "What's new"
                                    ChangelogKind.IMPROVED -> "Improved"
                                    ChangelogKind.FIXED -> "Fixed"
                                    ChangelogKind.PERFORMANCE ->
                                        "Performance"
                                    ChangelogKind.UI -> "UI"
                                    ChangelogKind.SECURITY -> "Security"
                                    ChangelogKind.BREAKING -> "Breaking"
                                    ChangelogKind.REMOVED -> "Removed"
                                    ChangelogKind.OTHER ->
                                        "Also in this update"
                                },
                                style = MaterialTheme.typography
                                    .titleSmall,
                                color = kindColor,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }
                    items(section.items, key = { "${section.kind}-$it" }) { item ->
                        Row(modifier = Modifier.padding(start = 4.dp)) {
                            Text(
                                "•",
                                color = if (
                                    section.kind ==
                                    ChangelogKind.BREAKING
                                ) {
                                    if (palette.isDark) {
                                        Color(0xFFEF4444)
                                    } else {
                                        Color(0xFF991B1B)
                                    }
                                } else {
                                    kindColor
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                item,
                                style = MaterialTheme.typography.bodyMedium,
                                color = palette.textSecondary
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { dismiss() }) {
                Text("Got it", color = palette.accent)
            }
        }
    )
}

/**
 * Checks GitHub Releases on app start and on every resume
 * (throttled to 15 minutes), offering the update in a dialog:
 * Update now, Later, or "Don't show this version again"
 * (remembered per version in settings). A periodic WorkManager
 * check (UpdateCheckWorker) covers the app-closed case with a
 * system notification; this dialog then appears on return.
 */
@Composable
private fun UpdatePrompt(viewModel: SpaceViewModel) {
    val context = LocalContext.current
    val palette = LocalShanevPalette.current
    val settings by viewModel.settings.collectAsState()
    var update by remember { mutableStateOf<AppUpdate?>(null) }
    var dontShowAgain by remember { mutableStateOf(false) }
    var lastCheckedAt by remember { mutableStateOf(0L) }
    var resumeTick by remember { mutableIntStateOf(0) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(resumeTick, settings.dismissedUpdateVersion) {
        val now = System.currentTimeMillis()
        if (now - lastCheckedAt < 15 * 60 * 1000L) {
            return@LaunchedEffect
        }
        lastCheckedAt = now
        val found = runCatching {
            UpdateChecker.check(BuildConfig.VERSION_NAME)
        }.getOrNull() ?: return@LaunchedEffect
        if (found.versionName == settings.dismissedUpdateVersion) {
            return@LaunchedEffect
        }
        if (update?.versionName != found.versionName) {
            update = found
            dontShowAgain = false
            // Cache notes for the post-install What's New dialog.
            viewModel.updateSettings {
                it.copy(
                    pendingWhatsNewVersion = found.versionName,
                    pendingWhatsNewNotes = found.releaseNotes,
                    pendingWhatsNewMeta = found.meta().encode()
                )
            }
        }
        // One real system notification per version, in addition to
        // the in-app dialog. No permission -> silently skip; the
        // dialog still shows.
        if (found.versionName != settings.lastNotifiedUpdateVersion) {
            val result = NotificationPoster.postUpdateAvailable(
                context, found.versionName
            )
            if (result == NotificationPoster.PostResult.POSTED) {
                viewModel.updateSettings {
                    it.copy(lastNotifiedUpdateVersion = found.versionName)
                }
            }
        }
    }

    val available = update ?: return
    fun dismiss() {
        if (dontShowAgain) {
            viewModel.updateSettings {
                it.copy(dismissedUpdateVersion = available.versionName)
            }
        }
        update = null
    }
    AlertDialog(
        onDismissRequest = { dismiss() },
        containerColor = palette.surfaceRaised,
        title = {
            Text(
                "New version ${available.versionName} available",
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary
            )
        },
        text = {
            Column {
                UpdateInfoRows(available.meta())
                Spacer(Modifier.height(12.dp))
                if (available.releaseNotes.isNotBlank()) {
                    val changelog = remember(available.versionName) {
                        parseChangelog(
                            available.releaseNotes.take(4000)
                        )
                    }
                    LazyColumn(
                        modifier = Modifier.heightIn(max = 300.dp)
                    ) {
                        changelog.sections.forEach { section ->
                            item(key = "upd-${section.kind}") {
                                Text(
                                    when (section.kind) {
                                        ChangelogKind.NEW ->
                                            "What's new"
                                        ChangelogKind.IMPROVED ->
                                            "Improved"
                                        ChangelogKind.FIXED -> "Fixed"
                                        ChangelogKind.PERFORMANCE ->
                                            "Performance"
                                        ChangelogKind.UI -> "UI"
                                        ChangelogKind.SECURITY ->
                                            "Security"
                                        ChangelogKind.BREAKING ->
                                            "Breaking"
                                        ChangelogKind.REMOVED ->
                                            "Removed"
                                        ChangelogKind.OTHER ->
                                            "Also in this update"
                                    },
                                    style = MaterialTheme.typography
                                        .titleSmall,
                                    color = palette.accent,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier
                                        .padding(top = 10.dp, bottom = 2.dp)
                                )
                            }
                            items(
                                section.items,
                                key = { "upd-${section.kind}-$it" }
                            ) { item ->
                                Text(
                                    "•  $item",
                                    style = MaterialTheme.typography
                                        .bodyMedium,
                                    color = palette.textSecondary
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { dontShowAgain = !dontShowAgain },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = dontShowAgain,
                        onCheckedChange = { dontShowAgain = it },
                        colors = CheckboxDefaults.colors(
                            checkedColor = palette.accent,
                            uncheckedColor = palette.textSecondary
                        )
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "Don't show this version again",
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.textSecondary
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = {
                UpdateChecker.downloadAndInstall(context, available)
                update = null
            }) {
                Text("Update", color = palette.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = { dismiss() }) {
                Text("Later", color = palette.textSecondary)
            }
        }
    )
}

/**
 * Visible update download: MB downloaded of total, percent and
 * speed, then the installing state. Shown wherever the download
 * was started from (update dialog or Settings).
 */
@Composable
private fun UpdateDownloadDialog() {
    val context = LocalContext.current
    val palette = LocalShanevPalette.current
    val state by UpdateChecker.downloadState.collectAsState()
    val download = state ?: return
    var hiddenFor by remember { mutableStateOf<String?>(null) }
    if (hiddenFor == download.versionName &&
        download.phase == UpdateChecker.DownloadPhase.DOWNLOADING
    ) {
        return
    }
    fun mb(bytes: Long): String =
        String.format(java.util.Locale.US, "%.1f", bytes / 1048576.0)
    AlertDialog(
        onDismissRequest = {
            if (download.phase ==
                UpdateChecker.DownloadPhase.DOWNLOADING
            ) {
                hiddenFor = download.versionName
            } else {
                UpdateChecker.dismissDownloadState()
            }
        },
        containerColor = palette.surfaceRaised,
        title = {
            Text(
                when (download.phase) {
                    UpdateChecker.DownloadPhase.DOWNLOADING ->
                        "Downloading Shanev Space ${download.versionName}"
                    UpdateChecker.DownloadPhase.INSTALLING ->
                        "Installing Shanev Space ${download.versionName}"
                    UpdateChecker.DownloadPhase.FAILED ->
                        "Update download failed"
                },
                style = MaterialTheme.typography.titleLarge,
                color = palette.textPrimary
            )
        },
        text = {
            Column {
                when (download.phase) {
                    UpdateChecker.DownloadPhase.DOWNLOADING -> {
                        LinearProgressIndicator(
                            progress = {
                                if (download.totalBytes > 0) {
                                    download.downloadedBytes.toFloat() /
                                        download.totalBytes
                                } else 0f
                            },
                            modifier = Modifier.fillMaxWidth(),
                            color = palette.accent,
                            trackColor = palette.border
                        )
                        Spacer(Modifier.height(12.dp))
                        if (UpdateDownloadSize.isKnown(
                                download.totalBytes
                            )
                        ) {
                            Text(
                                "${mb(download.downloadedBytes)} MB of " +
                                    "${mb(download.totalBytes)} MB · " +
                                    "${download.percent}%",
                                style = MaterialTheme.typography
                                    .bodyMedium,
                                color = palette.textPrimary
                            )
                        } else {
                            // No trustworthy total yet: skeleton,
                            // never a provisional number.
                            Box(
                                modifier = Modifier
                                    .width(180.dp)
                                    .height(12.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(palette.border)
                            )
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "Calculating download size…",
                                style = MaterialTheme.typography
                                    .bodyMedium,
                                color = palette.textSecondary
                            )
                        }
                        Text(
                            "Speed ${mb(download.speedBytesPerSec)} MB/s",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary
                        )
                    }
                    UpdateChecker.DownloadPhase.INSTALLING -> {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = palette.accent,
                            trackColor = palette.border
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            "Download complete " +
                                "(${mb(download.totalBytes)} MB). " +
                                "Confirm the install in the system " +
                                "installer.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary
                        )
                    }
                    UpdateChecker.DownloadPhase.FAILED -> {
                        Text(
                            download.error ?: "Download failed",
                            style = MaterialTheme.typography.bodyMedium,
                            color = palette.textSecondary
                        )
                    }
                }
            }
        },
        confirmButton = {
            when (download.phase) {
                UpdateChecker.DownloadPhase.DOWNLOADING -> {
                    TextButton(onClick = {
                        hiddenFor = download.versionName
                    }) {
                        Text("Hide", color = palette.accent)
                    }
                }
                UpdateChecker.DownloadPhase.INSTALLING -> {
                    TextButton(onClick = {
                        UpdateChecker.dismissDownloadState()
                    }) {
                        Text("Done", color = palette.accent)
                    }
                }
                UpdateChecker.DownloadPhase.FAILED -> {
                    TextButton(onClick = {
                        // Retry through the system DownloadManager.
                        UpdateChecker.downloadAndInstallViaManager(
                            context,
                            AppUpdate(
                                versionName = download.versionName,
                                releaseNotes = "",
                                apkUrl = "https://github.com/xshanev/" +
                                    "shanev-workspace/releases/download/" +
                                    "v${download.versionName}/" +
                                    "shanev-space-v" +
                                    "${download.versionName}.apk",
                                apkSizeBytes = download.totalBytes
                            )
                        )
                    }) {
                        Text("Retry", color = palette.accent)
                    }
                }
            }
        },
        dismissButton = {
            if (download.phase ==
                UpdateChecker.DownloadPhase.DOWNLOADING
            ) {
                TextButton(onClick = { UpdateChecker.cancelDownload() }) {
                    Text("Cancel", color = palette.textSecondary)
                }
            } else if (download.phase ==
                UpdateChecker.DownloadPhase.FAILED
            ) {
                TextButton(onClick = {
                    UpdateChecker.dismissDownloadState()
                }) {
                    Text("Close", color = palette.textSecondary)
                }
            }
        }
    )
}

/**
 * Startup splash: logo plus "Shanev Space" letters rising one by one,
 * staircase-style (each letter starts a little lower than the previous),
 * with a smooth spring. Total under a second; purely an overlay.
 */
@Composable
private fun SplashOverlay() {
    val palette = LocalShanevPalette.current
    var started by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { started = true }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background),
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val logoAlpha by animateFloatAsState(
                targetValue = if (started) 1f else 0f,
                animationSpec = tween(420),
                label = "splashLogo"
            )
            id.web.shanev.space.ui.components.AppLogoImage(
                modifier = Modifier
                    .size(96.dp)
                    .clip(RoundedCornerShape(24.dp))
                    .alpha(logoAlpha)
            )
            Spacer(Modifier.height(26.dp))
            Row {
                val word = "Shanev Space"
                word.forEachIndexed { index, letter ->
                    val progress by animateFloatAsState(
                        targetValue = if (started) 1f else 0f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessLow
                        ),
                        label = "splashLetter$index"
                    )
                    // Letters further right start lower (staircase) and
                    // settle to the baseline as their spring progresses;
                    // the delay fraction staggers them one by one.
                    val delayFraction = index * 0.045f
                    val local = ((progress - delayFraction) /
                        (1f - delayFraction)).coerceIn(0f, 1f)
                    Text(
                        text = letter.toString(),
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (index < 6) palette.textPrimary
                        else palette.accent,
                        modifier = Modifier
                            .offset {
                                IntOffset(
                                    0,
                                    ((1f - local) * (26 + index * 5))
                                        .toInt()
                                )
                            }
                            .alpha(local)
                    )
                }
            }
        }
    }
}


    /**
     * If the previous run crashed, surface the recorded crash once with
     * Copy / GitHub issue / Share / Export actions instead of leaving
     * only a silent file in Settings.
     */
    @Composable
    private fun CrashReportPrompt() {
        val context = LocalContext.current
        var crash by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(Unit) {
            val file = java.io.File(context.filesDir, "last-crash.txt")
            if (file.exists() && file.length() > 0) {
                val prefs = context.getSharedPreferences(
                    "shanev_activity", android.content.Context.MODE_PRIVATE
                )
                val seen = prefs.getLong("last_seen_crash", 0L)
                if (file.lastModified() > seen) {
                    crash = runCatching { file.readText() }.getOrNull()
                }
            }
        }
        crash?.let { detail ->
            ErrorReportDialog(
                title = "Shanev Space crashed last time",
                detail = detail,
                fileName = "shanev-crash.txt",
                onDismiss = {
                    val file = java.io.File(
                        context.filesDir, "last-crash.txt"
                    )
                    context.getSharedPreferences(
                        "shanev_activity",
                        android.content.Context.MODE_PRIVATE
                    ).edit()
                        .putLong("last_seen_crash", file.lastModified())
                        .apply()
                    crash = null
                }
            )
        }
    }
