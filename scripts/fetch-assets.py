#!/usr/bin/env python3
"""Fetch binary assets that are not committed to the repository.

Downloads:
  * gradle/wrapper/gradle-wrapper.jar (Gradle 8.14.3)
  * site/logo.png (app logo artwork) -> launcher mipmaps, adaptive
    foreground and assets/logo.png (binary, not committed as res)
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


LOGO_URL = (
    "https://raw.githubusercontent.com/xshanev/shanev-workspace/main/"
    "site/logo.png"
)


def ensure_pillow():
    try:
        from PIL import Image
        return Image
    except ImportError:
        import subprocess
        subprocess.check_call(
            [sys.executable, "-m", "pip", "install", "--quiet", "pillow"]
        )
        from PIL import Image
        return Image


def build_icons() -> None:
    """Generate launcher icons from the logo artwork in site/logo.png."""
    local_logo = ROOT / "site" / "logo.png"
    if local_logo.exists():
        data = local_logo.read_bytes()
    else:
        print("Downloading logo artwork")
        data = download(LOGO_URL)
    Image = ensure_pillow()
    logo = Image.open(io.BytesIO(data)).convert("RGB")
    side = min(logo.size)
    logo = logo.crop((
        (logo.width - side) // 2, (logo.height - side) // 2,
        (logo.width + side) // 2, (logo.height + side) // 2,
    ))

    res = ROOT / "app" / "src" / "main" / "res"
    # Legacy launcher icons (pre-adaptive, API < 26).
    for density, size in [
        ("mdpi", 48), ("hdpi", 72), ("xhdpi", 96),
        ("xxhdpi", 144), ("xxxhdpi", 192),
    ]:
        folder = res / f"mipmap-{density}"
        folder.mkdir(parents=True, exist_ok=True)
        icon = logo.resize((size, size), Image.LANCZOS)
        icon.save(folder / "ic_launcher.png", optimize=True)
        icon.save(folder / "ic_launcher_round.png", optimize=True)
    # Adaptive foreground: artwork scaled into the safe zone on black.
    canvas = Image.new("RGB", (432, 432), (5, 5, 7))
    inner = logo.resize((340, 340), Image.LANCZOS)
    canvas.paste(inner, (46, 46))
    drawable = res / "drawable-nodpi"
    drawable.mkdir(parents=True, exist_ok=True)
    canvas.save(drawable / "ic_launcher_foreground.png", optimize=True)
    # The generated PNG replaces the old vector foreground/background.
    for stale in ["ic_launcher_foreground.xml", "ic_launcher_background.xml"]:
        path = res / "drawable" / stale
        if path.exists():
            path.unlink()
    # In-app logo (About sheet).
    assets = ROOT / "app" / "src" / "main" / "assets"
    assets.mkdir(parents=True, exist_ok=True)
    logo.resize((256, 256), Image.LANCZOS).save(
        assets / "logo.png", optimize=True
    )
    print("Launcher icons generated from logo artwork.")


def main() -> int:
    build_icons()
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
            # Subset to Latin + symbols the UI uses (web content uses
            # system fonts, not these) and pin timestamps so font
            # entries are byte-identical between CI builds. That
            # halves font size and keeps delta updates small.
            from fontTools import subset as ft_subset
            ranges = [(0, 0x24F), (0x2000, 0x214F), (0x2190, 0x22FF),
                      (0x25A0, 0x27BF), (0xFE00, 0xFEFF)]
            unicodes = [c for a, b in ranges for c in range(a, b + 1)]
            options = ft_subset.Options(
                layout_features="*", name_IDs="*",
                notdef_outline=True, recalc_bounds=True)
            subsetter = ft_subset.Subsetter(options)
            subsetter.populate(unicodes=unicodes)
            subsetter.subset(font)
            font.recalcTimestamp = False
            if "head" in font:
                font["head"].created = 2082844800
                font["head"].modified = 2082844800
            font.save(target)
            print(f"  wrote {target.relative_to(ROOT)}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
