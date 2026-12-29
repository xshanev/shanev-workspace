package id.web.shanev.space.domain

/**
 * Best-effort account-name detection after login.
 *
 * There is no universal way to read "who is logged in" from a website, so
 * this runs a small read-only script that checks a few well-known, public
 * identity markers (meta tags and profile links). It never reads password
 * fields, tokens, or storage. When nothing matches, the user names the
 * account manually.
 */
object UsernameDetector {

    /** JavaScript evaluated in the page; resolves to a string ("" = unknown). */
    val script: String = """
        (function() {
          try {
            function clean(v) {
              if (!v) return '';
              v = String(v).trim().replace(/^@/, '');
              if (v.length < 1 || v.length > 64) return '';
              if (/\s/.test(v)) return '';
              return v;
            }
            var metaSelectors = [
              'meta[name="user-login"]',
              'meta[property="profile:username"]',
              'meta[name="twitter:creator"]',
              'meta[property="og:username"]'
            ];
            for (var i = 0; i < metaSelectors.length; i++) {
              var m = document.querySelector(metaSelectors[i]);
              var v = clean(m && m.getAttribute('content'));
              if (v) return v;
            }
            var dataLogin = document.querySelector('[data-login]');
            var dl = clean(dataLogin && dataLogin.getAttribute('data-login'));
            if (dl) return dl;
            // Google-style account button: aria-label contains the email.
            var labelled = document.querySelectorAll('[aria-label*="@"]');
            for (var j = 0; j < labelled.length; j++) {
              var label = labelled[j].getAttribute('aria-label') || '';
              var email = label.match(/[\w.+-]+@[\w-]+\.[\w.]+/);
              if (email) return clean(email[0].split('@')[0]);
            }
            // Avatar image alt text like "@username" (GitHub and similar).
            var avatars = document.querySelectorAll('img.avatar[alt^="@"]');
            for (var k = 0; k < avatars.length; k++) {
              var alt = clean(avatars[k].getAttribute('alt'));
              if (alt) return alt;
            }
            var named = document.querySelector(
              '.username, .user-name, .account-name, [data-testid="username"]'
            );
            var nv = clean(named && named.textContent);
            if (nv) return nv;
            return '';
          } catch (e) { return ''; }
        })();
    """.trimIndent()

    /** Cleans the raw evaluateJavascript result (a JSON-quoted string). */
    fun parseResult(raw: String?): String? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val unquoted = raw.trim()
            .removeSurrounding("\"")
            .replace("\\\"", "\"")
            .replace("\\\\", "\\")
            .trim()
            .removePrefix("@")
        if (unquoted.isEmpty() || unquoted.length > 64 || unquoted.any { it.isWhitespace() }) {
            return null
        }
        return unquoted
    }
}
