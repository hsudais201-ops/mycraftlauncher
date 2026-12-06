#!/usr/bin/env python3
"""Draws the two icons of the built-in features (96x96 PNG, the launcher's colours). Run once; the PNGs are committed
under store/sources/<id>/icon.png and are the source of truth after that."""
import sys
from PIL import Image, ImageDraw

BG = (26, 36, 29, 255)      # card colour of the launcher
ACCENT = (167, 240, 112, 255)
MUTED = (154, 168, 159, 255)
SS = 4                       # draw 4x bigger, then shrink for smooth edges
N = 96 * SS

def base():
    im = Image.new("RGBA", (N, N), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    d.rounded_rectangle((0, 0, N - 1, N - 1), radius=22 * SS, fill=BG)
    d.rounded_rectangle((3 * SS, 3 * SS, N - 1 - 3 * SS, N - 1 - 3 * SS), radius=19 * SS, outline=(42, 56, 46, 255), width=2 * SS)
    return im, d

def server_stats(path):
    im, d = base()
    # signal bars of growing height, the last one in the accent colour
    x0, bottom, w, gap = 22 * SS, 70 * SS, 10 * SS, 5 * SS
    for i, h in enumerate((14, 26, 38, 50)):
        x = x0 + i * (w + gap)
        d.rounded_rectangle((x, bottom - h * SS, x + w, bottom), radius=3 * SS, fill=ACCENT if i == 3 else MUTED)
    im.resize((96, 96), Image.LANCZOS).save(path, optimize=True)

def social_hub(path):
    im, d = base()
    def person(cx, cy, r, color):
        d.ellipse((cx - r, cy - 2 * r - 2 * SS, cx + r, cy - 2 * SS), fill=color)           # head
        d.pieslice((cx - int(1.7 * r), cy, cx + int(1.7 * r), cy + int(3.4 * r)), 180, 360, fill=color)  # shoulders
    person(40 * SS, 44 * SS, 9 * SS, MUTED)
    person(58 * SS, 50 * SS, 11 * SS, ACCENT)
    im.resize((96, 96), Image.LANCZOS).save(path, optimize=True)

if __name__ == "__main__":
    root = sys.argv[1]
    server_stats(root + "/server-stats/icon.png")
    social_hub(root + "/social-hub/icon.png")
