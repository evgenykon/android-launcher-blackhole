"""Preview-рендер главного экрана: та же математика, что в BlackHoleView.kt.

Только для документации/визуальной проверки (частицы, сжатие диска,
яркостные бакеты, горизонт, фотонное кольцо). В APK не входит.
Нужен лишь Pillow: python tools/preview.py
"""
import math
import random

from PIL import Image, ImageDraw, ImageFont

W, H = 1080, 2340
R = min(W, H) * 0.105
INNER, OUTER = 1.45, 3.85
SQUASH = 0.245
ROLL = 0.0
CX, CY = W / 2, H * 0.5

random.seed(20260101)
N = 620
parts = []
for i in range(N):
    u = random.random()
    radius = INNER + (OUTER - INNER) * (u ** 1.35)
    angle = random.random() * math.tau
    speed = 2.1 / (radius ** 1.5)
    thick = (random.random() - 0.5) * 0.09
    trail = 0.18 + random.random() * 0.22
    bucket = max(0, min(3, 3 - int(u * 3.4)))
    parts.append((radius, angle, speed, thick, trail, bucket))

COLORS = [(0x8A, 0x46, 0x12, 150), (0xC4, 0x77, 0x22, 195),
          (0xF0, 0xAD, 0x4A, 230), (0xFF, 0xF6, 0xE0, 255)]
WIDTHS = [2, 3, 4, 5]


def ramp(value, stops):
    """Линейная интерполяция по таблице (x, y)."""
    for i in range(len(stops) - 1):
        x0, y0 = stops[i]
        x1, y1 = stops[i + 1]
        if x0 <= value <= x1:
            t = (value - x0) / (x1 - x0) if x1 > x0 else 0
            return y0 + (y1 - y0) * t
    return stops[-1][1]


def radial_layer(size_px, color, stops, preview=192):
    """Круглый радиальный градиент: считаем в низком разрешении и растягиваем."""
    small = Image.new("L", (preview, preview), 0)
    px = small.load()
    half = preview / 2
    for y in range(preview):
        for x in range(preview):
            d = math.hypot(x + 0.5 - half, y + 0.5 - half) / half
            if d <= 1:
                px[x, y] = int(max(0, min(255, ramp(d, stops))))
    alpha = small.resize((size_px, size_px), Image.BICUBIC)
    layer = Image.new("RGBA", (size_px, size_px), color + (0,))
    layer.putalpha(alpha)
    return layer


# ---------------------------------------------------------------- основа
base = Image.new("RGB", (W, H), (5, 5, 6)).convert("RGBA")

# свечение вокруг горизонта (halloShader в Kotlin)
glow_d = int(R * 5.4 * 2)
glow = radial_layer(
    glow_d,
    (0xFF, 0xC4, 0x6B),
    [(0.0, 0), (0.18, 48), (0.32, 26), (0.6, 8), (1.0, 0)],
)
base.alpha_composite(glow, (int(CX - glow_d / 2), int(CY - glow_d / 2)))

# ---------------------------------------------------------------- диск
outer_px = OUTER * R
disk_d = int(outer_px * 2) + 2
ann_alpha = radial_layer(
    disk_d,
    (0xFF, 0xF2, 0xD2),
    [(0.0, 0), (0.30, 0), (0.335, 120), (0.37, 200), (0.45, 190),
     (0.60, 120), (0.80, 45), (1.0, 0)],
)
# перекрашиваем кольцо: у внутреннего края бело-золотой, снаружи тёмно-янтарный
grad = Image.new("RGBA", (disk_d, disk_d), (0, 0, 0, 0))
gpx = grad.load()
a = ann_alpha.split()[3]
apx = a.load()
for y in range(disk_d):
    dy = y - disk_d / 2
    for x in range(disk_d):
        alpha = apx[x, y]
        if not alpha:
            continue
        t = max(0.0, min(1.0, (math.hypot(x - disk_d / 2, dy) / outer_px - 0.33) / 0.67))
        gpx[x, y] = (
            int(0xFF - (0xFF - 0x8A) * t),
            int(0xF2 - (0xF2 - 0x46) * t),
            int(0xD2 - (0xD2 - 0x12) * t),
            alpha,
        )
disk = grad.resize((disk_d, max(1, int(disk_d * SQUASH))), Image.LANCZOS)
base.alpha_composite(disk, (int(CX - disk_d / 2), int(CY - disk_d * SQUASH / 2)))


def draw_half(img, front):
    layer = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(layer)
    for radius, angle, speed, thick, trail, bucket in parts:
        if (math.sin(angle) > 0) != front:
            continue
        rp = radius * R
        a0 = angle - speed * trail
        coords = {}
        for is_head, ang in ((True, angle), (False, a0)):
            x = math.cos(ang) * rp
            y = math.sin(ang) * rp
            X = CX + x * math.cos(ROLL) - y * math.sin(ROLL)
            Y = CY + (x * math.sin(ROLL) + y * math.cos(ROLL)) * SQUASH + thick * R
            coords[is_head] = (X, Y)
        d.line([coords[False], coords[True]], fill=COLORS[bucket], width=WIDTHS[bucket])
    return Image.alpha_composite(img, layer)


img = draw_half(base, front=False)

d = ImageDraw.Draw(img)
# горизонт событий
d.ellipse([CX - R, CY - R, CX + R, CY + R], fill=(0, 0, 0, 255))
# фотонное кольцо
d.ellipse([CX - R, CY - R, CX + R, CY + R], outline=(0xFF, 0xC9, 0x7A, 26), width=16)
d.ellipse([CX - R, CY - R, CX + R, CY + R], outline=(0xFF, 0xE9, 0xC4, 200), width=3)

img = draw_half(img, front=True)

# ---------------------------------------------------------------- часы и дата
font = ImageFont.truetype("C:/Windows/Fonts/segoeuil.ttf", 150)
small = ImageFont.truetype("C:/Windows/Fonts/arial.ttf", 30)
d = ImageDraw.Draw(img)
d.text((72, 150), "08:15", font=font, fill=(0xF3, 0xEF, 0xE6, 255))
d.text((76, 320), "СУББОТА, 5 ДЕКАБРЯ", font=small, fill=(0xE3, 0xB8, 0x5A, 255))
d.text((330, H - 120), "СВАЙП ВВЕРХ · ПРИЛОЖЕНИЯ", font=small, fill=(0x8C, 0x87, 0x78, 255))

img.convert("RGB").save("docs/preview-home.png", optimize=True)
print("saved docs/preview-home.png", img.size)
