"""Draw the OpenAir icons for every platform from design/mark.py. Needs Pillow.

    python3 design/make_icons.py

macOS .icns, Windows .ico, Linux PNGs and SVG.
"""

import math
from pathlib import Path

from PIL import Image, ImageDraw

from mark import mark, svg

ROOT = Path(__file__).resolve().parents[1]
BIG = dict(cx=240, cy=272, R=112, r=66, b=47, s=112, lx=328, ly=184)
SMALL = dict(cx=228, cy=284, R=138, r=78, b=58, s=138, lx=338, ly=174)
G = (1, 153, 97, 255)
W = (255, 255, 255, 255)
SS = 8


def shapes(cx, cy, R, r, b, s, lx, ly):
    """The ring and the leaf as polygons on the 512 box (same numbers as mark())."""

    def arc(x, y, rad, a0, a1, n=240):
        return [
            (x + rad * math.cos(a0 + (a1 - a0) * i / n), y + rad * math.sin(a0 + (a1 - a0) * i / n)) for i in range(n + 1)
        ]

    d = -math.pi / 4
    outer, inner = math.asin(b / R), math.asin(b / r)
    ring = arc(cx, cy, R, d + outer, d - outer + 2 * math.pi) + arc(cx, cy, r, d - inner + 2 * math.pi, d + inner)
    h = s / 2
    leaf = arc(lx + h, ly + h, s, math.pi, 1.5 * math.pi) + arc(lx - h, ly - h, s, 0, 0.5 * math.pi)
    return ring, leaf


def draw(px, tile=True, small=None, inset=0.0, radius=160.5 / 512, scale=1.0, fg=W, bg=None):
    """One square icon. inset: empty margin as a share of the side; scale: symbol size against the tile."""
    small = px <= 40 if small is None else small
    n = px * SS
    im = Image.new("RGBA", (n, n), bg or (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    m = n * inset
    side = n - 2 * m
    if tile:
        d.rounded_rectangle((m, m, n - m - 1, n - m - 1), radius=side * radius, fill=G)
    k = side / 512 * scale
    off = n / 2 - 256 * k
    for poly in shapes(**(SMALL if small else BIG)):
        d.polygon([(off + x * k, off + y * k) for x, y in poly], fill=fg)
    return im.resize((px, px), Image.LANCZOS)


def save(im, path):
    path = ROOT / path
    path.parent.mkdir(parents=True, exist_ok=True)
    im.save(path)


def main():
    # macOS: the symbol on the system's own icon shape (100/1024 margin, 22.5% corners).
    mac = draw(1024, inset=100 / 1024, radius=0.225, small=False)
    sizes = [draw(p, inset=100 / 1024, radius=0.225) for p in (16, 32, 64, 128, 256, 512)]
    mac.save(ROOT / "app/Resources/AppIcon.icns", append_images=sizes)
    # Windows
    ico = {p: draw(p) for p in (16, 20, 24, 32, 40, 48, 64, 128, 256)}
    out = ROOT / "clients/windows/assets/openair.ico"
    out.parent.mkdir(parents=True, exist_ok=True)
    ico[256].save(out, sizes=[(p, p) for p in ico], append_images=[ico[p] for p in ico if p != 256])
    # Linux and the desktop window
    for p in (16, 24, 32, 48, 64, 128, 256, 512):
        save(draw(p), f"clients/linux/assets/icons/{p}x{p}/openair.png")
    (ROOT / "clients/linux/assets/openair.svg").write_text(svg(mark(**BIG), 512) + "\n")
    # The store picture. The Android app's own icons are in its repository.
    save(draw(512, tile=False, bg=G, small=False), "design/brand/openair-android-512.png")
    save(draw(1024, small=False), "design/brand/openair-icon-1024.png")


if __name__ == "__main__":
    main()
