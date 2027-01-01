# Repository rename analysis: shanev-workspace -> Shanev-Space

Status: prepared locally, NOT renamed. Rename is a manual GitHub
Settings action by the owner.

## Name recommendation

**Shanev-Space** over ShanevSpace.

- GitHub repo names are case-insensitive for URLs; the display
  case is preserved. Both spellings resolve to the same repo.
- The hyphen keeps the two brand words tokenised for search and
  matches the APK asset naming (`shanev-space-vX.Y.Z.apk`).
- ShanevSpace matches the landing domain (shanevspace.pages.dev),
  but reads as one invented word in URLs and clone commands.
- Either is safe technically; this is a branding choice only.

## Impact on installed apps (the critical part)

GitHub redirects renamed repositories: web URLs, git remotes, the
REST API, and release asset download URLs under the old name keep
working and 301 to the new name. Consequences per surface:

- **In-app updates (installed versions)**: UpdateChecker calls
  `api.github.com/repos/xshanev/shanev-workspace/releases/latest`.
  The API answers with a redirect to the new name;
  HttpURLConnection follows GET redirects, and the asset
  `browser_download_url` values in the response already carry the
  new name. Old versions keep updating.
- **Delta updates**: asset names do not contain the repo name, so
  delta matching is unaffected.
- **New builds**: UpdateChecker now tries `xshanev/Shanev-Space`
  first and falls back to `xshanev/shanev-workspace`
  (`REPO_CANDIDATES`). Before the rename the first candidate 404s
  and the fallback answers; after the rename the first answers
  directly. Safe in both orders: ship this build first, rename
  whenever.
- **Hard rule**: never create a new repository named
  `shanev-workspace` after renaming. That kills the redirect and
  strands every installed version on a dead update URL.

## Places that still say shanev-workspace

All keep working through the redirect, but update them in the
same batch as the rename for cleanliness:

| Place | What |
| --- | --- |
| `util/UpdateChecker.kt` | fallback candidate (keep forever) |
| `util/ErrorReporter.kt` | GitHub issue URL |
| `ui/AppRoot.kt` | DownloadManager retry APK URL |
| `ui/screens/SettingsScreen.kt` | source-code link + label |
| `util/UpdateLogic.kt` | releases URL text |
| `site/index.html` | download/GitHub links, JSON-LD, download-count API |
| `README.md` / `README.id.md` | badges and links |
| `scripts/fetch-assets.py` | raw.githubusercontent logo URL (CI) |
| `tools/update-landing.py` | releases API URL |
| GitHub repo About | description/website stay, topics stay |

CI note: `scripts/fetch-assets.py` fetches the logo from
raw.githubusercontent under the old name; raw URLs also redirect
after a rename, but update the script in the rename batch so CI
does not depend on the redirect.

## Rename checklist (owner, ~2 minutes)

1. Ship a release containing `REPO_CANDIDATES` first.
2. GitHub repo Settings -> Repository name -> `Shanev-Space`.
3. Update the table above in one commit; redeploy landing.
4. Verify: old release URL redirects, in-app update check on an
   old build still finds the latest release, landing download
   count still loads, CI build green (fetch-assets).
5. Do not reuse the old name for any new repository.
