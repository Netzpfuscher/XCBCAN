#!/usr/bin/env python3
"""Generate the XCB CAN Studio launcher icon raster assets.

The adaptive icon foreground/background are hand-maintained vector XML in
app/src/main/res/drawable. This script generates the legacy WebP fallbacks and
a documentation preview using the same geometry and palette.
"""
from __future__ import annotations

from pathlib import Path

from PIL import Image, ImageDraw, ImageOps

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "app" / "src" / "main" / "res"
PREVIEW = ROOT / "docs" / "screenshots" / "app-icon.png"

# Palette shared with ic_launcher_background.xml and ic_launcher_foreground.xml.
BG_TOP = (6, 20, 29, 255)
BG_BOTTOM = (12, 58, 67, 255)
GLOW = (36, 166, 153, 255)
RING = (87, 230, 210, 198)
X_COLOR = (244, 251, 255, 255)
NODE = (87, 230, 210, 255)

# Geometry in the 108x108 adaptive-icon viewport.
CENTER = 54.0
RING_RADIUS = 27.0
X_START = 35.5
X_END = 72.5
X_STROKE = 8.5
RING_STROKE = 3.0
NODE_RADIUS = 4.8


def vertical_gradient(size: int) -> Image.Image:
    top = Image.new("RGBA", (size, size), BG_TOP)
    bottom = Image.new("RGBA", (size, size), BG_BOTTOM)
    mask = Image.linear_gradient("L").resize((size, size))
    return Image.composite(bottom, top, mask)


def background(size: int) -> Image.Image:
    base = vertical_gradient(size)
    glow = Image.new("RGBA", (size, size), GLOW)
    radial = ImageOps.invert(Image.radial_gradient("L")).resize((size, size))
    mask = radial.point(lambda v: int(v * 0.42))
    return Image.composite(glow, base, mask)


def draw_glyph(size: int) -> Image.Image:
    """Draw the ring + X + terminal nodes on a transparent layer."""
    scale = 4
    big = size * scale
    unit = big / 108.0
    layer = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    draw = ImageDraw.Draw(layer)

    cx = cy = CENTER * unit
    ring = RING_RADIUS * unit
    stroke = max(1, round(RING_STROKE * unit))
    draw.ellipse(
        (cx - ring, cy - ring, cx + ring, cy + ring),
        outline=RING,
        width=stroke,
    )

    x_stroke = max(1, round(X_STROKE * unit))
    points = [
        (X_START * unit, X_START * unit, X_END * unit, X_END * unit),
        (X_END * unit, X_START * unit, X_START * unit, X_END * unit),
    ]
    for x0, y0, x1, y1 in points:
        draw.line((x0, y0, x1, y1), fill=X_COLOR, width=x_stroke)

    node_r = NODE_RADIUS * unit
    for x, y in (
        (X_START, X_START),
        (X_END, X_START),
        (X_START, X_END),
        (X_END, X_END),
    ):
        px, py = x * unit, y * unit
        draw.ellipse((px - node_r, py - node_r, px + node_r, py + node_r), fill=NODE)

    return layer.resize((size, size), Image.LANCZOS)


def make_icon(size: int, round_icon: bool) -> Image.Image:
    icon = background(size).convert("RGBA")
    icon.alpha_composite(draw_glyph(size))
    mask = Image.new("L", (size, size), 0)
    draw = ImageDraw.Draw(mask)
    if round_icon:
        draw.ellipse((0, 0, size - 1, size - 1), fill=255)
    else:
        draw.rounded_rectangle((0, 0, size - 1, size - 1), radius=round(size * 0.215), fill=255)
    icon.putalpha(mask)
    return icon


def main() -> None:
    densities = {
        "mdpi": 48,
        "hdpi": 72,
        "xhdpi": 96,
        "xxhdpi": 144,
        "xxxhdpi": 192,
    }
    for name, size in densities.items():
        folder = RES / f"mipmap-{name}"
        folder.mkdir(parents=True, exist_ok=True)
        square = make_icon(size, round_icon=False)
        round_icon = make_icon(size, round_icon=True)
        square.save(folder / "ic_launcher.webp", "WEBP", lossless=True, method=6)
        round_icon.save(folder / "ic_launcher_round.webp", "WEBP", lossless=True, method=6)

    PREVIEW.parent.mkdir(parents=True, exist_ok=True)
    preview = make_icon(512, round_icon=False)
    preview.save(PREVIEW, "PNG")
    make_icon(512, round_icon=True).save(ROOT / "docs" / "screenshots" / "app-icon-round.png", "PNG")
    print(f"Wrote launcher icons and {PREVIEW}")


if __name__ == "__main__":
    main()
