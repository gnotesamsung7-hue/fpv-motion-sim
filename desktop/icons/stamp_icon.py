"""Adds the version and build number to the icon (where Mark's sketch had "ver.G") and writes
gabriel.png, icon-{16..256}.png and gabriel.ico. Needs only Pillow, so GitHub Actions runs it on every build.
Run: python stamp_icon.py [VERSION] [BUILD]   (defaults: version from app/build.gradle.kts, build "dev")"""
import os, re, sys
from PIL import Image, ImageDraw, ImageFilter, ImageFont
HERE = os.path.dirname(os.path.abspath(__file__))
version = sys.argv[1] if len(sys.argv) > 1 else re.search(r'versionName = "([^"]+)"',
    open(os.path.join(HERE, "..", "..", "app", "build.gradle.kts")).read()).group(1)
build = sys.argv[2] if len(sys.argv) > 2 else "dev"
base = Image.open(os.path.join(HERE, "gabriel_base.png")).convert("RGBA")
plain = Image.open(os.path.join(HERE, "gabriel_plain.png")).convert("RGBA")
S = base.width
LINES = [("v" + version, ImageFont.truetype(os.path.join(HERE, "Orbitron-700.ttf"), 50), 752, 708),
         ("BUILD " + build, ImageFont.truetype(os.path.join(HERE, "Orbitron-700.ttf"), 30), 752, 748)]
def draw_text(img, fill, stroke, sw):
    d = ImageDraw.Draw(img)
    for t, f, x, y in LINES: d.text((x, y), t, font=f, anchor="mm", fill=fill, stroke_width=sw, stroke_fill=stroke)
shadow = Image.new("RGBA", (S, S), (0, 0, 0, 0)); draw_text(shadow, (2, 6, 14, 160), (2, 6, 14, 160), 10)
base.alpha_composite(shadow.filter(ImageFilter.GaussianBlur(8)))
glow = Image.new("RGBA", (S, S), (0, 0, 0, 0)); draw_text(glow, (0x2D, 0xE2, 0xFF, 255), (0x2D, 0xE2, 0xFF, 255), 5)
base.alpha_composite(glow.filter(ImageFilter.GaussianBlur(10)))
draw_text(base, (255, 255, 255, 255), (0x2D, 0xE2, 0xFF, 255), 3)
base.save(os.path.join(HERE, "gabriel.png"))
sizes = [16, 24, 32, 48, 64, 128, 256]
icons = [(base if s >= 48 else plain).resize((s, s), Image.LANCZOS) for s in sizes]   # no lettering when tiny
for s, im in zip(sizes, icons): im.save(os.path.join(HERE, f"icon-{s}.png"))
icons[-1].save(os.path.join(HERE, "gabriel.ico"), sizes=[(s, s) for s in sizes], append_images=icons[:-1])
print("icon stamped:", version, "build", build)
