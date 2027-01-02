package id.web.shanev.space.domain

import android.content.Context
import id.web.shanev.space.util.AppLog
import java.util.Base64
import java.util.concurrent.Executors
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Latest user-agent presets from useragents.me (updated weekly
 * upstream). Fetched at most weekly, cached in SharedPreferences,
 * with the built-in enum strings as offline fallback.
 *
 * A refresh NEVER changes a live WebView: WebViewSetup pins the UA
 * per session and only a new view / explicit picker choice picks
 * up a newer catalog string, so a captcha session never sees its
 * identity change mid-challenge.
 */
object UserAgentCatalog {

    /**
     * Catalog is INACTIVE by default (2027-01-02 regression):
     * after it shipped, Turnstile/reCAPTCHA returned 600010 even
     * on a fresh account with the Chrome preset, while the
     * pre-catalog clean-mode build passed on the same account.
     * No cache load, no fetch, no catalog string or label reaches
     * a WebView; presets are the built-in enum strings only,
     * exactly as in the passing build. Parse/cache code stays
     * for a future opt-in, gated by this flag.
     */
    const val ENABLED = false

    private const val PREFS = "shanev_ua_catalog"
    private const val KEY_DATA = "data"
    private const val KEY_FETCHED = "fetched_at"
    private const val KEY_ATTEMPT = "attempt_at"
    private const val API_URL = "https://useragents.me/api"
    private const val STALE_MS = 7L * 24 * 60 * 60 * 1000
    private const val RETRY_MS = 6L * 60 * 60 * 1000

    @Volatile
    private var entries: Map<UserAgentPreset, String> = emptyMap()

    @Volatile
    var fetchedAt: Long = 0L
        private set

    private val executor = Executors.newSingleThreadExecutor()

    fun userAgent(preset: UserAgentPreset): String =
        (if (ENABLED) entries[preset] else null)
            ?: preset.userAgent
            ?: UserAgentPreset.CHROME_ANDROID.userAgent!!

    /** "Safari iPhone 27.0" -- label plus catalog version. */
    fun label(preset: UserAgentPreset): String {
        // Plain label like the passing build: a catalog version
        // in the picker ("Chrome Android 159.0.8154.109") claimed
        // an identity the engine-consistent UA never sends.
        if (!ENABLED || preset == UserAgentPreset.CUSTOM) {
            return preset.label
        }
        val version = versionOf(userAgent(preset))
        return if (version == null) preset.label
        else "${preset.label} $version"
    }

    fun isPresetUa(ua: String): Boolean =
        UserAgentPreset.entries.any {
            it != UserAgentPreset.CUSTOM &&
                (userAgent(it) == ua || it.userAgent == ua)
        }

    fun versionOf(ua: String): String? =
        Regex("""(?:EdgA|Edg|Firefox|Chrome|CriOS|FxiOS)/([0-9]+(?:\.[0-9]+)*)""")
            .find(ua)?.groupValues?.get(1)
            ?: Regex("""Version/([0-9]+(?:\.[0-9]+)*)""")
                .find(ua)?.groupValues?.get(1)

    /** Load cache synchronously (cheap prefs read), refresh async. */
    fun init(context: Context) {
        if (!ENABLED) return
        runCatching {
            val prefs = context.getSharedPreferences(
                PREFS, Context.MODE_PRIVATE
            )
            fetchedAt = prefs.getLong(KEY_FETCHED, 0L)
            entries = decode(prefs.getString(KEY_DATA, "") ?: "")
        }
        // No fetch at startup: catalog is only for explicit
        // preset choices, refreshed when the picker opens.
    }

    fun refreshIfStale(context: Context) {
        if (!ENABLED) return
        val now = System.currentTimeMillis()
        val prefs = context.applicationContext.getSharedPreferences(
            PREFS, Context.MODE_PRIVATE
        )
        if (now - prefs.getLong(KEY_FETCHED, 0L) < STALE_MS) return
        if (now - prefs.getLong(KEY_ATTEMPT, 0L) < RETRY_MS) return
        prefs.edit().putLong(KEY_ATTEMPT, now).apply()
        val appContext = context.applicationContext
        executor.execute {
            runCatching {
                val client = OkHttpClient.Builder()
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .readTimeout(15, TimeUnit.SECONDS)
                    .build()
                val body = client.newCall(
                    Request.Builder().url(API_URL).build()
                ).execute().use { response ->
                    if (!response.isSuccessful) {
                        error("HTTP ${response.code}")
                    }
                    response.body?.string() ?: error("empty body")
                }
                val parsed = parse(body)
                if (parsed.size < 4) error("too few presets")
                entries = parsed
                fetchedAt = System.currentTimeMillis()
                appContext.getSharedPreferences(
                    PREFS, Context.MODE_PRIVATE
                ).edit()
                    .putString(KEY_DATA, encode(parsed))
                    .putLong(KEY_FETCHED, fetchedAt)
                    .apply()
                AppLog.log(
                    "ua-catalog",
                    "updated presets=${parsed.size} source=useragents.me"
                )
            }.onFailure {
                AppLog.log(
                    "ua-catalog",
                    "refresh failed, keeping cache/fallback: " +
                        it.javaClass.simpleName
                )
            }
        }
    }

    internal fun encode(map: Map<UserAgentPreset, String>): String =
        map.entries.joinToString(";") { (preset, ua) ->
            preset.name + "~" + Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(ua.toByteArray(Charsets.UTF_8))
        }

    internal fun decode(encoded: String): Map<UserAgentPreset, String> =
        encoded.split(';').mapNotNull { entry ->
            val preset = UserAgentPreset.entries.firstOrNull {
                it.name == entry.substringBefore('~')
            } ?: return@mapNotNull null
            val ua = runCatching {
                String(
                    Base64.getUrlDecoder()
                        .decode(entry.substringAfter('~', "")),
                    Charsets.UTF_8
                )
            }.getOrNull() ?: return@mapNotNull null
            if (isValid(ua)) preset to ua else null
        }.toMap()

    internal fun isValid(ua: String): Boolean =
        ua.startsWith("Mozilla/5.0") && ua.length in 40..512 &&
            !ua.contains("; wv") && ua.none { it.code < 32 }

    /**
     * Pick the newest entry per preset from the API "latest"
     * sections. Pure string parsing (no org.json) so unit tests
     * run on the JVM; every candidate is validated and must carry
     * the expected browser token.
     */
    internal fun parse(json: String): Map<UserAgentPreset, String> {
        val latest = json.substringAfter("\"latest\"", "")
        if (latest.isEmpty()) return emptyMap()
        fun section(name: String): List<Pair<String, String>> {
            val start = latest.indexOf("\"$name\"")
            if (start < 0) return emptyList()
            val rest = latest.substring(start)
            val names = listOf(
                "windows_desktop", "mac_desktop", "linux_desktop",
                "iphone", "ipad", "android_mobile"
            )
            val end = names.mapNotNull { other ->
                if (other == name) null
                else rest.indexOf("\"$other\"", 10)
                    .takeIf { it > 0 }
            }.minOrNull() ?: rest.length
            val slice = rest.substring(0, end)
            return Regex(
                """"useragent"\s*:\s*"([^"]+)"[\s\S]*?"browser"\s*:\s*("[^"]*"|null)"""
            ).findAll(slice).map { match ->
                match.groupValues[1] to
                    match.groupValues[2].trim('"')
            }.toList()
        }
        val android = section("android_mobile")
        val iphone = section("iphone")
        val windows = section("windows_desktop")
        val mac = section("mac_desktop")
        fun pick(
            list: List<Pair<String, String>>,
            browserPrefix: String,
            token: String,
            prefer: (String) -> Boolean = { true }
        ): String? = list
            .filter { (ua, browser) ->
                browser.startsWith(browserPrefix) &&
                    ua.contains(token) && isValid(ua)
            }
            .sortedByDescending { (ua, _) -> if (prefer(ua)) 1 else 0 }
            .firstOrNull()?.first
            ?.let { normalize(it) }

        val result = mutableMapOf<UserAgentPreset, String>()
        pick(android, "Chrome Mobile", "Chrome/") {
            !it.contains("EdgA/") && !it.contains("OPR/")
        }?.let { result[UserAgentPreset.CHROME_ANDROID] = it }
        pick(android, "Microsoft Edge", "EdgA/")
            ?.let { result[UserAgentPreset.EDGE_ANDROID] = it }
        pick(android, "Firefox Mobile", "Firefox/") {
            !it.contains("LG-") && !it.contains("SM-")
        }?.let { result[UserAgentPreset.FIREFOX_ANDROID] = it }
        pick(iphone, "Mobile Safari", "Version/") {
            it.contains("(iPhone;")
        }?.let { result[UserAgentPreset.SAFARI_IPHONE] = it }
        pick(windows, "Chrome ", "Chrome/") {
            !it.contains("Edg/")
        }?.let { result[UserAgentPreset.CHROME_DESKTOP] = it }
        pick(windows, "Microsoft Edge", "Edg/")
            ?.let { result[UserAgentPreset.EDGE_DESKTOP] = it }
        pick(windows, "Firefox ", "Firefox/")
            ?.let { result[UserAgentPreset.FIREFOX_DESKTOP] = it }
        pick(mac, "Safari ", "Version/")
            ?.let { result[UserAgentPreset.SAFARI_DESKTOP] = it }
        return result
    }

    /** Hide the specific Android device model some entries carry. */
    internal fun normalize(ua: String): String =
        ua.replace(
            Regex("""\(Linux; Android ([0-9.]+); [^)]+\)"""),
            "(Linux; Android \$1; K)"
        )
}
