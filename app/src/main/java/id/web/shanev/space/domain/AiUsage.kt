package id.web.shanev.space.domain

import android.webkit.JavascriptInterface
import org.json.JSONObject

/**
 * Realtime AI usage/limits, read in-page from the same internal endpoints
 * each site's own usage page calls, using the account profile's session.
 * Tokens (ChatGPT accessToken, DeepSeek userToken, Gemini XSRF) are read
 * and used inside the page only; the bridge receives usage numbers only.
 * Endpoints are undocumented and may change; every failure falls back to
 * the official usage page. Numbers are never guessed: a meter without a
 * server-reported total shows remaining counts, not an invented percent.
 */
data class UsageMeter(
    val label: String,
    val usedPercent: Double?,
    val detail: String?,
    val resetsAtMs: Long?
)

data class UsageSnapshot(
    val site: String,
    val plan: String?,
    val source: String,
    val meters: List<UsageMeter>,
    val fetchedAtMs: Long
)

object AiUsage {

    fun supports(host: String?): Boolean {
        val h = host?.lowercase()?.removePrefix("www.") ?: return false
        return listOf(
            "claude.ai", "chatgpt.com", "grok.com", "muse.ai",
            "gemini.google.com", "perplexity.ai", "deepseek.com"
        ).any { h == it || h.endsWith(".$it") }
    }

    /** Parse the normalized JSON the in-page script sends to the bridge. */
    fun parse(json: String, fetchedAtMs: Long): Result<UsageSnapshot> =
        runCatching {
            val o = JSONObject(json)
            if (!o.optBoolean("ok")) {
                throw IllegalStateException(
                    o.optString("error").ifBlank { "Usage unavailable" }
                )
            }
            val arr = o.optJSONArray("meters")
                ?: throw IllegalStateException("No usage data returned")
            val meters = buildList {
                for (i in 0 until arr.length()) {
                    val m = arr.optJSONObject(i) ?: continue
                    add(
                        UsageMeter(
                            label = m.optString("label").ifBlank { "Usage" },
                            usedPercent = if (m.has("usedPercent") &&
                                !m.isNull("usedPercent")
                            ) {
                                m.optDouble("usedPercent").coerceIn(0.0, 100.0)
                            } else {
                                null
                            },
                            detail = m.optString("detail").ifBlank { null },
                            resetsAtMs = if (m.has("resetsAtMs") &&
                                !m.isNull("resetsAtMs")
                            ) {
                                m.optLong("resetsAtMs").takeIf { it > 0 }
                            } else {
                                null
                            }
                        )
                    )
                }
            }
            if (meters.isEmpty()) {
                throw IllegalStateException("No usage data returned")
            }
            UsageSnapshot(
                site = o.optString("site"),
                plan = o.optString("plan").ifBlank { null },
                source = o.optString("source"),
                meters = meters,
                fetchedAtMs = fetchedAtMs
            )
        }

    /**
     * In-page fetch script. Runs on the account's own page so cookies and
     * session apply; reports through the ShanevUsage bridge exactly once.
     */
    val FETCH_SCRIPT: String = """
        (function() {
          var done = false;
          function send(obj) {
            if (done) return; done = true;
            try { ShanevUsage.result(JSON.stringify(obj)); } catch (e) {}
          }
          function fail(msg) { send({ ok: false, error: String(msg || 'failed') }); }
          var host = location.hostname.toLowerCase().replace(/^www\./, '');
          function is(d) { return host === d || host.endsWith('.' + d); }
          function jget(url, headers) {
            return fetch(url, { credentials: 'include', headers: headers || {} })
              .then(function(r) {
                if (!r.ok) throw new Error('HTTP ' + r.status);
                return r.json();
              });
          }
          function isoMs(v) {
            if (!v) return null;
            var t = Date.parse(v);
            return isNaN(t) ? null : t;
          }
          try {
            if (is('claude.ai')) {
              jget('/api/organizations').then(function(orgs) {
                var org = (orgs || []).filter(function(o) {
                  return (o.capabilities || []).indexOf('chat') >= 0;
                })[0] || (orgs || [])[0];
                if (!org) throw new Error('No organization');
                var plan = org.claude_max ? 'Claude Max'
                  : org.claude_pro ? 'Claude Pro' : null;
                return jget('/api/organizations/' + org.uuid + '/usage')
                  .then(function(u) {
                    var meters = [];
                    if (Array.isArray(u.limits) && u.limits.length) {
                      u.limits.forEach(function(l) {
                        meters.push({
                          label: String(l.kind || 'Usage').replace(/_/g, ' '),
                          usedPercent: l.percent,
                          resetsAtMs: isoMs(l.resets_at)
                        });
                      });
                    } else {
                      [['five_hour', '5-hour session'],
                       ['seven_day', 'Weekly'],
                       ['seven_day_sonnet', 'Weekly Sonnet'],
                       ['seven_day_opus', 'Weekly Opus']].forEach(function(p) {
                        var w = u[p[0]];
                        if (w && typeof w.utilization === 'number') {
                          meters.push({
                            label: p[1], usedPercent: w.utilization,
                            resetsAtMs: isoMs(w.resets_at)
                          });
                        }
                      });
                    }
                    send({ ok: true, site: 'Claude', plan: plan,
                      source: 'claude.ai/api/organizations/{org}/usage',
                      meters: meters });
                  });
              }).catch(function(e) { fail(e.message); });
            } else if (is('chatgpt.com')) {
              jget('/api/auth/session').then(function(s) {
                if (!s || !s.accessToken) throw new Error('Not signed in');
                var headers = { 'Authorization': 'Bearer ' + s.accessToken };
                var acct = s.account && (s.account.id || s.account.account_id);
                if (acct) headers['ChatGPT-Account-ID'] = acct;
                return jget('/backend-api/wham/usage', headers);
              }).then(function(u) {
                var meters = [];
                var rl = u.rate_limit || {};
                [rl.primary_window, rl.secondary_window].forEach(function(w) {
                  if (!w || typeof w.used_percent !== 'number') return;
                  var secs = w.limit_window_seconds || 0;
                  var label = secs === 18000 ? '5-hour limit'
                    : secs === 604800 ? 'Weekly limit'
                    : secs ? Math.round(secs / 3600) + '-hour limit'
                    : 'Usage limit';
                  meters.push({
                    label: label, usedPercent: w.used_percent,
                    resetsAtMs: w.reset_at ? w.reset_at * 1000 : null
                  });
                });
                var credits = u.rate_limit_reset_credits;
                if (credits && typeof credits.available_count === 'number') {
                  meters.push({ label: 'Banked resets',
                    detail: credits.available_count + ' available' });
                }
                send({ ok: true, site: 'ChatGPT',
                  plan: u.plan_type || null,
                  source: 'chatgpt.com/backend-api/wham/usage',
                  meters: meters });
              }).catch(function(e) { fail(e.message); });
            } else if (is('grok.com')) {
              var kinds = ['DEFAULT', 'REASONING', 'DEEPSEARCH'];
              Promise.all(kinds.map(function(kind) {
                return fetch('/rest/rate-limits', {
                  method: 'POST', credentials: 'include',
                  headers: { 'Content-Type': 'application/json' },
                  body: JSON.stringify({ requestKind: kind })
                }).then(function(r) {
                  return r.ok ? r.json() : null;
                }).catch(function() { return null; });
              })).then(function(results) {
                var meters = [];
                results.forEach(function(u, i) {
                  if (!u || typeof u.totalQueries !== 'number' ||
                      !u.totalQueries) return;
                  var used = u.totalQueries - (u.remainingQueries || 0);
                  meters.push({
                    label: kinds[i].charAt(0) + kinds[i].slice(1).toLowerCase() +
                      ' queries',
                    usedPercent: used / u.totalQueries * 100,
                    detail: (u.remainingQueries || 0) + ' of ' +
                      u.totalQueries + ' left' +
                      (u.windowSizeSeconds
                        ? ' · ' + Math.round(u.windowSizeSeconds / 3600) +
                          'h window'
                        : '')
                  });
                });
                if (!meters.length) throw new Error('No rate-limit data');
                send({ ok: true, site: 'Grok',
                  source: 'grok.com/rest/rate-limits', meters: meters });
              }).catch(function(e) { fail(e.message); });
            } else if (is('perplexity.ai')) {
              jget('/rest/rate-limit/all').then(function(u) {
                var names = {
                  remaining_pro: 'Pro Search',
                  remaining_research: 'Deep Research',
                  remaining_labs: 'Create Files & Apps',
                  remaining_agentic_research: 'Browser Agent'
                };
                var meters = [];
                Object.keys(names).forEach(function(k) {
                  if (typeof u[k] === 'number') {
                    meters.push({ label: names[k],
                      detail: u[k] + ' remaining' });
                  }
                });
                if (!meters.length) throw new Error('No quota data');
                send({ ok: true, site: 'Perplexity',
                  source: 'perplexity.ai/rest/rate-limit/all',
                  meters: meters });
              }).catch(function(e) { fail(e.message); });
            } else if (is('deepseek.com')) {
              var token = null;
              try {
                var raw = localStorage.getItem('userToken');
                token = raw ? (JSON.parse(raw).value || raw) : null;
              } catch (e) {}
              var headers = token
                ? { 'Authorization': 'Bearer ' + token } : {};
              jget('/api/v0/users/feature_quota', headers).then(function(u) {
                var data = (u && u.data && (u.data.biz_data || u.data)) || {};
                var quotas = data.quotas || data.feature_quotas || [];
                var meters = [];
                (Array.isArray(quotas) ? quotas : []).forEach(function(q) {
                  var total = q.total != null ? q.total
                    : q.limit != null ? q.limit : q.quota;
                  var remaining = q.remaining != null ? q.remaining
                    : q.remaining_quota;
                  var label = q.model || q.feature || q.name || 'Quota';
                  if (typeof total === 'number' && total > 0 &&
                      typeof remaining === 'number') {
                    meters.push({ label: String(label),
                      usedPercent: (total - remaining) / total * 100,
                      detail: remaining + ' of ' + total + ' left',
                      resetsAtMs: q.reset_at
                        ? (q.reset_at > 1e12 ? q.reset_at : q.reset_at * 1000)
                        : isoMs(q.resets_at) });
                  } else if (q.is_exhausted != null) {
                    meters.push({ label: String(label),
                      detail: q.is_exhausted ? 'Exhausted' : 'Available' });
                  }
                });
                if (!meters.length) {
                  throw new Error('DeepSeek reports no consumer quota');
                }
                send({ ok: true, site: 'DeepSeek',
                  source: 'chat.deepseek.com/api/v0/users/feature_quota',
                  meters: meters });
              }).catch(function(e) { fail(e.message); });
            } else if (is('gemini.google.com')) {
              var at = (window.WIZ_global_data || {}).SNlM0e;
              if (!at) throw new Error('Session token not found');
              var body = 'f.req=' + encodeURIComponent(
                JSON.stringify([[['jSf9Qc', '[]', null, 'generic']]])) +
                '&at=' + encodeURIComponent(at);
              fetch('/_/BardChatUi/data/batchexecute?rpcids=jSf9Qc&rt=c', {
                method: 'POST', credentials: 'include',
                headers: { 'Content-Type':
                  'application/x-www-form-urlencoded;charset=UTF-8' },
                body: body
              }).then(function(r) {
                if (!r.ok) throw new Error('HTTP ' + r.status);
                return r.text();
              }).then(function(text) {
                var meters = [];
                var lines = text.split('\n');
                for (var i = 0; i < lines.length; i++) {
                  var parsed;
                  try { parsed = JSON.parse(lines[i]); } catch (e) { continue; }
                  var stack = [parsed];
                  while (stack.length) {
                    var node = stack.pop();
                    if (Array.isArray(node)) {
                      if (node.length >= 4 &&
                          typeof node[1] === 'number' &&
                          (node[2] === 1 || node[2] === 2) &&
                          Array.isArray(node[3]) &&
                          Array.isArray(node[3][0]) &&
                          typeof node[3][0][0] === 'number') {
                        meters.push({
                          label: node[2] === 1 ? 'Current limit'
                            : 'Weekly limit',
                          usedPercent: node[1] <= 1
                            ? node[1] * 100 : node[1],
                          resetsAtMs: node[3][0][0] * 1000
                        });
                      }
                      node.forEach(function(c) { stack.push(c); });
                    } else if (typeof node === 'string' &&
                        node.charAt(0) === '[') {
                      try { stack.push(JSON.parse(node)); } catch (e) {}
                    }
                  }
                }
                var seen = {};
                meters = meters.filter(function(m) {
                  if (seen[m.label]) return false;
                  seen[m.label] = true; return true;
                });
                if (!meters.length) throw new Error('No usage data');
                send({ ok: true, site: 'Gemini',
                  source: 'gemini.google.com batchexecute jSf9Qc',
                  meters: meters });
              }).catch(function(e) { fail(e.message); });
            } else if (is('muse.ai')) {
              // No usage API: the settings dialog posts a Next.js server
              // action whose id changes per deploy. Discover it boundedly
              // from the page chunks, then post it same-origin.
              fetch('/', { credentials: 'include' })
                .then(function(r) { return r.text(); })
                .then(function(html) {
                  var urls = [];
                  var re = /\/_next\/static\/(?:immutable\/)?chunks\/[^"']+\.js/g;
                  var m;
                  while ((m = re.exec(html)) && urls.length < 60) {
                    if (urls.indexOf(m[0]) < 0) urls.push(m[0]);
                  }
                  var idx = 0;
                  function next() {
                    if (idx >= urls.length) {
                      throw new Error('Usage action not found');
                    }
                    var batch = urls.slice(idx, idx + 8);
                    idx += 8;
                    return Promise.all(batch.map(function(u) {
                      return fetch(u).then(function(r) {
                        return r.ok ? r.text() : '';
                      }).catch(function() { return ''; });
                    })).then(function(texts) {
                      for (var i = 0; i < texts.length; i++) {
                        var t = texts[i];
                        var at2 = t.indexOf('fetchSubscriptionAction');
                        if (at2 < 0) continue;
                        var windowText = t.slice(
                          Math.max(0, at2 - 400), at2 + 400);
                        var idm = windowText.match(/[0-9a-f]{40,}/);
                        if (idm) return idm[0];
                      }
                      return next();
                    });
                  }
                  return next();
                }).then(function(actionId) {
                  return fetch('/', {
                    method: 'POST', credentials: 'include',
                    headers: {
                      'Content-Type': 'text/plain;charset=UTF-8',
                      'Next-Action': actionId
                    },
                    body: '[]'
                  });
                }).then(function(r) {
                  if (!r.ok) throw new Error('HTTP ' + r.status);
                  return r.text();
                }).then(function(text) {
                  var pct = text.match(/"percentUsed"\s*:\s*([0-9.]+)/);
                  if (!pct) throw new Error('No usage in response');
                  var reset = text.match(/"resetsAt"\s*:\s*"?([0-9]+)"?/);
                  var tier = text.match(
                    /"tier"\s*:\s*\{[^}]*"name"\s*:\s*"([^"]+)"/);
                  var label = text.match(/"usageRowValueLabel"\s*:\s*"([^"]+)"/);
                  send({ ok: true, site: 'Muse',
                    plan: tier ? tier[1] : null,
                    source: 'muse.ai settings subscription action',
                    meters: [{
                      label: 'Weekly allowance',
                      usedPercent: parseFloat(pct[1]),
                      detail: label ? label[1] : null,
                      resetsAtMs: reset
                        ? (reset[1].length > 12
                            ? parseInt(reset[1], 10)
                            : parseInt(reset[1], 10) * 1000)
                        : null
                    }] });
                }).catch(function(e) { fail(e.message); });
            } else {
              fail('Unsupported site');
            }
          } catch (e) {
            fail(e.message);
          }
        })();
    """.trimIndent()
}

/** Bridge receiving usage numbers only; never tokens or cookies. */
class AiUsageBridge(private val onResult: (String) -> Unit) {
    @JavascriptInterface
    fun result(json: String?) {
        onResult(json ?: """{"ok":false,"error":"Empty response"}""")
    }

    companion object {
        const val BRIDGE_NAME = "ShanevUsage"
    }
}
