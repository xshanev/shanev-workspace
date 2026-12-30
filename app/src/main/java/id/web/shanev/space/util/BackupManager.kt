package id.web.shanev.space.util

import id.web.shanev.space.browser.profile.ProfileManager
import id.web.shanev.space.data.database.AccountEntity
import id.web.shanev.space.data.database.BookmarkEntity
import id.web.shanev.space.data.database.WebsiteEntity
import org.json.JSONArray
import org.json.JSONObject

/**
 * Backup file (JSON) with websites, accounts, bookmarks, and each
 * account's cookies for its website origin, so restoring usually keeps
 * the user signed in. LocalStorage/IndexedDB cannot be exported from
 * WebView, so some sites may still ask to log in again.
 * Treat the file as a credential: it contains session cookies.
 */
object BackupManager {

    fun export(
        websites: List<WebsiteEntity>,
        accounts: List<AccountEntity>,
        bookmarks: List<BookmarkEntity>
    ): String {
        val root = JSONObject()
        root.put("app", "shanev-space")
        root.put("backupVersion", 1)
        root.put("exportedAt", System.currentTimeMillis())
        val sites = JSONArray()
        websites.forEach { site ->
            val siteJson = JSONObject()
                .put("name", site.name)
                .put("url", site.url)
                .put("description", site.description ?: JSONObject.NULL)
                .put("customIcon", site.customIcon ?: JSONObject.NULL)
                .put("notificationEnabled", site.notificationEnabled)
            val accountsJson = JSONArray()
            accounts.filter { it.websiteId == site.id }.forEach { account ->
                val cookies = runCatching {
                    ProfileManager.cookieManagerFor(account.profileId)
                        .getCookie(site.url)
                }.getOrNull()
                val accountJson = JSONObject()
                    .put("name", account.accountName)
                    .put("customIcon", account.customIcon ?: JSONObject.NULL)
                    .put("lastVisitedUrl", account.lastVisitedUrl ?: JSONObject.NULL)
                    .put("notificationEnabled", account.notificationEnabled)
                    .put("cookies", cookies ?: JSONObject.NULL)
                val bookmarksJson = JSONArray()
                bookmarks.filter { it.accountId == account.id }.forEach { b ->
                    bookmarksJson.put(
                        JSONObject().put("title", b.title).put("url", b.url)
                    )
                }
                accountJson.put("bookmarks", bookmarksJson)
                accountsJson.put(accountJson)
            }
            siteJson.put("accounts", accountsJson)
            sites.put(siteJson)
        }
        root.put("websites", sites)
        return root.toString(2)
    }

    data class ImportedAccount(
        val name: String,
        val customIcon: String?,
        val lastVisitedUrl: String?,
        val notificationEnabled: Boolean,
        val cookies: String?,
        val bookmarks: List<Pair<String, String>>
    )

    data class ImportedWebsite(
        val name: String,
        val url: String,
        val description: String?,
        val customIcon: String?,
        val notificationEnabled: Boolean,
        val accounts: List<ImportedAccount>
    )

    fun parse(json: String): List<ImportedWebsite> {
        val root = JSONObject(json)
        require(root.optString("app") == "shanev-space") {
            "Not a Shanev Space backup file"
        }
        val sites = root.optJSONArray("websites") ?: JSONArray()
        return (0 until sites.length()).map { i ->
            val site = sites.getJSONObject(i)
            val accountsJson = site.optJSONArray("accounts") ?: JSONArray()
            ImportedWebsite(
                name = site.optString("name"),
                url = site.optString("url"),
                description = site.optString("description")
                    .takeIf { it.isNotBlank() && it != "null" },
                customIcon = site.optString("customIcon")
                    .takeIf { it.isNotBlank() && it != "null" },
                notificationEnabled = site.optBoolean("notificationEnabled", true),
                accounts = (0 until accountsJson.length()).map { j ->
                    val account = accountsJson.getJSONObject(j)
                    val bookmarksJson =
                        account.optJSONArray("bookmarks") ?: JSONArray()
                    ImportedAccount(
                        name = account.optString("name"),
                        customIcon = account.optString("customIcon")
                            .takeIf { it.isNotBlank() && it != "null" },
                        lastVisitedUrl = account.optString("lastVisitedUrl")
                            .takeIf { it.isNotBlank() && it != "null" },
                        notificationEnabled =
                            account.optBoolean("notificationEnabled", true),
                        cookies = account.optString("cookies")
                            .takeIf { it.isNotBlank() && it != "null" },
                        bookmarks = (0 until bookmarksJson.length()).map { k ->
                            val b = bookmarksJson.getJSONObject(k)
                            b.optString("title") to b.optString("url")
                        }
                    )
                }
            )
        }.filter { it.url.isNotBlank() }
    }

    /** Restores cookies into a freshly created account profile. */
    fun restoreCookies(profileId: String, url: String, cookies: String?) {
        if (cookies.isNullOrBlank()) return
        runCatching {
            val manager = ProfileManager.cookieManagerFor(profileId)
            manager.setAcceptCookie(true)
            cookies.split(";").map { it.trim() }
                .filter { it.contains("=") }
                .forEach { pair -> manager.setCookie(url, pair) }
            manager.flush()
        }
    }
}
