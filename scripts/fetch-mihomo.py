#!/usr/bin/env python3
"""Fetch the Mihomo core binary for bundling into the APK.

Downloads the latest MetaCubeX/mihomo Android arm64 release asset,
gunzips it, and places it at
app/src/main/jniLibs/arm64-v8a/libmihomo.so so Gradle packages it as a
native library. With useLegacyPackaging + extractNativeLibs, Android
extracts it to nativeLibraryDir at install time — the one app-owned
directory SELinux allows executing from on targetSdk 36 (executing a
downloaded binary from filesDir is blocked by W^X: error=13).

The binary is gitignored and fetched in CI before the Gradle build.
Only arm64-v8a is bundled (ABI splits in app/build.gradle.kts), so
32-bit devices are not supported.
"""

import gzip
import json
import os
import shutil
import sys
import urllib.request

API_URL = "https://api.github.com/repos/MetaCubeX/mihomo/releases/latest"
ASSET_PREFIX = "mihomo-android-arm64-v8"
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
DEST = os.path.join(
    ROOT, "app", "src", "main", "jniLibs", "arm64-v8a", "libmihomo.so"
)


def fetch_json(url):
    request = urllib.request.Request(
        url,
        headers={
            "Accept": "application/vnd.github+json",
            "User-Agent": "shanev-space-fetch-mihomo",
        },
    )
    token = os.environ.get("GITHUB_TOKEN") or os.environ.get("GH_TOKEN")
    if token:
        request.add_header("Authorization", "Bearer " + token)
    with urllib.request.urlopen(request, timeout=60) as response:
        return json.load(response)


def main():
    release = fetch_json(API_URL)
    tag = release.get("tag_name", "?")
    asset = None
    for candidate in release.get("assets", []):
        name = candidate.get("name", "")
        if name.startswith(ASSET_PREFIX) and name.endswith(".gz"):
            asset = candidate
            break
    if asset is None:
        print(f"No {ASSET_PREFIX}*.gz asset in mihomo {tag}", file=sys.stderr)
        return 1

    url = asset["browser_download_url"]
    print(f"Downloading {asset['name']} (mihomo {tag})")
    request = urllib.request.Request(
        url, headers={"User-Agent": "shanev-space-fetch-mihomo"}
    )
    os.makedirs(os.path.dirname(DEST), exist_ok=True)
    tmp = DEST + ".tmp"
    with urllib.request.urlopen(request, timeout=300) as response:
        with gzip.GzipFile(fileobj=response) as gz, open(tmp, "wb") as out:
            shutil.copyfileobj(gz, out, length=1024 * 1024)

    size = os.path.getsize(tmp)
    if size < 1024 * 1024:
        os.remove(tmp)
        print(f"Extracted core suspiciously small: {size} bytes", file=sys.stderr)
        return 1
    os.replace(tmp, DEST)
    os.chmod(DEST, 0o755)
    print(f"Wrote {DEST} ({size / 1048576:.1f} MB, mihomo {tag})")
    return 0


if __name__ == "__main__":
    sys.exit(main())
