#!/usr/bin/env python3
"""Fetch binary assets that are not committed to the repository.

Downloads:
  * gradle/wrapper/gradle-wrapper.jar (Gradle 8.14.3)
  * Inter and Plus Jakarta Sans variable fonts from google/fonts,
    instanced to static weights in app/src/main/res/font/

Requires: fonttools (pip install fonttools). Run once after cloning,
and in CI before building.
"""

import io
import sys
import urllib.request
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent

WRAPPER_URL = (
    "https://github.com/gradle/gradle/raw/v8.14.3/"
    "gradle/wrapper/gradle-wrapper.jar"
)

FONTS = [
    (
        "inter",
        "https://github.com/google/fonts/raw/main/ofl/inter/"
        "Inter%5Bopsz%2Cwght%5D.ttf",
        {"opsz": 14},
    ),
    (
        "jakarta",
        "https://github.com/google/fonts/raw/main/ofl/plusjakartasans/"
        "PlusJakartaSans%5Bwght%5D.ttf",
        {},
    ),
]

WEIGHTS = {
    "regular": 400,
    "medium": 500,
    "semibold": 600,
    "bold": 700,
    "extrabold": 800,
}


def download(url: str) -> bytes:
    request = urllib.request.Request(url, headers={"User-Agent": "shanev-space"})
    with urllib.request.urlopen(request) as response:
        return response.read()


def main() -> int:
    wrapper = ROOT / "gradle" / "wrapper" / "gradle-wrapper.jar"
    if not wrapper.exists():
        print(f"Downloading {wrapper.relative_to(ROOT)}")
        wrapper.parent.mkdir(parents=True, exist_ok=True)
        wrapper.write_bytes(download(WRAPPER_URL))

    font_dir = ROOT / "app" / "src" / "main" / "res" / "font"
    font_dir.mkdir(parents=True, exist_ok=True)
    missing = [
        font_dir / f"{name}_{weight}.ttf"
        for name, _, _ in FONTS
        for weight in WEIGHTS
        if not (font_dir / f"{name}_{weight}.ttf").exists()
    ]
    if not missing:
        print("Fonts already present.")
        return 0

    try:
        from fontTools.ttLib import TTFont
        from fontTools.varLib.instancer import instantiateVariableFont
    except ImportError:
        print("fonttools is required: pip install fonttools", file=sys.stderr)
        return 1

    for name, url, extra_axes in FONTS:
        print(f"Downloading {name} variable font")
        data = download(url)
        for weight_name, weight in WEIGHTS.items():
            target = font_dir / f"{name}_{weight_name}.ttf"
            if target.exists():
                continue
            font = TTFont(io.BytesIO(data))
            axes = dict(extra_axes)
            axes["wght"] = weight
            instantiateVariableFont(font, axes, inplace=True)
            font.save(target)
            print(f"  wrote {target.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
