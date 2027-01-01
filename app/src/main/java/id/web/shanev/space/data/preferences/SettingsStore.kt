package id.web.shanev.space.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class ThemeMode { DARK, LIGHT, SYSTEM }
enum class FontChoice { INTER, PLUS_JAKARTA_SANS }

/** Where finished downloads are saved. */
enum class DownloadDestinationMode {
    /** System Downloads automatically, with layered fallbacks. */
    AUTO,
    /** Ask for a location (SAF) after the file is captured. */
    ASK,
    /** A user-chosen SAF folder with a persisted grant. */
    FOLDER
}

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.DARK,
    /** ARGB accent colour. Default is electric amethyst. */
    val accentArgb: Long = 0xFFB26BFF,
    val fontChoice: FontChoice = FontChoice.INTER,
    val javaScriptEnabled: Boolean = true,
    val desktopSiteByDefault: Boolean = false,
    val thirdPartyCookies: Boolean = true,
    val defaultHomepage: String = "",
    val askBeforeDownload: Boolean = false,
    val downloadDestinationMode: DownloadDestinationMode =
        DownloadDestinationMode.AUTO,
    /** Persisted SAF tree URI for FOLDER mode; blank = not chosen. */
    val downloadFolderUri: String = "",
    val downloadFolderLabel: String = "",
    /** Open cross-site links in a preview panel instead of replacing the page. */
    val linkPreviewEnabled: Boolean = true,
    /** Eruda devtools overlay, re-injected on every page change. */
    val erudaEnabled: Boolean = false,
    /** Keep console/network logs across page changes (Preserve log). */
    val devtoolsPreserveLog: Boolean = true,
    /** Enter picture-in-picture automatically when leaving the app. */
    val pipEnabled: Boolean = false,
    val notificationsEnabled: Boolean = true,
    val notificationSound: Boolean = true,
    val notificationVibration: Boolean = true,
    val notificationGrouping: Boolean = true,
    /** Remove a site notification from the status bar once opened. */
    val clearNotificationAfterOpening: Boolean = true,
    /** Badge-polling interval in minutes (WorkManager minimum is 15). */
    val pollingIntervalMinutes: Int = 30,
    val appLockEnabled: Boolean = false,
    /** Keystore-encrypted PIN verifier; never the PIN itself. */
    val encryptedPinVerifier: String? = null,
    val onboardingDone: Boolean = false,
    /** Spotlight onboarding tour shown (separate so existing users,
        who saw the old card tour, still get the spotlight once). */
    val spotlightTourDone: Boolean = false,
    /** Update version the user chose not to be reminded about. */
    val dismissedUpdateVersion: String = "",
    /** Last update version already announced via system notification. */
    val lastNotifiedUpdateVersion: String = "",
    /** versionCode last seen by the What's New dialog; 0 = never. */
    val lastSeenVersionCode: Int = 0,
    /** Release notes cached when an update was found, shown after
        installing it as What's New even when offline. */
    val pendingWhatsNewVersion: String = "",
    val pendingWhatsNewNotes: String = "",
    /** In-app proxy (bundled Mihomo) enabled. */
    val proxyEnabled: Boolean = false,
    /** Proxy location: SINGAPORE, JAPAN or CUSTOM (ProxyLocation). */
    val proxyLocation: String = "SINGAPORE",
    /** User-imported proxy links (vless/trojan/ss/vmess, one per line). */
    val proxyCustomConfig: String = "",
    /** Per-website auto-allow flags, encoded by AiSiteConfig.
        Legacy entries act as the website default layer. */
    val siteAutoAllow: String = "",
    /** Global auto-allow default for all accounts (AiSiteConfig). */
    val autoAllowDefault: String = "",
    /** Per-account auto-allow overrides (AiSiteConfig). */
    val accountAutoAllow: String = "",
    /** Cached update metadata: version|date|apkBytes|deltaBytes|from. */
    val pendingWhatsNewMeta: String = "",
    /** Browser tab search engine (SearchEngine name). */
    val searchEngine: String = "GOOGLE",
    /** Browser homepage; blank means the search engine home page. */
    val browserHomepage: String = "",
    /** Start-page shortcuts, encoded by BrowserDataCodec. */
    val browserShortcuts: String = "",
    /** Recent Browser history for suggestions, encoded by BrowserDataCodec. */
    val browserHistory: String = "",
    /** Global user-agent preset (UserAgentPreset name). */
    val userAgentPreset: String = "CHROME_ANDROID",
    /** Custom global user-agent text. */
    val userAgentCustom: String = "",
    /** Per-website user-agent overrides, encoded by UserAgents. */
    val siteUserAgents: String = "",
    /** Automatically clear cache when it grows past the limit. */
    val autoCacheTrim: Boolean = false,
    /** Cache size limit in MB for auto trim. */
    val cacheLimitMb: Int = 200
)

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "shanev_settings"
)

class SettingsStore(private val context: Context) {

    private object Keys {
        val themeMode = stringPreferencesKey("theme_mode")
        val accent = intPreferencesKey("accent_argb")
        val font = stringPreferencesKey("font_choice")
        val javaScript = booleanPreferencesKey("javascript_enabled")
        val desktop = booleanPreferencesKey("desktop_site_default")
        val thirdPartyCookies = booleanPreferencesKey("third_party_cookies")
        val homepage = stringPreferencesKey("default_homepage")
        val askDownload = booleanPreferencesKey("ask_before_download")
        val downloadDestination =
            stringPreferencesKey("download_destination_mode")
        val downloadFolderUri =
            stringPreferencesKey("download_folder_uri")
        val downloadFolderLabel =
            stringPreferencesKey("download_folder_label")
        val linkPreview = booleanPreferencesKey("link_preview_enabled")
        val eruda = booleanPreferencesKey("eruda_enabled")
        val preserveLog = booleanPreferencesKey("devtools_preserve_log")
        val pip = booleanPreferencesKey("pip_enabled")
        val notifications = booleanPreferencesKey("notifications_enabled")
        val notifSound = booleanPreferencesKey("notification_sound")
        val notifVibration = booleanPreferencesKey("notification_vibration")
        val notifGrouping = booleanPreferencesKey("notification_grouping")
        val clearNotifAfterOpen = booleanPreferencesKey(
            "clear_notification_after_opening"
        )
        val pollingInterval = intPreferencesKey("polling_interval_minutes")
        val appLock = booleanPreferencesKey("app_lock_enabled")
        val pinVerifier = stringPreferencesKey("pin_verifier_encrypted")
        val onboarding = booleanPreferencesKey("onboarding_done")
        val spotlightTour = booleanPreferencesKey("spotlight_tour_done")
        val dismissedUpdate = stringPreferencesKey("dismissed_update_version")
        val lastNotifiedUpdate = stringPreferencesKey("last_notified_update_version")
        val lastSeenVersionCode = intPreferencesKey("last_seen_version_code")
        val pendingWhatsNewVersion = stringPreferencesKey("pending_whats_new_version")
        val pendingWhatsNewNotes = stringPreferencesKey("pending_whats_new_notes")
        val proxyEnabled = booleanPreferencesKey("proxy_enabled")
        val proxyLocation = stringPreferencesKey("proxy_location")
        val proxyCustom = stringPreferencesKey("proxy_custom_config")
        val siteAutoAllow = stringPreferencesKey("site_auto_allow")
        val autoAllowDefault = stringPreferencesKey("auto_allow_default")
        val accountAutoAllow = stringPreferencesKey("account_auto_allow")
        val pendingWhatsNewMeta =
            stringPreferencesKey("pending_whats_new_meta")
        val searchEngine = stringPreferencesKey("search_engine")
        val browserHomepage = stringPreferencesKey("browser_homepage")
        val browserShortcuts = stringPreferencesKey("browser_shortcuts")
        val browserHistory = stringPreferencesKey("browser_history")
        val userAgentPreset = stringPreferencesKey("user_agent_preset")
        val userAgentCustom = stringPreferencesKey("user_agent_custom")
        val siteUserAgents = stringPreferencesKey("site_user_agents")
        val autoCacheTrim = booleanPreferencesKey("auto_cache_trim")
        val cacheLimitMb = intPreferencesKey("cache_limit_mb")
    }

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            themeMode = prefs[Keys.themeMode]
                ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.DARK,
            accentArgb = prefs[Keys.accent]?.toLong()?.and(0xFFFFFFFFL) ?: 0xFFB26BFF,
            fontChoice = prefs[Keys.font]
                ?.let { runCatching { FontChoice.valueOf(it) }.getOrNull() }
                ?: FontChoice.INTER,
            javaScriptEnabled = prefs[Keys.javaScript] ?: true,
            desktopSiteByDefault = prefs[Keys.desktop] ?: false,
            thirdPartyCookies = prefs[Keys.thirdPartyCookies] ?: true,
            defaultHomepage = prefs[Keys.homepage] ?: "",
            askBeforeDownload = prefs[Keys.askDownload] ?: false,
            downloadDestinationMode = prefs[Keys.downloadDestination]
                ?.let {
                    runCatching {
                        DownloadDestinationMode.valueOf(it)
                    }.getOrNull()
                } ?: DownloadDestinationMode.AUTO,
            downloadFolderUri = prefs[Keys.downloadFolderUri] ?: "",
            downloadFolderLabel = prefs[Keys.downloadFolderLabel] ?: "",
            linkPreviewEnabled = prefs[Keys.linkPreview] ?: true,
            erudaEnabled = prefs[Keys.eruda] ?: false,
            devtoolsPreserveLog = prefs[Keys.preserveLog] ?: true,
            pipEnabled = prefs[Keys.pip] ?: false,
            notificationsEnabled = prefs[Keys.notifications] ?: true,
            notificationSound = prefs[Keys.notifSound] ?: true,
            notificationVibration = prefs[Keys.notifVibration] ?: true,
            notificationGrouping = prefs[Keys.notifGrouping] ?: true,
                clearNotificationAfterOpening =
                    prefs[Keys.clearNotifAfterOpen] ?: true,
            pollingIntervalMinutes = prefs[Keys.pollingInterval] ?: 30,
            appLockEnabled = prefs[Keys.appLock] ?: false,
            encryptedPinVerifier = prefs[Keys.pinVerifier],
            onboardingDone = prefs[Keys.onboarding] ?: false,
            spotlightTourDone = prefs[Keys.spotlightTour] ?: false,
            dismissedUpdateVersion = prefs[Keys.dismissedUpdate] ?: "",
            lastNotifiedUpdateVersion = prefs[Keys.lastNotifiedUpdate] ?: "",
            lastSeenVersionCode = prefs[Keys.lastSeenVersionCode] ?: 0,
            pendingWhatsNewVersion = prefs[Keys.pendingWhatsNewVersion] ?: "",
            pendingWhatsNewNotes = prefs[Keys.pendingWhatsNewNotes] ?: "",
            proxyEnabled = prefs[Keys.proxyEnabled] ?: false,
            proxyLocation = prefs[Keys.proxyLocation] ?: "SINGAPORE",
            proxyCustomConfig = prefs[Keys.proxyCustom] ?: "",
            siteAutoAllow = prefs[Keys.siteAutoAllow] ?: "",
            autoAllowDefault = prefs[Keys.autoAllowDefault] ?: "",
            accountAutoAllow = prefs[Keys.accountAutoAllow] ?: "",
            pendingWhatsNewMeta = prefs[Keys.pendingWhatsNewMeta] ?: "",
            searchEngine = prefs[Keys.searchEngine] ?: "GOOGLE",
            browserHomepage = prefs[Keys.browserHomepage] ?: "",
            browserShortcuts = prefs[Keys.browserShortcuts] ?: "",
            browserHistory = prefs[Keys.browserHistory] ?: "",
            userAgentPreset = prefs[Keys.userAgentPreset] ?: "CHROME_ANDROID",
            userAgentCustom = prefs[Keys.userAgentCustom] ?: "",
            siteUserAgents = prefs[Keys.siteUserAgents] ?: "",
            autoCacheTrim = prefs[Keys.autoCacheTrim] ?: false,
            cacheLimitMb = prefs[Keys.cacheLimitMb] ?: 200
        )
    }

    suspend fun update(transform: (AppSettings) -> AppSettings) {
        // Read-modify-write through a single edit so concurrent updates from
        // different settings rows cannot clobber each other.
        context.dataStore.edit { prefs ->
            val current = AppSettings(
                themeMode = prefs[Keys.themeMode]
                    ?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                    ?: ThemeMode.DARK,
                accentArgb = prefs[Keys.accent]?.toLong()?.and(0xFFFFFFFFL) ?: 0xFFB26BFF,
                fontChoice = prefs[Keys.font]
                    ?.let { runCatching { FontChoice.valueOf(it) }.getOrNull() }
                    ?: FontChoice.INTER,
                javaScriptEnabled = prefs[Keys.javaScript] ?: true,
                desktopSiteByDefault = prefs[Keys.desktop] ?: false,
                thirdPartyCookies = prefs[Keys.thirdPartyCookies] ?: true,
                defaultHomepage = prefs[Keys.homepage] ?: "",
                askBeforeDownload = prefs[Keys.askDownload] ?: false,
                downloadDestinationMode =
                    prefs[Keys.downloadDestination]?.let {
                        runCatching {
                            DownloadDestinationMode.valueOf(it)
                        }.getOrNull()
                    } ?: DownloadDestinationMode.AUTO,
                downloadFolderUri = prefs[Keys.downloadFolderUri] ?: "",
                downloadFolderLabel =
                    prefs[Keys.downloadFolderLabel] ?: "",
            downloadDestinationMode = prefs[Keys.downloadDestination]
                ?.let {
                    runCatching {
                        DownloadDestinationMode.valueOf(it)
                    }.getOrNull()
                } ?: DownloadDestinationMode.AUTO,
            downloadFolderUri = prefs[Keys.downloadFolderUri] ?: "",
            downloadFolderLabel = prefs[Keys.downloadFolderLabel] ?: "",
            linkPreviewEnabled = prefs[Keys.linkPreview] ?: true,
            erudaEnabled = prefs[Keys.eruda] ?: false,
            devtoolsPreserveLog = prefs[Keys.preserveLog] ?: true,
            pipEnabled = prefs[Keys.pip] ?: false,
                notificationsEnabled = prefs[Keys.notifications] ?: true,
                notificationSound = prefs[Keys.notifSound] ?: true,
                notificationVibration = prefs[Keys.notifVibration] ?: true,
                notificationGrouping = prefs[Keys.notifGrouping] ?: true,
                clearNotificationAfterOpening =
                    prefs[Keys.clearNotifAfterOpen] ?: true,
                pollingIntervalMinutes = prefs[Keys.pollingInterval] ?: 30,
                appLockEnabled = prefs[Keys.appLock] ?: false,
                encryptedPinVerifier = prefs[Keys.pinVerifier],
                onboardingDone = prefs[Keys.onboarding] ?: false,
                spotlightTourDone = prefs[Keys.spotlightTour] ?: false,
                dismissedUpdateVersion = prefs[Keys.dismissedUpdate] ?: "",
                lastNotifiedUpdateVersion = prefs[Keys.lastNotifiedUpdate] ?: "",
                lastSeenVersionCode = prefs[Keys.lastSeenVersionCode] ?: 0,
                pendingWhatsNewVersion = prefs[Keys.pendingWhatsNewVersion] ?: "",
                pendingWhatsNewNotes = prefs[Keys.pendingWhatsNewNotes] ?: "",
                proxyEnabled = prefs[Keys.proxyEnabled] ?: false,
                proxyLocation = prefs[Keys.proxyLocation] ?: "SINGAPORE",
                proxyCustomConfig = prefs[Keys.proxyCustom] ?: "",
                siteAutoAllow = prefs[Keys.siteAutoAllow] ?: "",
                autoAllowDefault = prefs[Keys.autoAllowDefault] ?: "",
                accountAutoAllow = prefs[Keys.accountAutoAllow] ?: "",
                pendingWhatsNewMeta =
                    prefs[Keys.pendingWhatsNewMeta] ?: "",
                searchEngine = prefs[Keys.searchEngine] ?: "GOOGLE",
                browserHomepage = prefs[Keys.browserHomepage] ?: "",
                browserShortcuts = prefs[Keys.browserShortcuts] ?: "",
                browserHistory = prefs[Keys.browserHistory] ?: "",
                userAgentPreset = prefs[Keys.userAgentPreset] ?: "CHROME_ANDROID",
                userAgentCustom = prefs[Keys.userAgentCustom] ?: "",
                siteUserAgents = prefs[Keys.siteUserAgents] ?: "",
            autoCacheTrim = prefs[Keys.autoCacheTrim] ?: false,
            cacheLimitMb = prefs[Keys.cacheLimitMb] ?: 200
            )
            val next = transform(current)
            prefs[Keys.themeMode] = next.themeMode.name
            prefs[Keys.accent] = next.accentArgb.toInt()
            prefs[Keys.font] = next.fontChoice.name
            prefs[Keys.javaScript] = next.javaScriptEnabled
            prefs[Keys.desktop] = next.desktopSiteByDefault
            prefs[Keys.thirdPartyCookies] = next.thirdPartyCookies
            prefs[Keys.homepage] = next.defaultHomepage
            prefs[Keys.askDownload] = next.askBeforeDownload
            prefs[Keys.downloadDestination] =
                next.downloadDestinationMode.name
            prefs[Keys.downloadFolderUri] = next.downloadFolderUri
            prefs[Keys.downloadFolderLabel] = next.downloadFolderLabel
            prefs[Keys.linkPreview] = next.linkPreviewEnabled
            prefs[Keys.eruda] = next.erudaEnabled
            prefs[Keys.preserveLog] = next.devtoolsPreserveLog
            prefs[Keys.pip] = next.pipEnabled
            prefs[Keys.notifications] = next.notificationsEnabled
            prefs[Keys.notifSound] = next.notificationSound
            prefs[Keys.notifVibration] = next.notificationVibration
            prefs[Keys.notifGrouping] = next.notificationGrouping
            prefs[Keys.clearNotifAfterOpen] =
                next.clearNotificationAfterOpening
            prefs[Keys.pollingInterval] = next.pollingIntervalMinutes
            prefs[Keys.appLock] = next.appLockEnabled
            if (next.encryptedPinVerifier == null) {
                prefs.remove(Keys.pinVerifier)
            } else {
                prefs[Keys.pinVerifier] = next.encryptedPinVerifier
            }
            prefs[Keys.onboarding] = next.onboardingDone
            prefs[Keys.spotlightTour] = next.spotlightTourDone
            prefs[Keys.dismissedUpdate] = next.dismissedUpdateVersion
            prefs[Keys.lastNotifiedUpdate] = next.lastNotifiedUpdateVersion
            prefs[Keys.lastSeenVersionCode] = next.lastSeenVersionCode
            prefs[Keys.pendingWhatsNewVersion] = next.pendingWhatsNewVersion
            prefs[Keys.pendingWhatsNewNotes] = next.pendingWhatsNewNotes
            prefs[Keys.proxyEnabled] = next.proxyEnabled
            prefs[Keys.proxyLocation] = next.proxyLocation
            prefs[Keys.proxyCustom] = next.proxyCustomConfig
            prefs[Keys.siteAutoAllow] = next.siteAutoAllow
            prefs[Keys.autoAllowDefault] = next.autoAllowDefault
            prefs[Keys.accountAutoAllow] = next.accountAutoAllow
            prefs[Keys.pendingWhatsNewMeta] = next.pendingWhatsNewMeta
            prefs[Keys.searchEngine] = next.searchEngine
            prefs[Keys.browserHomepage] = next.browserHomepage
            prefs[Keys.browserShortcuts] = next.browserShortcuts
            prefs[Keys.browserHistory] = next.browserHistory
            prefs[Keys.userAgentPreset] = next.userAgentPreset
            prefs[Keys.userAgentCustom] = next.userAgentCustom
            prefs[Keys.siteUserAgents] = next.siteUserAgents
            prefs[Keys.autoCacheTrim] = next.autoCacheTrim
            prefs[Keys.cacheLimitMb] = next.cacheLimitMb
        }
    }
}
