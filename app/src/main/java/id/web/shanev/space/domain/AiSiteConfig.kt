package id.web.shanev.space.domain

import android.webkit.JavascriptInterface

/**
 * Per-website auto-allow configuration, aimed at AI chat sites that ask for
 * microphone/camera/location/notification permission repeatedly, plus the
 * official usage/limits page for known AI hosts.
 *
 * Honest limits (see docs/ai-site-config-pending.md): no consumer AI site
 * exposes an exact remaining-token count. Their official usage pages show a
 * percentage of an allowance plus a reset time (Perplexity may show exact
 * remaining searches). Shanev opens that official page in the account's own
 * profile instead of scraping or guessing numbers.
 */
/** Per-account override: null field = inherit website/global default. */
data class AccountAutoAllowOverride(
    val microphone: Boolean? = null,
    val camera: Boolean? = null,
    val location: Boolean? = null,
    val notifications: Boolean? = null,
    val autoApprovePrompts: Boolean? = null
) {
    fun isEmpty(): Boolean = microphone == null && camera == null &&
        location == null && notifications == null &&
        autoApprovePrompts == null
}

data class SiteAutoAllow(
    val microphone: Boolean = false,
    val camera: Boolean = false,
    val location: Boolean = false,
    /** Notification shim forwarding. Default on: it was already automatic;
        turning this off blocks in-page notifications for this website. */
    val notifications: Boolean = true,
    /** Auto-click in-page approval cards. Default OFF, known AI hosts only. */
    val autoApprovePrompts: Boolean = false
)

object AiSiteConfig {

    /** Hosts treated as known AI sites (subdomains included). */
    val knownAiHosts: List<String> = listOf(
        "claude.ai",
        "chatgpt.com",
        "grok.com",
        "muse.ai",
        "gemini.google.com",
        "perplexity.ai",
        "deepseek.com"
    )

    fun isKnownAiHost(host: String?): Boolean {
        val h = host?.lowercase()?.removePrefix("www.") ?: return false
        return knownAiHosts.any { h == it || h.endsWith(".$it") }
    }

    /**
     * Official usage/limits page for a known AI host, or null for other
     * sites. URLs verified 2026-12-30 against the research doc and web
     * sources; Muse has no verified deep link, so its root opens and the
     * user goes Menu > Settings > General > Usage.
     */
    fun usageUrlFor(host: String?): String? {
        val h = host?.lowercase()?.removePrefix("www.") ?: return null
        fun matches(domain: String) = h == domain || h.endsWith(".$domain")
        return when {
            matches("claude.ai") -> "https://claude.ai/settings/usage"
            matches("chatgpt.com") -> "https://chatgpt.com/settings/usage"
            // Grok Settings > Usage deep link; dashboard/usage is the
            // X-Subscription variant.
            matches("grok.com") -> "https://grok.com/?_s=usage"
            matches("muse.ai") -> "https://muse.ai"
            matches("gemini.google.com") -> "https://gemini.google.com/usage"
            matches("perplexity.ai") -> "https://www.perplexity.ai/settings/account"
            matches("deepseek.com") -> "https://chat.deepseek.com"
            else -> null
        }
    }

    /** Where the user lands for Muse, since no deep link is verified. */
    fun usageHintFor(host: String?): String? =
        if (isKnownAiHost(host) &&
            host?.lowercase()?.removePrefix("www.")?.endsWith("muse.ai") == true
        ) {
            "Open Menu > Settings > General > Usage for weekly % and reset."
        } else {
            null
        }

    // -- Persistence: compact map in one DataStore string -------------------
    // Format: "websiteId:mic,camera,loc,nonotif,approve;websiteId:mic"
    // Notifications default on, so only the opt-out is stored.

    fun decode(encoded: String, websiteId: Long): SiteAutoAllow {
        val entry = encoded.split(';')
            .firstOrNull { it.substringBefore(':') == websiteId.toString() }
            ?: return SiteAutoAllow()
        val flags = entry.substringAfter(':', "").split(',').toSet()
        return SiteAutoAllow(
            microphone = "mic" in flags,
            camera = "camera" in flags,
            location = "loc" in flags,
            notifications = "nonotif" !in flags,
            autoApprovePrompts = "approve" in flags
        )
    }

    fun encode(encoded: String, websiteId: Long, value: SiteAutoAllow): String {
        val flags = buildList {
            if (value.microphone) add("mic")
            if (value.camera) add("camera")
            if (value.location) add("loc")
            if (!value.notifications) add("nonotif")
            if (value.autoApprovePrompts) add("approve")
        }
        val rest = encoded.split(';')
            .filter { it.isNotBlank() && it.substringBefore(':') != websiteId.toString() }
        val mine = if (flags.isEmpty()) {
            emptyList()
        } else {
            listOf("$websiteId:${flags.joinToString(",")}")
        }
        return (rest + mine).joinToString(";")
    }
    // -- Global default + per-account overrides ---------------------------
    // Resolution order: account override > legacy per-website entry
    // (migrated as the website default) > global Settings default.
    // Global default uses the same flag encoding as one website entry
    // without the id prefix; empty means factory defaults.
    fun decodeGlobal(encoded: String): SiteAutoAllow {
        if (encoded.isBlank()) return SiteAutoAllow()
        val flags = encoded.split(',').toSet()
        return SiteAutoAllow(
            microphone = "mic" in flags,
            camera = "camera" in flags,
            location = "loc" in flags,
            notifications = "nonotif" !in flags,
            autoApprovePrompts = "approve" in flags
        )
    }

    fun encodeGlobal(value: SiteAutoAllow): String = buildList {
        if (value.microphone) add("mic")
        if (value.camera) add("camera")
        if (value.location) add("loc")
        if (!value.notifications) add("nonotif")
        if (value.autoApprovePrompts) add("approve")
    }.joinToString(",")

    private fun accountKey(websiteId: Long, accountId: Long) =
        "w${websiteId}a$accountId"

    // Override flags carry explicit on/off: mic/nomic, camera/nocamera,
    // loc/noloc, notif/nonotif, approve/noapprove. Absent = inherit.
    fun decodeAccount(
        encoded: String, websiteId: Long, accountId: Long
    ): AccountAutoAllowOverride {
        val key = accountKey(websiteId, accountId)
        val entry = encoded.split(';')
            .firstOrNull { it.substringBefore(':') == key }
            ?: return AccountAutoAllowOverride()
        val flags = entry.substringAfter(':', "").split(',').toSet()
        fun tri(on: String, off: String): Boolean? = when {
            on in flags -> true
            off in flags -> false
            else -> null
        }
        return AccountAutoAllowOverride(
            microphone = tri("mic", "nomic"),
            camera = tri("camera", "nocamera"),
            location = tri("loc", "noloc"),
            notifications = tri("notif", "nonotif"),
            autoApprovePrompts = tri("approve", "noapprove")
        )
    }

    fun encodeAccount(
        encoded: String, websiteId: Long, accountId: Long,
        value: AccountAutoAllowOverride
    ): String {
        val key = accountKey(websiteId, accountId)
        val flags = buildList {
            fun addTri(v: Boolean?, on: String, off: String) {
                if (v == true) add(on) else if (v == false) add(off)
            }
            addTri(value.microphone, "mic", "nomic")
            addTri(value.camera, "camera", "nocamera")
            addTri(value.location, "loc", "noloc")
            addTri(value.notifications, "notif", "nonotif")
            addTri(value.autoApprovePrompts, "approve", "noapprove")
        }
        val rest = encoded.split(';')
            .filter { it.isNotBlank() && it.substringBefore(':') != key }
        val mine = if (flags.isEmpty()) emptyList()
            else listOf("$key:${flags.joinToString(",")}")
        return (rest + mine).joinToString(";")
    }

    /** Effective setting for one account; never leaks across accounts. */
    fun resolve(
        globalDefault: SiteAutoAllow,
        websiteDefault: SiteAutoAllow?,
        account: AccountAutoAllowOverride
    ): SiteAutoAllow {
        val base = websiteDefault ?: globalDefault
        return SiteAutoAllow(
            microphone = account.microphone ?: base.microphone,
            camera = account.camera ?: base.camera,
            location = account.location ?: base.location,
            notifications = account.notifications ?: base.notifications,
            autoApprovePrompts = account.autoApprovePrompts
                ?: base.autoApprovePrompts
        )
    }

    /** Legacy entry exists? Distinguishes migrated website default
        from "no website entry, use global". */
    fun hasWebsiteEntry(encoded: String, websiteId: Long): Boolean =
        encoded.split(';').any {
            it.substringBefore(':') == websiteId.toString()
        }

    fun resolveFor(
        globalEncoded: String,
        websiteEncoded: String,
        accountEncoded: String,
        websiteId: Long,
        accountId: Long
    ): SiteAutoAllow = resolve(
        decodeGlobal(globalEncoded),
        if (hasWebsiteEntry(websiteEncoded, websiteId)) {
            decode(websiteEncoded, websiteId)
        } else null,
        decodeAccount(accountEncoded, websiteId, accountId)
    )
}

/**
 * Bridge for the auto-approve observer: the page can only report that a
 * button was clicked, so Shanev can toast it. It exposes nothing else.
 */
class AutoApproveBridge(private val onClicked: (String) -> Unit) {
    @Volatile
    private var lastToastAt: Long = 0

    @JavascriptInterface
    fun clicked(label: String?) {
        val now = System.currentTimeMillis()
        if (now - lastToastAt < 2_000) return
        lastToastAt = now
        onClicked(label?.trim()?.take(40).orEmpty())
    }

    companion object {
        const val BRIDGE_NAME = "ShanevAutoApprove"

        /**
         * Careful in-page approval auto-clicker. Safeguards:
         * - runs only on known AI hosts (checked again in JS),
         * - exact-match button text only (Approve/Allow/Setuju/Izinkan/
         *   Continue/Lanjutkan),
         * - only inside a dialog/alertdialog, or a container that also has
         *   a Deny/Reject/Tolak/Cancel button (approval-card pattern),
         * - never when the dialog mentions delete/payment/purchase/password
         *   (English or Indonesian),
         * - each element clicked at most once, 3s global cooldown,
         * - every click reported to Shanev for a toast.
         */
        val START_SCRIPT: String = """
            (function() {
              var HOSTS = ['claude.ai','chatgpt.com','grok.com','muse.ai',
                           'gemini.google.com','perplexity.ai','deepseek.com'];
              var host = location.hostname.toLowerCase().replace(/^www\./, '');
              var known = HOSTS.some(function(d) {
                return host === d || host.endsWith('.' + d);
              });
              if (!known) return;
              if (window.__shanevAutoApprove) return;
              var APPROVE = ['approve','allow','setuju','izinkan',
                             'continue','lanjutkan'];
              var REJECT = ['deny','reject','decline','tolak','cancel',
                            'batal','batalkan','disallow'];
              var DANGER = ['delete','remove','payment','pay ','purchase',
                            'buy','subscribe','password','hapus','bayar',
                            'beli','langganan','kata sandi','transfer'];
              var lastClick = 0;
              function norm(el) {
                return (el.innerText || el.value || el.getAttribute('aria-label') || '')
                  .trim().toLowerCase().replace(/\s+/g, ' ');
              }
              function visible(el) {
                if (el.disabled) return false;
                var r = el.getBoundingClientRect();
                return r.width > 0 && r.height > 0;
              }
              function buttonsIn(root) {
                return Array.prototype.slice.call(root.querySelectorAll(
                  'button, [role="button"], input[type="button"], input[type="submit"]'));
              }
              function scan() {
                var now = Date.now();
                if (now - lastClick < 3000) return;
                var candidates = buttonsIn(document).filter(function(el) {
                  return visible(el) && !el.dataset.shanevClicked &&
                    APPROVE.indexOf(norm(el)) >= 0;
                });
                for (var i = 0; i < candidates.length; i++) {
                  var el = candidates[i];
                  var dialog = el.closest('[role="dialog"], [role="alertdialog"], [aria-modal="true"]');
                  var container = dialog;
                  if (!container) {
                    var node = el.parentElement;
                    for (var depth = 0; node && depth < 6; depth++) {
                      var hasReject = buttonsIn(node).some(function(b) {
                        return b !== el && REJECT.indexOf(norm(b)) >= 0;
                      });
                      if (hasReject) { container = node; break; }
                      node = node.parentElement;
                    }
                  }
                  if (!container) continue;
                  var text = (container.innerText || '').toLowerCase();
                  var dangerous = DANGER.some(function(w) {
                    return text.indexOf(w) >= 0;
                  });
                  if (dangerous) continue;
                  el.dataset.shanevClicked = '1';
                  lastClick = now;
                  var label = norm(el);
                  el.click();
                  try { ShanevAutoApprove.clicked(label); } catch (e) {}
                  return;
                }
              }
              var observer = new MutationObserver(function() { scan(); });
              observer.observe(document.documentElement,
                { childList: true, subtree: true });
              var timer = setInterval(scan, 1500);
              window.__shanevAutoApprove = {
                stop: function() {
                  observer.disconnect();
                  clearInterval(timer);
                  window.__shanevAutoApprove = null;
                }
              };
              scan();
            })();
        """.trimIndent()

        val STOP_SCRIPT: String =
            "(function(){try{if(window.__shanevAutoApprove)" +
                "window.__shanevAutoApprove.stop();}catch(e){}})()"
    }
}
