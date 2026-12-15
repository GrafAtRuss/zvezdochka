"""Raster store and launcher art. Run once; images are committed."""
import math
from pathlib import Path
from PIL import Image, ImageDraw, ImageFont

ROOT = Path(__file__).resolve().parents[1]
CREAM = (246, 239, 228)
CORAL = (196, 85, 42)
INK = (36, 23, 15)
GOLD = (212, 160, 23)
NAVY = (14, 26, 43)
FONT = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 64)
FONT_SM = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 28)
SERIF = ImageFont.truetype("/usr/share/fonts/truetype/liberation/LiberationSerif-Bold.ttf", 92)


def star(draw, cx, cy, r_out, r_in, fill, points=8):
    pts = []
    for i in range(points * 2):
        ang = -math.pi / 2 + i * math.pi / points
        r = r_out if i % 2 == 0 else r_in
        pts.append((cx + r * math.cos(ang), cy + r * math.sin(ang)))
    draw.polygon(pts, fill=fill)


def icon(size, rounded=True):
    im = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    pad = int(size * 0.06)
    box = [pad, pad, size - pad, size - pad]
    if rounded:
        d.rounded_rectangle(box, radius=int(size * 0.22), fill=CREAM)
    else:
        d.rectangle(box, fill=CREAM)
    star(d, size / 2, size / 2, size * 0.34, size * 0.14, CORAL)
    return im


def save_icon():
    base = ROOT / "app/src/main/res"
    for folder, px in {
        "mipmap-mdpi": 48,
        "mipmap-hdpi": 72,
        "mipmap-xhdpi": 96,
        "mipmap-xxhdpi": 144,
        "mipmap-xxxhdpi": 192,
    }.items():
        dest = base / folder
        dest.mkdir(parents=True, exist_ok=True)
        icon(px).save(dest / "ic_launcher.png")
    store = ROOT / "store"
    store.mkdir(exist_ok=True)
    icon(512).save(store / "icon-512.png")


def card():
    w, h = 770, 436
    im = Image.new("RGB", (w, h), CREAM)
    d = ImageDraw.Draw(im)
    star(d, 150, 218, 92, 38, CORAL)
    d.text((280, 150), "Звёздочка", font=SERIF, fill=INK)
    d.text((284, 270), "Видео строго по возрасту", font=FONT_SM, fill=CORAL)
    im.save(ROOT / "store/card-770x436.png", optimize=True)


def background():
    w, h = 3840, 2160
    im = Image.new("RGB", (w, h), NAVY)
    d = ImageDraw.Draw(im)
    for i, col in enumerate((NAVY, (18, 36, 58), (28, 48, 72))):
        d.ellipse([400 + i * 80, 200 + i * 40, 3400 - i * 80, 1960 - i * 40], outline=col)
    star(d, 1920, 980, 520, 210, GOLD)
    star(d, 1920, 980, 180, 70, CREAM)
    im.save(ROOT / "store/bg-3840x2160.jpg", quality=85, optimize=True)


def banner():
    w, h = 320, 180
    im = Image.new("RGB", (w, h), CREAM)
    d = ImageDraw.Draw(im)
    star(d, 78, 90, 52, 21, CORAL)
    small = ImageFont.truetype("/usr/share/fonts/truetype/liberation/LiberationSerif-Bold.ttf", 36)
    d.text((150, 68), "Звёздочка", font=small, fill=INK)
    dest = ROOT / "app/src/main/res/drawable"
    dest.mkdir(parents=True, exist_ok=True)
    im.save(dest / "tv_banner.png")


if __name__ == "__main__":
    save_icon()
    card()
    background()
    banner()
    print("ok")
