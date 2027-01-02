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
 * Bridge for the auto-approve observer: the page can only report
 * that a button was clicked (toast + log) or why a candidate was
 * skipped (log). It exposes nothing else. Reasons are whitelisted
 * and labels/hosts truncated, so a page cannot stuff the log.
 */
class AutoApproveBridge(private val onClicked: (String) -> Unit) {
    /** Host of the page this bridge serves, set on the UI thread
     *  before START is evaluated; fills the log when the page
     *  reports an empty hostname (about:blank/srcdoc document). */
    @Volatile var expectedHost: String? = null
    @Volatile
    private var lastToastAt: Long = 0
    private val lastSkipAt = mutableMapOf<String, Long>()

    @JavascriptInterface
    fun clicked(label: String?, host: String?) {
        val safeLabel = label?.trim()?.take(40).orEmpty()
        id.web.shanev.space.util.AppLog.log(
            "auto-approve",
            "clicked label=$safeLabel host=${host?.take(80).orEmpty()}"
        )
        val now = System.currentTimeMillis()
        if (now - lastToastAt < 2_000) return
        lastToastAt = now
        onClicked(safeLabel)
    }

    @JavascriptInterface
    fun skipped(reason: String?, label: String?, host: String?) {
        val safeReason = reason?.takeIf { it in SKIP_REASONS }
            ?: return
        val safeHost = host?.takeIf { it.isNotBlank() }?.take(80)
            ?: (expectedHost ?: AutoApproveBridge.lastExpectedHost)
                ?.take(80).orEmpty()
        val key = "$safeReason|$safeHost"
        val now = System.currentTimeMillis()
        synchronized(lastSkipAt) {
            if (now - (lastSkipAt[key] ?: 0) < 10_000) return
            lastSkipAt[key] = now
        }
        id.web.shanev.space.util.AppLog.log(
            "auto-approve",
            "skip reason=$safeReason host=$safeHost " +
                "label=${label?.trim()?.take(40).orEmpty()}"
        )
    }

    companion object {
        const val BRIDGE_NAME = "ShanevAutoApprove"

        private val SKIP_REASONS = setOf(
            "not-known-host", "waiting-for-host", "text-not-exact",
            "not-visible",
            "no-dialog-or-reject-sibling", "danger-word",
            "cooldown", "already-clicked", "iframe-cross-origin"
        )

        /**
         * Careful in-page approval auto-clicker. Safeguards:
         * - runs only on known AI hosts (checked again in JS),
         * - exact-match button text only (EN + ID variants:
         *   Approve/Allow/Accept/Setuju/Setujui/Izinkan/...),
         * - only inside a dialog/alertdialog/<dialog>, or a
         *   container that also has a Deny/Reject/Tolak/Cancel
         *   button (approval-card pattern),
         * - never when the container mentions delete/payment/
         *   purchase/password (English or Indonesian),
         * - scans open shadow DOM and same-origin iframes too
         *   (cross-origin frames cannot be read; logged as skip),
         * - MutationObserver (childList + attributes +
         *   characterData, debounced) plus a 1.2s interval, so
         *   late/enabled/animated prompts are still caught,
         * - per-element click cap (2) and 2.5s global cooldown,
         * - every click and every skip reason reported to Shanev.
         */
        /** Last expected host, for log fill-in only. */
        @Volatile var lastExpectedHost: String? = null

        fun startScript(expectedHost: String?): String {
            lastExpectedHost = expectedHost
            val expected = expectedHost?.lowercase()
                ?.removePrefix("www.")
                ?.filter { it.isLetterOrDigit() || it == '.' || it == '-' }
                .orEmpty()
            return START_SCRIPT.replace("__EXPECTED_HOST__", expected)
        }

        val START_SCRIPT: String = """
            (function shanevAutoApproveStart() {
              var HOSTS = ['claude.ai','chatgpt.com','grok.com','muse.ai',
                           'gemini.google.com','perplexity.ai','deepseek.com'];
              var EXPECTED = '__EXPECTED_HOST__';
              var host = location.hostname.toLowerCase().replace(/^www\./, '');
              var known = HOSTS.some(function(d) {
                return host === d || host.endsWith('.' + d);
              });
              function reportSkip(reason, label) {
                try {
                  ShanevAutoApprove.skipped(reason, label || '', host);
                } catch (e) {}
              }
              if (!host) {
                // Evaluated in an about:blank/srcdoc document before
                // the real page committed (device log 2027-01-02:
                // skip not-known-host host=). Wait for a hostname
                // instead of skipping silently; navigation replaces
                // the document and onPageFinished re-applies anyway.
                reportSkip('waiting-for-host', '');
                var tries = (window.__shanevAutoApproveRetries || 0) + 1;
                window.__shanevAutoApproveRetries = tries;
                if (tries <= 60 && !window.__shanevAutoApproveWaiting) {
                  window.__shanevAutoApproveWaiting = true;
                  var iv = setInterval(function() {
                    var h = location.hostname.toLowerCase()
                      .replace(/^www\./, '');
                    if (h) {
                      clearInterval(iv);
                      window.__shanevAutoApproveWaiting = false;
                      window.__shanevAutoApproveRetries = 0;
                      shanevAutoApproveStart();
                    }
                  }, 500);
                }
                return;
              }
              if (!known) { reportSkip('not-known-host', ''); return; }
              if (window.__shanevAutoApprove) return;
              var APPROVE = ['approve','approve once','approve always',
                'allow','allow once','allow always','accept','confirm',
                'yes','yes, approve','yes, allow','proceed','authorize',
                'grant','grant access','continue','ok',
                'setuju','setujui','setuju sekali','izinkan',
                'izinkan sekali','izinkan selalu','ya','ya, izinkan',
                'ya, setuju','terima','konfirmasi','lanjutkan','lanjut',
                'berikan izin','oke'];
              var NEAR = /\b(approve|allow|accept|authorize|setuju|izinkan|terima|konfirmasi)\b/;
              var REJECT = ['deny','reject','decline','disallow','cancel',
                'no','no thanks','not now','skip','tolak','batal',
                'batalkan','tidak','tidak, terima kasih','jangan',
                'nanti saja','lewati'];
              var DANGER = ['delete','remove','payment','pay ','purchase',
                'buy','subscribe','password','checkout','permanently',
                'erase','hapus','bayar','beli','langganan','kata sandi',
                'transfer','permanen'];
              var lastClick = 0;
              var lastClickedLabel = '';
              var clickCounts = new WeakMap();
              var skipSeen = {};
              function skip(reason, label) {
                var key = reason + '|' + label;
                var now = Date.now();
                var windowMs = reason === 'text-not-exact' ?
                  300000 : 30000;
                if (now - (skipSeen[key] || 0) < windowMs) return;
                skipSeen[key] = now;
                reportSkip(reason, label);
              }
              function norm(el) {
                var raw = el.innerText || el.value ||
                  el.getAttribute('aria-label') ||
                  el.getAttribute('title') || '';
                return raw.trim().toLowerCase()
                  .replace(/\s+/g, ' ')
                  .replace(/^[✓✔→\s]+/, '')
                  .replace(/[.!…\s]+$/, '');
              }
              function visible(el) {
                if (el.disabled) return false;
                if (el.getAttribute('aria-disabled') === 'true') {
                  return false;
                }
                var r = el.getBoundingClientRect();
                if (r.width <= 0 || r.height <= 0) return false;
                try {
                  if (el.checkVisibility &&
                      !el.checkVisibility(
                        { checkOpacity: true,
                          checkVisibilityCSS: true })) {
                    return false;
                  }
                  var cs = getComputedStyle(el);
                  if (cs.display === 'none' ||
                      cs.visibility === 'hidden' ||
                      parseFloat(cs.opacity || '1') === 0) {
                    return false;
                  }
                } catch (e) {}
                return true;
              }
              var BTN = 'button, [role="button"], ' +
                'input[type="button"], input[type="submit"]';
              // Buttons in a root plus its open shadow trees.
              function collectButtons(root, out, depth) {
                if (!root || depth > 5 || out.length > 400) return out;
                try {
                  var found = root.querySelectorAll(BTN);
                  for (var i = 0; i < found.length; i++) {
                    out.push(found[i]);
                  }
                  var all = root.querySelectorAll('*');
                  for (var j = 0; j < all.length && j < 4000; j++) {
                    if (all[j].shadowRoot) {
                      observeRoot(all[j].shadowRoot);
                      collectButtons(all[j].shadowRoot, out, depth + 1);
                    }
                  }
                } catch (e) {}
                return out;
              }
              function allButtons() {
                var out = collectButtons(document, [], 0);
                var frames = document.querySelectorAll('iframe');
                for (var i = 0; i < frames.length && i < 10; i++) {
                  try {
                    var doc = frames[i].contentDocument;
                    if (doc) {
                      observeRoot(doc);
                      collectButtons(doc, out, 0);
                    }
                  } catch (e) {
                    skip('iframe-cross-origin', '');
                  }
                }
                return out;
              }
              function parentOf(el) {
                if (el.parentElement) return el.parentElement;
                var root = el.getRootNode && el.getRootNode();
                return root && root.host ? root.host : null;
              }
              function containerFor(el) {
                var node = el;
                for (var d = 0; node && d < 12; d++) {
                  var role = node.getAttribute &&
                    node.getAttribute('role');
                  if (role === 'dialog' || role === 'alertdialog' ||
                      node.getAttribute('aria-modal') === 'true' ||
                      node.tagName === 'DIALOG') {
                    return node;
                  }
                  node = parentOf(node);
                }
                node = parentOf(el);
                for (var depth = 0; node && depth < 8; depth++) {
                  var hasReject = collectButtons(node, [], 0)
                    .some(function(b) {
                      return b !== el &&
                        REJECT.indexOf(norm(b)) >= 0;
                    });
                  if (hasReject) return node;
                  node = parentOf(node);
                }
                return null;
              }
              function scan() {
                var buttons = allButtons();
                var now = Date.now();
                for (var i = 0; i < buttons.length; i++) {
                  var el = buttons[i];
                  var label = norm(el);
                  if (APPROVE.indexOf(label) < 0) {
                    // Only report near-miss labels inside a real
                    // dialog: chat option buttons containing the
                    // word approve (device log 2027-01-02) are
                    // not permission prompts and spammed the log
                    // every 30s.
                    if (label && label.length <= 40 &&
                        NEAR.test(label) && visible(el) &&
                        containerFor(el)) {
                      skip('text-not-exact', label);
                    }
                    continue;
                  }
                  if ((clickCounts.get(el) || 0) >= 2) {
                    skip('already-clicked', label);
                    continue;
                  }
                  if (!visible(el)) {
                    // A hidden duplicate of the button just
                    // clicked is not a failure.
                    if (!(label === lastClickedLabel &&
                          now - lastClick < 5000)) {
                      skip('not-visible', label);
                    }
                    continue;
                  }
                  var container = containerFor(el);
                  if (!container) {
                    skip('no-dialog-or-reject-sibling', label);
                    continue;
                  }
                  var text = (container.innerText ||
                    container.textContent || '').toLowerCase();
                  if (DANGER.some(function(w) {
                    return text.indexOf(w) >= 0;
                  })) {
                    skip('danger-word', label);
                    continue;
                  }
                  if (now - lastClick < 2500) {
                    skip('cooldown', label);
                    schedule(2600 - (now - lastClick));
                    continue;
                  }
                  clickCounts.set(
                    el, (clickCounts.get(el) || 0) + 1);
                  lastClick = now;
                  lastClickedLabel = label;
                  el.click();
                  try {
                    ShanevAutoApprove.clicked(label, host);
                  } catch (e) {}
                  return;
                }
              }
              var scheduled = null;
              function schedule(delay) {
                if (scheduled) return;
                scheduled = setTimeout(function() {
                  scheduled = null;
                  scan();
                }, delay == null ? 150 : delay);
              }
              var observers = [];
              var observed = new WeakSet();
              function observeRoot(root) {
                var target = root.documentElement || root;
                if (!target || observed.has(target)) return;
                observed.add(target);
                try {
                  var observer = new MutationObserver(function() {
                    schedule(150);
                  });
                  observer.observe(target, {
                    childList: true, subtree: true,
                    characterData: true, attributes: true,
                    attributeFilter: ['disabled', 'class', 'style',
                      'hidden', 'aria-label', 'aria-disabled', 'open']
                  });
                  observers.push(observer);
                } catch (e) {}
              }
              observeRoot(document);
              var timer = setInterval(scan, 1200);
              window.__shanevAutoApprove = {
                stop: function() {
                  observers.forEach(function(o) { o.disconnect(); });
                  observers = [];
                  clearInterval(timer);
                  if (scheduled) clearTimeout(scheduled);
                  window.__shanevAutoApprove = null;
                }
              };
              scan();
              setTimeout(scan, 400);
              setTimeout(scan, 1200);
            })();
        """.trimIndent()

        val STOP_SCRIPT: String =
            "(function(){try{if(window.__shanevAutoApprove)" +
                "window.__shanevAutoApprove.stop();}catch(e){}})()"
    }
}
