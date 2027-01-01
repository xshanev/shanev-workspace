# AI site special configuration — pending research

Status: MVP IMPLEMENTED 2026-12-30 (unreleased): per-website auto-allow toggles
(mic/camera/location/in-page notifications) in viewer More menu, Usage/limits
opens official page in preview panel for known AI hosts, optional default-OFF
auto-approve in-page prompts (known hosts, exact-match, dialog-only,
danger-word exclusion, toast per click). Badge (Option B) still pending
on-device verification.
User request: per-AI-site config in viewer More menu (three-dot) for claude.ai,
grok.com, muse.ai, chatgpt.com, etc. — auto-allow permission/question prompts,
and show remaining tokens/context. Checked one by one; unverified items marked.

## Honest headline

Exact remaining token count is NOT exposed by any consumer AI web UI checked.
Every major site now shows usage as a **percentage of an allowance** with a
reset time, on a Settings > Usage page. A Shanev badge can therefore show
"used X% · resets <time>" by reading that page in the account's own profile —
that is real data the site itself displays, not a guess. Perplexity is the
exception: remaining search count is an exact number.

## Per-site findings

| Site | Usage shown in web UI | Exact tokens/count? | Auto-allow prompts | Confidence |
|---|---|---|---|---|
| claude.ai | Settings > Usage (claude.ai/settings/usage): Current session (5-hour) % used + time left, Weekly limit % + reset. Paid plans; free may show less. | No. % only; Anthropic publishes no token/message number. | Mic (voice), notifications, file picker | High (multiple Dec 2026 sources) |
| chatgpt.com | Settings > Usage: 5-hour + weekly meters, % left + reset; shared ChatGPT/Codex allowance on Plus/Pro/Business; Instant text unlimited. | No. % only, explicitly "doesn't translate to a fixed number of messages". | Mic (voice), camera (video), notifications, file picker | High |
| grok.com | Settings > Usage: weekly pool % left + reset date (paid); free tier dynamic cap, only limit banner + sometimes retry time. | No for chat pool. A Chrome extension ("Grok Rate Limit Checker") claims remaining queries per request type from page-visible responses — UNVERIFIED, needs on-device check. | Mic (voice), notifications, file picker | Medium (paid % high; free/extension low) |
| muse.ai | Settings > General > Usage: weekly limit % used + reset date; separate "Additional tokens" balance (never expires). Paid totals published: Power 500M tokens/week, Maximum 3B/week; free total unpublished (~100M reported at launch, unverified now). | % only in UI. For paid plans, % x published total = estimate, must be labelled estimate. Additional-tokens balance may show exact number (unverified). | Mic, camera, notifications, file picker; approval cards are in-page UI, NOT auto-approvable safely | Medium-high |
| gemini.google.com | Settings > Usage limits (gemini.google.com/usage): 5-hour + weekly bars, % + reset; compute-based since May 2026. | No. % only. Context window sizes published per plan (32k/128k/1M) but not remaining. | Mic, camera (Live), location, notifications, file picker | High |
| perplexity.ai | Settings > Account: Pro Search usage. Page-visible feed perplexity.ai/rest/rate-limit/all returns remaining_pro, remaining_research, remaining_labs, remaining_agentic_research (documented by two open-source trackers). | YES exact remaining counts (no total in feed). | Mic, notifications, file picker | Medium-high (feed documented by trackers, verify on device) |

Sources (Dec 2026): claude.com usage docs + learn.larely.com, ccnavx.com;
notebookcheck.net, promptline.net, getprompting.com (ChatGPT);
binmage.com, limitdigest.com, whizi.io (Grok); metamuseai.site,
agent-signal.ai (Muse); goodroid.mediadoma.com, zarviz.com (Gemini);
resettoken.com, whizi.io (Perplexity).

## How a usage badge could work (legitimate, no token extraction)

Option A (safest, recommended): on demand from More menu "Usage", open the
site's own usage page (claude.ai/settings/usage, gemini.google.com/usage,
etc.) in the link-preview panel with the account profile. Zero scraping,
always correct, user reads the same numbers the site shows.

Option B (badge): background-load the usage page in a hidden WebView with the
same profile, scrape %/reset text from DOM with per-site selectors, cache with
timestamp, show in viewer header/More. Fragile: selectors break on redesign,
extra page load per check, some sites may challenge background loads.
Only build for sites verified on ricy's device with his accounts.

Option C (network intercept): read usage fields from responses the page itself
receives. Only Perplexity's rate-limit feed is documented; others UNVERIFIED.
Do not build on guessed endpoints. If explored, verify each endpoint in
DevTools Network on device first, read-only, no replaying with extracted auth.

Context remaining per conversation: not exposed anywhere. Only estimate from
visible message length vs published context window — label as rough estimate
or skip. Recommend skip in MVP.

## Auto-allow feasibility in current codebase

WebsiteViewer.kt today: onPermissionRequest (camera/mic/MIDI/protected media)
shows dialog, then runtime permission, then request.grant(); geolocation
prompt dialog with Allow once; JS alert/confirm/prompt dialogs; notification
shim forwards to Shanev notifications; file chooser opens system picker.

Per-site auto-allow toggle is straightforward:
- Store per-website (or per-account) flags: autoAllowMic, autoAllowCamera,
  autoAllowLocation, autoAllowNotifications.
- In onPermissionRequest: if site flag on AND Android runtime permission
  already granted to Shanev, grant immediately without dialog. If runtime
  permission missing, Android still requires the system prompt once — cannot
  be bypassed, and should not be.
- Geolocation: callback(origin, true, retain=true) when flag on.
- Notifications: already effectively auto via shim when notifications enabled.
- Clipboard: WebView has no clipboard permission prompt to auto-allow; page
  clipboard access depends on user gesture. Nothing to toggle.
- File picker: cannot auto-select files; system picker always required.
- In-page question/approval cards (e.g. Muse approval cards, ChatGPT
  confirmations): DOM automation to click approve is NOT recommended —
  fragile and bypasses a safety confirmation the user should see.

Security note: auto-allow must be opt-in per site, default off, and camera/mic
indicators remain Android's. Never grant silently for sites user didn't pick.

## Recommended MVP scope

1. More menu > "Site permissions" (only meaningful rows): toggles Auto-allow
   microphone / camera / location / notifications for this website, persisted
   per website. Applies in viewer; Browser tab later.
2. More menu > "Usage" for known AI hosts: opens official usage page in
   preview panel (Option A). Host map: claude.ai, chatgpt.com, grok.com,
   muse.ai, gemini.google.com, perplexity.ai.
3. Badge (Option B) only after on-device verification per site, starting with
   Perplexity exact count and Claude/ChatGPT/Gemini % if selectors stable.

## Open questions

- Per-website or per-account toggles? (Accounts on same site may differ.)
- Badge refresh: manual only, or on viewer open (extra load)?
- Muse additional-tokens exact balance visible in DOM? Verify on device.
- Grok free-tier remaining: verify extension claim on device or drop.
- Free-plan Claude usage page: does it show % bars? Verify with ricy account.

## Realtime usage panel (implemented, unverified on device)

In-page fetch from the account profile, tokens never leave the page,
bridge receives numbers only. Undocumented endpoints, fallback to the
official usage page on any failure.

| Site | Endpoint | Real data | Limit |
|---|---|---|---|
| Claude | GET /api/organizations → GET /api/organizations/{org}/usage | 5h/weekly/per-model % + reset, plan | Cloudflare; shape may change |
| ChatGPT | GET /api/auth/session (in-page) → GET /backend-api/wham/usage | 5h/weekly % + reset, plan, banked resets | Codex/plan windows, not per-model chat caps |
| Gemini | POST batchexecute rpcids=jSf9Qc with page SNlM0e | Current + weekly % + reset | Window length not stated by Google |
| Grok | POST /rest/rate-limits per requestKind | Remaining/total queries, window | No reset timestamp reported |
| Perplexity | GET /rest/rate-limit/all | Remaining Pro/Research/Labs/Agent counts | No totals, so no invented % |
| DeepSeek | GET /api/v0/users/feature_quota with in-page userToken | Per-model quota if server reports it | Consumer quota may be absent (free chat) |
| Muse | Next.js fetchSubscriptionAction: cached id (invalidated on failure) → observed site Next-Action → ranked chunk scan (exact createServerReference name match first) | Weekly % + reset, plan, tokens-left label | Action id changes per deploy; structured stage/endpoint/status error + attempts in panel and `[usage]` log; open Settings > General > Usage once to let the observer capture the id |
