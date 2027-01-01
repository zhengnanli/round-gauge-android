#!/usr/bin/env python3
"""Draw the markers of the map from the Maki icons in tools/blips (needs rsvg-convert, Pillow).

Writes shared/src/commonMain/composeResources/files/blips/*.png. tools/make_blips.py of the gauge draws the same signs for its screen.
"""
import io
import subprocess
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parent.parent
# In the order of TileEncoder.kt and of the gauge: the later ones are more important. The home is not in the tiles.
BLIPS = [("parking", "parking", "5B6EA8"), ("school", "school", "8E6BD8"), ("shop", "shop", "C060D0"), ("sight", "attraction", "E0559A"),
         ("bar", "bar", "B0489E"), ("cafe", "cafe", "B9774A"), ("food", "restaurant", "F2703C"), ("lodging", "lodging", "5F7BEA"),
         ("car", "car-repair", "7A8394"), ("grocery", "grocery", "3FA66B"), ("pharmacy", "pharmacy", "20A79B"),
         ("fire", "fire-station", "D9453A"), ("fuel", "fuel", "F09A20"), ("charge", "charging-station", "12A5B8"),
         ("tesla", "T", "E0203C"), ("police", "police", "2F6BFF"),
         ("hospital", "hospital", "F03A52"), ("bank", "$", "1FB866"), ("home", "home", "FF3FA4")]
SIZE = 96  # pixels


def sign(icon, size):
    """The sign as alpha values, size x size."""
    if len(icon) == 1:  # a letter; the bank of Maki is a bank note, hard to read when small
        big = Image.new("L", (size * 8, size * 8))
        font = ImageFont.truetype(str(ROOT / "tools/fonts/LilitaOne-Regular.ttf"), size * 8)
        ImageDraw.Draw(big).text((size * 4, size * 4), icon, 255, font, "mm")
        return big.resize((size, size), Image.LANCZOS)
    png = subprocess.run(["rsvg-convert", "-w", str(size), "-h", str(size), str(ROOT / f"tools/blips/{icon}.svg")], check=True, capture_output=True).stdout
    return Image.open(io.BytesIO(png)).convert("RGBA").getchannel("A")


def marker(icon, color):
    s = 4 * SIZE
    big = Image.new("RGBA", (s, s))
    d = ImageDraw.Draw(big)
    d.ellipse((4, 4, s - 5, s - 5), "#12052A")
    d.ellipse((s * 0.07, s * 0.07, s * 0.93, s * 0.93), "#" + color)
    out = big.resize((SIZE, SIZE), Image.LANCZOS)
    glyph = SIZE * 5 // 8
    at = (SIZE - glyph) // 2
    out.paste((255, 255, 255, 255), (at, at), sign(icon, glyph))
    return out


folder = ROOT / "shared/src/commonMain/composeResources/files/blips"
folder.mkdir(parents=True, exist_ok=True)
for name, icon, color in BLIPS:
    marker(icon, color).save(folder / f"{name}.png", optimize=True)
