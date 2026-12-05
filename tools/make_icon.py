#!/usr/bin/env python3
"""Generate the 手快 launcher icon (1024 master -> all mipmap buckets).

Design: an orange rounded-square tile, a white coupon ticket with side notches,
and a lightning bolt punched through the ticket. Legible at 48 px.
"""
from __future__ import annotations

import os
from PIL import Image, ImageDraw

HERE = os.path.dirname(os.path.abspath(__file__))
RES = os.path.join(HERE, "..", "app", "src", "main", "res")
S = 1024

ORANGE_TOP = (255, 138, 40)
ORANGE_BOTTOM = (222, 64, 15)
WHITE = (255, 255, 255)


def vertical_gradient(size: int, top: tuple[int, int, int], bottom: tuple[int, int, int]) -> Image.Image:
    img = Image.new("RGB", (1, size))
    px = img.load()
    for y in range(size):
        t = y / max(1, size - 1)
        px[0, y] = (
            round(top[0] + (bottom[0] - top[0]) * t),
            round(top[1] + (bottom[1] - top[1]) * t),
            round(top[2] + (bottom[2] - top[2]) * t),
        )
    return img.resize((size, size), Image.NEAREST)


def rounded_mask(size: int, radius: int) -> Image.Image:
    mask = Image.new("L", (size, size), 0)
    d = ImageDraw.Draw(mask)
    d.rounded_rectangle((0, 0, size - 1, size - 1), radius=radius, fill=255)
    return mask


def build_master() -> Image.Image:
    tile = vertical_gradient(S, ORANGE_TOP, ORANGE_BOTTOM).convert("RGBA")
    tile.putalpha(rounded_mask(S, radius=int(S * 0.23)))

    # Ticket body, kept inside the central ~70% so launcher masks don't clip it.
    ticket = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    td = ImageDraw.Draw(ticket)
    left, right = int(S * 0.26), int(S * 0.74)
    top, bottom = int(S * 0.17), int(S * 0.83)
    td.rounded_rectangle((left, top, right, bottom), radius=int(S * 0.055), fill=WHITE)

    # Side notches: punch back to transparent, then the tile shows through.
    notch_y = int(S * 0.5)
    notch_r = int(S * 0.055)
    for cx in (left, right):
        td.ellipse((cx - notch_r, notch_y - notch_r, cx + notch_r, notch_y + notch_r), fill=(0, 0, 0, 0))

    # Perforation line (light orange dashes) across the ticket.
    dash_w = int(S * 0.018)
    gap = int(S * 0.030)
    x = left + int(S * 0.045)
    line_y = notch_y
    while x < right - int(S * 0.045):
        td.rounded_rectangle(
            (x, line_y - dash_w // 2, x + gap, line_y + dash_w // 2),
            radius=dash_w // 2,
            fill=(255, 196, 150, 255),
        )
        x += gap + int(S * 0.022)

    # Lightning bolt, centered a little above the perforation.
    bolt = [
        (0.545, 0.245), (0.400, 0.520), (0.487, 0.520),
        (0.452, 0.755), (0.612, 0.455), (0.520, 0.455),
    ]
    poly = [(int(px * S), int(py * S)) for px, py in bolt]
    td.polygon(poly, fill=ORANGE_BOTTOM + (255,))

    out = Image.alpha_composite(tile, ticket)
    return out


def main() -> None:
    master = build_master()
    buckets = {
        "mipmap-mdpi": 48,
        "mipmap-hdpi": 72,
        "mipmap-xhdpi": 96,
        "mipmap-xxhdpi": 144,
        "mipmap-xxxhdpi": 192,
    }
    for folder, size in buckets.items():
        target = os.path.join(RES, folder)
        os.makedirs(target, exist_ok=True)
        master.resize((size, size), Image.LANCZOS).save(os.path.join(target, "ic_launcher.png"))
        print(f"{folder}: {size}x{size}")

    # Verification strip for visual inspection (also committed as docs/icon-preview.png).
    strip = Image.new("RGBA", (1024, 260), (255, 255, 255, 255))
    x = 16
    for size in (192, 144, 96, 72, 48):
        icon = master.resize((size, size), Image.LANCZOS)
        strip.alpha_composite(icon, (x, 16))
        x += size + 24
    docs = os.path.join(HERE, "..", "docs")
    os.makedirs(docs, exist_ok=True)
    strip.save(os.path.join(docs, "icon-preview.png"))
    master.save(os.path.join(docs, "icon-master.png"))
    print("wrote docs/icon-preview.png")


if __name__ == "__main__":
    main()
