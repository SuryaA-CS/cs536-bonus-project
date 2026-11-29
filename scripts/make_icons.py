# /// script
# requires-python = ">=3.10"
# dependencies = ["pillow"]
# ///
"""Generate the launcher icon of every app from assets/app_icon_source.png.

Writes, into each app module's src/main/res:
  mipmap-anydpi-v26/ic_launcher.xml   adaptive icon: white background + the glasses
  mipmap-<density>/ic_launcher_foreground.png  (108 dp, glasses inside the 66 dp safe zone)
  mipmap-<density>/ic_launcher.png    classic icon for launchers without adaptive icons
Run from bonus_project/:  uv run scripts/make_icons.py
"""
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
SOURCE = ROOT / "assets" / "app_icon_source.png"
MODULES = ["smartglass-stream/phone", "smartglass-stream/glass", "ai-application/phone",
           "ai-application/glass", "partC/evaluation-app/app"]
DENSITIES = {"mdpi": 1.0, "hdpi": 1.5, "xhdpi": 2.0, "xxhdpi": 3.0, "xxxhdpi": 4.0}

ADAPTIVE_XML = """<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@android:color/white" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
</adaptive-icon>
"""


def glasses() -> Image.Image:
    """The drawing cropped to its non-white pixels."""
    im = Image.open(SOURCE).convert("RGB")
    diff = ImageChops.difference(im, Image.new("RGB", im.size, "white")).convert("L")
    bbox = diff.point(lambda v: 255 if v > 12 else 0).getbbox()
    return im.crop(bbox)


def place(art: Image.Image, size: int, fit: float) -> Image.Image:
    """art centred on a white square of `size`, its diagonal `fit` x the square's side."""
    w, h = art.size
    scale = fit * size / (w * w + h * h) ** 0.5
    art = art.resize((max(1, round(w * scale)), max(1, round(h * scale))), Image.LANCZOS)
    canvas = Image.new("RGB", (size, size), "white")
    canvas.paste(art, ((size - art.width) // 2, (size - art.height) // 2))
    return canvas


def main():
    art = glasses()
    for module in MODULES:
        res = ROOT / module / "src" / "main" / "res"
        (res / "mipmap-anydpi-v26").mkdir(parents=True, exist_ok=True)
        (res / "mipmap-anydpi-v26" / "ic_launcher.xml").write_text(ADAPTIVE_XML)
        for name, k in DENSITIES.items():
            d = res / f"mipmap-{name}"
            d.mkdir(parents=True, exist_ok=True)
            # Adaptive foreground: 108 dp; the glasses' diagonal fits the 66 dp safe circle (with margin).
            place(art, round(108 * k), 62 / 108).save(d / "ic_launcher_foreground.png", optimize=True)
            # Classic icon: 48 dp white rounded square.
            size = round(48 * k)
            icon = place(art, size, 0.92).convert("RGBA")
            mask = Image.new("L", (size, size), 0)
            ImageDraw.Draw(mask).rounded_rectangle((0, 0, size - 1, size - 1), radius=size // 5, fill=255)
            icon.putalpha(mask)
            icon.save(d / "ic_launcher.png", optimize=True)
        print("icons written:", res.relative_to(ROOT))


if __name__ == "__main__":
    main()
