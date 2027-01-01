package id.web.shanev.space.domain

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebView
import id.web.shanev.space.util.AppLog
import org.json.JSONArray
import org.json.JSONObject
import java.util.Collections
import java.util.WeakHashMap

/**
 * Realtime AI usage/limits, read in-page from the same internal endpoints
 * each site's own usage page calls, using the account profile's session.
 * Tokens are read and used inside the page only; the bridge receives
 * usage numbers and structured error details only.
 *
 * Failure is never silent: every stage (discovery, fetch, parse) reports
 * host, endpoint and HTTP status to the panel and to latest.log as
 * `[usage] host=... stage=... status=... endpoint=...`, with Retry and
 * the official usage page as fallback. Numbers are never guessed.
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

/** Structured usage failure: exact stage, endpoint and HTTP status. */
class UsageException(
    val host: String,
    val stage: String,
    val endpoint: String?,
    val status: Int?,
    message: String,
    val attempts: List<String> = emptyList()
) : Exception(message) {
    fun detail(): String = buildString {
        append(message ?: "Usage unavailable")
        append("\nSite: ").append(host.ifBlank { "unknown" })
        append("\nStage: ").append(stage)
        if (!endpoint.isNullOrBlank()) append("\nEndpoint: ").append(endpoint)
        if (status != null && status > 0) append("\nHTTP status: ").append(status)
        attempts.takeLast(6).forEach { append("\n· ").append(it) }
    }
}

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
                val attempts = o.optJSONArray("attempts")?.let { arr ->
                    List(arr.length()) { arr.optString(it) }
                } ?: emptyList()
                throw UsageException(
                    host = o.optString("host"),
                    stage = o.optString("stage").ifBlank { "fetch" },
                    endpoint = o.optString("endpoint").ifBlank { null },
                    status = o.optInt("status").takeIf { it > 0 },
                    message = o.optString("error")
                        .ifBlank { "Usage unavailable" },
                    attempts = attempts
                )
            }
            val arr = o.optJSONArray("meters")
                ?: throw UsageException(
                    o.optString("host"), "parse", o.optString("source"),
                    null, "No usage data returned"
                )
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
                throw UsageException(
                    o.optString("host"), "parse", o.optString("source"),
                    null, "No usage data returned"
                )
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
     * Run the in-page fetch with three delivery paths, because a
     * JavascriptInterface added after page load may be invisible to
     * the already-loaded document (the original silent-timeout bug):
     * bridge installed at WebView creation, bridge result, and native
     * polling of window.__shanevUsageResult as fallback. Stage text is
     * polled too, so the panel shows discovery/fetch/parse live.
     */
    fun fetch(
        view: WebView,
        host: String?,
        onStage: (String) -> Unit,
        onResult: (Result<UsageSnapshot>) -> Unit
    ) {
        val cleanHost = host?.lowercase()?.removePrefix("www.")
            .orEmpty()
        AppLog.log("usage", "host=$cleanHost stage=start status=-")
        AiUsageBridge.install(view)
        var finished = false
        val handler = Handler(Looper.getMainLooper())
        fun finish(result: Result<UsageSnapshot>) {
            if (finished) return
            finished = true
            AiUsageBridge.setListener(view, null)
            result.onSuccess {
                AppLog.log(
                    "usage",
                    "host=$cleanHost stage=done status=200 " +
                        "source=${it.source}"
                )
            }.onFailure { e ->
                val u = e as? UsageException
                AppLog.log(
                    "usage",
                    "host=${u?.host?.ifBlank { cleanHost } ?: cleanHost} " +
                        "stage=${u?.stage ?: "unknown"} " +
                        "status=${u?.status ?: "-"} " +
                        "endpoint=${u?.endpoint ?: "-"} " +
                        "error=${e.message}"
                )
            }
            onResult(result)
        }
        AiUsageBridge.setListener(view) { json ->
            view.post { finish(parse(json, System.currentTimeMillis())) }
        }
        view.evaluateJavascript(
            "window.__shanevUsageResult='';" +
                "window.__shanevUsageStage='start';",
            null
        )
        view.evaluateJavascript(FETCH_SCRIPT, null)
        val deadline = System.currentTimeMillis() + 45_000
        var lastStage = ""
        fun poll() {
            if (finished) return
            if (System.currentTimeMillis() > deadline) {
                finish(
                    Result.failure(
                        UsageException(
                            cleanHost, lastStage.ifBlank { "timeout" },
                            null, null,
                            "Timed out reading usage (last stage: " +
                                lastStage.ifBlank { "none reported" } + ")"
                        )
                    )
                )
                return
            }
            view.evaluateJavascript(
                "(window.__shanevUsageStage||'')+'\\n'+" +
                    "(window.__shanevUsageResult||'')"
            ) { raw ->
                if (finished) return@evaluateJavascript
                val text = runCatching {
                    JSONArray("[" + (raw ?: "null") + "]").optString(0)
                }.getOrDefault("")
                val stage = text.substringBefore('\n')
                val resultJson = text.substringAfter('\n', "")
                if (stage.isNotBlank() && stage != lastStage) {
                    lastStage = stage
                    onStage(stage)
                    AppLog.log(
                        "usage",
                        "host=$cleanHost stage=$stage status=-"
                    )
                }
                if (resultJson.isNotBlank()) {
                    finish(parse(resultJson, System.currentTimeMillis()))
                } else {
                    handler.postDelayed({ poll() }, 400)
                }
            }
        }
        handler.postDelayed({ poll() }, 400)
    }

    val FETCH_SCRIPT: String = """
        (function() {
          var done = false;
          var attempts = [];
          var host = location.hostname.toLowerCase().replace(/^www\./, '');
          function is(d) { return host === d || host.endsWith('.' + d); }
          function stage(s) {
            try { window.__shanevUsageStage = s; } catch (e) {}
          }
          function attempt(s) { attempts.push(String(s)); }
          function send(obj) {
            if (done) return; done = true;
            obj.host = host;
            obj.attempts = attempts;
            stage(obj.ok ? 'done' : 'failed:' + (obj.stage || 'fetch'));
            try {
              window.__shanevUsageResult = JSON.stringify(obj);
            } catch (e) {}
            try { ShanevUsage.result(JSON.stringify(obj)); } catch (e) {}
          }
          function fail(stageName, endpoint, status, msg) {
            send({ ok: false, stage: stageName, endpoint: endpoint || '',
              status: status || 0, error: String(msg || 'failed') });
          }
          function failErr(e, fallbackStage, fallbackEndpoint) {
            if (e && e.__usage) {
              fail(e.stage, e.endpoint, e.status, e.message);
            } else {
              fail(fallbackStage || 'fetch', fallbackEndpoint || '', 0,
                (e && e.message) || String(e));
            }
          }
          function uerr(stageName, endpoint, status, msg) {
            var e = new Error(msg);
            e.__usage = true; e.stage = stageName;
            e.endpoint = endpoint; e.status = status || 0;
            return e;
          }
          function jget(url, headers, stageName) {
            stage(stageName || 'fetch');
            attempt('GET ' + url);
            return fetch(url, { credentials: 'include',
                headers: headers || {} })
              .then(function(r) {
                attempt('GET ' + url + ' -> HTTP ' + r.status);
                if (!r.ok) {
                  throw uerr(stageName || 'fetch', url, r.status,
                    'HTTP ' + r.status + ' from ' + url);
                }
                return r.text().then(function(t) {
                  try { return JSON.parse(t); } catch (e) {
                    throw uerr('parse', url, r.status,
                      'Response was not JSON (' +
                      t.slice(0, 80).replace(/\s+/g, ' ') + ')');
                  }
                });
              }, function(e) {
                throw uerr(stageName || 'fetch', url, 0,
                  'Network error: ' + ((e && e.message) || e));
              });
          }
          function isoMs(v) {
            if (!v) return null;
            if (typeof v === 'number') {
              return v > 1e12 ? v : v * 1000;
            }
            var t = Date.parse(v);
            return isNaN(t) ? null : t;
          }

          function numVal(v) {
            if (typeof v === 'number' && isFinite(v)) return v;
            if (typeof v === 'string') {
              var n = parseFloat(v.replace('%', '').trim());
              if (isFinite(n)) return n;
            }
            return null;
          }
          function shapeOf(v, depth) {
            if (v === null) return 'null';
            if (Array.isArray(v)) return 'array[' + v.length + ']' +
              (v.length && depth < 1 ? '<' + shapeOf(v[0], depth + 1) + '>' : '');
            if (typeof v === 'object') {
              if (depth >= 2) return 'object';
              return 'object{' + Object.keys(v).slice(0, 8).map(function(k) {
                return k + ':' + shapeOf(v[k], depth + 1);
              }).join(',') + '}';
            }
            return typeof v;
          }
          function pctOf(w, depth) {
            var direct = numVal(w);
            if (direct != null) return direct;
            if (!w || typeof w !== 'object' || depth > 2) return null;
            var keys = ['utilization', 'percent', 'used_percent',
              'usage_percent', 'percent_used', 'usedPercent',
              'fraction_used', 'fractionUsed', 'value', 'used_pct'];
            for (var i = 0; i < keys.length; i++) {
              var v = w[keys[i]];
              var n = numVal(v);
              if (n != null) {
                return (keys[i].indexOf('fraction') >= 0 && n <= 1)
                  ? n * 100 : n;
              }
              if (v && typeof v === 'object') {
                var nested = pctOf(v, depth + 1);
                if (nested != null) return nested;
              }
            }
            var used = numVal(w.used != null ? w.used : w.consumed);
            var limit = numVal(w.limit != null ? w.limit :
              (w.total != null ? w.total : w.quota));
            if (used != null && limit) return used / limit * 100;
            var rem = numVal(w.remaining);
            if (rem != null && limit) return (1 - rem / limit) * 100;
            // Nested window object under a wrapper key.
            var wraps = ['window', 'usage', 'limit', 'rate_limit', 'data'];
            for (var j = 0; j < wraps.length; j++) {
              if (w[wraps[j]] && typeof w[wraps[j]] === 'object') {
                var inner = pctOf(w[wraps[j]], depth + 1);
                if (inner != null) return inner;
              }
            }
            return null;
          }
          function resetOf(w, depth) {
            if (!w || typeof w !== 'object' || depth > 2) return null;
            var keys = ['resets_at', 'reset_at', 'resetsAt', 'resetAt',
              'reset_time', 'resets', 'expires_at'];
            for (var i = 0; i < keys.length; i++) {
              var t = isoMs(w[keys[i]]);
              if (t) return t;
              if (w[keys[i]] && typeof w[keys[i]] === 'object') {
                var nested = resetOf(w[keys[i]], depth + 1);
                if (nested) return nested;
              }
            }
            var wraps = ['window', 'usage', 'limit', 'rate_limit', 'data'];
            for (var j = 0; j < wraps.length; j++) {
              if (w[wraps[j]] && typeof w[wraps[j]] === 'object') {
                var inner = resetOf(w[wraps[j]], depth + 1);
                if (inner) return inner;
              }
            }
            return null;
          }
          try {
            if (is('claude.ai')) {
              jget('/api/organizations', null, 'discovery')
                .then(function(orgs) {
                  var org = (orgs || []).filter(function(o) {
                    return (o.capabilities || []).indexOf('chat') >= 0;
                  })[0] || (orgs || [])[0];
                  if (!org) {
                    throw uerr('discovery', '/api/organizations', 200,
                      'No organization in account (signed in?)');
                  }
                  var plan = org.claude_max ? 'Claude Max'
                    : org.claude_pro ? 'Claude Pro' : null;
                  return jget('/api/organizations/' + org.uuid + '/usage',
                    null, 'fetch').then(function(u) {
                    stage('parse');
                    var root = u || {};
                    // Unwrap nested containers some deploys use.
                    ['usage', 'data', 'rate_limits', 'limits_by_window']
                      .forEach(function(k) {
                        if (root[k] && typeof root[k] === 'object' &&
                            !Array.isArray(root[k]) &&
                            (root[k].five_hour !== undefined ||
                             root[k].seven_day !== undefined)) {
                          root = root[k];
                        }
                      });
                    var meters = [];
                    var seen = {};
                    function addMeter(label, w, primary) {
                      if (seen[label]) return;
                      var pct = pctOf(w, 0);
                      if (pct == null && primary &&
                          (w === null || w === undefined ||
                           (typeof w === 'object' &&
                            Object.keys(w).every(function(k) {
                              return w[k] === null ||
                                w[k] === undefined;
                            })))) {
                        // Primary window present as null/empty:
                        // server reports no usage for it.
                        pct = 0;
                      }
                      if (pct == null) return;
                      seen[label] = true;
                      meters.push({ label: label,
                        usedPercent: Math.max(0, Math.min(100, pct)),
                        resetsAtMs: resetOf(w, 0) });
                    }
                    if (Array.isArray(root.limits) && root.limits.length) {
                      root.limits.forEach(function(l) {
                        if (!l || typeof l !== 'object') return;
                        addMeter(String(l.kind || l.name || l.label ||
                          'Usage').replace(/_/g, ' '), l, false);
                      });
                    }
                    [['five_hour', '5-hour session', true],
                     ['seven_day', 'Weekly', true],
                     ['seven_day_sonnet', 'Weekly Sonnet', false],
                     ['seven_day_opus', 'Weekly Opus', false],
                     ['seven_day_cowork', 'Weekly Cowork', false],
                     ['seven_day_oauth_apps', 'Weekly OAuth apps', false],
                     ['seven_day_omelette', 'Weekly Omelette', false]]
                    .forEach(function(p) {
                      if (root[p[0]] !== undefined) {
                        addMeter(p[1], root[p[0]], p[2]);
                      }
                    });
                    // Any other *_hour / *_day window the server adds.
                    Object.keys(root).forEach(function(k) {
                      if (/(_hour|_day)$/.test(k) && !seen[k]) {
                        addMeter(k.replace(/_/g, ' '), root[k], false);
                      }
                    });
                    if (!meters.length) {
                      var shape = Object.keys(root).slice(0, 12)
                        .map(function(k) {
                          return k + '=' + shapeOf(root[k], 0);
                        }).join('; ');
                      throw uerr('parse', '/api/organizations/{org}/usage',
                        200, 'Usage response had no known meters; shape: ' +
                        shape);
                    }
                    send({ ok: true, site: 'Claude', plan: plan,
                      source: 'claude.ai/api/organizations/{org}/usage',
                      meters: meters });
                  });
                }).catch(function(e) { failErr(e, 'fetch'); });
            } else if (is('chatgpt.com')) {
              jget('/api/auth/session', null, 'discovery')
                .then(function(s) {
                  if (!s || !s.accessToken) {
                    throw uerr('discovery', '/api/auth/session', 200,
                      'Not signed in (no access token in session)');
                  }
                  var headers = {
                    'Authorization': 'Bearer ' + s.accessToken };
                  var acct = s.account &&
                    (s.account.id || s.account.account_id);
                  if (acct) headers['ChatGPT-Account-ID'] = acct;
                  return jget('/backend-api/wham/usage', headers, 'fetch');
                }).then(function(u) {
                  stage('parse');
                  var meters = [];
                  var rl = u.rate_limit || {};
                  [rl.primary_window, rl.secondary_window]
                  .forEach(function(w) {
                    if (!w || typeof w.used_percent !== 'number') return;
                    var secs = w.limit_window_seconds || 0;
                    meters.push({
                      label: secs === 18000 ? '5-hour limit'
                        : secs === 604800 ? 'Weekly limit'
                        : secs ? Math.round(secs / 3600) + '-hour limit'
                        : 'Usage limit',
                      usedPercent: w.used_percent,
                      resetsAtMs: isoMs(w.reset_at)
                    });
                  });
                  var credits = u.rate_limit_reset_credits;
                  if (credits &&
                      typeof credits.available_count === 'number') {
                    meters.push({ label: 'Banked resets',
                      detail: credits.available_count + ' available' });
                  }
                  if (!meters.length) {
                    throw uerr('parse', '/backend-api/wham/usage', 200,
                      'Usage response had no rate-limit windows; keys: ' +
                      Object.keys(u || {}).slice(0, 12).join(','));
                  }
                  send({ ok: true, site: 'ChatGPT',
                    plan: u.plan_type || null,
                    source: 'chatgpt.com/backend-api/wham/usage',
                    meters: meters });
                }).catch(function(e) { failErr(e, 'fetch'); });
            } else if (is('grok.com')) {
              var kinds = ['grok-3', 'grok-4', 'DEFAULT', 'REASONING', 'DEEPSEARCH'];
              stage('fetch');
              Promise.all(kinds.map(function(kind) {
                attempt('POST /rest/rate-limits ' + kind);
                return fetch('/rest/rate-limits', {
                  method: 'POST', credentials: 'include',
                  headers: { 'Content-Type': 'application/json' },
                  body: JSON.stringify(kind.indexOf('grok') === 0 ? { modelName: kind } : { requestKind: kind })
                }).then(function(r) {
                  attempt(kind + ' -> HTTP ' + r.status);
                  return r.ok ? r.json().then(function(j) {
                    j.__status = r.status; return j;
                  }) : { __status: r.status };
                }).catch(function(e) {
                  return { __status: 0,
                    __error: String((e && e.message) || e) };
                });
              })).then(function(results) {
                stage('parse');
                var meters = [];
                results.forEach(function(u, i) {
                  if (!u || typeof u.totalQueries !== 'number' ||
                      !u.totalQueries) return;
                  var used = u.totalQueries - (u.remainingQueries || 0);
                  meters.push({
                    label: kinds[i] + ' queries',
                    usedPercent: used / u.totalQueries * 100,
                    detail: (u.remainingQueries || 0) + ' of ' +
                      u.totalQueries + ' left' +
                      (u.windowSizeSeconds
                        ? ' · ' + Math.round(u.windowSizeSeconds / 3600) +
                          'h window' : '')
                  });
                });
                if (!meters.length) {
                  var st = results.map(function(r) {
                    return r.__status;
                  }).join('/');
                  throw uerr('parse', '/rest/rate-limits',
                    results[0] ? results[0].__status : 0,
                    'No rate-limit data (HTTP ' + st + ' per kind)');
                }
                send({ ok: true, site: 'Grok',
                  source: 'grok.com/rest/rate-limits', meters: meters });
              }).catch(function(e) { failErr(e, 'fetch'); });
            } else if (is('perplexity.ai')) {
              jget('/rest/rate-limit/all', null, 'fetch')
                .then(function(u) {
                  stage('parse');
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
                  if (!meters.length) {
                    throw uerr('parse', '/rest/rate-limit/all', 200,
                      'Quota response had no known fields; keys: ' +
                      Object.keys(u || {}).slice(0, 12).join(','));
                  }
                  send({ ok: true, site: 'Perplexity',
                    source: 'perplexity.ai/rest/rate-limit/all',
                    meters: meters });
                }).catch(function(e) { failErr(e, 'fetch'); });
            } else if (is('deepseek.com')) {
              stage('discovery');
              var token = null;
              try {
                var raw = localStorage.getItem('userToken');
                if (raw) {
                  try { token = JSON.parse(raw).value || raw; }
                  catch (e2) { token = raw; }
                }
              } catch (e) {}
              attempt('userToken ' + (token ? 'found' : 'missing'));
              var headers = token
                ? { 'Authorization': 'Bearer ' + token } : {};
              jget('/api/v0/users/feature_quota', headers, 'fetch')
                .then(function(u) {
                  stage('parse');
                  if (u && u.code && u.code !== 0) {
                    throw uerr('fetch', '/api/v0/users/feature_quota',
                      200, 'DeepSeek code ' + u.code + ': ' +
                      (u.msg || u.message || 'error'));
                  }
                  var data = (u && u.data && (u.data.biz_data || u.data))
                    || {};
                  var quotas = data.quotas || data.feature_quotas || [];
                  var meters = [];
                  (Array.isArray(quotas) ? quotas : []).forEach(
                    function(q) {
                      var total = q.total != null ? q.total
                        : q.limit != null ? q.limit : q.quota;
                      var remaining = q.remaining != null ? q.remaining
                        : q.remaining_quota;
                      var label = q.model || q.feature || q.name ||
                        'Quota';
                      if (typeof total === 'number' && total > 0 &&
                          typeof remaining === 'number') {
                        meters.push({ label: String(label),
                          usedPercent: (total - remaining) / total * 100,
                          detail: remaining + ' of ' + total + ' left',
                          resetsAtMs: isoMs(q.reset_at || q.resets_at) });
                      } else if (q.is_exhausted != null) {
                        meters.push({ label: String(label),
                          detail: q.is_exhausted
                            ? 'Exhausted' : 'Available' });
                      }
                    });
                  if (!meters.length) {
                    throw uerr('parse', '/api/v0/users/feature_quota',
                      200, 'DeepSeek reports no consumer quota ' +
                      '(free chat may have none)');
                  }
                  send({ ok: true, site: 'DeepSeek',
                    source: 'chat.deepseek.com/api/v0/users/feature_quota',
                    meters: meters });
                }).catch(function(e) { failErr(e, 'fetch'); });
            } else if (is('gemini.google.com')) {
              stage('discovery');
              var wiz = window.WIZ_global_data || {};
              var at = wiz.SNlM0e || wiz.FdrFJe;
              if (!at) {
                throw uerr('discovery', 'batchexecute jSf9Qc', 0,
                  'Session token (SNlM0e) not found on page; ' +
                  'open Gemini chat first, then retry');
              }
              stage('fetch');
              attempt('POST batchexecute rpcids=jSf9Qc');
              var body = 'f.req=' + encodeURIComponent(
                JSON.stringify([[['jSf9Qc', '[]', null, 'generic']]])) +
                '&at=' + encodeURIComponent(at);
              fetch('/_/BardChatUi/data/batchexecute?rpcids=jSf9Qc&rt=c', {
                method: 'POST', credentials: 'include',
                headers: { 'Content-Type':
                  'application/x-www-form-urlencoded;charset=UTF-8' },
                body: body
              }).then(function(r) {
                attempt('batchexecute -> HTTP ' + r.status);
                if (!r.ok) {
                  throw uerr('fetch', 'batchexecute jSf9Qc', r.status,
                    'HTTP ' + r.status + ' from batchexecute');
                }
                return r.text();
              }).then(function(text) {
                stage('parse');
                var meters = [];
                text.split('\n').forEach(function(line) {
                  var parsed;
                  try { parsed = JSON.parse(line); }
                  catch (e) { return; }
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
                });
                var seen = {};
                meters = meters.filter(function(m) {
                  if (seen[m.label]) return false;
                  seen[m.label] = true; return true;
                });
                if (!meters.length) {
                  throw uerr('parse', 'batchexecute jSf9Qc', 200,
                    'No usage meters in batchexecute response (' +
                    text.length + ' bytes)');
                }
                send({ ok: true, site: 'Gemini',
                  source: 'gemini.google.com batchexecute jSf9Qc',
                  meters: meters });
              }).catch(function(e) { failErr(e, 'fetch'); });
            } else if (is('muse.ai')) {
              museUsage(stage, attempt, send, fail, uerr, isoMs);
            } else {
              fail('discovery', '', 0, 'Unsupported site: ' + host);
            }
          } catch (e) {
            failErr(e, 'discovery');
          }

          // ---- Muse: Next.js server-action discovery, layered ----
          // A cached action id from a previous success (invalidated on
          // failure), B id captured by observing the site's own
          // Next-Action requests, C ranked chunk scan. Candidates are
          // tried in order; every attempt is logged with HTTP status.
          function museUsage(stage, attempt, send, fail, uerr, isoMs) {
            var CACHE_KEY = 'shanevUsageAction';
            function cacheGet() {
              try {
                return JSON.parse(localStorage.getItem(CACHE_KEY) ||
                  'null');
              } catch (e) { return null; }
            }
            function cacheSet(id, fingerprint) {
              try {
                localStorage.setItem(CACHE_KEY, JSON.stringify({
                  id: id, fingerprint: fingerprint || '',
                  at: Date.now()
                }));
              } catch (e) {}
            }
            function cacheClear() {
              try { localStorage.removeItem(CACHE_KEY); } catch (e) {}
            }
            // Observe the site's own server actions: when Settings >
            // Usage fires fetchSubscriptionAction, remember its id.
            function installObserver() {
              if (window.__shanevUsageObserver) return;
              window.__shanevUsageObserver = true;
              var origFetch = window.fetch;
              window.fetch = function(input, init) {
                var p = origFetch.apply(this, arguments);
                try {
                  var headers = (init && init.headers) || {};
                  var actionId = null;
                  if (headers instanceof Headers) {
                    actionId = headers.get('Next-Action');
                  } else {
                    actionId = headers['Next-Action'] ||
                      headers['next-action'];
                  }
                  if (actionId && /^[0-9a-f]{40,}$/.test(actionId)) {
                    p.then(function(r) {
                      return r.clone().text();
                    }).then(function(t) {
                      if (/percentUsed|usageRowValueLabel/.test(t)) {
                        cacheSet(actionId, 'observed');
                        attempt('observed site Next-Action, cached');
                      }
                    }).catch(function() {});
                  }
                } catch (e) {}
                return p;
              };
            }
            installObserver();

            function parseFlight(text) {
              var pct = text.match(
                /"(?:percentUsed|percent_used|usedPercent|usagePercent)"\s*:\s*([0-9.]+)/);
              if (!pct) {
                pct = text.match(
                  /"(?:fractionUsed|usedFraction)"\s*:\s*([0-9.]+)/);
                if (pct) pct[1] = String(parseFloat(pct[1]) * 100);
              }
              if (!pct) return null;
              var reset = text.match(
                /"(?:resetsAt|resets_at|resetAt|reset_at)"\s*:\s*"?([0-9]{10,13}|[0-9]{4}-[0-9T:.-]+Z?)"?/);
              var tier = text.match(
                /"(?:tier|plan)"\s*:\s*\{[^}]*"name"\s*:\s*"([^"]+)"/) ||
                text.match(/"(?:tierName|planName|plan_name)"\s*:\s*"([^"]+)"/);
              var label = text.match(
                /"(?:usageRowValueLabel|usageLabel|tokensLeftLabel)"\s*:\s*"([^"]+)"/);
              return {
                plan: tier ? tier[1] : null,
                meters: [{
                  label: 'Weekly allowance',
                  usedPercent: parseFloat(pct[1]),
                  detail: label ? label[1] : null,
                  resetsAtMs: reset ? isoMs(
                    /^[0-9]+$/.test(reset[1])
                      ? parseInt(reset[1], 10) : reset[1]) : null
                }]
              };
            }

            function tryAction(id, sourceLabel) {
              var paths = [location.pathname || '/', '/'];
              paths = paths.filter(function(p, i) {
                return paths.indexOf(p) === i;
              });
              function tryPath(i) {
                if (i >= paths.length) {
                  return Promise.reject(uerr('action',
                    'POST ' + paths[0], 0,
                    'Action ' + sourceLabel + ' gave no usage'));
                }
                stage('action');
                attempt('POST ' + paths[i] + ' Next-Action (' +
                  sourceLabel + ')');
                return fetch(paths[i], {
                  method: 'POST', credentials: 'include',
                  headers: {
                    'Content-Type': 'text/plain;charset=UTF-8',
                    'Accept': 'text/x-component',
                    'Next-Action': id
                  },
                  body: '[]'
                }).then(function(r) {
                  attempt('action -> HTTP ' + r.status);
                  return r.text().then(function(text) {
                    stage('parse');
                    var parsed = parseFlight(text);
                    if (r.ok && parsed) return parsed;
                    if ((r.status === 404 || r.status === 405) &&
                        i + 1 < paths.length) {
                      return tryPath(i + 1);
                    }
                    throw uerr(r.ok ? 'parse' : 'action',
                      'POST ' + paths[i], r.status,
                      r.ok
                        ? 'Flight response had no percentUsed (' +
                          text.length + ' bytes)'
                        : 'HTTP ' + r.status + ' from server action');
                  });
                }, function(e) {
                  throw uerr('action', 'POST ' + paths[i], 0,
                    'Network error: ' + ((e && e.message) || e));
                });
              }
              return tryPath(0);
            }

            function chunkUrls(html) {
              var urls = [];
              function add(u) {
                if (u && urls.indexOf(u) < 0 && urls.length < 140) {
                  urls.push(u);
                }
              }
              try {
                performance.getEntriesByType('resource')
                  .forEach(function(e) {
                    if (/\/_next\/static\/.*\.js($|\?)/.test(e.name)) {
                      add(new URL(e.name).pathname);
                    }
                  });
              } catch (e) {}
              Array.prototype.forEach.call(
                document.scripts || [], function(s) {
                  if (s.src) {
                    try { add(new URL(s.src).pathname); } catch (e) {}
                  }
                });
              var re = /\/_next\/static\/(?:immutable\/)?chunks\/[^"'\s]+\.js/g;
              var m;
              while ((m = re.exec(html || ''))) add(m[0]);
              return urls;
            }

            function scanChunks(urls) {
              stage('discovery:chunk-scan');
              attempt('scanning ' + urls.length + ' chunks');
              var candidates = []; // {id, score}
              function addCandidate(id, score) {
                if (!/^[0-9a-f]{42}$/.test(id)) return;
                var found = null;
                candidates.forEach(function(c) {
                  if (c.id === id) found = c;
                });
                if (found) {
                  found.score = Math.max(found.score, score);
                } else {
                  candidates.push({ id: id, score: score });
                }
              }
              var idx = 0;
              function nextBatch() {
                if (idx >= urls.length) {
                  candidates.sort(function(a, b) {
                    return b.score - a.score;
                  });
                  attempt('chunk scan candidates: ' +
                    candidates.length);
                  return Promise.resolve(candidates.slice(0, 6));
                }
                var batch = urls.slice(idx, idx + 8);
                idx += 8;
                return Promise.all(batch.map(function(u) {
                  return fetch(u, { credentials: 'include' })
                    .then(function(r) { return r.ok ? r.text() : ''; })
                    .catch(function() { return ''; });
                })).then(function(texts) {
                  texts.forEach(function(t) {
                    if (!t) return;
                    // Exact: createServerReference("id", ..., "name")
                    var exact = t.match(
                      /createServerReference\(\s*"([0-9a-f]{42})"[^)]{0,300}?"fetchSubscriptionAction"/g);
                    (exact || []).forEach(function(hit) {
                      var idm = hit.match(/"([0-9a-f]{42})"/);
                      if (idm) addCandidate(idm[1], 100);
                    });
                    // Near the export name, ranked by distance.
                    var nameAt = t.indexOf('fetchSubscriptionAction');
                    while (nameAt >= 0) {
                      var win = t.slice(
                        Math.max(0, nameAt - 2000), nameAt + 2000);
                      var idRe = /[0-9a-f]{42}/g;
                      var im;
                      while ((im = idRe.exec(win))) {
                        var dist = Math.abs(
                          (Math.max(0, nameAt - 2000) + im.index) -
                          nameAt);
                        addCandidate(im[0],
                          Math.max(10, 90 - Math.floor(dist / 40)));
                      }
                      nameAt = t.indexOf(
                        'fetchSubscriptionAction', nameAt + 1);
                    }
                    // Chunk mentioning usage fields: ids inside are
                    // weaker candidates.
                    if (/percentUsed|usageRowValueLabel|subscription/i
                        .test(t)) {
                      var anyRe = /createServerReference\(\s*"([0-9a-f]{42})"/g;
                      var am;
                      while ((am = anyRe.exec(t))) {
                        addCandidate(am[1], 5);
                      }
                    }
                  });
                  // Stop early once an exact match is known.
                  var hasExact = candidates.some(function(c) {
                    return c.score >= 100;
                  });
                  return hasExact
                    ? Promise.resolve(candidates
                        .sort(function(a, b) { return b.score - a.score; })
                        .slice(0, 6))
                    : nextBatch();
                });
              }
              return nextBatch();
            }

            stage('discovery');
            var cached = cacheGet();
            var queue = [];
            if (cached && cached.id) {
              queue.push({ id: cached.id,
                label: 'cached/' + (cached.fingerprint || 'deploy') });
              attempt('cached action id present');
            }
            function runQueue(i) {
              if (i < queue.length) {
                return tryAction(queue[i].id, queue[i].label)
                  .then(function(parsed) {
                    cacheSet(queue[i].id, queue[i].label);
                    send({ ok: true, site: 'Muse',
                      plan: parsed.plan,
                      source: 'muse.ai fetchSubscriptionAction (' +
                        queue[i].label + ')',
                      meters: parsed.meters });
                  })
                  .catch(function(e) {
                    attempt(queue[i].label + ' failed: ' +
                      ((e && e.message) || e));
                    if (queue[i].label.indexOf('cached') === 0) {
                      cacheClear();
                      attempt('cache invalidated');
                    }
                    return runQueue(i + 1);
                  });
              }
              if (queue.scanned) {
                fail('discovery', 'fetchSubscriptionAction', 0,
                  'Could not discover the usage action. Open ' +
                  'Settings > General > Usage once so Shanev can ' +
                  'observe it, then Retry. Or use the official page.');
                return Promise.resolve();
              }
              queue.scanned = true;
              return fetch(location.pathname || '/',
                  { credentials: 'include' })
                .then(function(r) {
                  attempt('GET page html -> HTTP ' + r.status);
                  return r.ok ? r.text() : '';
                })
                .catch(function() { return ''; })
                .then(function(html) {
                  return scanChunks(chunkUrls(html));
                })
                .then(function(candidates) {
                  candidates.forEach(function(c) {
                    queue.push({ id: c.id,
                      label: 'chunk-scan score ' + c.score });
                  });
                  return runQueue(i);
                })
                .catch(function(e) {
                  fail('discovery', 'chunk scan', 0,
                    'Chunk scan failed: ' +
                    ((e && e.message) || e));
                });
            }
            runQueue(0);
          }
        })();
    """.trimIndent()
}

/**
 * Bridge receiving usage numbers only; never tokens or cookies.
 * Installed at WebView creation (a JavascriptInterface added after
 * page load may be invisible to the loaded document); listeners are
 * per-WebView so pooled surfaces never cross-deliver.
 */
class AiUsageBridge private constructor(
    private val view: WebView
) {
    @JavascriptInterface
    fun result(json: String?) {
        val listener = synchronized(listeners) { listeners[view] }
        listener?.invoke(
            json ?: """{"ok":false,"stage":"bridge","error":"Empty response"}"""
        )
    }

    companion object {
        const val BRIDGE_NAME = "ShanevUsage"
        private val listeners =
            Collections.synchronizedMap(
                WeakHashMap<WebView, (String) -> Unit>()
            )
        private val installed: MutableSet<WebView> =
            Collections.newSetFromMap(WeakHashMap<WebView, Boolean>())

        fun install(view: WebView) {
            synchronized(installed) {
                if (installed.add(view)) {
                    view.addJavascriptInterface(
                        AiUsageBridge(view), BRIDGE_NAME
                    )
                }
            }
        }

        fun setListener(view: WebView, listener: ((String) -> Unit)?) {
            synchronized(listeners) {
                if (listener == null) {
                    listeners.remove(view)
                } else {
                    listeners[view] = listener
                }
            }
        }
    }
}
